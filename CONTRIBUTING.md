# Contributing

Bug reports, ideas and pull requests are welcome. By contributing you agree that your contribution
is provided under the project's licence, the [PolyForm Noncommercial License 1.0.0](LICENSE.md),
and that the maintainer may also license it to others under different terms, including commercial
ones.

## Before you open a pull request

1. Keep the change small and about one thing. Describe what it does and how you tested it.
2. Run the checks that CI runs, each from the repository root (the Python tests need the virtual
   environment described in the README section *Python companion scripts*):

   ```bash
   cd android
   ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
   ```

   ```bash
   cd scripts
   .venv/bin/python -m unittest discover -s tests -v
   ```

3. Test on a real phone when you touch the alarm, the notification listener, permissions or
   anything that runs in the background. Install over an existing install and check that rules
   and settings are still there.

## Rules that protect existing installs

Phones hold data under these names. Changing one silently breaks every installed copy, so a pull
request must not rename them:

- the application id and namespace `com.example.notifwatch`;
- the classes named in `AndroidManifest.xml` (renaming `NotifListener` revokes notification access);
- the preference files `notifwatch`, `notifwatch_secrets`, `notifwatch_state` and their keys
  (including the prefixes `rule:` and `tg_offset:`);
- the rule JSON keys in `RuleJson.kt`;
- the notification channel ids `watch`, `alarm`, `notices`;
- the Android Keystore alias `notifwatch_secrets_v1` in `SecretStore.kt`;
- the signed MQTT message format in `MqttSignature.kt`, which the Python scripts also speak.

A change to stored data needs a migration and a unit test that reads the old format.

## Style

- Kotlin follows the [Android Kotlin style guide](https://developer.android.com/kotlin/style-guide);
  Python follows PEP 8 with type hints.
- Everything is in English: code, comments, texts shown to the user, commit messages.
- Comments are few and short. Write one only for what the code cannot say: why, a trap, a unit, a
  platform rule, a name that must never change. Do not restate the code or tell its history.
- User-visible texts go into `android/app/src/main/res/values/strings.xml`.
- No real names, phone numbers, tokens, chat ids, private hosts or topics anywhere: not in code,
  tests, examples, screenshots or commit messages. Use made-up values.
- Do not upgrade Gradle, the Android Gradle plugin, Kotlin, libraries or the SDK levels together
  with another change: a version upgrade is its own pull request.

## Security

Never weaken a protection to make something work, and report vulnerabilities privately as
described in [SECURITY.md](SECURITY.md).
