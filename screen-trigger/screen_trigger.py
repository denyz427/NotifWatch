"""Click a screen position and press Enter when a saved picture is shown again or NotifWatch sends an MQTT command.

Command line: `python screen_trigger.py --help`. Notebook: screen_trigger.ipynb calls the same functions.
Settings and the saved picture live in the user's profile (`show` prints where). MQTT secrets come from
environment variables or a .env file in that folder, never from the settings file.
"""

from __future__ import annotations

import argparse
import atexit
import contextlib
import copy
import dataclasses
import functools
import getpass
import hashlib
import hmac
import ipaddress
import json
import logging
import math
import os
import queue
import random
import re
import reprlib
import secrets
import sys
import tempfile
import threading
import time
from collections import deque
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, BinaryIO

import mss
from PIL import Image, ImageChops
from PIL.PngImagePlugin import PngInfo

APP_NAME = "screen_trigger"  # folder name in the user's profile: renaming it orphans saved settings
SETTINGS_FILE = "settings.json"
REFERENCE_FILE = "reference.png"
SECRETS_FILE = ".env"
LOCK_FILE = "watcher.lock"
SETTINGS_FORMAT_VERSION = 1
REGION_TEXT_KEY = "screen_trigger_region"  # PNG text chunk that ties the picture to the area it shows

TRIGGERS = ("image", "mqtt", "mqtt_then_image")
# NotifWatch's connection types -> (paho transport, TLS).
TRANSPORTS = {"tcp": ("tcp", False), "ssl": ("tcp", True), "ws": ("websockets", False), "wss": ("websockets", True)}
SECRET_VARIABLE = "SCREEN_TRIGGER_MQTT_SECRET"
PASSWORD_VARIABLE = "SCREEN_TRIGGER_MQTT_PASSWORD"

MAX_CLOCK_DIFFERENCE_SECONDS = 5.0  # same limit as the app (MqttSignature.kt)
SIGNATURE_HEX_CHARS = 16
MAX_PAYLOAD_BYTES = 64 * 1024
TIMESTAMP = re.compile(rb"[0-9]{1,15}(?:\.[0-9]{1,15})?")
REFUSAL_NOTE_SECONDS = 60.0

MAX_COORDINATE = 32767
MAX_REGION_SIDE = 8192  # a square of this side stays below Pillow's size limit for pictures
SHOWN_POLLS = 2  # polls in a row that must match before the click
RETRY_SECONDS = 2.0  # pause before trying again after a click that could not be done
MQTT_ACTION_TRIES = 3  # trigger mqtt: tries per command; a picture trigger retries while the picture is shown
SCREEN_RETRY_SECONDS = 1.0

SAMPLE_SECONDS = 0.008  # one pointer update per 8 ms, like a 125 Hz mouse
MIN_MOVE_SECONDS, MAX_MOVE_SECONDS = 0.08, 1.6
FITTS_A, FITTS_B, FITTS_TARGET_PIXELS = 0.10, 0.12, 20.0  # movement time = A + B * log2(distance / target + 1)
CORRECTION_MIN_PIXELS, CORRECTION_CHANCE, MAX_MISS_PIXELS = 300.0, 0.5, 30.0
POINTER_SLACK_PIXELS = 3  # rounding on scaled displays stays below this; a hand on the mouse does not
CLICK_JITTER_PIXELS = 2

Bounds = tuple[int, int, int, int]  # left, top, right, bottom, all inclusive

log = logging.getLogger(APP_NAME)
_quote = reprlib.Repr()  # a wrong value is quoted in the message, cut to a readable length
_quote.maxstring = _quote.maxother = 80


class ScreenTriggerError(Exception):
    """A problem the user can fix; the message says how."""


class SettingsError(ScreenTriggerError):
    """A setting is missing or not allowed."""


# Settings


@dataclass(slots=True)
class Region:
    """A screen rectangle in pixels; left and top are negative on a monitor left of or above the main one."""

    left: int
    top: int
    width: int
    height: int


@dataclass(slots=True)
class Point:
    x: int
    y: int


@dataclass(slots=True)
class MqttSettings:
    host: str = ""
    port: int = 1883
    transport: str = "tcp"
    websocket_path: str = "/mqtt"
    topic: str = ""
    command: str = ""  # the rule's MQTT message in NotifWatch: a fixed text that no notification can produce
    username: str = ""
    signed: bool = True  # messages must carry the app's shared-secret signature


@dataclass(slots=True)
class Settings:
    trigger: str = "image"
    region: Region | None = None
    click_point: Point | None = None
    color_tolerance: int = 16  # largest red/green/blue difference (0-255) that still counts as the same pixel
    match_percent: float = 97.0
    poll_interval_seconds: float = 0.2
    reappear_seconds: float = 1.0  # after a click the picture must be gone this long before it counts as shown again
    armed_timeout_seconds: float = 60.0  # mqtt_then_image: how long to watch for the picture after a command
    enter_delay_seconds: float = 0.4  # time the clicked window gets before Enter is pressed
    mqtt: MqttSettings = field(default_factory=MqttSettings)


def settings_folder() -> Path:
    """Default folder for settings.json, reference.png and .env, per operating system."""
    home = Path.home()
    if sys.platform == "win32":
        base = Path(os.environ.get("APPDATA") or home / "AppData" / "Roaming")
    elif sys.platform == "darwin":
        base = home / "Library" / "Application Support"
    else:
        base = Path(os.environ.get("XDG_CONFIG_HOME") or home / ".config")
    return base / APP_NAME


def _folder(folder: str | Path | None) -> Path:
    return settings_folder() if folder is None else Path(folder)


def _make_folder(folder: Path) -> None:
    try:
        folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    except OSError as error:
        raise SettingsError(f"cannot use the settings folder {folder}: {error}") from error


def _whole(value: Any, name: str, low: int, high: int) -> None:
    if type(value) is not int or not low <= value <= high:
        raise SettingsError(f"{name} must be a whole number from {low} to {high}, not {_quote.repr(value)}")


def _number(value: Any, name: str, low: float, high: float) -> None:
    # The chained comparison is False for NaN, so NaN is refused too.
    if type(value) not in (int, float) or not low <= value <= high:
        raise SettingsError(f"{name} must be a number from {low:g} to {high:g}, not {_quote.repr(value)}")


def _text(value: Any, name: str, max_length: int) -> None:
    # Refused: control characters, and lone surrogates (JSON can hold them, UTF-8 cannot).
    if not isinstance(value, str) or len(value) > max_length or any(
            ord(char) < 32 or 0xD800 <= ord(char) <= 0xDFFF for char in value):
        raise SettingsError(f"{name} must be text of at most {max_length} characters on one line, "
                            f"not {_quote.repr(value)}")


def _require_host(host: str) -> None:
    """Refuse what the app's broker field accepts but a socket does not: tcp://name, name:port, spaces."""
    problem = any(char in host for char in " /<>@")
    if ":" in host and not problem:
        try:
            ipaddress.IPv6Address(host)
        except ValueError:
            problem = True
    try:
        host.encode("idna")  # paho's network thread dies on a name the idna codec refuses
    except UnicodeError:
        problem = True
    if problem:
        raise SettingsError(f"mqtt.host must be only the broker's host name or IP address, without tcp:// and "
                            f"without the port (that is mqtt.port), not {_quote.repr(host)}")


