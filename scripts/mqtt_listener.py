"""Receive what NotifWatch publishes over MQTT and check it against the shared secret.

MqttListener is the MQTT part only. Switch, at the bottom, is an example handler: replace it
with your own. The message format is defined by MqttSignature.kt in the Android app.
"""

from __future__ import annotations

import atexit
import hashlib
import hmac
import os
import random
import re
import threading
import time
from concurrent.futures import Future, ThreadPoolExecutor
from typing import Callable

import paho.mqtt.client as mqtt
from dotenv import load_dotenv
from paho.mqtt.client import CallbackAPIVersion

load_dotenv()

MQTT_BROKER = os.getenv("MQTT_BROKER", "broker.hivemq.com")
MQTT_PORT = int(os.getenv("MQTT_PORT", "1883"))
# The old names APPS_MQTT_TOPIC and MQTTsecret are still read so existing .env files keep working.
MQTT_LISTEN_TOPIC = os.getenv("MQTT_LISTEN_TOPIC", os.getenv("APPS_MQTT_TOPIC", ""))
MQTT_SECRET = os.getenv("MQTT_SECRET", os.getenv("MQTTsecret", ""))

MAX_CLOCK_DIFFERENCE_SECONDS = 5.0  # same limit as the app (MqttSignature.kt)
SIGNATURE_HEX_CHARS = 16
# Decimal numbers only: float() alone would also accept "nan", and such a time never expires.
_TIMESTAMP = re.compile(r"[+-]?(?:[0-9]+\.?[0-9]*|\.[0-9]+)(?:[eE][+-]?[0-9]+)?")


def verify_message(payload: str, secret: str | bytes, now: float | None = None) -> str | None:
    """The command inside payload when it is valid and fresh, as the app checks it; else None.

    With a secret the form is sig:ts:command: sig is the first 16 hex characters of
    HMAC-SHA256(secret, "ts:command") and ts (Unix seconds) is at most 5 seconds from now.
    Unlike the app, only plain decimal times are accepted. Without a secret the trimmed payload
    is the command.
    """
    key = secret.encode("utf-8") if isinstance(secret, str) else secret
    if not key:
        return payload.strip() or None

    parts = payload.split(":", 2)
    if len(parts) < 3:
        return None
    signature, timestamp, command = parts
    if _TIMESTAMP.fullmatch(timestamp) is None:
        return None
    if now is None:
        now = time.time()
    if abs(now - float(timestamp)) > MAX_CLOCK_DIFFERENCE_SECONDS:
        return None

    expected = hmac.new(
        key, f"{timestamp}:{command}".encode("utf-8"), hashlib.sha256
    ).hexdigest()[:SIGNATURE_HEX_CHARS]
    # Constant-time comparison: the time it takes must not show how much of a guess was right.
    if not hmac.compare_digest(signature.encode("utf-8"), expected.encode("ascii")):
        return None
    return command


