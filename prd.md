# Product Requirements Document: Honda Beat NFC Starter Immobilizer

**Document status:** Draft for technical specification  
**Product:** DIY secondary security system for a Honda Beat motorcycle  
**Primary components:** ESP32-D, PN532 NFC reader, HW-803 relay, buzzer, Android companion app  
**Audience:** Firmware, Android, hardware, integration, and test implementers

## 1. Overview, goals, and non-goals

### 1.1 Overview

The product is a secondary starter authorization system. With the ignition key ON, the motorcycle's normal electrical systems remain powered, but the starter-button circuit is inhibited until a registered NFC card/tag is presented. After a valid card is read, the system allows the rider to press the starter button for a limited window. The system does not control or interrupt the engine after it starts.

An Android app connects to the ESP32 over Bluetooth Classic Serial Port Profile (SPP) to list, enroll, revoke, and manage cards. Android Bluetooth pairing is performed in Android Settings before the app connects.

### 1.2 Goals

1. Keep the starter-button circuit inhibited by default while the ignition is ON.
2. Enable starting for 10 seconds after a valid registered card is read.
3. Permit card administration only from an authenticated, authorized app session.
4. Retain registered-card records across power loss.
5. Prevent an administrative action from leaving the system with no master card, except during first-time provisioning when no card exists yet.
6. Keep NFC, Bluetooth, and timer processing responsive while the buzzer sounds or the starter window is active.
7. Keep the relay confined to the starter-button circuit so loss of authorization or power cannot stop an already-running engine.

### 1.3 Non-goals

1. This product is not a replacement for the motorcycle's factory ignition, steering lock, alarm, or other security systems.
2. It does not provide cryptographic proof that an NFC card is genuine. UID-only cards can be cloned.
3. It does not immobilize the fuel, ignition, ECU, or engine-running circuit.
4. It does not provide cloud accounts, remote access, GPS tracking, or over-the-air firmware updates.
5. It does not guarantee theft prevention against physical access, wiring bypass, relay bypass, or component replacement.
6. It is not certified as an automotive or motorcycle safety/security product.

## 2. Users and use cases

### 2.1 Users

- **Rider/owner:** Starts the motorcycle with an enrolled NFC card and manages cards from a paired Android phone.
- **Administrator:** The owner using an authenticated app session to enroll, revoke, rename, or designate master cards.
- **Installer/developer:** Wires and configures the system and verifies that the relay only affects the starter-button circuit.

### 2.2 Primary use cases

1. **Authorized start:** Rider turns the key ON, taps a registered card, hears one beep, then presses the starter button within 10 seconds.
2. **Unauthorized card:** Rider or other person taps an unregistered card; system sounds three beeps and keeps the starter inhibited.
3. **Enroll card:** Administrator connects and authenticates in the app, starts enrollment, taps a new card before timeout, and confirms its optional label/master status.
4. **Revoke card:** Administrator selects a card and confirms removal. Removing a master requires re-entering username and password.
5. **Manage masters:** Administrator designates up to two cards as masters. The only remaining master cannot be demoted or removed.
6. **First-time provisioning:** With an empty card list, the starter remains inhibited. Administrator changes the default credential and enrolls the first card as a master before normal operation.
7. **Fault or disconnect:** NFC or Bluetooth failure does not permit an unknown card to start the bike; existing records remain intact and the relay returns to the inhibited state when the 10-second window expires.

## 3. System architecture

```mermaid
flowchart LR
    KEY[Ignition-switched accessory line] --> PROT[Automotive fuse and transient protection]
    PROT --> BUCK[12 V to 9 V buck converter]
    BUCK --> ESP[ESP32-D controller]
    ESP <-->|PN532 interface: I2C provisional| NFC[PN532 V3 reader]
    ESP -->|GPIO 23| RELAY[HW-803 relay module]
    ESP -->|GPIO 19 PWM / LEDC| BUZZER[Buzzer module]
    RELAY -->|Isolates/enables starter-button circuit only| STARTER[Starter-button circuit]
    PHONE[Android app] <-->|Bluetooth Classic SPP, newline-delimited text| ESP
    ESP --> NVS[Non-volatile storage: cards and credential verifier]
```

**Power/logic concept:** Accessory power is present only while the ignition key is ON. The ESP32 boots into starter-inhibited state. A valid card energizes the relay for up to 10 seconds to enable the starter-button circuit. Relay de-energization, controller reset, and power loss shall never interrupt an already-running engine because the relay shall not be connected to an engine-running circuit.

**Interface decision for this PRD:** PN532 shall use I2C as the provisional interface to minimize signal wiring. The exact ESP32 GPIO assignment, PN532 board switch/jumper configuration, and logic-voltage compatibility remain to be verified in the technical specification and on the actual boards. The existing relay and buzzer mappings are GPIO 23 and GPIO 19 respectively.

## 4. Hardware requirements, wiring overview, and BOM

### 4.1 Hardware requirements

