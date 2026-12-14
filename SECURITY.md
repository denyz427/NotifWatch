# Security policy

NotifWatch reads other apps' notifications and stores broker passwords, shared secrets and bot
tokens, so security reports are taken seriously.

## Reporting a vulnerability

Please do not describe a security problem in a public issue.

Report it privately through GitHub: open the repository's **Security** tab and choose
**Report a vulnerability** (GitHub's private vulnerability reporting). If that button is missing,
open an issue that says only that you have a security report and asks for a private channel,
without any details. Describe what an attacker can do, the steps to reproduce it, and the
app version (`versionName` in `android/app/build.gradle.kts`) and Android version you used.

Never include real secrets, tokens, phone numbers or notification contents in a report: use
made-up values.

## Supported versions

Only the newest version on the default branch receives fixes.

## What the app is designed to protect

The README section [Privacy and security](README.md#privacy-and-security) lists what is stored,
what leaves the phone, and which components other apps can reach. A report that shows one of those
statements to be wrong is especially welcome.
