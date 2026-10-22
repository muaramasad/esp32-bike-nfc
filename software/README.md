# Honda Beat Secure Android app

This is a lightweight native Kotlin Android app for the ESP32 Classic Bluetooth
SPP firmware in `../hardware/beta_code/beta_code.ino`.

## Open in Android Studio

1. Open the `software` directory as a project.
2. Use JDK 17, install Android SDK Platform 35 and matching build tools when
   Android Studio prompts, then sync the Gradle project.
3. Connect a physical Android phone with USB debugging enabled and run the
   `app` configuration. No emulator is needed.
4. Pair `honda-beat-secure-BT` in Android Bluetooth settings before connecting
   from the app. The app uses already-paired devices only.

The project uses Kotlin, Android Views, and platform Bluetooth/cryptography
APIs without third-party runtime dependencies. The Gradle wrapper uses Gradle
8.9, compatible with Android Gradle Plugin 8.7.3. Use JDK 17.

## Current features

- Connect to the paired ESP32 over Bluetooth Classic SPP.
- Check firmware protocol version, authenticate using the firmware's
  PBKDF2-HMAC-SHA256 and one-use HMAC challenge.
- Force a change from the initial `admin` / `admin` credentials before card
  management. The app does not persist passwords or authentication proofs.
- Show controller status and registered card UIDs/master flags.
- Enroll a card with the firmware's 30-second enrollment window; cancel
  enrollment; promote/demote masters within the firmware's one-to-two-master
  rules; remove cards, with re-authentication before removing a master.
- Update firmware from the authenticated home screen. Select a compiled `.bin`
  file, approve the protected `beat-secure-ota` Wi-Fi connection, and keep the
  app open while it uploads and waits for installation confirmation. The
  controller intentionally disconnects Bluetooth for OTA and reboots after a
  successful update. Reconnect over Bluetooth after it has restarted. The
  Android app uses a system Wi-Fi network request on Android 10+ and legacy
  Wi-Fi configuration on Android 8/9; required runtime Wi-Fi permission is
  requested when the update begins.

The app only displays UIDs and master status because those are the fields the
current firmware returns. Labels and creation timestamps are not yet supported
by the controller protocol.

## Firmware compatibility

The client follows the current firmware command format: newline-terminated
`HELLO`, `CHALLENGE`, `AUTH`, `REAUTH`, `SETCRED`, `STATUS`, `LIST`, `ENROLL`,
`CANCEL`, `SETMASTER`, `REMOVE`, and `LOGOUT` commands. Enrollment events use
the firmware's `EVT ENROLL ...` responses.

Bluetooth pairing and SPP communication must be tested with the intended ESP32
core and Android phone. Begin with bench testing; do not connect the relay to
the motorcycle starter circuit until the controller behavior has been checked.