- **NFR-01:** The ESP32 shall be powered from the motorcycle's ignition-switched accessory line, not from an always-on battery feed.
- **NFR-02:** The input power path shall include an appropriately rated fuse located close to the accessory-line tap.
- **NFR-03:** The input power path shall include automotive transient/noise protection appropriate to the motorcycle supply, including reverse-polarity and load-dump/transient considerations. The specified 12 V-to-9 V buck converter alone shall not be assumed to provide these protections.
- **NFR-04:** The buck converter shall provide a regulated 9 V output rated for at least 2 A. ESP32, PN532, relay module, and buzzer supply/logic compatibility shall be verified; no module shall be powered above its rated voltage.
- **NFR-05:** The ESP32, PN532, relay module, and buzzer shall use a common logic ground unless the final wiring design explicitly provides appropriate isolation.
- **NFR-06:** Relay GPIO 23 and buzzer GPIO 19 shall be used unless bench validation identifies an electrical conflict or boot-strapping hazard requiring a documented change.
- **NFR-07:** The relay shall interrupt only the starter-button control circuit, using contacts and wiring rated for that circuit. It shall not switch starter-motor current.
- **NFR-08:** Relay contact selection and wiring shall be configured so that the starter-button circuit is inhibited when the relay is de-energized and enabled only while the relay is energized. The exact HW-803 contact topology shall be verified with a meter before bike installation.
- **NFR-09:** Wiring shall be insulated, strain-relieved, protected from abrasion, heat, moisture, and vibration, and routed away from moving parts and high-current ignition/starter wiring where practicable.
- **NFR-10:** Installation shall preserve all factory functions when the accessory-system relay is de-energized, apart from the intentional starter-button inhibition while the security controller is powered and not authorized.
- **NFR-11:** PN532 shall use I2C provisionally. The final specification shall identify SDA/SCL GPIOs, address/configuration, voltage levels, pull-ups, and board switch/jumper configuration before wiring.
- **NFR-12:** The installation shall be inspected and electrically tested on the bench before connection to the motorcycle. The starter-button circuit shall be identified from the motorcycle wiring diagram or verified by a qualified person; wire colors alone are insufficient.

### 4.2 Wiring overview

1. Tap the ignition-switched accessory line through a dedicated fuse.
2. Route that feed through automotive transient/reverse-polarity protection and then the 12 V-to-9 V converter.
3. Connect the converter output only to modules whose input rating permits 9 V; otherwise add the required regulated rail(s) in the final design.
4. Connect all required logic grounds to a suitable common ground; do not use the motorcycle frame as a substitute for a defined return path without verifying the circuit.
5. Connect ESP32 GPIO 23 to the HW-803 control input, observing its high-level trigger configuration.
6. Connect the HW-803 contacts in series with the starter-button control path so the unenergized relay inhibits button operation and energized relay enables it. Do not connect to the starter motor cable.
7. Connect ESP32 GPIO 19 to the low-level-trigger buzzer module. Preserve the tested LEDC PWM helper behavior: constant HIGH is silent; constant LOW is on.
8. Connect PN532 using the selected interface and voltage-safe logic levels. I2C is provisional until board revision and GPIO availability are confirmed.
9. Keep all connections secure and protected against vibration and accidental shorting.

### 4.3 Bill of materials

| Item | Quantity | Notes |
|---|---:|---|
| ESP32-D, 38-pin, with 38-pin expansion board | 1 | Main controller; Classic Bluetooth SPP required |
| PN532 V3 NFC module | 1 | NFC reader; I2C provisional |
| HW-803 relay module | 1 | High-level trigger jumper; starter-button control circuit only |
| Low-level-trigger buzzer module | 1 | GPIO 19; LEDC PWM; HIGH=silent, LOW=on |
| 12 V-to-9 V buck converter, 2 A | 1 | Input conditioning/protection must be separately verified |
| Inline fuse and holder | 1 | Rating determined from measured load and wiring |
| Automotive transient/reverse-polarity protection | 1 set | Final parts/rating determined during electrical design |
| Automotive-grade wire, connectors, insulation, loom, and strain relief | As needed | Sized for control and supply currents |
| Android phone and USB data cable | 1 each | Physical-device development and app use; no emulator required |

## 5. Firmware functional requirements

1. **FR-01:** On power-up, firmware shall configure the relay to starter-inhibited/OFF before enabling NFC or Bluetooth processing.
2. **FR-02:** On power-up and reset, the buzzer shall remain silent without a transient/glitch beep. GPIO/PWM initialization shall preserve the buzzer module's tested polarity: constant HIGH is silent and constant LOW is on.
3. **FR-03:** The controller shall begin with the starter inhibited. It shall not enable the starter solely because the card list is empty, NFC initialization failed, Bluetooth disconnected, or the controller rebooted.
4. **FR-04:** When a registered card UID is detected outside enrollment mode, firmware shall sound one beep and energize the relay to enable the starter-button circuit.
5. **FR-05:** When an unregistered card UID is detected outside enrollment mode, firmware shall sound three beeps and keep the relay de-energized/starter inhibited.
6. **FR-06:** A valid-card authorization window shall last 10 seconds from successful recognition. At expiry the relay shall de-energize unless a new valid-card presentation starts a new window.
7. **FR-07:** The 10-second timer and all buzzer patterns shall be non-blocking; Bluetooth commands, NFC polling, and safety-state processing shall continue during timing and sound playback.
8. **FR-08:** Registered card records shall be stored in non-volatile memory and survive loss of accessory power and controller reset.
9. **FR-09:** A card tap outside an explicitly started enrollment session shall never create or modify a card record.
10. **FR-10:** Card enrollment, revocation, label changes, and master-status changes shall only be accepted through an authenticated and authorized Bluetooth app session.
11. **FR-11:** The system shall support no more than two master cards and, after initial provisioning, shall maintain at least one master card.
12. **FR-12:** First boot or detected empty card storage shall leave the starter inhibited and enter a provisioning-required condition. Only authenticated Bluetooth enrollment shall permit creation of the first card, which shall be designated master.
13. **FR-13:** Firmware shall reject an operation that removes/demotes the only master or creates a third master, return a defined error to the app, and leave stored data unchanged.
14. **FR-14:** If PN532 initialization or subsequent health checks fail, the controller shall keep the starter inhibited, report an NFC fault over Bluetooth when available, and continue servicing Bluetooth and recovery/reinitialization attempts without registering cards.
15. **FR-15:** Bluetooth disconnection shall cancel any active enrollment session and clear its pending card capture. It shall not erase stored records or extend an active 10-second starter window.
16. **FR-16:** A new valid card read during an active 10-second window shall restart the window at 10 seconds from that new read. An invalid card shall not extend the window.
17. **FR-17:** Firmware shall reuse the tested buzzer helper/pattern behavior and preserve the tested serial-command patterns (`on`, `off`, `buzz`, `stop`, `sos`, `nokia`, `tempo180`, `tempo225`) for bench development where applicable. Diagnostic serial commands shall not bypass app authentication for persistent card administration.
18. **FR-18:** Firmware shall expose controller status including state, remaining authorization time (if any), NFC health, enrollment state, card count, master count, and provisioning-required state.
19. **FR-19:** On brownout, watchdog reset, or reboot, firmware shall return to starter-inhibited state and shall not corrupt or silently clear valid non-volatile records.
20. **FR-20:** Firmware shall validate card UIDs and storage capacity before committing changes and shall report storage or validation failures explicitly.

