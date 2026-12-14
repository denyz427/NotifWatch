"""Publish commands to NotifWatch over MQTT, signed with the shared secret when one is set.

One connection is opened at import and reused for every topic: the app refuses messages older
than 5 seconds, and opening a connection for each message can use up much of that time.
The message format is defined by MqttSignature.kt in the Android app.
"""

from __future__ import annotations

import atexit
import hashlib
import hmac
import os
import random
import threading
import time
from concurrent.futures import Future, ThreadPoolExecutor, as_completed
from typing import Final, Iterable, Sequence

import paho.mqtt.client as mqtt
from dotenv import load_dotenv
from paho.mqtt.client import CallbackAPIVersion
from paho.mqtt.enums import MQTTErrorCode

load_dotenv()

MQTT_BROKER: Final[str] = os.getenv("MQTT_BROKER", "broker.hivemq.com")
MQTT_PORT: Final[int] = int(os.getenv("MQTT_PORT", "1883"))
# Used only when the caller gives no topic or no secret.
MQTT_TOPIC: Final[str] = os.getenv("MQTT_TOPIC", "")
# The old name MQTTsecret is still read so existing .env files keep working.
MQTT_SECRET: Final[str] = os.getenv("MQTT_SECRET", os.getenv("MQTTsecret", ""))


def sign_message(text: str, secret: bytes, timestamp: float) -> str:
    """The payload to publish for text: "sig:ts:text", or text itself when secret is empty."""
    if not secret:
        return text
    signature = hmac.new(
        secret, f"{timestamp}:{text}".encode("utf-8"), hashlib.sha256
    ).hexdigest()[:16]
    return f"{signature}:{timestamp}:{text}"


def _secret_bytes(secret: str | bytes | None) -> bytes:
    """None means the secret from the environment; an empty secret means unsigned."""
    if secret is None:
        return MQTT_SECRET.encode("utf-8")
    return secret.encode("utf-8") if isinstance(secret, str) else secret


