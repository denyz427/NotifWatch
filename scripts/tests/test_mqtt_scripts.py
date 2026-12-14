"""Tests for mqtt_sender.py and mqtt_listener.py. No broker is needed.

Run from the scripts folder: python -m unittest discover -s tests -v
The fixed payloads are the ones in MqttSignatureTest.kt, so both sides are held to one format.
"""

from __future__ import annotations

import contextlib
import hashlib
import hmac
import importlib
import io
import os
import sys
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import mqtt_listener  # noqa: E402
from paho.mqtt.enums import MQTTErrorCode  # noqa: E402

# Importing mqtt_sender opens its shared connection: a fake client keeps the tests off the network.
with mock.patch("paho.mqtt.client.Client"):
    import mqtt_sender  # noqa: E402


def signed(timestamp_text: str, command: str, secret: str) -> str:
    """A correctly signed payload with the timestamp written exactly as given."""
    message = f"{timestamp_text}:{command}".encode("utf-8")
    signature = hmac.new(secret.encode("utf-8"), message, hashlib.sha256).hexdigest()[:16]
    return f"{signature}:{timestamp_text}:{command}"


class VerifyMessageTest(unittest.TestCase):

    def test_accepts_the_payloads_of_the_kotlin_tests(self):
        verify = mqtt_listener.verify_message
        self.assertEqual(
            "ring-now",
            verify("81d0c2b8c0bf25a1:1700000000.123:ring-now", "key-A", now=1700000000.123))
        self.assertEqual(
            "true",
            verify("c7b0068ee54e46bf:1764565447.8237433:true", "shared-secret", now=1764565448.0))

    def test_keeps_colons_inside_the_command(self):
        self.assertEqual(
            "cmd:with:colons",
            mqtt_listener.verify_message(
                "9cdec705ec403ffe:1700000000.000:cmd:with:colons", "s:with:colons", now=1700000001.0))

    def test_takes_the_secret_as_text_or_bytes(self):
        payload = "81d0c2b8c0bf25a1:1700000000.123:ring-now"
        self.assertEqual("ring-now", mqtt_listener.verify_message(payload, b"key-A", now=1700000000.123))

    def test_uses_the_clock_when_no_time_is_given(self):
        payload = mqtt_sender.sign_message("ring-now", b"secret", time.time())
        self.assertEqual("ring-now", mqtt_listener.verify_message(payload, "secret"))

    def test_refuses_stale_and_future_messages(self):
        payload = mqtt_sender.sign_message("x", b"secret", 1700000000.0)
        self.assertIsNone(mqtt_listener.verify_message(payload, "secret", now=1700000006.0))
        self.assertIsNone(mqtt_listener.verify_message(payload, "secret", now=1699999994.0))

    def test_accepts_a_difference_of_exactly_the_limit(self):
        payload = mqtt_sender.sign_message("x", b"secret", 1700000000.0)
        self.assertEqual("x", mqtt_listener.verify_message(payload, "secret", now=1700000005.0))
        self.assertEqual("x", mqtt_listener.verify_message(payload, "secret", now=1699999995.0))

    def test_refuses_a_wrong_secret_or_a_changed_message(self):
        now = 1700000000.0
        payload = mqtt_sender.sign_message("open", b"secret", now)
        self.assertEqual("open", mqtt_listener.verify_message(payload, "secret", now=now))
        self.assertIsNone(mqtt_listener.verify_message(payload, "other", now=now))
        self.assertIsNone(mqtt_listener.verify_message(payload.replace(":open", ":close"), "secret", now=now))
        self.assertIsNone(mqtt_listener.verify_message(payload.replace("1700000000.0", "1700000001.0"),
                                                       "secret", now=now))
        self.assertIsNone(mqtt_listener.verify_message(
            "81D0C2B8C0BF25A1:1700000000.123:ring-now", "key-A", now=1700000000.123))

    def test_refuses_what_is_not_in_the_signed_form(self):
        now = 1700000000.0
        for payload in ("garbage", "", "a:notanumber:cmd", "only:1700000000.0", "::", "ring-now"):
            with self.subTest(payload=payload):
                self.assertIsNone(mqtt_listener.verify_message(payload, "secret", now=now))

    def test_refuses_a_signed_time_that_is_not_a_number(self):
        for timestamp_text in ("nan", "NaN", "inf", "Infinity", "1_700_000_000", " 1700000000.0"):
            with self.subTest(timestamp=timestamp_text):
                payload = signed(timestamp_text, "x", "secret")
                self.assertIsNone(mqtt_listener.verify_message(payload, "secret", now=1700000000.0))

    def test_an_empty_command_with_a_valid_signature_is_returned_as_it_is(self):
        payload = signed("1700000000.0", "", "secret")
        self.assertEqual("", mqtt_listener.verify_message(payload, "secret", now=1700000000.0))

    def test_without_a_secret_the_trimmed_payload_is_the_command(self):
        self.assertEqual("ring-now", mqtt_listener.verify_message("  ring-now \n", ""))
        self.assertEqual("ring-now", mqtt_listener.verify_message("ring-now", b""))
        self.assertEqual("a:b:c", mqtt_listener.verify_message("a:b:c", ""))
        self.assertIsNone(mqtt_listener.verify_message("   ", ""))
        self.assertIsNone(mqtt_listener.verify_message("", ""))