def validate(settings: Settings) -> None:
    """Raise SettingsError for the first setting whose type or range is wrong."""
    if settings.trigger not in TRIGGERS:
        raise SettingsError(f"trigger must be one of {', '.join(TRIGGERS)}, not {_quote.repr(settings.trigger)}")
    region = settings.region
    if region is not None:
        if not isinstance(region, Region):
            raise SettingsError("region must hold left, top, width and height")
        _whole(region.left, "region.left", -MAX_COORDINATE, MAX_COORDINATE)
        _whole(region.top, "region.top", -MAX_COORDINATE, MAX_COORDINATE)
        _whole(region.width, "region.width", 1, MAX_REGION_SIDE)
        _whole(region.height, "region.height", 1, MAX_REGION_SIDE)
    point = settings.click_point
    if point is not None:
        if not isinstance(point, Point):
            raise SettingsError("click_point must hold x and y")
        _whole(point.x, "click_point.x", -MAX_COORDINATE, MAX_COORDINATE)
        _whole(point.y, "click_point.y", -MAX_COORDINATE, MAX_COORDINATE)
    _whole(settings.color_tolerance, "color_tolerance", 0, 255)
    _number(settings.match_percent, "match_percent", 1, 100)
    _number(settings.poll_interval_seconds, "poll_interval_seconds", 0.02, 60)
    _number(settings.reappear_seconds, "reappear_seconds", 0, 3600)
    _number(settings.armed_timeout_seconds, "armed_timeout_seconds", 1, 86400)
    if settings.trigger == "mqtt_then_image" and (
            settings.armed_timeout_seconds < SHOWN_POLLS * settings.poll_interval_seconds):
        raise SettingsError(f"armed_timeout_seconds must be at least {SHOWN_POLLS} x poll_interval_seconds: the "
                            f"picture has to be seen on {SHOWN_POLLS} polls in a row")
    _number(settings.enter_delay_seconds, "enter_delay_seconds", 0, 60)

    mqtt_settings = settings.mqtt
    if not isinstance(mqtt_settings, MqttSettings):
        raise SettingsError("mqtt must hold host, port, transport, websocket_path, topic, command, username, signed")
    _text(mqtt_settings.host, "mqtt.host", 253)
    _require_host(mqtt_settings.host)
    _whole(mqtt_settings.port, "mqtt.port", 1, 65535)
    if not isinstance(mqtt_settings.transport, str) or mqtt_settings.transport not in TRANSPORTS:
        raise SettingsError(f"mqtt.transport must be one of {', '.join(TRANSPORTS)}, "
                            f"not {_quote.repr(mqtt_settings.transport)}")
    _text(mqtt_settings.websocket_path, "mqtt.websocket_path", 200)
    if not mqtt_settings.websocket_path.startswith("/"):
        raise SettingsError("mqtt.websocket_path must start with /")
    _text(mqtt_settings.topic, "mqtt.topic", 200)
    if "+" in mqtt_settings.topic or "#" in mqtt_settings.topic:
        raise SettingsError("mqtt.topic must be one exact topic, without + or #")
    _text(mqtt_settings.command, "mqtt.command", 1000)
    _text(mqtt_settings.username, "mqtt.username", 200)
    if type(mqtt_settings.signed) is not bool:
        raise SettingsError(f"mqtt.signed must be true or false, not {_quote.repr(mqtt_settings.signed)}")


def _fill(kind: type, data: Any, name: str) -> Any:
    """Build a settings dataclass from a JSON object; a misspelled key is an error, not a silent default."""
    if not isinstance(data, dict):
        raise SettingsError(f"{name} must be an object in braces")
    known = {item.name for item in dataclasses.fields(kind)}
    unknown = sorted(set(data) - known)
    if unknown:
        raise SettingsError(f"unknown setting {unknown[0]!r} in {name}")
    try:
        return kind(**data)
    except TypeError:
        raise SettingsError(f"{name} needs all of: {', '.join(sorted(known))}") from None


def _no_duplicate_keys(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    data = dict(pairs)
    if len(data) != len(pairs):
        raise SettingsError("a setting is written twice")
    return data


def _refuse_constant(name: str) -> None:
    raise SettingsError(f"{name} is not a usable number")


def load_settings(folder: str | Path | None = None) -> Settings:
    """Read settings.json from the folder; the defaults when there is no file yet."""
    path = _folder(folder) / SETTINGS_FILE
    try:
        text = path.read_text(encoding="utf-8-sig")  # Windows editors may add a byte order mark
    except FileNotFoundError:
        return Settings()
    except (OSError, UnicodeError) as error:
        raise SettingsError(f"{path} cannot be read ({error}): save it as UTF-8 text, or delete it to start "
                            "again") from error
    try:
        data = json.loads(text, object_pairs_hook=_no_duplicate_keys, parse_constant=_refuse_constant)
        if not isinstance(data, dict):
            raise SettingsError("the file must hold one object in braces")
        version = data.pop("format_version", None)
        if type(version) is not int or version != SETTINGS_FORMAT_VERSION:
            raise SettingsError(f"format_version is {_quote.repr(version)}; "
                                f"this program reads {SETTINGS_FORMAT_VERSION}")
        if isinstance(data.get("region"), dict):
            data["region"] = _fill(Region, data["region"], "region")
        if isinstance(data.get("click_point"), dict):
            data["click_point"] = _fill(Point, data["click_point"], "click_point")
        if "mqtt" in data:
            data["mqtt"] = _fill(MqttSettings, data["mqtt"], "mqtt")
        settings = _fill(Settings, data, "the settings")
        validate(settings)
    except (ValueError, RecursionError, SettingsError) as error:
        raise SettingsError(f"{path}: {error}. Correct the file, or delete it to start again.") from error
    return settings


def _write_atomic(path: Path, write: Callable[[BinaryIO], Any]) -> None:
    """Write the whole file or nothing: a crash halfway keeps the old file."""
    descriptor, temporary = tempfile.mkstemp(dir=path.parent, prefix=path.name + ".", suffix=".tmp")
    try:
        with os.fdopen(descriptor, "wb") as handle:
            write(handle)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temporary, path)
    except BaseException:
        with contextlib.suppress(OSError):
            os.unlink(temporary)
        raise


def save_settings(settings: Settings, folder: str | Path | None = None) -> Path:
    """Check the settings and write settings.json; return the file."""
    validate(settings)
    path = _folder(folder) / SETTINGS_FILE
    _make_folder(path.parent)
    data = {"format_version": SETTINGS_FORMAT_VERSION, **dataclasses.asdict(settings)}
    text = json.dumps(data, indent=2, ensure_ascii=False) + "\n"
    _write_atomic(path, lambda handle: handle.write(text.encode("utf-8")))
    return path


def _secret(name: str, folder: Path) -> str:
    """The environment variable, else the same name in the folder's .env file, else an empty text."""
    value = os.environ.get(name)
    secrets_file = folder / SECRETS_FILE
    if not value and secrets_file.is_file():
        try:
            from dotenv import dotenv_values
        except ImportError:
            raise ScreenTriggerError(f"{secrets_file} needs python-dotenv: pip install python-dotenv") from None
        try:
            # interpolate=False: a "$" in a password must stay a "$".
            value = dotenv_values(secrets_file, interpolate=False, encoding="utf-8").get(name)
        except (OSError, UnicodeError) as error:
            # Only the kind of error is shown: its text can quote the file's content.
            raise SettingsError(f"{secrets_file} cannot be read ({type(error).__name__}): save it as UTF-8 "
                                "text") from None
    value = value or ""
    try:
        value.encode("utf-8")
    except UnicodeEncodeError:
        raise SettingsError(f"{name} is not UTF-8 text") from None
    return value


def ask_secret() -> None:
    """Ask for the app's shared secret without showing it; it is kept until this Python ends, in no file."""
    secret = getpass.getpass("Shared secret (just Enter to use the one in .env): ")
    if secret:
        os.environ[SECRET_VARIABLE] = secret


def _secrets_file_warning(folder: Path) -> str:
    """Why the folder's .env file is not private enough, or ""."""
    secrets_file = folder / SECRETS_FILE
    with contextlib.suppress(OSError):
        if os.name == "posix" and secrets_file.stat().st_mode & 0o077:
            return f"{secrets_file} can be read by other users of this computer: run chmod 600 on it"
    return ""


def _uses_picture(settings: Settings) -> bool:
    return settings.trigger != "mqtt"


def _uses_mqtt(settings: Settings) -> bool:
    return settings.trigger != "image"


# Screen


