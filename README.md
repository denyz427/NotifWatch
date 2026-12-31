<p align="center">
  <img src="docs/images/logo.png" alt="NotifWatch logo" width="128" height="128">
</p>

# NotifWatch

NotifWatch is an Android app that watches for keywords and acts on them.

- **Triggers:** notifications of other apps, MQTT commands, Telegram messages to your bot.
- **Actions:** ring an alarm (sound, vibration, a red full-screen alarm over the lock screen),
  publish an MQTT message, send a Telegram message.

Typical uses: wake up when a certain notification arrives, let a script on your computer ring your
phone, or let your phone tell a script that a notification arrived.

```mermaid
flowchart LR
    N["Notifications of other apps"] --> R
    M["MQTT commands"] --> R
    T["Telegram messages to your bot"] --> R
    R{"Rules<br>(first match wins)"} --> A["Alarm"]
    R --> P["Publish an MQTT message"]
    R --> S["Send a Telegram message"]
```

<p align="center">
  <img src="docs/images/screen-main.png" alt="Main screen: status, mode buttons, recording and the rule list" width="270">
  &nbsp;
  <img src="docs/images/screen-alarm.png" alt="The red full-screen alarm with its Stop alarm button" width="270">
</p>
<p align="center"><sub>Rendered from the app's own Compose previews, with sample data.</sub></p>

Everything stays on your phone unless you configure an MQTT broker or a Telegram bot. There are no
accounts, no analytics and no servers of the project's own.

## Contents