class SignMessageTest(unittest.TestCase):

    def test_makes_the_payloads_of_the_kotlin_tests(self):
        self.assertEqual("81d0c2b8c0bf25a1:1700000000.123:ring-now",
                         mqtt_sender.sign_message("ring-now", b"key-A", 1700000000.123))
        self.assertEqual("c7b0068ee54e46bf:1764565447.8237433:true",
                         mqtt_sender.sign_message("true", b"shared-secret", 1764565447.8237433))

    def test_without_a_secret_the_payload_is_the_text(self):
        self.assertEqual("ring-now", mqtt_sender.sign_message("ring-now", b"", 1700000000.0))

    def test_what_it_signs_is_accepted_by_the_listener(self):
        sent_at = 1750000000.456
        payload = mqtt_sender.sign_message("alarm on", b"secret", sent_at)
        self.assertEqual("alarm on", mqtt_listener.verify_message(payload, "secret", now=sent_at + 1))


class SignalSenderTest(unittest.TestCase):

    def setUp(self):
        with mock.patch.object(mqtt_sender.mqtt, "Client"):
            self.sender = mqtt_sender.SignalSender(broker="broker.invalid", port=1883)
        self.addCleanup(self.sender.close)
        self.client = self.sender._client
        self.client.publish.return_value.rc = MQTTErrorCode.MQTT_ERR_SUCCESS
        self.client.publish.return_value.is_published.return_value = True
        self.enterContext(contextlib.redirect_stdout(io.StringIO()))

    def connect(self):
        self.sender._on_connect(self.client, None, None, 0)

    def test_connects_without_blocking_and_keeps_one_client(self):
        self.client.connect_async.assert_called_once_with("broker.invalid", 1883, keepalive=30)
        self.client.loop_start.assert_called_once_with()
        self.assertFalse(self.sender.connected)
        self.connect()
        self.assertTrue(self.sender.connected)

    def test_publishes_a_signed_payload_with_qos_1(self):
        self.connect()
        self.assertTrue(self.sender.send("ring-now", "notifwatch/alerts", "key-A"))
        (topic, payload), options = self.client.publish.call_args
        self.assertEqual("notifwatch/alerts", topic)
        self.assertEqual({"qos": 1}, options)
        self.assertEqual("ring-now", mqtt_listener.verify_message(payload, "key-A"))

    def test_an_empty_secret_sends_the_plain_text(self):
        self.connect()
        self.assertTrue(self.sender.send("ring-now", "notifwatch/alerts", ""))
        self.client.publish.assert_called_once_with("notifwatch/alerts", "ring-now", qos=1)

    def test_an_empty_topic_is_refused(self):
        self.connect()
        self.assertFalse(self.sender.send("ring-now", ""))
        self.client.publish.assert_not_called()

    def test_nothing_is_published_while_not_connected(self):
        self.assertFalse(self.sender.send("ring-now", "notifwatch/alerts", "key-A", timeout=0.05))
        self.client.publish.assert_not_called()

    def test_a_connection_lost_during_the_publish_is_a_failure(self):
        self.connect()
        self.client.publish.return_value.rc = MQTTErrorCode.MQTT_ERR_NO_CONN
        self.assertFalse(self.sender.send("ring-now", "notifwatch/alerts", "key-A"))

    def test_send_many_reports_each_topic(self):
        self.connect()
        results = self.sender.send_many([
            ("true", "notifwatch/switch", "key-A"),
            ("ring-now", "notifwatch/alerts"),
            ("ring-now", "", "key-A"),
        ])
        self.assertEqual({"notifwatch/switch": True, "notifwatch/alerts": True, "": False}, results)


    def test_a_publish_the_broker_does_not_confirm_is_a_failure(self):
        self.connect()
        self.client.publish.return_value.is_published.return_value = False
        self.assertFalse(self.sender.send("ring-now", "notifwatch/alerts", "key-A", timeout=0.05))

    def test_a_publish_paho_refuses_is_a_failure(self):
        self.connect()
        self.client.publish.return_value.rc = MQTTErrorCode.MQTT_ERR_QUEUE_SIZE
        self.assertFalse(self.sender.send("ring-now", "notifwatch/alerts", "key-A"))
        self.client.publish.return_value.wait_for_publish.assert_not_called()

    def test_without_topic_and_secret_the_environment_values_are_used(self):
        self.connect()
        with mock.patch.object(mqtt_sender, "MQTT_TOPIC", "notifwatch/commands"), \
                mock.patch.object(mqtt_sender, "MQTT_SECRET", "env-secret"):
            self.assertTrue(self.sender.send("ring-now"))
        (topic, payload), _ = self.client.publish.call_args
        self.assertEqual("notifwatch/commands", topic)
        self.assertEqual("ring-now", mqtt_listener.verify_message(payload, "env-secret"))

    def test_close_disconnects_before_stopping_the_loop(self):
        calls = []
        self.client.disconnect.side_effect = lambda: calls.append("disconnect")
        self.client.loop_stop.side_effect = lambda: calls.append("loop_stop")
        self.sender.close()
        self.assertEqual(["disconnect", "loop_stop"], calls)
        self.assertFalse(self.sender.connected)