def _dpi_awareness() -> int:
    """Ask Windows for per-monitor DPI awareness; return the level in force (2 per monitor, 1 system, 0 none)."""
    import ctypes

    try:
        shcore = ctypes.windll.shcore
        shcore.SetProcessDpiAwareness(2)  # refused, harmlessly, when the process already has a level
        level = ctypes.c_int(0)
        if shcore.GetProcessDpiAwareness(None, ctypes.byref(level)) == 0:
            return level.value
    except (AttributeError, OSError):
        log.debug("cannot set the DPI awareness", exc_info=True)
    return 0


@functools.cache
def _prepare_platform() -> None:
    """Once per process, before any pointer or capture call: make positions mean real screen pixels."""
    if sys.platform == "win32":
        # Without this, pointer positions are scaled on a 125 % or 150 % display and captures are not.
        level = _dpi_awareness()
        if level != 2:
            log.warning("Windows display scaling is not fully handled in this process (DPI awareness %d): positions "
                        "can be off on a scaled screen. Start a fresh Python and import screen_trigger first.", level)
    elif sys.platform.startswith("linux") and (
            os.environ.get("XDG_SESSION_TYPE") == "wayland" or os.environ.get("WAYLAND_DISPLAY")):
        raise ScreenTriggerError("Wayland is not supported: log in with an X11 (Xorg) session")


def _open_screen() -> Any:
    """A capture object; use and close it on the thread that opened it."""
    _prepare_platform()
    try:
        return mss.MSS()
    except mss.ScreenShotError as error:
        raise ScreenTriggerError(f"cannot read the screen: {error}") from error


def _virtual_screen(screen: Any) -> Bounds:
    whole = screen.monitors[0]
    return whole["left"], whole["top"], whole["left"] + whole["width"] - 1, whole["top"] + whole["height"] - 1


def _require_on_screen(bounds: Bounds, region: Region | None = None, point: Point | None = None) -> None:
    left, top, right, bottom = bounds
    screen = f"the screen, which is ({left}, {top}) to ({right}, {bottom})"
    if region is not None and not (
            left <= region.left and top <= region.top
            and region.left + region.width - 1 <= right and region.top + region.height - 1 <= bottom):
        raise SettingsError(f"the picture area {region} is not inside {screen}")
    if point is not None and not (left <= point.x <= right and top <= point.y <= bottom):
        raise SettingsError(f"the click position {point} is not inside {screen}")


def _grab(screen: Any, region: Region) -> Image.Image:
    shot = screen.grab({"left": region.left, "top": region.top, "width": region.width, "height": region.height})
    # shot.size is what the system really returned; the fourth byte of each pixel is ignored.
    return Image.frombytes("RGB", shot.size, shot.bgra, "raw", "BGRX")


def _grab_or_explain(screen: Any, region: Region) -> Image.Image:
    """_grab after checking that the area is on the screen, with capture errors as ScreenTriggerError."""
    _require_on_screen(_virtual_screen(screen), region=region)
    try:
        return _grab(screen, region)
    except mss.ScreenShotError as error:
        raise ScreenTriggerError(f"cannot read the screen: {error}") from error


class Reference:
    """The saved picture, prepared once so that each comparison runs in Pillow's C code."""

    __slots__ = ("image", "detail_pixels", "_detail", "_over_tolerance")

    def __init__(self, image: Image.Image, color_tolerance: int) -> None:
        self.image = image
        self._over_tolerance = [0] * (color_tolerance + 1) + [255] * (255 - color_tolerance)
        plain_colour = max(image.getcolors(image.width * image.height))[1]
        plain = Image.new("RGB", image.size, plain_colour)
        # Detail = pixels that are not the background colour. Without this a blank area of the same
        # colour would match a small text on a plain background by more than 97 %.
        self._detail = self._mismatch(ImageChops.difference(image, plain))
        self.detail_pixels: int = self._detail.histogram()[255]

    def _mismatch(self, difference: Image.Image) -> Image.Image:
        """Mask that is 255 where a pixel differs by more than the tolerance on any channel."""
        red, green, blue = difference.split()
        return ImageChops.lighter(ImageChops.lighter(red, green), blue).point(self._over_tolerance)

    def match_percent(self, frame: Image.Image) -> float:
        """How much of the picture is in the frame: the lower of all pixels and detail pixels, 0 to 100."""
        if frame.size != self.image.size:
            raise ScreenTriggerError(f"the screen area is {frame.size} pixels but the saved picture is "
                                     f"{self.image.size}: the display scaling changed, capture the picture again")
        difference = ImageChops.difference(self.image, frame)
        if difference.getbbox() is None:
            return 100.0
        mismatch = self._mismatch(difference)
        wrong = mismatch.histogram()[255] / (frame.width * frame.height)
        wrong_detail = mismatch.histogram(self._detail)[255] / self.detail_pixels
        return 100.0 * (1.0 - max(wrong, wrong_detail))


def _reference(image: Image.Image, settings: Settings) -> Reference:
    reference = Reference(image, settings.color_tolerance)
    if reference.detail_pixels == 0:
        raise ScreenTriggerError("the picture is one plain colour at this color_tolerance, so there is nothing to "
                                 "recognise: choose an area with text or a shape in it")
    return reference


def _region_text(region: Region) -> str:
    return f"{region.left},{region.top},{region.width},{region.height}"


def _count_down(seconds: float, what: str) -> None:
    for left in range(math.ceil(seconds), 0, -1):
        print(f"{what} in {left} s", flush=True)
        time.sleep(min(1.0, seconds))


def capture_reference(settings: Settings, folder: str | Path | None = None, delay_seconds: float = 0.0) -> Path:
    """Save what settings.region shows now as the picture to wait for; return the PNG file.

    Show the picture and move the pointer off it first; delay_seconds gives time for that.
    A watcher that is running keeps the picture it started with.
    """
    validate(settings)
    if settings.region is None:
        raise SettingsError("set the picture area (region) first")
    path = _folder(folder) / REFERENCE_FILE
    with _open_screen() as screen:
        _require_on_screen(_virtual_screen(screen), region=settings.region)
        _count_down(delay_seconds, "Saving the picture")
        image = _grab_or_explain(screen, settings.region)
    _reference(image, settings)
    details = PngInfo()
    details.add_text(REGION_TEXT_KEY, _region_text(settings.region))
    _make_folder(path.parent)
    _write_atomic(path, lambda handle: image.save(handle, format="PNG", pnginfo=details))
    return path


def load_reference(settings: Settings, folder: str | Path | None = None) -> Reference:
    """Read reference.png and check that it belongs to settings.region."""
    path = _folder(folder) / REFERENCE_FILE
    if settings.region is None:
        raise SettingsError("set the picture area (region) first")
    try:
        with Image.open(path, formats=["PNG"]) as opened:
            saved_region = opened.text.get(REGION_TEXT_KEY)
            image = opened.convert("RGB")
    except FileNotFoundError:
        raise ScreenTriggerError("there is no saved picture yet: capture it first") from None
    except (OSError, ValueError, SyntaxError, Image.DecompressionBombError) as error:
        raise ScreenTriggerError(f"{path} cannot be read ({error}): capture the picture again") from error
    if saved_region != _region_text(settings.region):
        raise ScreenTriggerError("the picture area changed after the picture was saved: capture it again")
    return _reference(image, settings)


def match_now(settings: Settings, folder: str | Path | None = None) -> float:
    """How well the screen area matches the saved picture right now, in percent."""
    validate(settings)
    reference = load_reference(settings, folder)
    with _open_screen() as screen:
        return reference.match_percent(_grab_or_explain(screen, settings.region))


def check(settings: Settings, folder: str | Path | None = None, seconds: float | None = 10.0) -> None:
    """Print the match twice a second (until Ctrl+C when seconds is None), to tune match_percent."""
    validate(settings)
    reference = load_reference(settings, folder)
    end = None if seconds is None else time.monotonic() + seconds
    with _open_screen() as screen:
        while end is None or time.monotonic() < end:
            percent = reference.match_percent(_grab_or_explain(screen, settings.region))
            verdict = "shown" if percent >= settings.match_percent else "not shown"
            print(f"match {percent:6.2f} %  (needs {settings.match_percent:g} %)  ->  {verdict}", flush=True)
            time.sleep(0.5)