## 6. Android app functional requirements

1. **AR-01:** The app shall connect to the ESP32 using Bluetooth Classic SPP after the user has paired the device in Android Settings. It shall not require an emulator.
2. **AR-02:** The app shall guide the user to enable Bluetooth, grant required Android-version-specific permissions, pair in Settings, and select/connect to the expected device.
3. **AR-03:** The app shall provide a username/password login form. The initial controller credentials shall be `admin` / `admin`.
4. **AR-04:** The first successful login with default credentials shall require a password change before card administration is enabled. The user shall be prompted to set a non-default password; username change shall be supported or explicitly report as not supported.
5. **AR-05:** The app shall store any saved credential only in Android Keystore-backed encrypted storage, with an explicit opt-in to remember the credential. By default, credentials shall not be saved in plaintext or ordinary app preferences.
6. **AR-06:** The app shall show the controller's registered-card list with UID, optional user label, master flag, and clear indication of connection/status freshness.
7. **AR-07:** The app shall refresh the card list from the controller and shall not treat a locally cached list as authoritative.
8. **AR-08:** The app shall start card enrollment only after an authenticated administrative session, display the enrollment timeout, and instruct the user to tap the new card.
9. **AR-09:** Enrollment shall time out after 30 seconds unless the user cancels or the controller reports a result. On timeout or cancel, the app shall request/confirm termination and the controller shall discard any uncommitted UID.
10. **AR-10:** The app shall show successful enrollment and refresh the authoritative list. Every successful add shall cause exactly one confirmation beep from the controller.
11. **AR-11:** The app shall display a clear error and the controller shall sound three beeps when enrollment attempts to add a duplicate UID. The duplicate shall not alter the existing record.
12. **AR-12:** The app shall permit revocation of a selected card after confirmation. Every successful removal shall cause exactly one confirmation beep and refresh the list.
13. **AR-13:** Before removing a master card, the app shall require the user to re-enter username and password. The controller shall independently enforce this authorization and shall reject removal if the credential check fails.
14. **AR-14:** The app shall permit changing a card's optional label and master status, subject to controller authorization and master-count rules.
15. **AR-15:** The app shall not permit more than two masters and shall explain that at least one master must remain. The controller shall enforce the same limits regardless of app behavior.
16. **AR-16:** If the only master would be removed or demoted, the app shall show a clear error and the controller shall reject the operation without changing data.
17. **AR-17:** The app shall show connection loss, authentication failure, controller/NFC/storage errors, malformed response, and command timeout distinctly; it shall not show success for an unconfirmed operation.
18. **AR-18:** The app shall allow the user to cancel enrollment and shall not imply that a card was enrolled until the controller confirms a durable save.
19. **AR-19:** The app shall display controller status, including NFC availability, provisioning state, current starter authorization window, and remaining time if supplied.
20. **AR-20:** The app shall retain no card data as the source of truth and shall clear session authentication state on disconnect, app logout, or configured inactivity timeout.

## 7. Bluetooth protocol requirements

1. **BT-01:** The ESP32 shall expose the tested Bluetooth Classic SPP service using the device name `ESP32-Relay`, unless a final product name is approved before implementation.
2. **BT-02:** The protocol shall be UTF-8 text, with exactly one command or response per line, terminated by newline (`\n`). Implementations shall tolerate CRLF input by removing a trailing carriage return.
3. **BT-03:** The protocol shall define at least `AUTH`, `LIST`, `ADD`, `REMOVE`, `SETMASTER`, `RENAME`, `ENROLL`, `CANCEL`, `STATUS`, and `LOGOUT` operations, with corresponding success/error responses.
4. **BT-04:** Every command response shall have an unambiguous success or failure prefix (`OK` or `ERR`) and a machine-readable error code. Response fields and escaping rules shall be fully specified in `spec.md`.
5. **BT-05:** Card-changing commands shall require a successfully authenticated app session. Read-only status/list access shall also require authentication unless the technical specification documents and justifies a strictly limited unauthenticated status surface.
6. **BT-06:** The app shall authenticate using the controller's configured username/password. The controller shall validate credentials; a UI-only login shall not authorize Bluetooth commands.
7. **BT-07:** Credentials shall be transmitted only over an encrypted, paired Bluetooth link. The implementation shall require authenticated Bluetooth pairing/passkey protection and shall reject or document insecure/unbonded connections; feasibility on the selected ESP32 Bluetooth stack shall be confirmed before implementation.
8. **BT-08:** Each authenticated session shall expire after 5 minutes of inactivity or immediately on disconnect/logout. The app shall re-authenticate after expiry.
9. **BT-09:** An enrollment command shall establish one pending enrollment with a 30-second timeout. A second enrollment request shall be rejected as busy until the first is completed, canceled, or expired.
10. **BT-10:** The controller shall reject malformed, oversized, unknown, unauthenticated, unauthorized, and out-of-state commands with an explicit `ERR` code and shall remain operational.
11. **BT-11:** The implementation shall impose a maximum line length of 256 bytes. A line exceeding the limit shall be discarded through its newline and reported as malformed; it shall not be partially executed.
12. **BT-12:** The controller shall send a response for every complete command line, including `PING` if retained from the baseline test. Responses shall be newline-terminated.
13. **BT-13:** Commands that mutate persistent state shall return success only after the update is committed to non-volatile storage.
14. **BT-14:** Bluetooth disconnection shall invalidate the current session and cancel pending enrollment without affecting already-committed records.
15. **BT-15:** Protocol processing shall not block NFC polling, timer expiry, relay safety behavior, or buzzer pattern playback.
16. **BT-16:** The exact command grammar, field encoding, escaping, UID representation, authentication exchange, and error-code registry shall be specified in `spec.md`; command names and behavioral constraints in this PRD are mandatory.