class MqttListenerTest(unittest.TestCase):

    def setUp(self):
        self.received: list[str] = []
        with mock.patch.object(mqtt_listener.mqtt, "Client"):
            self.listener = mqtt_listener.MqttListener(
                "notifwatch/alerts", self.on_payload, broker="broker.invalid", port=1883)
        self.client = self.listener._client
        self.output = self.enterContext(contextlib.redirect_stdout(io.StringIO()))
        self.addCleanup(self.listener.stop, 0.1)

    def on_payload(self, payload: str) -> None:
        self.received.append(payload)

    def message(self, payload: bytes) -> None:
        self.listener._on_message(self.client, None, mock.Mock(payload=payload))

    def test_start_connects_without_blocking_and_runs_the_loop_with_retry(self):
        self.listener.start()
        self.client.connect_async.assert_called_once_with("broker.invalid", 1883, keepalive=60)
        self.listener._loop_task.result(1)
        self.client.loop_forever.assert_called_once_with(retry_first_connection=True)
        self.assertIs(self.listener._loop_task, self.listener.start())

    def test_subscribes_on_every_connect(self):
        self.listener._on_connect(self.client, None, None, 0, None)
        self.listener._on_connect(self.client, None, None, 0, None)
        self.assertEqual([mock.call("notifwatch/alerts", qos=1)] * 2, self.client.subscribe.call_args_list)
        self.assertTrue(self.listener.connected)

    def test_a_refused_connection_subscribes_to_nothing(self):
        self.listener._on_connect(self.client, None, None, 5, None)
        self.client.subscribe.assert_not_called()
        self.assertFalse(self.listener.connected)

    def test_a_disconnect_clears_the_connected_state(self):
        self.listener._on_connect(self.client, None, None, 0, None)
        self.listener._on_disconnect(self.client, None, None, 7, None)
        self.assertFalse(self.listener.connected)

    def test_messages_reach_the_handler_in_order_and_bad_utf8_is_replaced(self):
        self.listener.start()
        self.message(b"first")
        self.message(b"caf\xc3\xa9\xff")
        self.listener._pool.submit(lambda: None).result(1)
        self.assertEqual(["first", "caf\u00e9\ufffd"], self.received)

    def test_the_handler_runs_on_the_worker_thread_not_in_the_paho_callback(self):
        threads: list[str] = []
        self.listener._on_payload = lambda payload: threads.append(threading.current_thread().name)
        self.listener.start()
        self.message(b"x")
        self.listener._pool.submit(lambda: None).result(1)
        self.assertEqual(1, len(threads))
        self.assertTrue(threads[0].startswith("mqtt-work"), threads[0])

    def test_an_error_in_the_handler_is_printed_and_does_not_escape(self):
        def failing(payload: str) -> None:
            raise RuntimeError("boom")

        self.listener._on_payload = failing
        self.listener.start()
        self.message(b"x")
        self.listener._pool.submit(lambda: None).result(1)
        self.assertIn("handler error: RuntimeError: boom", self.output.getvalue())

    def test_a_message_after_stop_is_dropped(self):
        self.listener.start()
        self.listener.stop(0.1)
        self.message(b"late")
        self.assertEqual([], self.received)

    def test_stop_disconnects_and_start_works_again(self):
        self.listener.start()
        self.listener.stop(0.1)
        self.client.disconnect.assert_called_once_with()
        self.assertIsNone(self.listener._loop_task)
        self.listener.start()
        self.assertEqual(2, self.client.connect_async.call_count)