# Pointer and keyboard


def _input_modules() -> tuple[Any, Any]:
    """pynput's mouse and keyboard modules, imported late: on Linux the import itself needs the X display."""
    _prepare_platform()
    try:
        from pynput import keyboard, mouse
    except ImportError as error:
        reason = str(error).split("\n", 1)[0]  # pynput adds paragraphs of advice for other setups
        raise ScreenTriggerError(f"cannot control the mouse and keyboard: {reason}") from error
    return mouse, keyboard


def _pointer_position(mouse: Any) -> tuple[int, int] | None:
    """Where the pointer is; None when the system does not say (a locked Windows screen)."""
    position = mouse.position
    return None if position is None else (round(position[0]), round(position[1]))


def pick_point(seconds: float = 5.0, what: str = "the click position") -> Point:
    """Count down while the user holds the pointer over a spot, then return that spot."""
    mouse = _input_modules()[0].Controller()
    print(f"Hold the pointer over {what}.", flush=True)
    _count_down(seconds, "Reading the pointer")
    position = _pointer_position(mouse)
    if position is None:
        raise ScreenTriggerError("cannot read the pointer position (is the screen locked?)")
    print(f"{what}: x={position[0]} y={position[1]}", flush=True)
    return Point(*position)


def pick_region(seconds: float = 5.0) -> Region:
    """Pick two opposite corners of the picture area with the pointer."""
    first = pick_point(seconds, "one corner of the picture area")
    second = pick_point(seconds, "the opposite corner")
    left, top = min(first.x, second.x), min(first.y, second.y)
    return Region(left, top, abs(first.x - second.x) + 1, abs(first.y - second.y) + 1)


def _between(rng: random.Random, low: float, high: float) -> float:
    return low + (high - low) * rng.random()


def _bell(rng: random.Random, low: float, high: float) -> float:
    """A value from low to high that is most often near the middle."""
    return low + (high - low) * (rng.random() + rng.random()) / 2


def pointer_path(start: tuple[int, int], end: tuple[int, int], rng: random.Random,
                 bounds: Bounds | None = None) -> list[tuple[int, int, float]]:
    """Hand-like pointer positions from start to end as (x, y, seconds after the start); empty when equal.

    The stroke starts slowly, speeds up and slows down (minimum-jerk profile), bows a little to one
    side, and a long move may land slightly off and correct itself. The last position is exactly end.
    """
    distance = math.dist(start, end)
    if distance == 0:
        return []
    seconds = (FITTS_A + FITTS_B * math.log2(distance / FITTS_TARGET_PIXELS + 1)) * _between(rng, 0.8, 1.25)
    seconds = min(max(seconds, MIN_MOVE_SECONDS), MAX_MOVE_SECONDS)
    strokes: list[tuple[tuple[float, float], tuple[float, float], float]] = [(start, end, seconds)]
    if distance >= CORRECTION_MIN_PIXELS and rng.random() < CORRECTION_CHANCE:
        ux, uy = (end[0] - start[0]) / distance, (end[1] - start[1]) / distance
        along = max(-MAX_MISS_PIXELS, min(MAX_MISS_PIXELS, distance * _between(rng, -0.04, 0.03)))
        across = along * _between(rng, -0.4, 0.4)
        aim = (end[0] + ux * along - uy * across, end[1] + uy * along + ux * across)
        share = _between(rng, 0.15, 0.25)
        strokes = [(start, aim, seconds * (1 - share)), (aim, end, seconds * share)]
    path: list[tuple[int, int, float]] = []
    last = (start[0], start[1])
    elapsed = 0.0
    for index, ((ax, ay), (bx, by), stroke_seconds) in enumerate(strokes):
        length = math.hypot(bx - ax, by - ay) or 1.0
        nx, ny = -(by - ay) / length, (bx - ax) / length  # unit vector across the stroke
        bow, skew = length * _between(rng, -0.07, 0.07), _between(rng, 0.7, 1.4)
        wave = length * _between(rng, -0.015, 0.015)
        steps = max(1, math.ceil(stroke_seconds / SAMPLE_SECONDS))
        for step in range(1, steps + 1):
            t = step / steps
            s = t * t * t * (10 + t * (6 * t - 15))  # minimum-jerk progress from 0 to 1
            side = bow * math.sin(math.pi * s**skew) + wave * math.sin(2 * math.pi * s)
            x, y = round(ax + (bx - ax) * s + nx * side), round(ay + (by - ay) * s + ny * side)
            if bounds is not None:
                x, y = min(max(x, bounds[0]), bounds[2]), min(max(y, bounds[1]), bounds[3])
            if step == steps and index == len(strokes) - 1:
                x, y = end
            if (x, y) != last:
                last = (x, y)
                path.append((x, y, elapsed + stroke_seconds * t))
        elapsed += stroke_seconds
    return path


def _near(first: tuple[int, int], second: tuple[int, int]) -> bool:
    return max(abs(first[0] - second[0]), abs(first[1] - second[1])) <= POINTER_SLACK_PIXELS


def _hold(device: Any, key: Any, seconds: float) -> None:
    """Press a mouse button or key for a moment; it is released even when interrupted."""
    device.press(key)
    try:
        time.sleep(seconds)
    finally:
        device.release(key)


def _primary_button() -> Any:
    """The pynput button that the system takes as the primary (left) click."""
    from pynput.mouse import Button

    if sys.platform == "win32":
        import ctypes

        # "Switch primary and secondary buttons" also swaps clicks sent by programs. 23 = SM_SWAPBUTTON.
        if ctypes.windll.user32.GetSystemMetrics(23):
            return Button.right
    return Button.left


def perform_action(mouse: Any, keyboard: Any, target: Point, bounds: Bounds, enter_delay_seconds: float,
                   stop: threading.Event, rng: random.Random, click: bool = True,
                   confirm: Callable[[], bool] | None = None) -> tuple[bool, str]:
    """Move the pointer like a hand, left-click the target and press Enter.

    Returns (clicked, problem); problem is "" when everything was done, else what was not and why.
    With click=False the pointer only moves. confirm is asked just before the click; False gives it up.
    """
    from pynput.keyboard import Key

    start = _pointer_position(mouse)
    if start is None:
        return False, "cannot read the pointer position (is the screen locked?)"
    aim = (min(max(target.x + rng.randint(-CLICK_JITTER_PIXELS, CLICK_JITTER_PIXELS), bounds[0]), bounds[2]),
           min(max(target.y + rng.randint(-CLICK_JITTER_PIXELS, CLICK_JITTER_PIXELS), bounds[1]), bounds[3]))
    path = pointer_path(start, aim, rng, bounds)
    # Where the pointer may be found before the next step: where it was put, or where the system
    # moved it instead (a screen edge). Anywhere else means a person is using the mouse.
    expected: tuple[tuple[int, int], ...] = (start,)
    began = time.monotonic()
    for index, (x, y, due) in enumerate(path):
        if stop.is_set():
            return False, "stopped"
        delay = began + due - time.monotonic()
        if delay > 0:
            time.sleep(delay)
        elif delay < -SAMPLE_SECONDS and index < len(path) - 1:
            continue  # running late: skip this position instead of replaying the backlog in a burst
        position = _pointer_position(mouse)
        if position is None or not any(_near(position, spot) for spot in expected):
            return False, "someone moved the mouse"
        mouse.position = (x, y)
        landed = _pointer_position(mouse)
        expected = ((x, y),) if landed is None else ((x, y), landed)
    time.sleep(_bell(rng, 0.05, 0.25))
    position = _pointer_position(mouse)
    if stop.is_set():
        return False, "stopped"
    if position is None or not _near(position, aim):
        return False, "the pointer is not on the click position (someone moved the mouse, or the screen is locked)"
    if not click:
        return False, ""
    if confirm is not None and not confirm():
        return False, "the picture is no longer shown"
    _hold(mouse, _primary_button(), _bell(rng, 0.06, 0.14))
    try:
        if stop.wait(enter_delay_seconds * _between(rng, 0.85, 1.15)):
            return True, "stopped before Enter"
        _hold(keyboard, Key.enter, _bell(rng, 0.06, 0.17))
    except Exception as error:  # noqa: BLE001 - the click is done: say so, or the caller would click again
        return True, f"{type(error).__name__}: {error}"
    return True, ""