- [What is in this repository](#what-is-in-this-repository)
- [Build and install the app](#build-and-install-the-app)
- [First start on the phone](#first-start-on-the-phone)
- [Using the app](#using-the-app)
- [MQTT](#mqtt)
- [Telegram](#telegram)
- [Python companion scripts](#python-companion-scripts)
- [Screen trigger](#screen-trigger)
- [Turning it off](#turning-it-off)
- [Privacy and security](#privacy-and-security)
- [Android version notes](#android-version-notes)
- [Development](#development)
- [Release build](#release-build)
- [Contributing](#contributing)
- [License](#license)

## What is in this repository

| Folder | What it is | Language |
|---|---|---|
| [`android/`](android) | The NotifWatch app, a complete Android Studio project | Kotlin, Jetpack Compose |
| [`scripts/`](scripts) | `mqtt_sender.py` sends signed commands to the app; `mqtt_listener.py` receives what the app publishes | Python 3.11+ |
| [`screen-trigger/`](screen-trigger) | Clicks screen positions and presses Enter on your computer when the app sends an MQTT command or one of the saved pictures appears | Python 3.11+ |

The app works on its own. The Python parts are optional.

## Build and install the app

There is no ready-made APK: you build the app yourself. You need a computer (Windows, macOS or Linux), an Android phone with **Android 8.0 or newer**
and a USB cable.

| | The project is built and tested with |
|---|---|
| Android Studio | Quail 3 (2026.1.3) or newer |
| Android Gradle plugin / Gradle | 9.3.3 / 9.5.1 (Gradle wrapper, download verified by checksum) |
| Kotlin / JDK | 2.3.20 / 17 (downloaded automatically when missing) |
| SDK levels | `compileSdk` 37, `targetSdk` 37, `minSdk` 26 (Android 8.0) |

### 1. Get the source

Download the repository as a zip (**Code > Download ZIP** on GitHub) and unzip it, or clone it:

```bash
git clone <URL of this repository>
```

Use a short path without spaces or non-English letters, for example `C:\dev\NotifWatch`.

### 2. Open the project in Android Studio

1. Install [Android Studio](https://developer.android.com/studio) and finish its setup wizard, which
   installs the Android SDK.
2. Choose **Open** and select the **`android`** folder of this repository (the folder that contains
   `settings.gradle.kts`), not the repository root.
3. Wait until the Gradle sync has finished. The first sync downloads Gradle, the libraries and, if
   missing, a JDK 17 and the Android SDK platform for API level 37 (Android 17); this needs an
   internet connection.
4. If Android Studio offers to upgrade the Android Gradle plugin, **decline**: AGP 9.3 is the
   newest that Android Studio Quail 3 opens, and the versions in this project are chosen to work
   together.

### 3. Prepare the phone

1. Open **Settings > About phone** and tap **Build number** seven times to enable the developer
   options (the exact place differs between phone makers).
2. In **Settings > System > Developer options**, switch on **USB debugging**.
3. Connect the phone with the USB cable and confirm **Allow USB debugging** on the phone.

### 4. Run

Select your phone in the device list at the top of Android Studio and press **Run** (the green
triangle). Android Studio builds the app, installs it and starts it.

### Build from the command line instead

With the Android SDK installed and `ANDROID_HOME` pointing to it (or a `local.properties` file
with `sdk.dir=...` in the `android` folder), and a JDK 17 or newer:

```bash
cd android
./gradlew :app:assembleDebug
```

On Windows use `gradlew.bat` instead of `./gradlew`. The APK is written to
`android/app/build/outputs/apk/debug/app-debug.apk`. Install it on a connected phone with USB
debugging on (`adb` is in the `platform-tools` folder of the Android SDK):

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Updating an installed app

**Install over the old version; do not uninstall it.** Uninstalling deletes your rules and
settings. An update keeps them only when it is signed with the same key as the installed app. A
debug build is signed with a debug key that Android Studio creates once per computer, so an update
built on another computer is refused by Android until the old app is uninstalled.

Raise `versionCode` in `android/app/build.gradle.kts` with every build you hand to someone else.

## First start on the phone

The **Permissions** card shows ✓ or ✗ for each item and an **Enable** button while it is missing.

- **Notification access** (required). If the switch is greyed out: App info > ⋮ >
  **Allow restricted settings** (Android 13 and newer, for apps installed outside a store), then
  try again.
- **Show notifications** (Android 13 and newer) and **Full-screen alarm** (Android 14 and newer).
- **Alarm sound after a restart (exact alarms)** (Android 17) is shown only while exact alarms are
  not allowed; they are normally granted at install, see
  [Android version notes](#android-version-notes).
- **Ignore battery optimization** lets monitoring run and restart in the background.
- **Phone makers' own battery managers** can still stop the app. On Samsung: Settings > Battery >
  Background usage limits > **Never sleeping apps** > add NotifWatch (menu names differ between
  One UI versions).
- **Local network** (Android 17) is only shown when your MQTT broker has a home-network address.

Then press **🔔 Test alarm now**. Test your real rule overnight before you rely on it.

## Using the app

### Modes

| Mode | What happens |
|---|---|
| `MONITOR` | The rules run. |
| `5m` / `15m` / `60m` / `∞` | Notifications are recorded into the log without any alarm or message. Each entry names the rule that *would* have fired, so you can test rules safely. |
| `OFF` | Everything stops, see [Turning it off](#turning-it-off). |

### Rules

The first matching rule wins. Reorder rules with ▲▼, or long-press ⠿ and drag. **Duplicate** in the
editor saves a copy, connection settings and passwords included.

**When** (what fires the rule):

- **Notifications** of all apps or of chosen apps, and/or **Telegram messages**, matched by a
  keyword expression.
- **MQTT messages:** the rule fires on a message that equals its command exactly.

**Keyword expressions** such as `(gold || silver) && !demo`:

| Write | Meaning |
|---|---|
| `a && b` | both must appear |
| `a \|\| b` or `a, b` | one of them must appear |
| `!a` | must not appear |
| `( )` | grouping; `!` binds tightest, then `&&`, then `\|\|` |
| `price limit` | a keyword may contain spaces and is then one phrase |

Matching ignores upper and lower case. With **Whole word only**, `gold` does not match `golden`.
A rule can also list exceptions: texts that stop it from firing.

**Then** (what the rule does): ring the alarm (its own sound or none, its own duration), publish an
MQTT message, send a Telegram message. Messages may contain the placeholders `{rule}`, `{source}`,
`{app}`, `{title}` and `{text}`.

`{title}` and `{text}` send a notification's content off the phone. For notifications that their
app marks as *secret*, the title and text are never logged or forwarded: messages show `(hidden)`
instead, and the log notes that the content is hidden.

### Connection settings per rule

Next to each source and action is its settings button: **MQTT listen settings**, **MQTT send
settings**, **Telegram listen settings**, **Telegram send settings**. Each holds one or more
settings (**+ Add setting**), and the rule uses all of them.

- **Every field left empty uses the main MQTT or Telegram card**, whose value is shown under the
  field. Leave everything empty and the rule uses the main settings exactly. The topic of an MQTT
  send setting falls back to the rule's publish topic.
- **Copy from …** copies the other list of the same service (listen ↔ send).
- Identical settings are merged into one when you press **Done**.
- To protect your login, the main username and password are only ever sent to the main broker's
  host. A setting with its own broker uses its own login, or none.
- Each setting's **Test connection** or **Test bot** button checks what `MONITOR` will really use.

## MQTT

Fill in the **MQTT** card (the main settings), press **Test connection** (it tries every address
and connection type and reports what works), then **Save**. While `MONITOR` is on, the app connects
to each broker that an enabled rule uses: one connection per distinct broker and login, shared by
every rule that uses it, and none at all when no rule uses MQTT.

| Connection type | Default port | Encrypted |
|---|---|---|
| `tcp` | 1883 | no |
| `ssl` | 8883 | yes |
| `ws` | 8000 | no |
| `wss` | 8884 | yes |

- **Receiving:** rules with *MQTT messages* switched on listen on the topics of their MQTT listen
  settings (the wildcards `+` and `#` work). A message fires the first such rule whose command
  equals it.
- **Publishing:** rules publish with QoS 1 through every MQTT send setting, each to its own topic
  or the rule's publish topic.
- **Dropped connections:** the app connects again by itself with a new connection, as when
  `MONITOR` starts, and the MQTT status line shows each attempt. A message a rule sends meanwhile
  waits up to 30 seconds for the connection and is signed only when it leaves.
- Messages this phone published itself and retained (old) messages never fire rules.

### The signed message format

Without a shared secret, the payload is the command text itself, and anyone who can publish to
your topic can fire your rules. With a shared secret, every message in both directions has this
form:

```text
sig:ts:command
```

- `ts` is the Unix time in seconds and may have decimals.
- `sig` is the first 16 hexadecimal characters of `HMAC-SHA256(secret, "ts:command")`.
- A message whose `ts` differs from the receiver's clock by more than **5 seconds** is refused, so
  a recorded message cannot be replayed later. The clocks of phone and computer must agree.

Each rule uses its own secret or the main one. The signature proves who sent a command; it does
not hide it. `tcp` and `ws` also send your broker password unencrypted: prefer `ssl` or `wss`.

On a public test broker everybody can read and publish every topic. Use a topic name nobody would
guess, always set a shared secret, and never put private information into a command.

## Telegram

1. In Telegram, talk to **@BotFather**, send `/newbot`, copy the token into the **Telegram** card
   and press **Save**.
2. Send your bot any message, press **Test bot**, then **Allow** your chat. Only allowed chats can
   fire rules, because anyone who finds a bot can write to it.
3. Optionally set a default chat for rule messages: a chat id, or a public `@channel` where the bot
   is an administrator. Left empty, the first allowed chat is used. Press **Save** again.
4. A rule can listen to other bots and chats (**Telegram listen settings**) and send through other
   bots to one or more chats (**Telegram send settings**). **Test bot** there lists the chats that
   wrote to that bot, with **Allow**. Settings that end up with the same bot share one reader.

What a bot can and cannot do is decided by Telegram:

- It reads messages sent **to it**, messages in groups it is a member of (all of them only when it
  is an administrator there or its privacy mode is off, see @BotFather `/setprivacy`), and posts of
  channels where it is an administrator.
- It cannot read your own chats, and bots never see messages sent by other bots.
- Only one program may read a bot's messages at a time. If a script also polls the same token, or
  a webhook is set, the status line says so (error 409).
- Sending is limited by Telegram (about 1 message per second per chat, 20 per minute in a group).
  Each rule also sends at most 10 messages per minute, which stops message loops.

## Python companion scripts

[`scripts/`](scripts) holds two small programs for the computer side. Both speak the
[signed message format](#the-signed-message-format) and need **Python 3.11 or newer**.

| File | Direction | Use it to |
|---|---|---|
| `mqtt_sender.py` | computer → phone | fire a rule in the app from your own program |
| `mqtt_listener.py` | phone → computer | react on the computer when a rule in the app publishes a message |

### Setup

```bash
cd scripts
python -m venv .venv
.venv/bin/pip install -r requirements.txt
cp .env.example .env
```

On Windows the program is `.venv\Scripts\pip`, and `copy` replaces `cp`. On macOS and Linux, use
`python3` if `python` is not found. Then edit `.env`:

| Variable | Meaning |
|---|---|
| `MQTT_BROKER` | host name of the broker, the same one as in the app |
| `MQTT_PORT` | its plain TCP port, usually 1883 |
| `MQTT_TOPIC` | topic the sender publishes to when the caller names none: a topic the app listens on |
| `MQTT_LISTEN_TOPIC` | topic the listener subscribes to: a topic the app publishes to |
| `MQTT_SECRET` | the shared secret, equal to the one set in the app; empty means unsigned |

`.env` holds your secret: it is excluded by `.gitignore` and must never be committed.

Both scripts connect over plain TCP without a broker login, so topics and messages travel
unencrypted; the shared secret only protects against forged commands. When `MQTT_BROKER` is not
set, they use the public test broker `broker.hivemq.com`.

### mqtt_sender.py

In the app, create a rule with **MQTT messages** switched on, the command `ring-now`, and an MQTT
listen setting whose topic and shared secret equal `MQTT_TOPIC` and `MQTT_SECRET`. Then, from your
own Python program in the `scripts` folder:

```python
from mqtt_sender import send_signal, sender

send_signal("ring-now")                                   # topic and secret from .env
send_signal("ring-now", topic="notifwatch/commands", secret="another secret")

sender.send_many([                                        # several at once
    ("ring-now", "notifwatch/commands"),
    ("true", "notifwatch/switch", "a third secret"),
])
```

- `send_signal` returns `True` when the broker confirmed the message within the timeout (5 seconds
  unless you pass `timeout=`), otherwise `False`; most failures also print the reason.
- Importing the module opens one connection in the background and keeps it for the whole program.
  Reusing it matters, because the app refuses messages older than 5 seconds.
- `send_signal_async` returns a `Future` instead of blocking.
- Running `python mqtt_sender.py` is a demo: it sends `ring-now` twice to `MQTT_TOPIC`, then
  `true` to `notifwatch/switch` and `ring-now` to `notifwatch/alerts`, signed with example
  secrets. Run it only against a broker of your own.

### mqtt_listener.py

In the app, give a rule the action **Publish an MQTT message** with a topic equal to
`MQTT_LISTEN_TOPIC` and the same shared secret. Run the example, which keeps an on/off state that
the messages `true` and `false` switch:

```bash
.venv/bin/python mqtt_listener.py
```

In your own program, use the two building blocks:

```python
from mqtt_listener import MqttListener, verify_message

def on_payload(payload: str) -> None:
    command = verify_message(payload, "the shared secret")
    if command is not None:               # None: wrong signature, or older than 5 seconds
        print("the app sent:", command)

listener = MqttListener(topic="notifwatch/alerts", on_payload=on_payload)
listener.start()                          # runs in the background and reconnects by itself
listener.wait_connected(10)
...
listener.stop()
```

`on_payload` runs on one worker thread, one message at a time and in the order received, so it may
do slow work such as an HTTP request.

### Tests

```bash
cd scripts
.venv/bin/python -m unittest discover -s tests -v
```

The tests need no broker. They include signed messages that are also checked by the app's unit
tests, so both sides are proven to speak the same format.

## Screen trigger

[`screen-trigger/`](screen-trigger) turns an MQTT command from the app into a mouse click and an
Enter key press on your computer. It can also wait for a saved picture to appear on the screen, for
the picture or the command, whichever comes, or for the command first and the picture after it. You
can save up to 20 pictures; any one of them counts. With *picture or command*, an event that causes
both can click twice when they do not come almost together.

Each time it triggers, it does up to 20 left clicks one after the other. Each click has its own
position, its own delay and the choice to press Enter after it or not. A command that arrives while
the clicks are being done is ignored; a new picture that is still shown afterwards starts them again.

```bash
cd screen-trigger
python -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python screen_trigger.py --help
```

On Windows the two programs are `.venv\Scripts\pip` and `.venv\Scripts\python`; on macOS and
Linux, use `python3` if `python` is not found. On Linux the screen trigger needs an X11 (Xorg)
session, not Wayland, and installing `pynput` compiles a part in C, so a C compiler must be
installed.

The notebook [`screen_trigger.ipynb`](screen-trigger/screen_trigger.ipynb) walks through the same
setup step by step: choose the trigger, save the pictures, choose the click positions, enter the
MQTT settings, test, run. Run it on the computer whose screen is watched.

Settings and the saved pictures are stored in your user profile. The shared secret and the broker
password are read from the environment variables `SCREEN_TRIGGER_MQTT_SECRET` and
`SCREEN_TRIGGER_MQTT_PASSWORD` or from a `.env` file in the settings folder, never from the
settings file. Without a shared secret, anyone who can publish to the topic can make your computer
click.

## Turning it off

**OFF** stops the monitoring service and its connections **and** unbinds the notification listener,
so nothing of NotifWatch keeps running in the background. The monitoring notification also has a
**Turn off** button.

Android itself reconnects an enabled notification listener about 10 seconds after **Force stop**.
NotifWatch notices a force stop (Android 14 and newer) and switches itself `OFF`; the main screen
then says so. After a phone restart, Android starts the listener once; when the mode is `OFF`,
NotifWatch unbinds again at once.

## Privacy and security

- **Stored on the phone only**, in the app's private storage:
  - settings and rules (`shared_prefs/notifwatch.xml`);
  - the MQTT passwords, shared secrets and bot tokens of the main settings and of every rule,
    **encrypted with AES-256-GCM** under a key in the Android Keystore
    (`shared_prefs/notifwatch_secrets.xml`; a rule's secrets are deleted with the rule);
  - small app state such as each bot's message position (`shared_prefs/notifwatch_state.xml`);
  - the recording log (`files/logs/notifications.txt`, at most 5 MB, the oldest half is dropped
    when it is full; **Clear** deletes it).
- **Backups and transfers to a new phone are off.** Android's **Clear storage** and uninstalling
  remove everything, including the encryption key.
- **What leaves the phone** is only what you configure: MQTT messages to your brokers and Telegram
  messages to `api.telegram.org` over HTTPS. The main MQTT login is sent only to the main broker.
  There are no analytics and no other connections. Message texts never go to the system log.
- **What other apps can reach:** every component is private except the launcher screen, the
  notification listener (only the system may bind it) and the boot receiver (it only resumes the
  mode you chose). The AndroidX profile installer adds one more receiver that only the system and
  `adb` may call. The log is shared only through a one-file grant when you press **Share**.

To report a vulnerability, see [SECURITY.md](SECURITY.md).

## Android version notes

- **Background alarm sound (Android 17):** Android 17 mutes background audio unless the service was
  started while the app was on screen, or the app holds an exact-alarm permission and plays alarm
  audio. NotifWatch declares `USE_EXACT_ALARM`, which is granted at install, so alarms stay audible
  after a phone restart or an update.
- **Service type:** the monitoring service has the type `specialUse`. Unlike `mediaPlayback`, it
  may start again after a phone restart (a rule since Android 15).
- **Google Play:** the application id is `com.example.notifwatch`, which Google Play does not
  accept, and `USE_EXACT_ALARM`, `USE_FULL_SCREEN_INTENT` and the `specialUse` service type each
  need a declaration there. The project is meant to be built and installed by yourself.

## Development

```text
android/app/src/main/kotlin/com/example/notifwatch/
  MainActivity, AlarmActivity, AlarmService, NotifListener, BootReceiver   Android components
  NotifWatchApp, AppGraph   process start-up and the long-lived objects (manual dependency injection)
  rules/      Rule, RuleJson (storage format), KeywordExpression, RuleMatcher, MessageTemplate
  engine/     RuleEngine (events -> actions), MonitorControl (modes, restart, force stop),
              OutboundGuard (message loops), ConnectionResolver (rule + main settings -> what a rule uses),
              ConnectionPlan (connections to open), Routing (which rule a message reaches)
  mqtt/       MqttSignature (signed format), MqttEndpoint, MqttTopic (wildcards),
              MqttNetwork (address choice, diagnosis), MqttConnection
  telegram/   TelegramApi (HTTPS), TelegramJson (parsing), TelegramPoller (long polling), TelegramModels
  data/       SettingsRepository, SecretStore, LogStore, AppStateStore, RuntimeStatus, ConnectionTester
  alarm/      AlarmPlayer (sound, vibration, volume), AppNotifications (channels, notifications)
  system/     SystemAccess (permissions, settings screens), ListenerBinding, PermissionState
  ui/         main/ (screen, ViewModel, one file per card), rules/ (editor, settings panels,
              reorder list), sound/, alarm/, components/, theme/
android/app/src/test/   unit tests of the pure logic
scripts/tests/          unit tests of the Python MQTT scripts
```

Checks to run before you hand a change over (CI runs the same on every push and pull request).
From the repository root:

```bash
cd android
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

From the repository root again, with the virtual environment from [Setup](#setup):

```bash
cd scripts
.venv/bin/python -m unittest discover -s tests -v
```

Some names must never change, because installed apps hold data under them: the application id,
the classes in the manifest, the preference files and their keys, the rule JSON keys, the
notification channel ids, the Keystore alias and the signed MQTT message format. The list is in
[CONTRIBUTING.md](CONTRIBUTING.md).

## Release build

Release builds are not optimised by R8. Turning R8 on needs keep rules for Eclipse Paho, which
loads classes by name, and a full test of the release build.

A release build is signed with **your own** key: in Android Studio use **Build > Generate Signed
App Bundle or APK**, choose **APK** and create or select your key store. That key differs from the
debug key, so installing a release build over a debug install requires uninstalling first, which
deletes the app's data. Keep the key and
its passwords outside this repository; the `.gitignore` files already exclude `*.jks`,
`*.keystore`, `keystore.properties` and `local.properties`.

## Contributing

Bug reports and pull requests are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md).

## License

NotifWatch is licensed under the [PolyForm Noncommercial License 1.0.0](LICENSE.md): you may use,
change and share it for any noncommercial purpose, for free. Commercial use is not permitted.
For commercial use, ask the maintainer for a separate licence by opening an issue.

This is a source-available licence, not an open-source licence as defined by the Open Source
Initiative, because it restricts commercial use.

Third-party parts keep their own licences: the Gradle wrapper in `android/` and the status-bar
bell icon (Material Icons), both Apache License 2.0, and the libraries that the build or `pip`
downloads, such as AndroidX and Jetpack Compose (Apache License
2.0) and the Eclipse Paho MQTT client (Eclipse Public License 2.0 and Eclipse Distribution License
1.0).