class SignalSender:
    """A long-lived MQTT client. One instance serves every topic."""

    def __init__(
        self,
        broker: str = MQTT_BROKER,
        port: int = MQTT_PORT,
        keepalive: int = 30,
        max_workers: int = 2,
    ) -> None:
        # Set while the broker has accepted the connection (CONNACK).
        self._ready = threading.Event()

        # Only limits how many send_async calls wait at once: publish() is thread-safe
        # and the sends share no state.
        self._pool = ThreadPoolExecutor(
            max_workers=max_workers, thread_name_prefix="mqtt-send"
        )

        client_id = f"notifwatch-sender-{random.randint(0, 0xFFFF):04x}"
        self._client = mqtt.Client(CallbackAPIVersion.VERSION2, client_id=client_id)
        self._client.on_connect = self._on_connect
        self._client.on_disconnect = self._on_disconnect
        self._client.reconnect_delay_set(min_delay=1, max_delay=30)
        # connect_async does not block: when the broker is down the program keeps running
        # and paho retries in the background.
        self._client.connect_async(broker, port, keepalive=keepalive)
        self._client.loop_start()
        atexit.register(self.close)

    def _on_connect(self, client, userdata, flags, reason_code, properties=None) -> None:
        if reason_code == 0:
            self._ready.set()
        else:
            self._ready.clear()
            print(f"MQTT connection refused: {reason_code}")

    def _on_disconnect(self, client, userdata, flags, reason_code, properties=None) -> None:
        self._ready.clear()

    @property
    def connected(self) -> bool:
        return self._ready.is_set()

    def send(
        self,
        text: str,
        topic: str | None = None,
        secret: str | bytes | None = None,
        timeout: float = 5.0,
    ) -> bool:
        """Send one command; True when it was published within timeout seconds.

        topic=None and secret=None use the values from the environment. topic="" is refused;
        secret="" sends the command unsigned.
        """
        topic = MQTT_TOPIC if topic is None else topic
        if not topic:
            print("empty topic: nothing sent")
            return False

        # A publish before CONNACK fails with MQTT_ERR_NO_CONN, so wait for the connection.
        deadline = time.monotonic() + timeout
        if not self._ready.wait(timeout):
            print(f"MQTT is not connected; '{text}' not sent")
            return False
        remaining = max(0.1, deadline - time.monotonic())

        # The timestamp is taken after the connection is ready: the app refuses messages
        # older than 5 seconds, and the wait above must not use up that time.
        payload = sign_message(text, _secret_bytes(secret), time.time())

        try:
            # QoS 1: paho keeps the message until the broker confirms it.
            info = self._client.publish(topic, payload, qos=1)
        except Exception as e:
            print(f"publish to '{topic}' failed: {e}")
            return False

        # The connection can drop between wait() and publish(). At QoS 1 paho still sends
        # the message after it reconnects, but the app may then refuse it as too old.
        if info.rc == MQTTErrorCode.MQTT_ERR_NO_CONN:
            print(f"connection lost while sending '{text}'; reported as failed")
            return False
        if info.rc != MQTTErrorCode.MQTT_ERR_SUCCESS:
            print(f"publish to '{topic}' refused by paho: rc={info.rc}")
            return False

        try:
            info.wait_for_publish(remaining)
        except (ValueError, RuntimeError) as e:
            print(f"publish to '{topic}' failed: {e}")
            return False
        return info.is_published()

    def send_async(
        self,
        text: str,
        topic: str | None = None,
        secret: str | bytes | None = None,
        timeout: float = 5.0,
    ) -> Future[bool]:
        """Send without blocking the caller; the Future holds the result of send()."""
        return self._pool.submit(self.send, text, topic, secret, timeout)

    def send_many(
        self,
        signals: Iterable[Sequence],
        timeout: float = 5.0,
    ) -> dict[str, bool]:
        """Send several commands at once, each to its own topic and with its own secret.

        signals holds (text, topic) or (text, topic, secret) items. Returns {topic: sent}.
        """
        pending: dict[Future[bool], str] = {}
        for item in signals:
            text, topic = item[0], item[1]
            secret = item[2] if len(item) > 2 else None
            pending[self.send_async(text, topic, secret, timeout)] = topic

        results: dict[str, bool] = {t: False for t in pending.values()}
        try:
            for future in as_completed(pending, timeout=timeout + 5):
                topic = pending[future]
                try:
                    results[topic] = future.result()
                except Exception as e:
                    print(f"send to '{topic}' raised: {e}")
        except TimeoutError:
            # Needs Python 3.11+: before that, as_completed raises a different TimeoutError class.
            print("send_many: some sends did not finish in time")
        return results

    def close(self) -> None:
        """Disconnect cleanly and stop the worker threads."""
        try:
            # disconnect() first: the network loop must still run to send DISCONNECT.
            self._client.disconnect()
            self._client.loop_stop()
        except Exception:
            pass
        self._ready.clear()
        self._pool.shutdown(wait=False)


# The one connection shared by the whole program. connect_async does not block the import.
sender = SignalSender()


def send_signal(
    text: str,
    topic: str | None = None,
    secret: str | bytes | None = None,
    timeout: float = 5.0,
) -> bool:
    """Send one command on the shared connection; see SignalSender.send."""
    return sender.send(text, topic, secret, timeout)


def send_signal_async(
    text: str,
    topic: str | None = None,
    secret: str | bytes | None = None,
    timeout: float = 5.0,
) -> Future[bool]:
    return sender.send_async(text, topic, secret, timeout)


if __name__ == "__main__":
    started = time.time()
    print("send 1  :", send_signal("ring-now"), f"{time.time() - started:.3f}s")
    started = time.time()
    print("send 2  :", send_signal("ring-now"), f"{time.time() - started:.3f}s")
    print("together:", sender.send_many([
        ("true", "notifwatch/switch", "example-secret-1"),
        ("ring-now", "notifwatch/alerts", "example-secret-2"),
    ]))