## 8. Data model

### 8.1 Card record

| Field | Requirement |
|---|---|
| `uid` | Required, canonical byte sequence from the reader; unique among stored cards. The exact maximum UID length and text encoding shall be specified in `spec.md`. |
| `label` | Optional, user-editable display label; bounded length and character policy to be specified in `spec.md`. |
| `isMaster` | Required boolean. At most two records may have `true`; after bootstrap at least one shall remain. |
| `createdAt` | Required enrollment timestamp. If the ESP32 has no trusted clock, store a documented uptime/epoch approximation or have the app provide a timestamp; the chosen source and meaning shall be specified in `spec.md`. |

### 8.2 Credential and persistent state

- The controller shall persist the username, password verifier, salt, and a `mustChangeDefaultCredential`/provisioning flag in non-volatile storage.
- The initial credential shall be `admin` / `admin`; the first authenticated session shall be forced to change the password.
- Passwords shall not be stored in plaintext. The verifier shall use a per-device salt and a password-hashing/key-derivation method selected and parameterized in `spec.md`.
- App-side remembered credentials, if enabled by the user, shall be protected using Android Keystore-backed encrypted storage.
- Card records and credential state shall be updated atomically or with recovery behavior that preserves the last known valid database if a write is interrupted.
- The maximum number of non-master cards is not supplied. The specification shall set a capacity consistent with available NVS and define a clear full-storage error.

## 9. State machines

### 9.1 Firmware states

| State | Relay/buzzer behavior | Entry and transitions |
|---|---|---|
| **Boot/initialize** | Relay OFF/inhibited; buzzer silent | On power-up/reset, establish safe GPIO levels first. Initialize storage, PN532, and Bluetooth. Proceed to `IDLE` or `ERROR`; empty storage sets provisioning-required. |
| **IDLE** | Relay OFF/inhibited; buzzer silent except event patterns | Normal state. Valid card -> one beep and `ARMED`. Invalid card -> three beeps, remain `IDLE`. Authenticated `ENROLL` -> `ENROLLMENT`. |
| **ARMED** | Relay ON/enables starter-button circuit until deadline | Entered by valid UID. At 10-second deadline -> relay OFF and `IDLE`. New valid UID restarts deadline. Invalid UID does not extend deadline. Enrollment request cancels the start window and enters `ENROLLMENT`. |
| **ENROLLMENT** | Relay OFF/inhibited; buzzer indicates only specified enrollment outcomes | Entered by authorized app command; one UID may be captured within 30 seconds. New UID saved -> one beep and `IDLE`; duplicate -> three beeps, no write, enrollment ends with error; cancel, timeout, or disconnect -> discard pending UID and `IDLE`. |
| **ERROR** | Relay OFF/inhibited; buzzer silent except defined diagnostic pattern | Entered for NFC/storage/controller fault. Bluetooth remains available if functional. Retry/recovery may return to `IDLE`; no fault transition may energize relay. |

**State-machine invariants:** Relay ON is permitted only in `ARMED`; the relay shall be OFF in every other state. The starter authorization is temporary and never represents engine-running authorization. Enrollment always inhibits starting. Authentication/session state is orthogonal to the firmware operating state and expires independently.

### 9.2 App states

Disconnected -> Paired device selected -> Connected/unauthenticated -> Authenticated -> Enrollment pending or card management -> Disconnected/logged out. The app shall not issue card mutations before authentication and shall show the server-confirmed result for every mutation.

## 10. Security requirements and threat model

### 10.1 Threats and limits

- **UID cloning:** Many common NFC cards expose a clonable UID. A copied UID can satisfy a UID-only check. This is a known residual risk; stronger cryptographic cards/readers are outside the current hardware baseline.
- **Bluetooth interception/unauthorized access:** An attacker within radio range may attempt pairing, sniffing, replay, brute force, or malformed commands.
- **Default credentials:** `admin` / `admin` is publicly known and unsafe after installation.
- **Physical bypass:** An attacker with access to wiring can bridge relay contacts, replace the ESP32, disconnect the reader, or directly manipulate the starter circuit. Kick starting is not a threat because the kick-starter lever is removed.
- **Relay failure:** Relay contacts may stick open or closed. A stuck-open condition prevents starting; a stuck-closed condition defeats the starter inhibit.
- **Power fault:** Brownout, noise, or reset may cause a temporary no-start condition or controller restart. It must not stop an already-running engine.
- **Phone compromise:** Malware or physical access to a phone may expose app credentials or an authenticated session.

### 10.2 Security requirements