class MqttListener:
    """Subscribes to one topic until stopped; can be started again after stop().

    on_payload gets the text of each message, on one worker thread, in the order received.
    """

    def __init__(
        self,
        topic: str,
        on_payload: Callable[[str], None],
        broker: str = MQTT_BROKER,
        port: int = MQTT_PORT,
        keepalive: int = 60,
        qos: int = 1,
        name: str = "ListenMQTT",
    ) -> None:
        self._topic = topic
        self._on_payload = on_payload
        self._broker = broker
        self._port = port
        self._keepalive = keepalive
        self._qos = qos
        self._name = name

        # Set while the broker has accepted the connection (CONNACK).
        self._ready = threading.Event()
        self._loop_pool: ThreadPoolExecutor | None = None
        self._pool: ThreadPoolExecutor | None = None
        self._loop_task: Future | None = None
        self._stopping = False

        # A random id: no stored session is needed, and two instances with the same id
        # would disconnect each other.
        self._client = mqtt.Client(
            CallbackAPIVersion.VERSION2,
            client_id=f"notifwatch-listen-{random.randint(0, 0xFFFF):04x}",
        )
        self._client.on_connect = self._on_connect
        self._client.on_message = self._on_message
        self._client.on_disconnect = self._on_disconnect
        self._client.reconnect_delay_set(min_delay=1, max_delay=10)
        atexit.register(self.stop)

    def start(self) -> Future:
        """Run in the background; the returned Future is done when the network loop has ended."""
        if self._loop_task is not None:
            return self._loop_task
        self._stopping = False

        # Two pools of one worker each, created here so that start() works again after stop().
        # loop_forever() never gives its worker back, so it cannot share a pool with the
        # handler. One worker for the handler keeps the messages in order and lets the
        # handler check and change its state without a lock.
        self._loop_pool = ThreadPoolExecutor(max_workers=1, thread_name_prefix="mqtt-loop")
        self._pool = ThreadPoolExecutor(max_workers=1, thread_name_prefix="mqtt-work")

        self._client.connect_async(self._broker, self._port, keepalive=self._keepalive)
        self._loop_task = self._loop_pool.submit(self._run_loop)
        self._loop_task.add_done_callback(self._report_exit)
        return self._loop_task

    def _run_loop(self) -> None:
        # retry_first_connection: a broker that is down at start is waited for.
        self._client.loop_forever(retry_first_connection=True)

    def stop(self, timeout: float = 3.0) -> None:
        """Disconnect and wait up to timeout seconds for the network loop to end."""
        if self._loop_task is None:
            return
        self._stopping = True
        try:
            # disconnect() makes loop_forever() return in its own thread.
            self._client.disconnect()
        except Exception:
            pass
        try:
            self._loop_task.result(timeout)
        except Exception:
            pass
        self._loop_task = None
        self._ready.clear()
        for pool in (self._pool, self._loop_pool):
            if pool is not None:
                pool.shutdown(wait=False)
        self._pool = self._loop_pool = None

    def _report_exit(self, future: Future) -> None:
        """Print why the network loop ended, so that a dead listener is not silent."""
        if self._stopping:
            return
        try:
            future.result()
            print(f"{self._name} stopped by itself without an error")
        except Exception as e:
            print(f"{self._name} DIED: {type(e).__name__}: {e}")

    @property
    def connected(self) -> bool:
        return self._ready.is_set()

    def wait_connected(self, timeout: float = 10.0) -> bool:
        return self._ready.wait(timeout)

    def _on_connect(self, client, userdata, flags, reason_code, properties) -> None:
        if reason_code != 0:
            self._ready.clear()
            print(f"{self._name} refused by the broker: {reason_code}")
            return
        print(f"{self._name} connected -> {self._topic}")
        # Needed after every reconnect: a clean session drops the earlier subscription.
        client.subscribe(self._topic, qos=self._qos)
        self._ready.set()

    def _on_disconnect(self, client, userdata, flags, reason_code, properties) -> None:
        self._ready.clear()
        if not self._stopping:
            print(f"{self._name} disconnected (rc={reason_code}) - reconnecting")

    def _on_message(self, client, userdata, msg) -> None:
        # Nothing may raise here: paho re-raises an error from a callback and its loop ends.
        try:
            payload = msg.payload.decode("utf-8", errors="replace")
            pool = self._pool
            if pool is None:  # stop() ran meanwhile
                return
            # The handler runs in the pool: while this callback runs, paho reads no packets
            # and sends no keepalive ping, and the broker would drop the connection.
            pool.submit(self._run_handler, payload)
        except Exception as e:
            print(f"{self._name} on_message error: {e}")

    def _run_handler(self, payload: str) -> None:
        """Print an error from the handler: the pool would otherwise keep it unseen."""
        try:
            self._on_payload(payload)
        except Exception as e:
            print(f"{self._name} handler error: {type(e).__name__}: {e}")


class Switch:
    """Example handler: an on/off state set by the commands "true" and "false"."""

    def __init__(self, secret: str | bytes = "") -> None:
        self.on = False
        self._secret = secret
        self._last_payload = ""

    def handle(self, payload: str) -> None:
        """Called by MqttListener for each message."""
        if payload == self._last_payload:
            return

        command = verify_message(payload, self._secret)
        if command is None:
            return

        # The state check is what stops a repeated command: a signed payload holds its
        # time, so two of them are never equal.
        if command == "true" and not self.on:
            self.on = True
            print("switch ON")
        elif command == "false" and self.on:
            self.on = False
            print("switch OFF")
        self._last_payload = payload


def main() -> None:
    if not MQTT_LISTEN_TOPIC:
        raise SystemExit("MQTT_LISTEN_TOPIC is not set (see .env.example)")
    switch = Switch(MQTT_SECRET)
    listener = MqttListener(topic=MQTT_LISTEN_TOPIC, on_payload=switch.handle)
    listener.start()
    print("connected:", listener.wait_connected(10))
    try:
        while True:
            time.sleep(1)
    except KeyboardInterrupt:
        listener.stop()
        print("stopped. switch on =", switch.on)


if __name__ == "__main__":
    main()