class SwitchTest(unittest.TestCase):

    def handle(self, switch, payload):
        """What the switch printed while handling the payload."""
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            switch.handle(payload)
        return output.getvalue()

    def test_true_and_false_switch_the_state_and_print_the_change(self):
        switch = mqtt_listener.Switch()
        self.assertFalse(switch.on)
        self.assertEqual("switch ON\n", self.handle(switch, "true"))
        self.assertTrue(switch.on)
        self.assertEqual("switch OFF\n", self.handle(switch, "false"))
        self.assertFalse(switch.on)

    def test_a_command_for_the_state_it_already_has_changes_nothing(self):
        switch = mqtt_listener.Switch()
        self.assertEqual("", self.handle(switch, "false"))
        self.assertFalse(switch.on)
        self.handle(switch, "true")
        self.assertEqual("", self.handle(switch, " true "))
        self.assertTrue(switch.on)

    def test_an_unknown_command_changes_nothing(self):
        switch = mqtt_listener.Switch()
        self.assertEqual("", self.handle(switch, "ring-now"))
        self.assertFalse(switch.on)

    def test_an_identical_repeated_payload_is_not_checked_again(self):
        switch = mqtt_listener.Switch()
        with mock.patch.object(mqtt_listener, "verify_message", wraps=mqtt_listener.verify_message) as verify:
            self.handle(switch, "true")
            self.handle(switch, "true")
            self.assertEqual(1, verify.call_count)
            self.handle(switch, "false")
            self.assertEqual(2, verify.call_count)

    def test_with_a_secret_only_fresh_signed_commands_count(self):
        switch = mqtt_listener.Switch("secret")
        self.handle(switch, "true")
        self.handle(switch, mqtt_sender.sign_message("true", b"other", time.time()))
        self.handle(switch, mqtt_sender.sign_message("true", b"secret", time.time() - 60))
        self.assertFalse(switch.on)
        self.assertEqual("switch ON\n",
                         self.handle(switch, mqtt_sender.sign_message("true", b"secret", time.time())))
        self.assertTrue(switch.on)
        self.assertEqual("switch OFF\n",
                         self.handle(switch, mqtt_sender.sign_message("false", b"secret", time.time())))
        self.assertFalse(switch.on)


class EnvironmentTest(unittest.TestCase):

    def reloaded(self, module, environment):
        """The module as it is when imported with exactly these environment variables."""
        with mock.patch.dict(os.environ, environment, clear=True), \
                mock.patch("dotenv.load_dotenv"), mock.patch("paho.mqtt.client.Client"):
            return importlib.reload(module)

    def setUp(self):
        for module in (mqtt_listener, mqtt_sender):
            self.addCleanup(self.reloaded, module, dict(os.environ))

    def test_defaults(self):
        for module in (self.reloaded(mqtt_listener, {}), self.reloaded(mqtt_sender, {})):
            with self.subTest(module=module.__name__):
                self.assertEqual("broker.hivemq.com", module.MQTT_BROKER)
                self.assertEqual(1883, module.MQTT_PORT)
                self.assertEqual("", module.MQTT_SECRET)
        self.assertEqual("", mqtt_listener.MQTT_LISTEN_TOPIC)
        self.assertEqual("", mqtt_sender.MQTT_TOPIC)

    def test_the_variables_are_read(self):
        environment = {"MQTT_BROKER": "broker.example.com", "MQTT_PORT": "8883", "MQTT_SECRET": "new",
                       "MQTT_TOPIC": "notifwatch/commands", "MQTT_LISTEN_TOPIC": "notifwatch/alerts"}
        for module in (self.reloaded(mqtt_listener, environment), self.reloaded(mqtt_sender, environment)):
            with self.subTest(module=module.__name__):
                self.assertEqual("broker.example.com", module.MQTT_BROKER)
                self.assertEqual(8883, module.MQTT_PORT)
                self.assertEqual("new", module.MQTT_SECRET)
        self.assertEqual("notifwatch/alerts", mqtt_listener.MQTT_LISTEN_TOPIC)
        self.assertEqual("notifwatch/commands", mqtt_sender.MQTT_TOPIC)

    def test_the_old_names_are_still_read(self):
        environment = {"MQTTsecret": "old", "APPS_MQTT_TOPIC": "old/topic"}
        self.assertEqual("old", self.reloaded(mqtt_sender, environment).MQTT_SECRET)
        listener = self.reloaded(mqtt_listener, environment)
        self.assertEqual("old", listener.MQTT_SECRET)
        self.assertEqual("old/topic", listener.MQTT_LISTEN_TOPIC)

    def test_a_new_name_wins_over_its_old_name(self):
        environment = {"MQTT_SECRET": "new", "MQTTsecret": "old",
                       "MQTT_LISTEN_TOPIC": "new/topic", "APPS_MQTT_TOPIC": "old/topic"}
        self.assertEqual("new", self.reloaded(mqtt_sender, environment).MQTT_SECRET)
        listener = self.reloaded(mqtt_listener, environment)
        self.assertEqual("new", listener.MQTT_SECRET)
        self.assertEqual("new/topic", listener.MQTT_LISTEN_TOPIC)


if __name__ == "__main__":
    unittest.main()