1. **SEC-01:** The controller shall require authentication before every card-list or card-management operation, except any explicitly limited pairing/status bootstrap behavior documented in `spec.md`.
2. **SEC-02:** The system shall require the initial `admin` / `admin` password to be changed before card administration. The controller, not only the app, shall enforce this rule.
3. **SEC-03:** Controller credentials shall be stored as a salted password verifier, never as plaintext.
4. **SEC-04:** Bluetooth pairing shall be authenticated and link-encrypted; the final ESP32 stack configuration and Android compatibility shall be verified before release.
5. **SEC-05:** The controller shall rate-limit failed login attempts and apply a temporary lockout/backoff after repeated failures. Exact threshold and recovery shall be set in `spec.md`; lockout shall not erase credentials or card records.
6. **SEC-06:** Authenticated sessions shall expire after 5 minutes of inactivity, on disconnect, and on logout. Sensitive app screens shall not treat an expired session as valid.
7. **SEC-07:** Removing a master shall require fresh username/password verification. The controller shall enforce this requirement even if the app is modified.
8. **SEC-08:** Card enrollment shall be explicitly initiated by an authenticated session, be limited to 30 seconds, and be canceled on disconnect; ordinary taps shall never enroll.
9. **SEC-09:** The controller shall validate all input lengths, encodings, operation state, and authorization before changing persistent state.
10. **SEC-10:** The app shall not log passwords, password verifiers, session secrets, or complete authentication messages.
11. **SEC-11:** The product documentation and app shall disclose that UID-only NFC authentication is cloneable and shall not claim cryptographic card authenticity.
12. **SEC-12:** Physical wiring shall be concealed/protected where practicable, but the documentation shall state that a physical bypass remains possible and that this is a secondary system.
13. **SEC-13:** Firmware shall avoid fail-open authorization: NFC failure, empty/corrupt card storage, authentication failure, or malformed commands shall never energize the relay.

## 11. Safety requirements

1. **SAF-01:** The relay shall gate only the starter-button control path. It shall never interrupt ignition, fuel, ECU power, engine-running circuits, or starter-motor current.
2. **SAF-02:** Loss of ESP32 power, reset, brownout, NFC failure, Bluetooth disconnect, or expiration of the 10-second window shall not stop an engine that is already running.
3. **SAF-03:** The de-energized relay shall inhibit starter-button operation. A power dip may therefore prevent or interrupt a starting attempt, but shall not affect engine operation after the starter button is released and the engine is running.
4. **SAF-04:** If a power dip or reset occurs during starting, the controller shall reset to relay OFF/inhibited. The rider may need to restore power and re-present a valid card; the system shall not remain indefinitely enabled because of a reset.
5. **SAF-05:** Relay failure mode and contact behavior shall be verified before installation. The installation shall be rejected if a single relay failure can interrupt engine operation.
6. **SAF-06:** Before road use, the installer shall test that unauthorized cards cannot operate the starter button, authorized cards enable it only for the stated interval, and the engine remains unaffected by relay de-energization once running.
7. **SAF-07:** Product messaging shall describe this system as a DIY secondary starter inhibitor and shall not imply that it prevents all theft or is a certified safety system.

## 12. Non-functional requirements

1. **NFR-13:** The ESP32 shall be ready to process NFC and Bluetooth within 3 seconds after stable accessory power, excluding user pairing or first-time provisioning.
2. **NFR-14:** A card's valid/invalid decision and initial buzzer response shall begin within 500 ms of a complete readable UID being available from the PN532.
3. **NFR-15:** Relay de-energization shall occur no later than 100 ms after the 10-second authorization deadline, subject to MCU scheduling and hardware response.
4. **NFR-16:** Normal operation shall support concurrent NFC polling, SPP command processing, timer handling, and non-blocking buzzer patterns without missed command responses or timer expiry.
5. **NFR-17:** A complete Bluetooth command shall receive a success/error response within 2 seconds under normal conditions, excluding user card-tap time during enrollment.
6. **NFR-18:** Power consumption shall be measured at the accessory input for boot, idle, relay energized, Bluetooth connected, and buzzer active. The final specification shall set measured/acceptable current targets after the actual module loads are known; because the source is ignition-switched, key-off drain from this system shall be zero by design.
7. **NFR-19:** A reboot or interrupted non-volatile write shall preserve the previous valid card/credential database or report an explicit storage fault; it shall not silently accept an empty/corrupt database as provisioned.
8. **NFR-20:** The Android app shall target a minimum Android API level selected in `spec.md` after confirming the available phone and Bluetooth permission behavior.
9. **NFR-21:** Firmware shall be buildable in Arduino IDE using the ESP32 core, Classic Bluetooth support, and a PN532 library. Android shall use the recommended native Kotlin/Android Studio toolchain.
10. **NFR-22:** Development shall use a physical Android phone over USB debugging; an Android emulator is not required.
11. **NFR-23:** The project shall live in a single root folder with this layout, and each part shall be opened only in its designated tool:

    | Path | Content | Tool |
    |---|---|---|
    | `/` (root) | `prd.md`, `spec.md`, test records, wiring notes, and other documentation | VS Code |
    | `/hardware/` | ESP32 firmware (Arduino sketch folder(s), libraries notes, bench-test sketches) | Arduino IDE |
    | `/software/` | Android app (Gradle project) | Android Studio |

12. **NFR-24:** The firmware shall be a valid Arduino sketch folder inside `/hardware/` (main `.ino` file named after its folder), so it opens and builds directly in Arduino IDE. The existing tested relay/buzzer/SPP sketches shall be kept as bench-test sketches under `/hardware/`, separate from the production sketch.
13. **NFR-25:** The Android Studio project root shall be `/software/`; the app shall build with its own Gradle wrapper, with no build dependency on `/hardware/` or the root documentation.
14. **NFR-26:** Documentation shall be edited in VS Code as Markdown at the repository root and shall be the single source of truth. Protocol and pin-mapping definitions shall exist only in `spec.md` and be referenced, not duplicated, by the code comments.
15. **NFR-27:** Build outputs and local caches (`build/`, `.gradle/`, `.idea/`, `local.properties`, Arduino build cache) shall be excluded from version control by a root `.gitignore`. Credentials, signing keys, and keystores shall not be stored in the repository.