def test_action(settings: Settings, click: bool = False, delay_seconds: float = 3.0) -> str:
    """Move the pointer to the click position now; with click=True also click and press Enter.

    Returns "" when done, else why not.
    """
    validate(settings)
    if settings.click_point is None:
        raise SettingsError("set the click position (click_point) first")
    if _watcher is not None and _watcher.running:
        raise ScreenTriggerError("the watcher is running: stop it before testing the click")
    mouse, keyboard = _input_modules()
    with _open_screen() as screen:
        bounds = _virtual_screen(screen)
    _require_on_screen(bounds, point=settings.click_point)
    _count_down(delay_seconds, "Moving the pointer" + (", clicking and pressing Enter" if click else ""))
    return perform_action(mouse.Controller(), keyboard.Controller(), settings.click_point, bounds,
                          settings.enter_delay_seconds, threading.Event(), random.Random(), click)[1]


# MQTT


def verify_payload(payload: bytes, secret: bytes, now: float) -> tuple[str | None, str]:
    """Check a message as NotifWatch does; return (command, "") or (None, why it was refused).

    With a secret the form is sig:ts:command, where sig is the first 16 hex characters of
    HMAC-SHA256(secret, "ts:command") and ts (Unix seconds) is at most 5 s from now. Without a
    secret the payload is the command itself.
    """
    if len(payload) > MAX_PAYLOAD_BYTES:
        return None, "it is too long"
    command_bytes = payload
    if secret:
        parts = payload.split(b":", 2)
        # The strict timestamp form refuses "nan", which would otherwise never expire.
        if len(parts) != 3 or TIMESTAMP.fullmatch(parts[1]) is None:
            return None, "it is not in the form sig:ts:command (is a shared secret set in the app's rule?)"
        signature, timestamp, command_bytes = parts
        message = timestamp + b":" + command_bytes
        expected = hmac.new(secret, message, hashlib.sha256).hexdigest()[:SIGNATURE_HEX_CHARS]
        if not hmac.compare_digest(signature, expected.encode("ascii")):
            return None, "its signature is wrong (is the shared secret the same on both sides?)"
        difference = now - float(timestamp)
        if abs(difference) > MAX_CLOCK_DIFFERENCE_SECONDS:
            return None, (f"it is genuine but its time differs by {difference:+.1f} s from this computer's clock "
                          f"(limit {MAX_CLOCK_DIFFERENCE_SECONDS:g} s): set the clocks of phone and computer")
    try:
        command = command_bytes.decode("utf-8")
    except UnicodeDecodeError:
        return None, "it is not UTF-8 text"
    if not secret and not command.strip():
        return None, "it is empty"
    return command, ""


def _never_raise(callback: Callable[..., None]) -> Callable[..., None]:
    """paho ends its network thread when a callback raises, and then no message arrives any more."""

    @functools.wraps(callback)
    def safe(*arguments: Any) -> None:
        try:
            callback(*arguments)
        except Exception:  # noqa: BLE001 - any error here must be logged, not kill the thread
            log.exception("MQTT: error while handling an event")

    return safe


class MqttListener:
    """Receives NotifWatch commands; `received` gets the monotonic arrival time of each accepted one."""

    def __init__(self, settings: MqttSettings, secret: str, password: str, note: Callable[[str], None]) -> None:
        import paho.mqtt.client as mqtt

        self._host, self._port, self._topic = settings.host, settings.port, settings.topic
        if settings.signed and not secret:
            raise SettingsError("mqtt.signed is true but there is no shared secret")
        self._command = settings.command.strip()  # the app also compares the trimmed text
        self._secret = secret.encode("utf-8") if settings.signed else b""
        self._started_at = time.time()
        self._note = note
        self._last_said = ""
        self._stopping = False
        self._login_refused = False
        self._refusal_noted_at = -math.inf
        self._accepted: dict[bytes, float] = {}  # signature and time of recent messages -> when accepted
        self.received: queue.Queue[float] = queue.Queue(maxsize=16)
        self.connected = False
        self.refused = 0
        self.last_refusal = ""
        self.other_commands = 0

        transport, use_tls = TRANSPORTS[settings.transport]
        # At most 23 letters and digits: every MQTT 3.1.1 broker accepts that.
        self._client = client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2,
                                            client_id=f"screentrigger{secrets.token_hex(4)}", transport=transport)
        client.connect_timeout = 5.0  # also the longest that stop() can wait for an attempt under way
        client.reconnect_delay_set(min_delay=1, max_delay=30)
        if use_tls:
            client.tls_set()  # checks the certificate chain against the system store, and the host name
        if transport == "websockets":
            client.ws_set_options(path=settings.websocket_path)
        if settings.username:
            client.username_pw_set(settings.username, password or None)
        client.on_connect = self._on_connect
        client.on_connect_fail = self._on_connect_fail
        client.on_disconnect = self._on_disconnect
        client.on_subscribe = self._on_subscribe
        client.on_message = self._on_message

    def start(self) -> None:
        """Connect; a broker that cannot be reached yet is retried in the background."""
        try:
            self._client.connect(self._host, self._port, keepalive=30)
        except OSError as error:
            self._say(f"MQTT: cannot reach {self._host}:{self._port} ({error}); trying again in the background")
        self._client.loop_start()

    def stop(self) -> None:
        self._stopping = True
        try:
            self._client.disconnect()
            self._client.loop_stop()
        except (AttributeError, OSError):  # paho's thread can end between its own check and join
            log.debug("MQTT: ignored error while stopping", exc_info=True)
        self.connected = False

    def _say(self, message: str) -> None:
        if message != self._last_said:  # a broker that stays down must not repeat one line for ever
            self._last_said = message
            self._note(message)

    @_never_raise
    def _on_connect(self, client: Any, _userdata: Any, _flags: Any, reason_code: Any, _properties: Any) -> None:
        self._login_refused = reason_code.is_failure
        if reason_code.is_failure:
            self._say(f"MQTT: the broker refused the connection ({reason_code}): check user name and password")
            return
        client.subscribe(self._topic, qos=1)  # after every reconnect: the broker does not keep it

    @_never_raise
    def _on_subscribe(self, _client: Any, _userdata: Any, _mid: Any, reason_codes: Any, _properties: Any) -> None:
        if any(code.is_failure for code in reason_codes):
            self._say("MQTT: the broker refused the subscription to the topic")
            return
        self.connected = True
        self._say("MQTT: connected and listening")

    @_never_raise
    def _on_connect_fail(self, _client: Any, _userdata: Any) -> None:
        # paho passes no reason, but calls this while it handles the error (None if that ever changes).
        error = sys.exception()
        reason = f" ({error})" if error is not None else ""
        self._say(f"MQTT: cannot reach {self._host}:{self._port}{reason}; still trying")

    @_never_raise
    def _on_disconnect(self, _client: Any, _userdata: Any, _flags: Any, reason_code: Any, _properties: Any) -> None:
        was_connected, self.connected = self.connected, False
        if self._stopping:
            return
        if was_connected:
            self._say(f"MQTT: connection lost ({reason_code}); reconnecting")
        elif not self._login_refused:
            self._say("MQTT: the broker closed the connection before it was ready: check the connection type and port")

    @_never_raise
    def _on_message(self, _client: Any, _userdata: Any, message: Any) -> None:
        if message.retain:
            return  # a stored old message, not a command sent now (the app ignores these too)
        payload = bytes(message.payload)
        now = time.time()
        command, problem = verify_payload(payload, self._secret, now)
        if command is not None and command.strip() != self._command:
            self.other_commands += 1
            return
        if command is not None and self._secret:
            problem = self._replay_problem(payload, now)
        if problem:
            # The text of a refused message is never kept or logged: it can be a notification's content.
            self.refused += 1
            self.last_refusal = problem
            if time.monotonic() - self._refusal_noted_at >= REFUSAL_NOTE_SECONDS:
                self._note(f"MQTT: a message was refused because {problem}")
                self._refusal_noted_at = time.monotonic()
            return
        with contextlib.suppress(queue.Full):
            self.received.put_nowait(time.monotonic())

    def _replay_problem(self, payload: bytes, now: float) -> str:
        """Why a correctly signed message must not count (again), or ""."""
        signature, timestamp = payload.split(b":", 2)[:2]
        if float(timestamp) < self._started_at:
            return "it was sent before this watcher started"  # an earlier watcher may have acted on it
        valid_seconds = 2 * MAX_CLOCK_DIFFERENCE_SECONDS  # one message passes the time check for at most this long
        for key in [key for key, accepted_at in self._accepted.items() if abs(now - accepted_at) > valid_seconds]:
            del self._accepted[key]
        key = signature + b":" + timestamp
        if key in self._accepted:
            return "it was received before"  # a QoS 1 redelivery, or a recorded message sent again
        if len(self._accepted) >= 256:
            return "too many commands arrived within a few seconds"
        self._accepted[key] = now
        return ""