### 12.1 Development environment evaluation and recommendation

| Consideration | Native Kotlin (Android Studio) | React Native |
|---|---|---|
| Classic Bluetooth SPP | Direct Android Bluetooth APIs; no third-party SPP bridge required | Requires a third-party native SPP library/bridge; compatibility and maintenance add risk |
| Disk footprint | Android Studio, selected SDK/build tools, Gradle cache | Android Studio/SDK is still needed for Android builds, plus Node.js, package dependencies, and native module build artifacts |
| RAM/build behavior | Android Studio/Gradle can be heavy on 8 GB; no emulator keeps peak use lower | Metro/Node and native Android build tools run together; native dependencies can add memory and troubleshooting overhead |
| Build time | Initial Gradle sync/build can be slow; incremental native builds are straightforward | Additional JS bundling plus native Gradle build; often not meaningfully smaller for a single-device Android-only app |
| Complexity/risk | One Android codebase and platform Bluetooth API | JavaScript-to-native bridge and third-party SPP dependency create an additional failure surface |
| Fit for stated preference | Best fit: lower dependency footprint and least risk for Classic SPP | Not recommended for this hardware/protocol-specific Android-only app |

**Recommendation:** Use native Kotlin with Android Studio and Android's Bluetooth APIs. This best matches the preference for minimum additional tooling and reliable Classic Bluetooth SPP. Keep Android emulators and unused SDK platforms/system images uninstalled.

**Estimated disk budget (planning estimate; actual versions vary):**

| Component | Approximate disk |
|---|---:|
| Android Studio IDE | 2.5-4 GB |
| One Android SDK platform, platform tools, build tools, command-line tools | 2-4 GB |
| Gradle wrapper/distribution and dependency cache | 1-2 GB |
| Arduino IDE | 0.5-1 GB |
| ESP32 Arduino core/toolchain and required libraries | 1.5-3 GB |
| Project files, local build outputs, and firmware/app dependencies | 0.5-1.5 GB |
| **Expected total** | **8-15.5 GB** |

With 18 GB free, the recommended toolchain should fit if limited to one Android API platform, no emulator images, no duplicate SDKs, and periodic cleanup of build caches. Preserve at least 2 GB free for Windows and build headroom. Disk figures are estimates, not guaranteed installer sizes.

## 13. Test plan and acceptance criteria

Testing shall proceed on the bench before any motorcycle installation. Any relay/wiring test that could affect vehicle operation shall be performed with the motorcycle secured and the starter circuit safely isolated until verified.

| Test ID | Requirement(s) | Test / acceptance criterion |
|---|---|---|
| T-01 | FR-01, FR-02, FR-03, SAF-03 | Power-cycle/reset repeatedly; relay remains OFF/inhibited and buzzer silent at boot, with no glitch beep or momentary starter enable. |
| T-02 | FR-04, FR-05, FR-16 | Tap a registered UID; observe exactly one beep and relay ON. Tap an unknown UID; observe exactly three beeps and no relay activation/window extension. |
| T-03 | FR-06, FR-07, NFR-15 | Use a logic analyzer or timestamped observation; relay de-energizes at 10 seconds within 100 ms while Bluetooth commands and NFC remain responsive. |
| T-04 | FR-08, FR-19, FR-20, NFR-19 | Enroll records, remove accessory power, restore power, and verify records/credentials persist. Interrupt or simulate a failed write and verify prior valid data or explicit storage fault. |
| T-05 | FR-09, FR-10, FR-11, FR-12, FR-13 | Tap cards without enrollment and verify no writes. On empty storage verify starter remains inhibited; enroll first card through authenticated app as master. Verify third master and last-master removal/demotion are rejected without data changes. |
| T-06 | FR-14, SEC-13 | Disconnect/fault PN532; verify relay remains OFF, Bluetooth status reports NFC fault, no card is enrolled, and recovery can return to normal operation. |
| T-07 | FR-15, BT-08, BT-09, BT-14 | Disconnect during enrollment and during an armed window. Pending UID is discarded and session invalidated; armed window is not extended and expires normally. |
| T-08 | FR-17 | Exercise existing serial buzzer patterns and confirm active-low semantics and non-blocking playback; verify serial diagnostics cannot mutate persistent card data without app authorization. |
| T-09 | FR-18, AR-19 | Query status in idle, armed, enrollment, NFC fault, and provisioning-required conditions; fields accurately identify state, timer, health, counts, and flags. |
| T-10 | AR-01, AR-02, BT-01 | Pair in Android Settings, launch app, connect to `ESP32-Relay` over Classic SPP, and exchange newline-terminated messages on the target phone. |
| T-11 | AR-03, AR-04, SEC-02 | Authenticate with initial `admin` / `admin`; verify mandatory password change gates all card administration and old credentials stop working after change. |
| T-12 | AR-05, SEC-03, SEC-10 | Inspect app storage and controller NVS/logging; no plaintext password or authentication secret is present. Verify opt-in saved credentials are Keystore-protected. |
| T-13 | AR-06, AR-07, AR-19, AR-20 | Compare app list/status with controller records; verify refresh is authoritative and stale cached data is visibly identified, not shown as current. |
| T-14 | AR-08, AR-09, AR-18, BT-09 | Start enrollment; enroll a new card before 30 seconds, then separately cancel and allow timeout. Successful card persists; cancel/timeout leaves no record and reports final state. |
| T-15 | AR-10, AR-11, FR-20 | Add a new UID and then attempt duplicate enrollment. New add produces one beep and appears in list; duplicate produces three beeps, clear error, and no mutation. |
| T-16 | AR-12, AR-13, AR-14, AR-15, AR-16, SEC-07 | Remove non-master and master cards. Verify master removal prompts for fresh credentials; only-master removal/demotion and third-master assignment fail clearly and leave records unchanged. |
| T-17 | AR-17, BT-04, BT-10, BT-11, BT-12 | Send unknown, malformed, oversized, unauthorized, and out-of-state commands. Each receives an explicit newline-terminated error; oversized input is not partially executed and controller remains responsive. |
| T-18 | BT-02, BT-03, BT-05, BT-06, BT-13, BT-16 | Verify command/response line framing, authentication enforcement, defined command coverage, and that mutations respond OK only after durable commit. |
| T-19 | BT-07, SEC-04, SEC-05, SEC-06 | Verify bonded authenticated encrypted connection; attempt unbonded/insecure access, repeated bad passwords, replayed/stale session use, inactivity expiry, logout, and reconnect. Unauthorized mutations are rejected and lockout/backoff works as specified. |
| T-20 | SEC-01, SEC-08, SEC-09, SEC-11 | Verify list/mutations require auth, enrollment is explicit and time-limited, invalid fields are rejected, and user-facing documentation discloses UID cloning limitations. |
| T-21 | SEC-12, SAF-01, SAF-05, SAF-06, SAF-07, NFR-07, NFR-08, NFR-10, NFR-12 | On a protected bench/test setup, verify relay contacts gate only the starter-button control path, correct de-energized behavior, no starter-motor switching, safe routing, and installation inspection. Confirm engine-running circuits cannot be opened by relay operation. |
| T-22 | SAF-02, SAF-03, SAF-04, FR-19 | Simulate power dips/reset with engine-running circuit represented safely; relay state may inhibit a new start but must not interrupt the running circuit. After reset, authorization is cleared and a new valid tap is required. |
| T-23 | NFR-01, NFR-02, NFR-03, NFR-04, NFR-05, NFR-09, NFR-11 | Verify accessory-switched source, fuse, transient/reverse-polarity protection design, converter output/load compatibility, common ground, wire protection, and PN532 voltage/interface configuration. Measure no system key-off draw. |
| T-24 | NFR-13, NFR-14, NFR-16, NFR-17 | Measure boot readiness (<=3 s), UID-to-response start (<=500 ms), concurrent responsiveness, and command response (<=2 s) under normal conditions. |
| T-25 | NFR-18 | Measure input current in specified modes and record results. Confirm system is disconnected from the always-on battery feed and has no key-off drain. Define final current acceptance limits in the technical specification based on actual module specifications and measurements. |
| T-26 | NFR-20, NFR-21, NFR-22 | Build firmware in Arduino IDE and Android app with selected toolchain; install/debug on a physical phone via USB. Confirm no emulator is required and document Android API/tool versions. |
| T-27 | NFR-23, NFR-24, NFR-25, NFR-26, NFR-27 | On a fresh clone: open `/hardware/<sketch>` in Arduino IDE and compile; open `/software/` in Android Studio and sync/build; confirm docs live at root only, build outputs are git-ignored, and no secrets are committed. |

### 13.1 Release acceptance

The product is acceptable for controlled bike installation only when T-01 through T-27 pass or have an explicitly approved, documented deviation; all safety tests pass; the final relay wiring is verified to be starter-button-only; and initial default-password change plus first-master provisioning are demonstrated end to end.

## 14. Milestones

0. **M0 — Repository setup:** Create the root folder layout (`/hardware`, `/software`, root docs), root `.gitignore`, and move existing bench sketches into `/hardware/`.
1. **M1 — Hardware bring-up:** Confirm supply rails, transient protection, grounds, GPIO 23 relay behavior, GPIO 19 buzzer polarity/patterns, PN532 interface and voltage levels.
2. **M2 — Firmware baseline:** Implement safe boot, card recognition, 10-second non-blocking authorization, persistent data, faults, and defined states.
3. **M3 — Bluetooth protocol/security:** Implement SPP framing, authentication, session expiry, authorization, enrollment lifecycle, errors, and pairing/link-security verification.
4. **M4 — Android app:** Implement pairing/connect flow, forced credential change, card list, enroll/cancel, revoke, master controls, and status/error UI.
5. **M5 — Integration and bench acceptance:** Execute protocol/app/firmware acceptance tests, stress timers and disconnect/fault cases, and verify persistent data.
6. **M6 — Motorcycle installation:** Install fused/protected accessory feed and starter-button-only relay path; verify stationary operation and safety behavior before road use.

## 15. Risks, assumptions, and open questions

### 15.1 Assumptions

1. The relay is installed in a low-current starter-button control circuit, not the starter-motor power cable.
2. Relay de-energized means starter inhibited; relay energized means starter button enabled. This must be verified against actual HW-803 contact behavior before wiring.
3. The existing GPIO 23 relay, GPIO 19 active-low buzzer, and tested Classic Bluetooth SPP baseline are valid for the assembled boards.
4. NFC authentication is based on UID comparison unless the final card/reader technology supports a stronger authenticated protocol.
5. The phone and ESP32 can establish an authenticated, encrypted Bluetooth Classic pairing with the selected ESP32 core/stack.
6. The 9 V converter output is not assumed safe for every module; local regulators or alternate rails may be required.
7. No real-time clock is currently specified. `createdAt` therefore needs a defined source or documented approximation.
8. The 30-second enrollment timeout and 5-minute session inactivity timeout are product defaults selected for this PRD.
9. The product is a DIY secondary system and installation is not assumed to be certified or dealer-approved.
10. The kick-starter lever will be physically removed (committed decision), so the electric starter button is the only start path and the relay gate covers all starting. Push-starting/towing is not addressed.