# Watcher


def _lock_folder(folder: Path) -> int:
    """Take the folder's watcher lock, so two programs never click for the same settings.

    The system frees the lock when the process ends, however it ends. The file itself stays.
    """
    try:
        descriptor = os.open(folder / LOCK_FILE, os.O_RDWR | os.O_CREAT | getattr(os, "O_NOFOLLOW", 0), 0o600)
    except OSError as error:
        raise ScreenTriggerError(f"cannot use {folder / LOCK_FILE}: {error}") from error
    try:
        if sys.platform == "win32":
            import msvcrt

            msvcrt.locking(descriptor, msvcrt.LK_NBLCK, 1)
        else:
            import fcntl

            fcntl.flock(descriptor, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        os.close(descriptor)
        raise ScreenTriggerError(f"a watcher is already running with the settings in {folder}: stop it first "
                                 "(in a notebook: stop(), or restart the kernel)") from None
    return descriptor


def _unlock_folder(descriptor: int) -> None:
    with contextlib.suppress(OSError):
        if sys.platform == "win32":
            import msvcrt

            msvcrt.locking(descriptor, msvcrt.LK_UNLCK, 1)
        os.close(descriptor)


class Watcher:
    """Waits for the chosen trigger on a background thread and performs the click each time."""

    def __init__(self, settings: Settings, folder: str | Path | None = None, dry_run: bool = False) -> None:
        validate(settings)
        self.settings = copy.deepcopy(settings)  # later edits in a notebook must not change a running watcher
        self.folder = _folder(folder)
        self.dry_run = dry_run
        self.state = "not started"
        self.actions = 0
        self.error = ""
        self.events: deque[str] = deque(maxlen=50)
        self._events_lock = threading.Lock()  # status() on the caller's thread reads while other threads add
        self._confirm: Callable[[], bool] | None = None
        self._stop = threading.Event()
        # Waited on instead of Thread.join: before Python 3.13 a Ctrl+C during join(timeout) makes a
        # running thread count as ended, and the program would exit in the middle of a click.
        self._finished = threading.Event()
        self._thread: threading.Thread | None = None
        self._lock: int | None = None
        self._listener: MqttListener | None = None
        self._reference: Reference | None = None
        self._screen: Any = None
        self._screen_failed = False
        self._bounds: Bounds = (0, 0, 0, 0)
        self._mouse: Any = None
        self._keyboard: Any = None
        self._armed_until: float | None = None
        self._rng = random.Random()

    @property
    def running(self) -> bool:
        return self._thread is not None and not self._finished.is_set()

    def start(self) -> None:
        """Check everything on the caller's thread, so a problem is reported here; then watch in the background."""
        if self._thread is not None:
            raise ScreenTriggerError("this watcher was started before: make a new one")
        settings = self.settings
        if settings.click_point is None:
            raise SettingsError("set the click position (click_point) first")
        secret = password = ""
        if _uses_mqtt(settings):
            # A command is required: without one, a message that another rule signed with the same secret,
            # copied to this topic, would click.
            if not settings.mqtt.host or not settings.mqtt.topic or not settings.mqtt.command.strip():
                raise SettingsError("set mqtt.host, mqtt.topic and mqtt.command first")
            secret = _secret(SECRET_VARIABLE, self.folder)
            password = _secret(PASSWORD_VARIABLE, self.folder)
            if settings.mqtt.signed and not secret:
                secrets_file = self.folder / SECRETS_FILE
                renamed = ""
                if secrets_file.with_name(SECRETS_FILE + ".txt").is_file():
                    renamed = (f" (there is a {SECRETS_FILE}.txt: rename it to {SECRETS_FILE}; Notepad adds .txt "
                               "unless the file type is All files)")
                raise SettingsError(f"mqtt.signed is true but there is no shared secret: set the environment "
                                    f"variable {SECRET_VARIABLE}, or write {SECRET_VARIABLE}=... into "
                                    f"{secrets_file}{renamed}")
        if _uses_picture(settings):
            self._reference = load_reference(settings, self.folder)
        _make_folder(self.folder)
        self._lock = _lock_folder(self.folder)
        try:
            with _open_screen() as screen:
                self._bounds = _virtual_screen(screen)
                _require_on_screen(self._bounds, point=settings.click_point)
                if self._reference is not None:
                    # One real capture now: a picture of another size, or a screen that cannot be read, shows here.
                    self._reference.match_percent(_grab_or_explain(screen, settings.region))
            if not self.dry_run:
                # Made here because macOS wants the keyboard controller created on the main thread.
                mouse, keyboard = _input_modules()
                self._mouse, self._keyboard = mouse.Controller(), keyboard.Controller()
            if _uses_mqtt(settings):
                self._listener = MqttListener(settings.mqtt, secret, password, self._note)
        except BaseException:
            _unlock_folder(self._lock)
            raise
        if _uses_mqtt(settings):
            self._warn_about_mqtt(secret, password)
        region, point = settings.region, settings.click_point
        if _uses_picture(settings):
            if (region.left <= point.x < region.left + region.width
                    and region.top <= point.y < region.top + region.height):
                # No second look before the click here: the pointer over the picture may change how it looks.
                self._note("the click position is inside the picture area: if the picture looks different while the "
                           "pointer rests on it, it is not recognised until the pointer leaves; a nearby area "
                           "that does not change is safer")
            else:
                self._confirm = self._still_shown
        self.state = "starting"
        self._thread = threading.Thread(target=self._run, name="screen-trigger", daemon=True)
        self._thread.start()

    def _warn_about_mqtt(self, secret: str, password: str) -> None:
        mqtt_settings = self.settings.mqtt
        if not mqtt_settings.signed:
            self._note("MQTT: messages are not signed, so anyone who can publish to the topic can make this computer "
                       "click. Set a shared secret in the app's rule and mqtt.signed to true.", logging.WARNING)
        elif len(secret) < 16:
            self._note(f"MQTT: the shared secret has only {len(secret)} characters; a short one can be guessed from "
                       "one recorded message. Use a long random one in the app's rule and here.", logging.WARNING)
        if password and not mqtt_settings.username:
            self._note("MQTT: the broker password is not used, because mqtt.username is empty", logging.WARNING)
        elif password and not TRANSPORTS[mqtt_settings.transport][1]:
            self._note(f"MQTT: the password is sent unencrypted over {mqtt_settings.transport}; prefer ssl or wss",
                       logging.WARNING)
        if warning := _secrets_file_warning(self.folder):
            self._note(warning, logging.WARNING)

    def stop(self, timeout: float = 15.0) -> None:
        """Stop watching; a click or an MQTT connection attempt under way ends first (a few seconds at most)."""
        self._stop.set()
        if (self._thread is not None and self._thread is not threading.current_thread()
                and not self._finished.wait(timeout)):
            log.warning("the watcher has not stopped yet: it ends when its current step does")

    def join(self, timeout: float | None = None) -> None:
        """Wait until the watcher has ended, at most timeout seconds."""
        if self._thread is not None:
            self._finished.wait(timeout)

    def status(self) -> str:
        """State, counters and the latest events, as text."""
        lines = [f"state: {self.state}",
                 f"trigger: {self.settings.trigger}" + (" (dry run)" if self.dry_run else ""),
                 f"clicks done: {self.actions}"]
        listener = self._listener
        if listener is not None:
            lines.append(f"MQTT connected: {'yes' if listener.connected else 'no'}")
            if listener.refused:
                lines.append(f"MQTT messages refused: {listener.refused}; the last one because {listener.last_refusal}")
            if listener.other_commands:
                lines.append(f"MQTT messages with another text than mqtt.command: {listener.other_commands}")
        if self.error:
            lines.append(f"error: {self.error}")
        with self._events_lock:
            events = list(self.events)
        return "\n".join([*lines, "latest events:", *(f"  {event}" for event in events)])

    def _note(self, message: str, level: int = logging.INFO) -> None:
        with self._events_lock:
            self.events.append(f"{time.strftime('%H:%M:%S')} {message}")
        log.log(level, message)

    def _run(self) -> None:
        try:
            if self._listener is not None:
                self.state = "connecting to the MQTT broker"
                self._listener.start()
            self._watch()
            self.state = "stopped"
        except Exception as error:  # noqa: BLE001 - the thread must report every error instead of dying silently
            self.error = f"{type(error).__name__}: {error}"
            self.state = "stopped by an error"
            log.error("stopped by an error: %s", self.error, exc_info=not isinstance(error, ScreenTriggerError))
        finally:
            if self._listener is not None:
                self._listener.stop()
            self._close_screen()
            if self._lock is not None:
                _unlock_folder(self._lock)
            self._note(self.state)
            self._finished.set()

    def _watch(self) -> None:
        settings = self.settings
        must_reappear = False
        while not self._stop.is_set():
            if self._listener is not None:
                self.state = "waiting for an MQTT command"
                arrived = self._next_message()
                if arrived is None:
                    return
                if settings.trigger == "mqtt":
                    self._note("MQTT command received")
                    tries = 1
                    while not (clicked := self._act()) and tries < MQTT_ACTION_TRIES and not self._stop.wait(
                            RETRY_SECONDS):
                        tries += 1
                    if clicked:
                        self._ignore_waiting_commands()
                    elif not self._stop.is_set():
                        self._note("gave up on this MQTT command")
                    continue
                self._armed_until = arrived + settings.armed_timeout_seconds
                self._note(f"MQTT command received: watching for the picture for {settings.armed_timeout_seconds:g} s")
            clicked = False
            while not clicked and self._wait_for_picture(must_reappear):
                clicked = self._act()
                must_reappear = False
                if not clicked:
                    self._stop.wait(RETRY_SECONDS)
            if clicked and self._listener is not None:
                self._ignore_waiting_commands()
            must_reappear = clicked and settings.trigger == "image"

    def _ignore_waiting_commands(self) -> None:
        if self._newest_message() is not None:
            self._note("MQTT command(s) that arrived during the click were ignored")

    def _next_message(self) -> float | None:
        """Arrival time of the next MQTT command; None when stopped."""
        while not self._stop.is_set():
            with contextlib.suppress(queue.Empty):
                return self._listener.received.get(timeout=0.25)
        return None

    def _newest_message(self) -> float | None:
        """Empty the queue; arrival time of the newest command in it, or None."""
        newest = None
        with contextlib.suppress(queue.Empty):
            while True:
                newest = self._listener.received.get_nowait()
        return newest

    def _wait_for_picture(self, must_reappear: bool) -> bool:
        """Poll until the picture is shown; False when stopped or when the MQTT command has expired.

        After a click (must_reappear) the picture has to be gone for reappear_seconds first, so a
        picture that stays on screen, or has a blinking part, is clicked once.
        """
        settings = self.settings
        gone_polls_needed = max(1, math.ceil(settings.reappear_seconds / settings.poll_interval_seconds))
        self.state = "watching for the picture"
        armed = not must_reappear
        shown_polls = gone_polls = 0
        while not self._stop.is_set():
            if self._armed_until is not None:
                newer = self._newest_message()
                if newer is not None:
                    self._armed_until = newer + settings.armed_timeout_seconds
                if time.monotonic() > self._armed_until:
                    self._note("the picture did not appear in time: waiting for the next MQTT command")
                    return False
            percent = self._match()
            if percent is None:
                shown_polls = gone_polls = 0
                self._stop.wait(max(settings.poll_interval_seconds, SCREEN_RETRY_SECONDS))
                continue
            if percent >= settings.match_percent:
                shown_polls, gone_polls = shown_polls + 1, 0
                if armed and shown_polls >= SHOWN_POLLS:
                    self._note(f"the picture is shown (match {percent:.1f} %)")
                    return True
            else:
                shown_polls, gone_polls = 0, gone_polls + 1
                armed = armed or gone_polls >= gone_polls_needed
            self._stop.wait(settings.poll_interval_seconds)
        return False

    def _match(self) -> float | None:
        """Match of the watched area right now; None while the screen cannot be read."""
        try:
            if self._screen is None:
                self._screen = mss.MSS()
            percent = self._reference.match_percent(_grab(self._screen, self.settings.region))
        except mss.ScreenShotError as error:
            self._close_screen()  # a capture object is not reliable after an error: make a new one next time
            if not self._screen_failed:
                self._screen_failed = True
                self._note(f"cannot read the screen ({error}); is it locked or asleep? Trying again")
            return None
        if self._screen_failed:
            self._screen_failed = False
            self._note("the screen can be read again")
        return percent

    def _still_shown(self) -> bool:
        percent = self._match()
        return percent is not None and percent >= self.settings.match_percent

    def _close_screen(self) -> None:
        if self._screen is not None:
            with contextlib.suppress(mss.ScreenShotError):
                self._screen.close()
            self._screen = None

    def _act(self) -> bool:
        """Click and press Enter; True when done."""
        point = self.settings.click_point
        self.state = "clicking"
        if self.dry_run:
            clicked, problem = True, ""
        else:
            try:
                clicked, problem = perform_action(self._mouse, self._keyboard, point, self._bounds,
                                                  self.settings.enter_delay_seconds, self._stop, self._rng,
                                                  confirm=self._confirm)
            except Exception as error:  # noqa: BLE001 - one failed click must not end the watcher
                clicked, problem = False, f"{type(error).__name__}: {error}"
        if not clicked:
            self._note(f"did not click: {problem}")
            return False
        self.actions += 1
        self._note(f"{'dry run: would have clicked' if self.dry_run else 'clicked'} ({point.x}, {point.y}) "
                   + (f"but did not press Enter: {problem}" if problem else "and pressed Enter"))
        return True


# One watcher per process, kept here so a notebook cell that is run twice cannot lose a running one.
# globals().get: importlib.reload and %autoreload run this line again while a watcher may be running.
_watcher: Watcher | None = globals().get("_watcher")


def start(settings: Settings | None = None, folder: str | Path | None = None, dry_run: bool = False) -> Watcher:
    """Start watching in the background (settings=None reads settings.json); stop() ends it."""
    global _watcher
    if _watcher is not None and _watcher.running:
        raise ScreenTriggerError("already watching: call stop() first")
    watcher = Watcher(load_settings(folder) if settings is None else settings, folder, dry_run)
    watcher.start()
    _watcher = watcher
    atexit.unregister(stop)
    atexit.register(stop)
    return watcher


def stop() -> None:
    """Stop the watcher started with start()."""
    if _watcher is not None:
        _watcher.stop()


def status() -> str:
    """What the watcher is doing and its latest events."""
    return "not started" if _watcher is None else _watcher.status()


# Command line


def _ask(question: str, current: Any) -> str:
    """One answer from the terminal; Enter keeps the current value."""
    return input(f"{question} [{current}]: ").strip()


def _ask_yes(question: str) -> bool:
    while True:
        answer = _ask(question + " y/n", "n")
        if answer in ("", "n", "y"):
            return answer == "y"
        print("Type y or n.")


def _whole_numbers(answer: str, count: int) -> list[int]:
    """`count` whole numbers from an answer such as "10, 20"."""
    numbers = [int(part) for part in answer.replace(",", " ").split()]
    if len(numbers) != count:
        raise ValueError(answer)
    return numbers


def _ask_setting(settings: Settings, holder: Any, name: str, question: str, parse: Callable[[str], Any] = str,
                 hint: str = "") -> bool:
    """Ask for one setting until it is allowed; True when it changed. Enter keeps it, a single - empties a text."""
    current = getattr(holder, name)
    shown = "-" if current == "" else ("y" if current else "n") if isinstance(current, bool) else current
    while True:
        answer = _ask(question, shown)
        if not answer:
            return False
        try:
            setattr(holder, name, "" if answer == "-" and isinstance(current, str) else parse(answer))
            validate(settings)
            return True
        except (ValueError, KeyError):
            print(hint)
        except SettingsError as error:
            print(error)
        setattr(holder, name, current)


def _setup(folder: Path) -> None:
    """Ask for every setting in the console and save them; then save the picture."""
    settings = load_settings(folder)
    with _open_screen() as screen:
        bounds = _virtual_screen(screen)

    def region(answer: str) -> Region:
        chosen = pick_region() if answer == "p" else Region(*_whole_numbers(answer, 4))
        _require_on_screen(bounds, region=chosen)
        return chosen

    def point(answer: str) -> Point:
        chosen = pick_point() if answer == "p" else Point(*_whole_numbers(answer, 2))
        _require_on_screen(bounds, point=chosen)
        return chosen

    print("Press Enter to keep the value in [brackets].\n")
    _ask_setting(settings, settings, "trigger",
                 "Trigger: 1 = picture, 2 = MQTT command, 3 = MQTT command, then picture",
                 {"1": "image", "2": "mqtt", "3": "mqtt_then_image"}.__getitem__, "Type 1, 2 or 3.")
    save_picture = False
    if _uses_picture(settings):
        changed = _ask_setting(settings, settings, "region",
                               "Picture area: type left top width height, or p to pick with the mouse",
                               region, "Type 4 whole numbers, or p.")
        save_picture = settings.region is not None and (
            changed or not (folder / REFERENCE_FILE).is_file() or _ask_yes("Save the picture again?"))
    _ask_setting(settings, settings, "click_point", "Click position: type x y, or p to pick with the mouse",
                 point, "Type 2 whole numbers, or p.")

    if _uses_mqtt(settings):
        mqtt_settings = settings.mqtt
        _ask_setting(settings, mqtt_settings, "host", "MQTT broker host (name or IP address only)")
        _ask_setting(settings, mqtt_settings, "transport", "Connection type: tcp, ssl, ws or wss")
        _ask_setting(settings, mqtt_settings, "port", "Port (the app's defaults: tcp 1883, ssl 8883, ws 8000, "
                     "wss 8884)", int, "Type a whole number.")
        if mqtt_settings.transport in ("ws", "wss"):
            _ask_setting(settings, mqtt_settings, "websocket_path", "WebSocket path")
        _ask_setting(settings, mqtt_settings, "topic", "Topic the app's rule publishes to")
        _ask_setting(settings, mqtt_settings, "command", "Command = the rule's MQTT message, exactly")
        _ask_setting(settings, mqtt_settings, "username", "Broker user name (- = none)")
        _ask_setting(settings, mqtt_settings, "signed", "Messages are signed with the app's shared secret? y/n",
                     {"y": True, "n": False}.__getitem__, "Type y or n.")
        print(f"Secrets are not stored in the settings. Set {SECRET_VARIABLE} (shared secret) and, for a broker "
              f"login, {PASSWORD_VARIABLE} as environment variables or as NAME=value lines in "
              f"{folder / SECRETS_FILE}")

    print(f"Saved {save_settings(settings, folder)}")
    if save_picture:
        print("Show the picture now and move the pointer off it.")
        print(f"Saved {capture_reference(settings, folder, delay_seconds=5)} - open it to see what was saved.")
    print("Next: `test` shows where the pointer will go, `check` shows the match, `run` starts watching.")


def _show(folder: Path) -> None:
    settings = load_settings(folder)
    # realpath: a Python from the Microsoft Store keeps its files in a private copy of the profile folder.
    print(f"Settings folder: {os.path.realpath(folder)}")
    print(f"Saved picture:   {'yes' if (folder / REFERENCE_FILE).is_file() else 'not yet'} ({REFERENCE_FILE})")
    for name in (SECRET_VARIABLE, PASSWORD_VARIABLE):
        print(f"{name}: {'set' if _secret(name, folder) else 'not set'}")  # nosec: says only whether it is set
    print(json.dumps(dataclasses.asdict(settings), indent=2, ensure_ascii=False))


def _watch_until_interrupted(folder: Path, trigger: str | None, dry_run: bool) -> int:
    settings = load_settings(folder)
    if trigger is not None:
        settings.trigger = trigger
    watcher = start(settings, folder, dry_run)
    log.info("watching (trigger: %s). The computer must stay awake and unlocked. Ctrl+C stops.", settings.trigger)
    try:
        while watcher.running:
            watcher.join(0.2)  # short waits keep Ctrl+C working on Windows
    except KeyboardInterrupt:
        pass
    finally:
        watcher.stop()
    return 1 if watcher.error else 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Click a screen position and press Enter when a saved picture is shown again, "
                    "or when the NotifWatch app sends an MQTT command.",
        epilog="First use: setup, then test, then run. The clicked program needs the same rights as this one: "
               "a program that runs as administrator ignores clicks from a normal one.")
    parser.add_argument("--folder", type=Path, help="settings folder (default: in your profile; `show` prints it)")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("setup", help="ask for the picture area, the click position and the trigger; save them")
    commands.add_parser("capture", help="save the picture again (after a 5 s countdown)")
    commands.add_parser("check", help="print how well the screen matches the saved picture, until Ctrl+C")
    test = commands.add_parser("test", help="move the pointer to the click position after a 3 s countdown")
    test.add_argument("--click", action="store_true", help="also click and press Enter")
    run = commands.add_parser("run", help="watch for the trigger and click each time, until Ctrl+C")
    run.add_argument("--trigger", choices=TRIGGERS, help="use this trigger instead of the saved one")
    run.add_argument("--dry-run", action="store_true", help="only report when it would click")
    commands.add_parser("show", help="print the settings and where they are stored")
    arguments = parser.parse_args(argv)
    with contextlib.suppress(AttributeError, ValueError):
        # Output sent to a file or pipe on Windows uses a code page that cannot show every character.
        sys.stdout.reconfigure(errors="backslashreplace")

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s", datefmt="%H:%M:%S")
    folder = _folder(arguments.folder)
    try:
        if arguments.command == "setup":
            _setup(folder)
        elif arguments.command == "capture":
            print("Show the picture now and move the pointer off it.")
            print(f"Saved {capture_reference(load_settings(folder), folder, delay_seconds=5)}")
        elif arguments.command == "check":
            with contextlib.suppress(KeyboardInterrupt):
                check(load_settings(folder), folder, seconds=None)
        elif arguments.command == "test":
            problem = test_action(load_settings(folder), arguments.click)
            if problem:
                raise ScreenTriggerError(f"did not finish: {problem}")
        elif arguments.command == "run":
            return _watch_until_interrupted(folder, arguments.trigger, arguments.dry_run)
        else:
            _show(folder)
    except KeyboardInterrupt:
        return 1
    except EOFError:
        print("screen_trigger: no answer could be read: run setup in a console window", file=sys.stderr)
        return 1
    except (ScreenTriggerError, OSError) as error:  # OSError: a folder or file that cannot be used
        print(f"screen_trigger: {error}", file=sys.stderr)
        return 1
    return 0


if sys.platform == "win32":
    _prepare_platform()  # at import: before another package gives the process a different DPI awareness

if __name__ == "__main__":
    sys.exit(main())