### 15.2 Open Questions

1. **PN532 interface/pins:** Confirm I2C, actual SDA/SCL GPIOs, module switch/jumper setting, I2C address, pull-ups, and logic-voltage compatibility. I2C is the provisional decision.
2. **ESP32 board revision and power:** Confirm exact ESP32-D variant, board regulator input range, current capability, and whether the expansion board accepts 9 V directly.
3. **Power protection:** What fuse rating, transient suppressor, reverse-polarity protection, and filtering are appropriate for the specific Honda Beat year/model and accessory circuit?
4. **Relay contact verification:** Which HW-803 contacts and control polarity produce the required fail-safe behavior, and does the relay module have any boot-time input behavior that needs hardware biasing?
5. **Motorcycle wiring:** Which exact starter-button wire pair/circuit is used on the specific Honda Beat model/year, and can the circuit be safely interrupted without affecting other controls?
6. **NFC credential type:** Which card/tag types and UID lengths are in scope? Is the accepted cloneability risk acceptable, or is a cryptographic card/reader upgrade required?
7. **Master semantics:** Is `isMaster` only an administrative protection flag, or should master cards also have additional start/app privileges? This PRD assumes all registered cards can authorize starting and master affects administration constraints only.
8. **Card capacity:** What maximum total number of cards should be supported? The PRD requires capacity reporting but leaves the numeric capacity for `spec.md`.
9. **Username changes/recovery:** Should the username be changeable? What is the recovery/reset procedure if the admin password is forgotten? A physical reset procedure could erase cards and must be explicitly defined.
10. **Bluetooth pairing security:** Confirm that the chosen ESP32 core and phone support authenticated passkey pairing and encrypted SPP. If not, select and document an acceptable alternative before implementation; do not silently fall back to insecure pairing.
11. **Timestamp source:** Should `createdAt` be app-provided wall-clock time, ESP32 uptime, or omitted/unknown when no trusted clock exists?
12. **Android support range:** What phone model and minimum Android version must be supported?
13. **Power budget:** What measured currents and upper limits are acceptable for each mode, given actual board/module consumption?
14. **Buzzer policy:** Are enrollment timeout, cancel, and fault patterns required beyond the explicitly specified valid/invalid/add/remove feedback? This PRD does not assign additional audible patterns.
15. **Default device naming:** Retain tested `ESP32-Relay` or change to a final product-specific Bluetooth name?
16. **Install environment:** Is exposure to rain/washing expected, and what enclosure/IP protection level is required?
17. **Development disk budget:** Are Android Studio, SDKs, Gradle caches, Arduino packages, and project files all expected to reside on the same 18 GB system drive?

## 16. Traceability matrix

| Requirement ID(s) | Future `spec.md` section |
|---|---|
| FR-01–FR-03, FR-19 | Firmware boot, GPIO initialization, safe reset, and brownout handling |
| FR-04–FR-07, FR-16 | NFC decision logic, relay authorization window, timers, buzzer scheduling |
| FR-08–FR-13, FR-20 | Card storage schema, enrollment/revocation, master invariants, atomic writes |
| FR-14–FR-15, FR-18 | Fault handling, connectivity lifecycle, controller status |
| FR-17 | Buzzer helper reuse and serial diagnostics |
| AR-01–AR-05 | Android setup, Bluetooth connection, login, credential change/storage |
| AR-06–AR-07, AR-19–AR-20 | Card-list/status UI, source-of-truth rules, app session lifecycle |
| AR-08–AR-11, AR-18 | Enrollment UI and timeout/cancel/duplicate behavior |
| AR-12–AR-16 | Revoke, master designation, re-authentication, and error UX |
| AR-17 | Error handling and user-visible failure states |
| BT-01–BT-04, BT-10–BT-12, BT-16 | SPP service, framing, grammar, limits, response/error registry |
| BT-05–BT-09, BT-14 | Authentication, authorization, session/enrollment timeout, disconnect behavior |
| BT-13, FR-20 | Persistent mutation transaction and response ordering |
| SEC-01–SEC-13 | Threat model controls, credential handling, pairing, rate limiting, residual risks |
| SAF-01–SAF-07 | Relay topology, power-fault behavior, installation and safety validation |
| NFR-01–NFR-12 | Electrical design, pin/interface selection, wiring, BOM, development environment |
| NFR-13–NFR-19 | Timing, concurrency, power measurement, reliability, and persistence targets |
| NFR-20–NFR-22 | Android platform target and build/development workflow |
| NFR-23–NFR-27 | Repository layout, per-tool project roots, documentation ownership, ignore rules |
| Test IDs T-01–T-26 | Verification plan, test fixtures, measurements, and release checklist |

## Inputs needed for spec.md

- [ ] Confirm PN532 I2C pins/configuration and voltage levels.
- [ ] Confirm ESP32-D board power input limits and required regulated rails.
- [ ] Select fuse and automotive transient/reverse-polarity protection values.
- [ ] Verify Honda Beat model/year starter-button circuit and HW-803 contact behavior.
- [ ] Confirm NFC card type, UID format, and accepted cloning risk.
- [ ] Set total card capacity, UID/label bounds, timestamp source, and password recovery/reset behavior.
- [ ] Verify encrypted authenticated Bluetooth pairing on the selected ESP32 core and target Android phone.
- [ ] Select minimum Android version and capture measured power/current limits.
- [ ] Confirm repository layout (`/hardware`, `/software`, root docs), sketch folder names, Android package name, and version-control choice.
