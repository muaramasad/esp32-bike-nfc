# Technical Specification: Honda Beat NFC Starter Immobilizer

**Source:** [prd.md](./prd.md) (requirement IDs FR-, AR-, BT-, SEC-, SAF-, NFR-)  
**Status:** Draft v1.0 for implementation  
**Scope:** Hardware wiring, ESP32 firmware, Bluetooth protocol, Android app, security, safety, verification

## 1. Conventions

- "Shall" = mandatory. "Should" = recommended. "May" = optional.
- This spec contains no source code. Pseudo-structures and tables define behavior only.
- All times are milliseconds unless stated. Firmware timing uses a monotonic millisecond counter with unsigned-subtraction comparison (rollover-safe).
- Section numbers in this document are the targets of the traceability matrix in §13.
- The file is named `spec.md` because the PRD references that name.

## 2. Decisions that resolve PRD open questions

| # | PRD open question | Decision in this spec |
|---|---|---|
| D1 | PN532 interface/pins | **I2C**, SDA=GPIO21, SCL=GPIO22, 7-bit address 0x24, 100 kHz initially (400 kHz only after bench validation). |
| D2 | Card capacity | **20 cards total** (including masters). |
| D3 | UID formats | ISO14443A UIDs of **4, 7, or 10 bytes**. Stored/transferred as uppercase hex (8, 14, or 20 characters). |
| D4 | Master semantics | Master is an administration-protection flag only. **All registered cards (master or not) authorize starting.** |
| D5 | Username change | Supported through `SETCRED`. Username 3-16 characters. |
| D6 | Password recovery | No physical reset button in v1. Recovery = re-flash with the bench "erase NVS" sketch via USB; this erases all cards and restores `admin`/`admin` with forced change. |
| D7 | `createdAt` source | App-provided Unix epoch seconds (UTC) sent with `ENROLL`; `0` means unknown. The ESP32 has no trusted clock. |
| D8 | Bluetooth security | Classic SPP with **SSP (Secure Simple Pairing) enabled** for link encryption, plus **application-level challenge-response authentication** (password never transmitted). New-pairing exposure is a documented residual risk (§8). |
| D9 | Android support | `minSdk 26` (Android 8.0). Compile/target SDK = latest stable at project creation. Exact phone model to be recorded in the test log. |
| D10 | Device name | Keep `ESP32-Relay` for compatibility with the tested baseline; configurable by one constant. |
| D11 | Extra buzzer patterns | None beyond the PRD: valid = 1 beep, invalid = 3 beeps, add success = 1 beep, remove success = 1 beep, duplicate = 3 beeps. Timeout/cancel/fault are silent. |
| D12 | Enclosure | Sealed project box, target IP54 minimum, mounted under the seat/body panel away from direct water spray. |
| D13 | Drive/disk | Everything stays on the single 18 GB system drive; budget per PRD §12.1. |
| D14 | Service bypass | An **optional, concealed 2-pin service bypass connector** across the relay contacts is recommended so a dead controller does not strand the rider (§4.4). It is a deliberate security trade-off. |

## 3. Repository layout and toolchain

### 3.1 Layout (NFR-23 to NFR-27)

```
esp32-bike-nfc/
  prd.md                      documentation (VS Code)
  spec.md
  docs/                       wiring photos/notes, test logs (VS Code)
  .gitignore
  hardware/                   Arduino IDE
    bike_immobilizer/
      bike_immobilizer.ino    production sketch (main file name = folder name)
      (additional .h/.cpp tabs, see §5.3)
    bench/
      relay_buzzer_serial/    baseline tested sketch (relay + buzzer serial commands)
      spp_relay_test/         baseline tested SPP relay sketch
      erase_nvs/              recovery sketch (D6)
  software/                   Android Studio project root
    app/
    gradle/ gradlew gradlew.bat settings.gradle(.kts) build.gradle(.kts)
```

- `/software/` shall not reference files outside itself. `/hardware/` shall not reference `/software/`.
- `.gitignore` shall exclude: `software/**/build/`, `software/.gradle/`, `software/.idea/`, `software/local.properties`, `*.keystore`, `*.jks`, `hardware/**/build/`, `*.bin`/`*.elf` build outputs, and OS files.
- No password, keystore, or signing secret shall be committed. Debug builds use the Android debug keystore.

### 3.2 Toolchain

| Tool | Version/setting |
|---|---|
| Arduino IDE | 2.x |
| ESP32 Arduino core | Same version as the tested baseline sketches. If unknown, pin **2.0.17**. Record the version in `hardware/README`-level notes in `/docs/`. |
| Board | ESP32 Dev Module |
| Partition scheme | **Huge APP (3MB No OTA/1MB SPIFFS)**. Classic Bluetooth plus libraries may exceed the default 1.2 MB app partition. NVS partition remains the default size. |
| Libraries | Adafruit PN532 (I2C use), `Wire`, `BluetoothSerial`, `Preferences`, mbedTLS (bundled with the core: PBKDF2/HMAC-SHA256, SHA-256), `esp_random`. |
| Android Studio | Current stable. One SDK platform, platform-tools, build-tools only. No emulator or system images. |
| Language/build | Kotlin, Java 17 toolchain, Gradle wrapper from the project template. |
| Device | Physical phone, USB debugging, no emulator (NFR-22). |

## 4. Hardware specification

### 4.1 Pin map

| Signal | ESP32 GPIO | Direction | Idle/boot level | Notes |
|---|---:|---|---|---|
| Relay IN (HW-803) | 23 | Out | LOW (relay OFF) | High-level trigger. External **10 kOhm pull-down to GND** at the relay IN pin so the relay stays OFF while the ESP32 pin floats during reset/bootloader. |
| Buzzer IN (low-level trigger) | 19 | Out (LEDC PWM) | HIGH (silent) | External **10 kOhm pull-up** from buzzer IN to the logic rail the buzzer module is tested with, so the buzzer stays silent while the pin floats. |
| PN532 SDA | 21 | I/O | - | I2C data. |
| PN532 SCL | 22 | Out | - | I2C clock. |
| PN532 IRQ/RSTO | not used | - | - | Polling is used; leave unconnected. |
| Reserved/avoid | 0, 2, 12, 15 | - | - | Strapping pins; do not use for peripherals. |

If bench testing shows the PN532 or any pull network conflicts with the strapping levels or fails boot, change the pin through the single constants block (§5.2) and update this table.

### 4.2 Power architecture (NFR-01 to NFR-05)

```
Accessory (key-switched) wire
  -> fuse 1 A (within 150 mm of tap)
  -> reverse-polarity Schottky (>= 3 A, >= 40 V) in series
  -> TVS diode across the line to ground (bidirectional not required; unidirectional SMBJ18A or equivalent)
  -> LC filter (ferrite bead or 10 uH, plus 100 nF) and bulk capacitor 1000 uF / 35 V low-ESR
  -> buck converter 12 V -> 9 V, 2 A
  -> ESP32 38-pin expansion board DC input
       -> board 5 V rail: relay module VCC (and buzzer if tested at 5 V)
       -> board 3V3 rail: PN532 VCC (unless the module requires 5 V, see §4.6)
```

Requirements:

1. The expansion board's DC input marking/datasheet shall be checked to confirm it accepts 9 V. If it does not, the buck converter shall be adjusted to the board's rated input (typically 5 V) and the 5 V rail fed to the 5 V/VIN pin. The 9 V output shall never connect to a pin rated for 5 V.
2. Regulator temperature on the expansion board shall be measured after 30 minutes with relay ON and Bluetooth connected. If the on-board regulator exceeds 80 C, input voltage shall be reduced (adjust the buck) or a heat sink added.
3. The system shall be connected only to the ignition-switched accessory line. Zero key-off drain follows from the design and is verified by T-23/T-25.
4. A common ground shall join the buck output ground, ESP32, PN532, relay module, and buzzer module. Chassis ground is used only as the battery negative return for the accessory feed at a single, tested ground point.

**Cranking dip:** Battery voltage can sag below 9 V while the starter motor runs, causing the buck converter output to drop. The 1000 uF bulk capacitor and Schottky provide hold-up. Bench test T-22b (below) shall measure the supply while simulating a 12 V -> 8 V, 300 ms dip. If the ESP32 resets and the start is interrupted, add hold-up capacity or switch to a buck-boost converter. A reset inhibits the starter by design (SAF-04).

### 4.3 Transient and noise protection (NFR-03)

- Fuse 1 A fast-blow, automotive blade or inline glass.
- TVS: standoff >= 16 V, clamp voltage <= buck converter input absolute maximum. SMBJ18A is the reference part.
- Reverse polarity: series Schottky. With a reversed battery the TVS conducts and the fuse opens.
- Relay module flyback is provided by the module. The firmware shall not toggle the relay faster than once per 100 ms.
- Keep PN532 antenna and I2C wiring (<= 30 cm) away from ignition HT wiring. Use twisted pair for SDA/SCL with ground if length exceeds 15 cm.

### 4.4 Relay in the starter-button circuit (NFR-07, NFR-08, SAF-01)

1. Use relay **COM** and **NO** contacts. De-energized = open = starter button inhibited. Energized = closed = starter button operates.
2. Insert the contacts **in series with one wire of the starter-button switch circuit** (the low-current control side between the handlebar start switch and the starter relay/ECU). The starter motor cable shall never touch the relay.
3. Before cutting any wire, the installer shall identify the starter-button circuit from the Honda Beat service/wiring diagram for the exact year and model, and confirm with a multimeter: with the key ON and the start button pressed, which wire changes state. Wire colour alone is insufficient.
4. The expected circuit current shall be measured and shall be below 1 A; the relay module contact rating (typically 10 A) shall exceed it with margin.
5. **Fail-safe check:** with the controller unpowered, the starter button shall not start the engine. With the controller powered and relay ON, it shall.
6. **Engine-running independence:** the relay shall not be connected to ignition coil, CDI/ECU power, fuel pump, or any circuit needed while running. With the engine running, removing power from the controller shall not affect running.
7. **Service bypass (D14):** an optional 2-pin sealed connector in parallel with the COM/NO contacts allows a jumper plug to bypass the immobilizer. It shall be concealed, normally unplugged, and its existence documented in `/docs/`.
8. **Kick starter removed (committed decision):** the kick-starter lever shall be physically removed from the motorcycle, so the electric starter button is the only means of starting the engine and the relay gate covers every start path. Installation shall verify that the lever (and its splined shaft end) is removed and cannot be refitted without tools. Push-starting/towing remains outside the system's scope (§8).

### 4.5 Buzzer (FR-02)

- LEDC PWM channel on GPIO19, same channel/timer setup and tone helper as the tested baseline sketch.
- **Silent** = constant HIGH (duty 100%). **Tone** = PWM at tone frequency, 50% duty. The firmware shall configure the output HIGH before enabling the LEDC channel.
- The buzzer module supply rail shall be the same rail used in the successful bench test. A low-level-trigger module powered at 5 V may not fully turn off from a 3.3 V HIGH; the bench test is the acceptance evidence.

### 4.6 PN532 V3 (NFR-11)

- Set the module DIP/jumper switches to **I2C mode** (the module's marking identifies the SEL0/SEL1 positions; verify against the module's silkscreen before power-up).
- Power from the 3V3 rail unless the silkscreen/datasheet states 5 V supply only; if 5 V is required, verify that SDA/SCL logic levels remain 3.3 V-safe (many V3 boards pull I2C to the module rail) and add a level shifter if the pull-ups go to 5 V.
- Verify pull-ups on SDA/SCL (typically 4.7-10 kOhm to 3.3 V). Add them externally if absent.
- Antenna orientation and placement: mount the reader behind a non-metal panel within 2 cm of the surface; test read range >= 2 cm.

### 4.7 Bill of materials

| Item | Qty | Spec |
|---|---:|---|
| ESP32-D 38-pin dev board + 38-pin expansion board | 1 | Classic Bluetooth capable |
| PN532 V3 NFC module | 1 | I2C mode |
| HW-803 relay module | 1 | High-level trigger jumper |
| Buzzer module (low-level trigger) | 1 | As bench-tested |
| 12 V -> 9 V buck converter, 2 A | 1 | Verified input range >= 8-24 V |
| Fuse + holder | 1 | 1 A fast-blow, automotive |
| Schottky diode | 1 | >= 3 A, >= 40 V (e.g., SS34 class) |
| TVS diode | 1 | SMBJ18A or equivalent |
| Electrolytic capacitor | 1 | 1000 uF, 35 V, low-ESR |
| Ferrite bead/inductor + 100 nF ceramic | 1 set | Input filter |
| Resistors | 2 | 10 kOhm (relay pull-down, buzzer pull-up) |
| Pull-up resistors (if absent on PN532) | 2 | 4.7-10 kOhm |
| Wire, connectors, heat-shrink, loom, cable ties | as needed | Automotive grade, 0.5-1.0 mm2 |
| Project enclosure | 1 | IP54 target, with strain relief |
| NFC cards/tags | >= 3 | ISO14443A |
| Optional bypass connector | 1 | 2-pin sealed |

### 4.8 Installation procedure (summary)

1. Complete §4.9 on the bench with a 12 V supply and a lamp/meter load in place of the starter circuit.
2. Secure the motorcycle (centre stand, rear wheel off ground), disconnect the battery negative.
3. Identify and verify the accessory feed and the starter-button wire (§4.4).
4. Install fuse at the tap, then power chain, then relay contacts, then reader and buzzer.
5. Reconnect the battery, key OFF: verify no current draw from the system (T-25).
6. Confirm the kick-starter lever is removed (§4.4.8).
7. Key ON: perform SAF-06 tests (unauthorized card, authorized card, 10 s expiry, running engine unaffected).

### 4.9 Bench verification checklist

1. Supply voltages at each module under load; regulator temperature.
2. Relay OFF at power-up and during reset (scope/meter on contacts over 20 power cycles).
3. Buzzer silent at power-up (20 power cycles).
4. PN532 firmware version read via I2C; card read range.
5. Relay contact continuity matches §4.4.5.

## 5. Firmware specification

### 5.1 Build configuration

- `BENCH_COMMANDS` compile flag: **0 in production**. When 1, the baseline serial commands `on`/`off` (relay) are available over USB serial. The buzzer commands (`buzz`, `stop`, `sos`, `nokia`, `tempo180`, `tempo225`) are always available over USB serial (FR-17).
- No relay-affecting command shall be available over Bluetooth in production. The baseline Bluetooth `on`/`off` commands are removed (they would bypass NFC authorization). `ping` is replaced by `PING` (§6).
- Production sketch name: `bike_immobilizer`.

### 5.2 Constants (single configuration block)

| Name | Value | Source |
|---|---|---|
| `PIN_RELAY` | 23 | NFR-06 |
| `PIN_BUZZER` | 19 | NFR-06 |
| `PIN_SDA`/`PIN_SCL` | 21/22 | D1 |
| `ARM_WINDOW_MS` | 10000 | FR-06 |
| `ENROLL_TIMEOUT_MS` | 30000 | BT-09 |
| `SESSION_IDLE_MS` | 300000 | BT-08 |
| `CHALLENGE_TTL_MS` | 30000 | §6.4 |
| `REAUTH_TTL_MS` | 60000 | §6.4 |
| `LINE_MAX` | 256 bytes including newline | BT-11 |
| `LINE_PARTIAL_TIMEOUT_MS` | 5000 | §6.2 |
| `MAX_CARDS` | 20 | D2 |
| `MAX_MASTERS` | 2 | FR-11 |
| `LABEL_MAX` | 16 | §6.3 |
| `USER_MIN`/`USER_MAX` | 3/16 | D5 |
| `PASS_MIN` | 8 (app-side rule; controller verifies it is not `admin`) | SEC-02 |
| `PBKDF2_ITER` | 10000 | §5.10 |
| `LOCKOUT_THRESHOLD` | 5 consecutive failures | SEC-05 |
| `LOCKOUT_BASE_S` / `LOCKOUT_MAX_S` | 30 / 300 (doubling) | SEC-05 |
| `NFC_POLL_TIMEOUT_MS` | 50 | §5.6 |
| `NFC_REPRESENT_GAP_MS` | 700 | §5.6 |
| `NFC_HEALTH_PERIOD_MS` | 5000 | FR-14 |
| `NFC_FAIL_LIMIT` | 3 | FR-14 |
| `BEEP_TONE_HZ` | Copy from the tested buzzer helper (default 2000) | FR-17 |
| `BEEP_ON_MS` / `BEEP_GAP_MS` | 150 / 120 | §5.7 |
| `BUZZER_QUEUE_DEPTH` | 4 patterns | §5.7 |
| `WDT_TIMEOUT_S` | 5 | FR-19 |
| `BT_DEVICE_NAME` | `ESP32-Relay` | D10 |

### 5.3 Architecture and tasks (FR-07, BT-15, NFR-16)

Source tabs inside the sketch folder:

| Tab | Responsibility |
|---|---|
| `bike_immobilizer.ino` | `setup`/`loop`, wiring of modules |
| `config.h` | §5.2 constants |
| `relay` | Relay output API (only `armed` state may energize) |
| `buzzer` | Non-blocking pattern player (reuses the tested helper) |
| `nfc` | PN532 wrapper, poller task, presentation logic |
| `store` | NVS dual-slot database and credential storage |
| `auth` | PBKDF2, HMAC proof check, session, lockout |
| `proto` | Line framing, parsing, command handlers, event emission |
| `fsm` | State machine (§5.8) |

Concurrency model:

- **NFC task** (FreeRTOS, core 0, priority 1): performs blocking I2C PN532 operations and posts `UID_PRESENTED(uid)`, `NFC_FAULT`, `NFC_OK` messages to a queue (depth 4). It never touches the relay, buzzer, or storage.
- **Main loop** (Arduino loop task): drains the NFC queue, runs the state machine, services Bluetooth framing, runs the buzzer player, enforces timers, and feeds the watchdog. No call in the main loop shall block longer than 20 ms, except NVS writes (<= 100 ms typical) and PBKDF2 (see §5.10).
- Bluetooth stack callbacks only notify connection state through flags; they do not run command logic.

### 5.4 Boot sequence (FR-01, FR-02, FR-03, FR-19)

1. Set the relay output level LOW, then configure the pin as output. (Level before mode, to avoid glitches.)
2. Set the buzzer pin level HIGH, then configure LEDC at duty 100% (silent).
3. Enable the task watchdog (5 s) on the main loop and NFC task.
4. Open USB serial (115200) for diagnostics.
5. Load storage (§5.9). On result: `OK` -> continue; `FIRST_BOOT` -> create defaults; `CORRUPT` -> state ERROR with `STORAGE_FAULT`.
6. Start the NFC task (initialization is attempted inside the task; failure raises `NFC_FAULT`).
7. Start Bluetooth with SSP enabled and name `ESP32-Relay`.
8. Enter state IDLE (or ERROR per steps 5-6). Target: ready within 3 s (NFR-13); Bluetooth may take longer to advertise but shall be responsive within 5 s.

The relay shall never be energized during steps 1-8 for any reason.

### 5.5 Relay control (FR-04, FR-06, SAF-01)

- API: `relayOn()` allowed only when the FSM state is ARMED; `relayOff()` always allowed. Any state transition out of ARMED shall call `relayOff()` in the same loop iteration.
- Minimum interval between relay state changes: 100 ms.
- The relay output is energized **before** the confirmation beep is queued.

### 5.6 NFC handling (FR-04, FR-05, FR-09, FR-14, FR-16)

- Library calls: initialize, read firmware version for health check, passive target detection ISO14443A with a `NFC_POLL_TIMEOUT_MS` timeout, repeatedly.
- **Presentation definition:** a UID is "presented" when it is detected and either (a) it differs from the previously seen UID, or (b) the same UID was not detected for >= `NFC_REPRESENT_GAP_MS`. A card held on the reader generates a single presentation. A valid card must be removed and re-presented to restart the window (FR-16).
- UID length shall be 4, 7, or 10 bytes; any other length is ignored as an invalid read (no beep).
- **Health:** every `NFC_HEALTH_PERIOD_MS` read the PN532 firmware version. `NFC_FAIL_LIMIT` consecutive failures (health or poll bus errors) -> post `NFC_FAULT`. While faulted, attempt re-initialization every 5 s; on success post `NFC_OK`.
- I2C timeout shall be configured so that a stuck bus cannot hang the NFC task longer than 200 ms per call; the watchdog covers any worse case.
- Latency requirement: decision and first beep start within 500 ms of UID availability (NFR-14).

### 5.7 Buzzer patterns (FR-02, FR-07, FR-17, D11)

| Pattern | Sequence |
|---|---|
| `BEEP1` | tone 150 ms |
| `BEEP3` | tone 150 ms, gap 120 ms, tone 150 ms, gap 120 ms, tone 150 ms |
| Legacy (`sos`, `nokia`, `tempo*`, `buzz`, `stop`) | As in the tested helper, serial-command driven only |

- The player is a non-blocking state machine driven from the main loop using the millisecond counter.
- Patterns queue FIFO up to `BUZZER_QUEUE_DEPTH`; when full, new patterns are dropped. A legacy serial pattern (diagnostic) shall not preempt a security pattern.
- Silent state is always constant HIGH.

### 5.8 State machine (PRD §9, FR-03 to FR-16, SAF-04)

States: `BOOT`, `IDLE`, `ARMED`, `ENROLLMENT`, `ERROR`. ERROR has a reason: `NFC_FAULT` or `STORAGE_FAULT` (storage fault dominates).

Invariant: relay energized if and only if state == ARMED.

| # | From | Event | Guard | Actions | To |
|---|---|---|---|---|---|
| T1 | BOOT | init complete | storage OK | - | IDLE |
| T2 | BOOT | init complete | storage corrupt | set STORAGE_FAULT | ERROR |
| T3 | IDLE | UID presented | UID in database | relayOn, deadline = now + 10 s, queue BEEP1 | ARMED |
| T4 | IDLE | UID presented | UID not in database | queue BEEP3 | IDLE |
| T5 | ARMED | deadline reached | - | relayOff | IDLE |
| T6 | ARMED | UID presented | UID in database | deadline = now + 10 s, queue BEEP1 | ARMED |
| T7 | ARMED | UID presented | UID not in database | queue BEEP3 (deadline unchanged) | ARMED |
| T8 | IDLE or ARMED | `ENROLL` accepted | authenticated, NFC OK, storage OK | relayOff, start 30 s enrollment timer | ENROLLMENT |
| T9 | ENROLLMENT | UID presented | UID new, free slot | store card; on success queue BEEP1, emit `EVT ENROLLED` | IDLE |
| T10 | ENROLLMENT | UID presented | UID already stored | queue BEEP3, emit `EVT ENROLL_ERR DUPLICATE` | IDLE |
| T11 | ENROLLMENT | UID presented | list full | emit `EVT ENROLL_ERR FULL` | IDLE |
| T12 | ENROLLMENT | storage write fails | - | emit `EVT ENROLL_ERR STORAGE`, set STORAGE_FAULT | ERROR |
| T13 | ENROLLMENT | `CANCEL` | authenticated | discard pending, emit `EVT ENROLL_ERR CANCELLED` | IDLE |
| T14 | ENROLLMENT | 30 s timeout | - | discard pending, emit `EVT ENROLL_ERR TIMEOUT` | IDLE |
| T15 | ENROLLMENT | Bluetooth disconnect or session end | - | discard pending | IDLE |
| T16 | IDLE, ARMED, ENROLLMENT | `NFC_FAULT` | - | relayOff, cancel enrollment, emit `EVT NFC FAULT` | ERROR |
| T17 | ERROR (NFC_FAULT only) | `NFC_OK` | storage OK | emit `EVT NFC OK` | IDLE |
| T18 | any | storage load/write failure | - | relayOff | ERROR (STORAGE_FAULT) |

Additional rules:

- Bluetooth disconnect in ARMED does not change state or extend the deadline (FR-15). The window expires normally.
- In ERROR (NFC fault) the relay is OFF, card list/credential commands still operate, `ENROLL` returns `ERR NFC_FAULT`, and valid-card taps cannot occur because the reader is down.
- In ERROR (STORAGE_FAULT), start authorization is disabled and card mutations return `ERR STORAGE`. Only a re-flash/erase recovers (no automatic erase, NFR-19).
- Empty database (provisioning): IDLE state with `prov=1`. Every tap is invalid (BEEP3) until the first card is enrolled (FR-03, FR-12).
- Reset, brownout, or watchdog reset always yields BOOT -> relay OFF (FR-19, SAF-04).

### 5.9 Non-volatile storage (FR-08, FR-19, FR-20, NFR-19)

Storage: ESP32 NVS via `Preferences`, namespace `bike`. Keys: `init` (1 byte), `db0`, `db1`, `cr0`, `cr1` (blobs).

**Card database blob** (all integers little-endian):

| Offset | Size | Field |
|---:|---:|---|
| 0 | 4 | magic `BKDB` |
| 4 | 1 | format version = 1 |
| 5 | 4 | sequence number (unsigned) |
| 9 | 1 | card count (0-20) |
| 10 | 2 | reserved = 0 |
| 12 | 20 x 36 | card records (unused records zero-filled) |
| 732 | 4 | CRC-32 over bytes 0-731 |

**Card record (36 bytes):** `uidLen` (1: 4, 7, or 10) | `uid` (10, zero-padded) | `flags` (1; bit0 = master) | `label` (17, NUL-terminated ASCII, empty = no label) | `createdAt` (4, Unix seconds, 0 = unknown) | reserved (3).

**Credential blob:**

| Field | Size |
|---|---:|
| magic `BKCR` | 4 |
| version = 1 | 1 |
| sequence | 4 |
| `mustChange` (0/1) | 1 |
| username (NUL-terminated) | 17 |
| salt | 16 |
| iterations | 4 |
| verifier (PBKDF2-HMAC-SHA256 output) | 32 |
| CRC-32 over preceding bytes | 4 |

**Dual-slot write (atomic):**

1. Build the new blob with `sequence = current + 1`.
2. Write it to the inactive slot.
3. Read it back and verify magic, version, CRC, and invariants.
4. Only then treat the update as committed. The active slot is the valid slot with the higher sequence (unsigned wrap-safe comparison).
5. On any failure, the previous slot remains authoritative; report `ERR STORAGE`.

**Load rules:**

- `init` missing -> FIRST_BOOT: write an empty database (sequence 1) and default credentials (§5.10), then set `init`.
- `init` present: choose the valid slot with the highest sequence. If neither slot of either blob is valid -> CORRUPT (STORAGE_FAULT); no automatic erase.
- Validate invariants on load: count <= 20, masters <= 2, no duplicate UIDs, valid UID lengths, and if count > 0 then masters >= 1. Violation -> CORRUPT.

**Mutation rules (checked before any write):** UID format; label charset/length; duplicate UID; capacity; master limit; last-master protection; storage success. A rejected mutation shall leave both slots untouched.

### 5.10 Credentials and cryptography (SEC-02, SEC-03, SEC-05)

- Default credential at FIRST_BOOT: username `admin`, password `admin`, `mustChange = 1`. Salt = 16 random bytes (`esp_random`), iterations = 10000, verifier = PBKDF2-HMAC-SHA256(password, salt, iterations, 32 bytes). Plaintext password is never stored.
- PBKDF2 execution is only needed at FIRST_BOOT and when `SETCRED` checks that the new verifier is not the default (see below). It may take up to ~1 s; it shall run only when no ARMED window is active, and the watchdog shall be fed around it.
- Authentication uses HMAC-SHA256 with the **verifier as key** (§6.4). Comparisons shall be constant-time.
- `SETCRED` carries a client-generated salt and the client-computed verifier. The controller shall reject (`ERR DEFAULT_CREDENTIAL`) if PBKDF2("admin", newSalt, 10000) equals the submitted verifier. The controller also rejects `ERR BAD_ARG` for malformed username/salt/verifier. The app enforces password length >= 8 (the controller cannot verify length).
- Known limitation: possession of the stored verifier (flash dump) is sufficient to authenticate. Flash encryption/secure boot are out of scope (§8).
- Failed-attempt state (counter, lockout expiry) is kept in RAM, is global across connections, and resets on reboot.

### 5.11 Session and authorization (BT-05 to BT-08, SEC-01, SEC-06)

Session states: `UNAUTH` -> (AUTH ok) -> `LIMITED` if `mustChange = 1`, else `AUTHED`. `SETCRED` success moves LIMITED -> AUTHED.

| Item | Rule |
|---|---|
| Idle timeout | 300 s without any valid command from an authenticated session ends the session and emits `EVT SESSION_END IDLE`. |
| Disconnect/`LOGOUT` | Ends the session, cancels any pending enrollment, challenge, and reauth flag. |
| Challenge | One outstanding nonce per connection; TTL 30 s; consumed by the next `AUTH`/`REAUTH` attempt, success or failure. |
| Reauth flag | Set by a successful `REAUTH`; TTL 60 s; **consumed by exactly one** of: `REMOVE` of a master, or `SETCRED`. Ended by disconnect. |
| Lockout | 5 consecutive failed `AUTH`/`REAUTH` attempts -> lock for 30 s; each further batch of 5 doubles the lock to a maximum of 300 s. While locked, `AUTH`/`REAUTH`/`CHALLENGE` return `ERR LOCKED <cmd> <seconds>`. A success resets the counter. Lockout never alters stored data. |

Authorization matrix:

| Command | UNAUTH | LIMITED | AUTHED |
|---|:---:|:---:|:---:|
| `PING`, `HELLO`, `CHALLENGE`, `AUTH`, `LOGOUT` | allowed | allowed | allowed |
| `STATUS`, `REAUTH` | `ERR UNAUTH` | allowed | allowed |
| `SETCRED` | `ERR UNAUTH` | allowed (needs reauth) | allowed (needs reauth) |
| `LIST`, `ENROLL`, `CANCEL`, `REMOVE`, `SETMASTER`, `RENAME` | `ERR UNAUTH` | `ERR MUST_CHANGE` | allowed |

### 5.12 Command execution rules (FR-10, FR-11, FR-13, FR-20)

- **ENROLL:** preconditions: AUTHED, state IDLE or ARMED, NFC OK, storage OK, no enrollment active (`BUSY`), list not full (`FULL`). The first card ever enrolled (count == 0) becomes master automatically. Later cards are non-master, label empty.
- **REMOVE:** card must exist (`NOT_FOUND`). If the card is master: the reauth flag must be valid (`REAUTH_REQUIRED`) and it shall not be the only master (`LAST_MASTER`). Success -> commit, queue BEEP1, consume reauth. Removing a non-master does not consume reauth.
- **SETMASTER uid 1:** if masters already == 2 and the card is not master -> `MASTER_LIMIT`. **SETMASTER uid 0:** if the card is the only master -> `LAST_MASTER`. Setting the current value is a successful no-op (no write).
- **RENAME:** label validated, commit.
- Order of validation: syntax (`MALFORMED`/`BAD_ARG`) -> session (`UNAUTH`/`MUST_CHANGE`) -> state/precondition -> authorization (`REAUTH_REQUIRED`) -> business rules -> storage.
- A response is sent only after the commit (BT-13). Responses begin within 2 s (NFR-17), except that PBKDF2-containing `SETCRED` may take up to 3 s.

### 5.13 Fault handling summary (FR-14, FR-15, FR-19, SEC-13)

| Fault | Relay | Bluetooth | Behavior |
|---|---|---|---|
| PN532 init/health failure | OFF | Works | ERROR(NFC_FAULT); retry every 5 s; `STATUS nfc=FAULT`; `EVT NFC FAULT` |
| Empty database (first boot) | OFF | Works | IDLE with `prov=1`; all taps invalid |
| Storage corrupt | OFF | Works | ERROR(STORAGE_FAULT); mutations rejected; no auto-erase |
| Bluetooth disconnect | Unchanged (expires normally) | - | Session ended, enrollment cancelled, records untouched |
| Brownout/watchdog/reset | OFF | Restarts | Boot sequence; ARMED lost |
| Malformed command | Unchanged | Works | `ERR` response; no state change |

### 5.14 USB serial diagnostics (FR-17)

- Buzzer commands always available at 115200 baud: `buzz`, `stop`, `sos`, `nokia`, `tempo180`, `tempo225`.
- Relay commands `on`/`off` only when `BENCH_COMMANDS = 1`.
- Serial shall never expose, add, remove, or modify cards or credentials. A `diag` text print of state/uptime/NFC health is allowed. Logs shall not print passwords, verifiers, salts, nonces, or proofs (SEC-10). UIDs may be printed only when `BENCH_COMMANDS = 1`.

### 5.15 Status data (FR-18)

`STATUS` fields: `state`, `armed_ms` (remaining, 0 if not armed), `nfc` (`OK`/`FAULT`), `enroll` (0/1), `enroll_ms` (remaining), `cards`, `masters`, `prov` (1 if `cards == 0`), `mustchange`, `storage` (`OK`/`FAULT`), `fw` (version string), `uptime_s`.

## 6. Bluetooth protocol specification

### 6.1 Transport (BT-01, BT-07)

- Bluetooth Classic SPP, RFCOMM service UUID `00001101-0000-1000-8000-00805F9B34FB`, device name `ESP32-Relay`.
- SSP shall be enabled on the ESP32 so that bonding produces an encrypted link. Because the ESP32 has no display/keypad on the bike, the pairing association model is "Just Works". Authentication and replay protection are provided at the application layer (§6.4). If the selected core/phone cannot establish an encrypted link, the project shall stop and follow open item O1; it shall not silently fall back to unencrypted or legacy fixed-PIN pairing.
- Single client. A second RFCOMM connection attempt is refused by the stack.
- The Android app connects only to a bonded device chosen by the user.

### 6.2 Framing (BT-02, BT-10, BT-11)

- Encoding: US-ASCII. Allowed bytes: 0x20-0x7E and line terminators.
- One command or response per line. Terminator: `\n`. A trailing `\r` before `\n` is removed on input. Firmware always outputs `\n` only.
- Maximum line length: 256 bytes including terminator. Longer lines are discarded until the next `\n`, then answered with `ERR TOO_LONG -`.
- A partial line unfinished for 5 s is discarded and answered with `ERR MALFORMED -`.
- An empty line is ignored (no response).
- Disallowed bytes -> the line is `ERR MALFORMED -`.
- The firmware processes one command at a time in order of arrival and emits exactly one response (single or multi-line, §6.5) per command line. Events (§6.6) may appear between a command and its response only when no multi-line response is in progress.

### 6.3 Grammar

```
line      = command *(SP argument)
command   = 1*UPPER                       ; case-sensitive
argument  = 1*(%x21-7E)                   ; no spaces, single-space separated
uid       = 8HEX / 14HEX / 20HEX          ; uppercase 0-9A-F only
label     = 1*16(ALPHA / DIGIT / "_" / "." / "-")   ; and not equal to "-"
labelarg  = label / "-"                   ; "-" means empty label
user      = 3*16(ALPHA / DIGIT / "_" / "." / "-")
hexN      = uppercase hex, even length
ts        = 1*10DIGIT                     ; Unix seconds (0 = unknown), <= 4294967295
bit       = "0" / "1"

response  = ("OK" SP command *(SP field)) / ("ERR" SP code SP (command / "-") [SP detail])
event     = "EVT" SP name *(SP field)
```

Rules: arguments are separated by exactly one space; extra/missing spaces -> `MALFORMED`; wrong argument count -> `BAD_ARG`; invalid argument values -> `BAD_ARG`; unknown command -> `UNKNOWN_CMD`. Cards' lowercase hex is rejected (`BAD_ARG`).

### 6.4 Authentication exchange (BT-06, SEC-04, SEC-05, SEC-07)

Constants: PBKDF2-HMAC-SHA256, 10000 iterations, 16-byte salt, 32-byte output.

1. App sends `CHALLENGE`. Controller replies `OK CHALLENGE <iter> <saltHex32> <nonceHex32>` (nonce = 16 random bytes). The reply does not depend on the username (no account enumeration).
2. App computes `verifier = PBKDF2-HMAC-SHA256(password, salt, iter, 32)`.
3. App computes `proof = HMAC-SHA256(key = verifier, message = nonce || 0x3A || ASCII(user) || 0x3A || ASCII(purpose))`, with `purpose` = `AUTH` or `REAUTH`. Hex-encode uppercase (64 characters).
4. App sends `AUTH <user> <proofHex64>` (or `REAUTH <user> <proofHex64>`).
5. The controller recomputes and compares in constant time. The nonce is consumed whatever the result.
6. Master removal flow: app prompts for username and password, then `CHALLENGE`, `REAUTH`, then `REMOVE <uid>` within 60 s.
7. Credential change flow: `CHALLENGE`, `REAUTH` (with the current credential), then `SETCRED <newUser> <newSaltHex32> <newVerifierHex64>`. The app derives the new verifier with iterations = 10000.

Bad username and bad password both return `ERR BAD_CREDENTIALS`.

### 6.5 Commands

Responses are single lines unless stated. `<cmd>` echoes the command name.

| Command | Arguments | Pre-conditions | Success response | Errors |
|---|---|---|---|---|
| `PING` | none | any | `OK PING` | - |
| `HELLO` | none | any | `OK HELLO 1 <fwVersion> <mustchange 0/1> <lockSeconds>` (protocol version = 1) | - |
| `CHALLENGE` | none | not locked | `OK CHALLENGE <iter> <saltHex> <nonceHex>` | `LOCKED` |
| `AUTH` | `<user> <proofHex64>` | a challenge outstanding | `OK AUTH <LIMITED or AUTHED>` | `NO_CHALLENGE`, `BAD_CREDENTIALS`, `LOCKED`, `BAD_ARG` |
| `REAUTH` | `<user> <proofHex64>` | AUTHED/LIMITED, challenge outstanding | `OK REAUTH <ttlSeconds=60>` | `UNAUTH`, `NO_CHALLENGE`, `BAD_CREDENTIALS`, `LOCKED` |
| `LOGOUT` | none | any | `OK LOGOUT` | - |
| `STATUS` | none | LIMITED/AUTHED | `OK STATUS state=<..> armed_ms=<n> nfc=<..> enroll=<0/1> enroll_ms=<n> cards=<n> masters=<n> prov=<0/1> mustchange=<0/1> storage=<..> fw=<..> uptime_s=<n>` | `UNAUTH` |
| `LIST` | none | AUTHED | `OK LIST <count>` followed by `<count>` lines `CARD <uid> <labelarg> <master 0/1> <createdAt>`, then the line `END LIST` | `UNAUTH`, `MUST_CHANGE` |
| `ENROLL` | `<ts>` | AUTHED, IDLE/ARMED, NFC OK | `OK ENROLL 30` (timeout seconds); result follows as an event | `UNAUTH`, `MUST_CHANGE`, `BUSY`, `FULL`, `NFC_FAULT`, `STORAGE`, `BAD_ARG` |
| `CANCEL` | none | AUTHED | `OK CANCEL` (event `ENROLL_ERR CANCELLED` also emitted if enrollment was active) | `UNAUTH`, `BAD_STATE` if none active |
| `REMOVE` | `<uid>` | AUTHED | `OK REMOVE <uid>` + 1 beep | `NOT_FOUND`, `REAUTH_REQUIRED`, `LAST_MASTER`, `STORAGE`, `BAD_ARG` |
| `SETMASTER` | `<uid> <bit>` | AUTHED | `OK SETMASTER <uid> <bit>` | `NOT_FOUND`, `MASTER_LIMIT`, `LAST_MASTER`, `STORAGE`, `BAD_ARG` |
| `RENAME` | `<uid> <labelarg>` | AUTHED | `OK RENAME <uid>` | `NOT_FOUND`, `STORAGE`, `BAD_ARG` |
| `SETCRED` | `<newUser> <newSaltHex32> <newVerifierHex64>` | LIMITED/AUTHED with valid reauth | `OK SETCRED` | `REAUTH_REQUIRED`, `DEFAULT_CREDENTIAL`, `STORAGE`, `BAD_ARG` |

Notes:
- `ENROLL` capture saves the card as non-master with an empty label, `createdAt = ts`. The first card ever added is master. The app then uses `RENAME`/`SETMASTER` for label and master status.
- Duplicate enrollment attempts are signalled only through the event and 3 beeps.

### 6.6 Events (sent only to an authenticated session)

| Event | Meaning |
|---|---|
| `EVT STATE <state>` | Firmware state changed (`IDLE`, `ARMED`, `ENROLLMENT`, `ERROR`). |
| `EVT ENROLLED <uid>` | Card stored (1 beep already queued). |
| `EVT ENROLL_ERR <code> [uid]` | Enrollment ended without storing; `<code>` in `DUPLICATE`, `FULL`, `STORAGE`, `TIMEOUT`, `CANCELLED`, `NFC_FAULT`. |
| `EVT NFC <OK|FAULT>` | Reader health changed. |
| `EVT SESSION_END <IDLE>` | Session expired due to inactivity. |

Events never include credentials. Events are optional for correctness: the app shall also refresh through `STATUS`/`LIST`.

### 6.7 Error registry (BT-04, BT-10)

| Code | Meaning |
|---|---|
| `MALFORMED` | Bad bytes, spacing, incomplete line, or timeout of a partial line |
| `TOO_LONG` | Line exceeded 256 bytes |
| `UNKNOWN_CMD` | Unrecognized command (includes legacy lowercase `on`/`off`/`ping`) |
| `BAD_ARG` | Wrong argument count/format/value |
| `UNAUTH` | Not authenticated |
| `MUST_CHANGE` | Default credential must be changed first |
| `NO_CHALLENGE` | No valid outstanding challenge |
| `BAD_CREDENTIALS` | Username/password proof incorrect |
| `LOCKED` | Lockout active; detail = seconds remaining |
| `REAUTH_REQUIRED` | Fresh re-authentication required |
| `BAD_STATE` | Command not valid in current state |
| `BUSY` | Enrollment already active |
| `DUPLICATE` | UID already registered (event only) |
| `NOT_FOUND` | UID not registered |
| `LAST_MASTER` | Would remove/demote the only master |
| `MASTER_LIMIT` | Would exceed two masters |
| `FULL` | Card capacity reached |
| `NFC_FAULT` | Reader not available |
| `STORAGE` | Storage fault; no change committed |
| `DEFAULT_CREDENTIAL` | New credential equals the default |
| `TIMEOUT`, `CANCELLED` | Enrollment outcomes (event only) |
| `INTERNAL` | Unexpected firmware error |

### 6.8 Timers summary

| Timer | Value |
|---|---|
| Command response (firmware) | <= 2 s (3 s for `SETCRED`) |
| Command response timeout (app) | 3 s (5 s for `SETCRED`) |
| Challenge TTL | 30 s |
| Reauth TTL | 60 s |
| Enrollment | 30 s |
| Session inactivity | 300 s |
| Partial line | 5 s |
| Lockout | 30 s doubling to 300 s |

### 6.9 Example transcript (informative)

```
> HELLO
< OK HELLO 1 1.0.0 1 0
> CHALLENGE
< OK CHALLENGE 10000 000102030405060708090A0B0C0D0E0F A0A1A2A3A4A5A6A7A8A9AAABACADAEAF
> AUTH admin 81BE8EFA3711B9DAA74EA036E07E10A94F16C94C41D036F3F3DC12387C457420
< OK AUTH LIMITED
> LIST
< ERR MUST_CHANGE LIST
> ENROLL
< ERR BAD_ARG ENROLL
```

### 6.10 Test vectors (verified)

| Item | Value |
|---|---|
| Password / user | `admin` / `admin` |
| Salt | `000102030405060708090A0B0C0D0E0F` |
| Iterations | 10000 |
| Verifier | `56F4D4C212D47AAF17C0BC3858510A8F3C97439D700A3FA0353BF8C264BBC948` |
| Nonce | `A0A1A2A3A4A5A6A7A8A9AAABACADAEAF` |
| `AUTH` proof (message = nonce, `:admin:AUTH`) | `81BE8EFA3711B9DAA74EA036E07E10A94F16C94C41D036F3F3DC12387C457420` |
| `REAUTH` proof (message = nonce, `:admin:REAUTH`) | `C4F05647CCFD1DA5E45C5E7C4766167F686DE9DDBBEFC83CE6D8F7320B99130D` |

Both the firmware and the Android app shall reproduce these values in a unit test/bench check.

## 7. Android app specification

### 7.1 Project configuration

- Project root `/software/`, module `app`, application id `com.bikenfc.app` (placeholder, open item O6), single Activity with Fragments.
- Language Kotlin, UI with Android Views (XML) and Material Components, ViewBinding. Compose is not used, to keep build time and disk use low on the dev machine.
- `minSdk 26`; compile/target SDK = latest stable SDK installed (single platform).
- Dependencies limited to: AndroidX core, AppCompat, Material, Lifecycle (ViewModel, runtime), Kotlin coroutines, RecyclerView. Encryption uses the platform `AndroidKeyStore`/`javax.crypto` directly (no extra library). No network permission.
- ProGuard/R8 off for debug builds.

### 7.2 Permissions (AR-02)

| Android version | Permissions |
|---|---|
| API 31+ | `BLUETOOTH_CONNECT` (runtime). Scanning not used (`neverForLocation` not needed). |
| API 26-30 | `BLUETOOTH`, `BLUETOOTH_ADMIN` (install-time, `maxSdkVersion=30`) |

The app lists only already-bonded devices (`bondedDevices`), pre-selecting a device whose name equals `ESP32-Relay`. If no bonded device exists, the Connect screen shows the instruction "Pair ESP32-Relay in Android Bluetooth settings first" and a button opening Bluetooth settings.

### 7.3 Architecture (lightweight MVVM)

| Component | Responsibility |
|---|---|
| `BtTransport` | RFCOMM socket connect/close, IO coroutine reading bytes, line framing per §6.2, writing lines. Cancels discovery before connect; connect timeout 10 s. |
| `ProtocolClient` | One outstanding command at a time (Mutex), response parsing (single/multi-line, `END LIST`), response timeout, event dispatch via `SharedFlow`, error mapping to typed results. |
| `AuthManager` | PBKDF2/HMAC computation (`javax.crypto`), challenge flow, session timer, reauth helper. |
| `CredentialStore` | Optional "remember" storage (§7.8). |
| `CardRepository` | Holds the last fetched list with a timestamp; always refreshed from the controller after mutations. |
| ViewModels (`ConnectVM`, `LoginVM`, `CardsVM`) | Expose `StateFlow` UI state; no UI references. |

### 7.4 Screens and behavior

1. **Connect:** bonded device list, Connect button, Bluetooth-off prompt, permission prompt, progress, error text. On connect success send `HELLO`; verify protocol version 1, otherwise show "Incompatible firmware".
2. **Login:** username, password, optional "Remember credentials" switch (default OFF). Shows lockout countdown when `LOCKED`. Default credentials are not pre-filled.
3. **Change credentials (forced when `mustchange=1`, AR-04):** new username (3-16), new password (>= 8, not `admin`), confirmation. Uses `REAUTH` then `SETCRED`. Card management is unreachable until completed.
4. **Cards:** status bar (state, NFC OK/FAULT, armed seconds remaining if any, "Last updated hh:mm:ss"), `RecyclerView` of cards (UID, label or "(no label)", MASTER badge, created date or "unknown"), Add FAB, pull-to-refresh, overflow Logout. List shows a "stale" banner if the connection dropped.
5. **Card actions (bottom sheet):** Rename, Set/Unset master, Remove.
6. **Enrollment dialog:** instruction "Tap the new card on the reader", countdown from 30 s, Cancel button. Closes on `EVT ENROLLED` or `EVT ENROLL_ERR`.
7. **Master removal dialog:** username + password fields, Confirm. Runs `CHALLENGE`, `REAUTH`, `REMOVE`.

### 7.5 Flow rules

- **Refresh:** after connect/auth, after every successful mutation, and on pull-to-refresh: `STATUS` then `LIST` (AR-07). The UI never shows locally predicted success; it updates only after `OK` or the matching event (AR-18).
- **Add card (AR-08 to AR-11):** `ENROLL <now epoch seconds>` -> show dialog -> on `EVT ENROLLED <uid>` close dialog, refresh list, highlight the new card, prompt optional label and master toggle (both skippable). On `ENROLL_ERR DUPLICATE` show "This card is already registered". On `TIMEOUT`/`CANCELLED` close with the appropriate message. If the app's own 35 s guard expires without an event, send `CANCEL` and refresh.
- **Remove (AR-12, AR-13):** confirm dialog. For a master card, ask for credentials and run the reauth flow; wrong credentials -> "Incorrect username or password" (card kept).
- **Master rules (AR-14 to AR-16):** the app disables "Set master" when two masters exist and disables "Remove"/"Unset master" on the only master with an explanatory message. The controller remains authoritative; `MASTER_LIMIT` and `LAST_MASTER` errors are shown with clear text even if the UI checks were bypassed.
- **Disconnect (AR-17, AR-20):** socket error or end-of-stream moves the app to Disconnected, clears the session, cancels the enrollment dialog, and marks list data as stale. App moved to background for more than 60 s: logout and close the socket. Idle 5 minutes in the app: logout.

### 7.6 Error message mapping (AR-17)

| Result | User message |
|---|---|
| Bluetooth off/permission denied | Explains required action with a settings shortcut |
| Connect failure/timeout | "Cannot connect. Make sure the ignition is ON and the device is paired." |
| Response timeout | "No response from the controller." |
| `BAD_CREDENTIALS` | "Incorrect username or password." |
| `LOCKED n` | "Too many attempts. Try again in n seconds." |
| `MUST_CHANGE` | Redirect to the change-credentials screen |
| `DEFAULT_CREDENTIAL` | "Choose a password other than the default." |
| `REAUTH_REQUIRED` | Re-open the re-entry dialog |
| `DUPLICATE` | "This card is already registered." |
| `FULL` | "Card list is full (20)." |
| `MASTER_LIMIT` | "At most 2 master cards are allowed." |
| `LAST_MASTER` | "This is the only master card. Add another master first." |
| `NOT_FOUND` | "Card no longer exists." Refresh list. |
| `NFC_FAULT` | "The NFC reader is not responding." |
| `STORAGE` | "The controller could not save the change." |
| `MALFORMED`, `TOO_LONG`, `UNKNOWN_CMD`, `BAD_ARG`, `INTERNAL`, unparseable | "Unexpected response from the controller." Technical detail only in a debug log without secrets. |

### 7.7 Secure storage (AR-05, SEC-10)

- "Remember credentials" default OFF. When ON, store username plus the password encrypted with an AES-256-GCM key generated in Android Keystore (non-exportable, no user-authentication requirement) in app-private SharedPreferences. Turning the switch OFF, logging out explicitly, or changing the credential deletes it.
- Passwords, verifiers, nonces, and proofs shall never be logged, put in intents, saved in crash reports, or shown in UI error text.
- Android app backup disabled for the app (`allowBackup=false`) so stored data is not copied off the phone.
- `FLAG_SECURE` is set on login and credential screens.

### 7.8 Time and locale

`createdAt` is shown in the phone's local time zone. UIDs are shown as uppercase hex with colons every byte for display only; the protocol form has no colons.

## 8. Security specification (SEC-01 to SEC-13)

| ID | Specification |
|---|---|
| SEC-01 | Authorization matrix in §5.11; every list/mutation command requires AUTHED. |
| SEC-02 | `mustChange` flag enforced by firmware (§5.11, `MUST_CHANGE`) and `DEFAULT_CREDENTIAL` check (§5.10). |
| SEC-03 | PBKDF2-HMAC-SHA256, 10000 iterations, 16-byte random salt, §5.9/§5.10. |
| SEC-04 | SSP-encrypted link (§6.1) plus challenge-response with single-use nonce (§6.4). |
| SEC-05 | Lockout per §5.11. |
| SEC-06 | Session idle timeout 300 s, logout/disconnect clearing (§5.11, §7.5). |
| SEC-07 | `REAUTH` required by the firmware for master removal, single-use, 60 s TTL. |
| SEC-08 | Enrollment only by `ENROLL`, 30 s, cancelled on disconnect (§5.8). |
| SEC-09 | Validation order in §5.12; line limits §6.2; strict grammar §6.3. |
| SEC-10 | No secrets in logs (§5.14, §7.7). |
| SEC-11 | App "About/Security" screen states: "NFC UID cards can be cloned. This is a secondary deterrent and does not guarantee theft protection." Also in `/docs/`. |
| SEC-12 | Enclosure concealed; wiring route documented; bypass limits stated in docs. |
| SEC-13 | Fail-closed table §5.13; relay invariant §5.8. |

Residual risks accepted in v1:

1. UID cloning (D3).
2. "Just Works" pairing allows an attacker within range to bond; mitigated by application authentication, lockout, and the short exposure time (ignition ON only). Optional future mitigation: allow new bonds only for the first 2 minutes after boot or while no phone has ever bonded (O1).
3. Flash dump reveals the verifier (no flash encryption).
4. Physical wire bypass is not prevented. Kick starting is eliminated by design (kick-starter lever removed, §4.4.8); push-starting/towing is not prevented.
5. Lockout counters reset on reboot (requires physical power cycle).

## 9. Safety specification (SAF-01 to SAF-07)

| ID | Specification |
|---|---|
| SAF-01 | §4.4 items 1-3 and 6: relay on the starter-button circuit only. |
| SAF-02 | Running engine independent of the controller: §4.4.6, verified by T-21/T-22. |
| SAF-03 | De-energized relay = inhibited starter; no firmware or hardware path energizes the relay except ARMED (§5.5, §5.8). |
| SAF-04 | Reset/brownout/watchdog always -> relay OFF (§5.4, §5.8). The rider re-taps a valid card. Hold-up capacitance per §4.2. |
| SAF-05 | Bench and installation verification of relay contacts (§4.9, §4.4.5). The relay-stuck-closed condition cannot be detected in v1 (no sense input); it is controlled by contact selection (NO), a relay rated >= 3x load, and periodic checking (annual: confirm an unauthorized tap does not allow starting). |
| SAF-06 | Pre-ride test list: (1) unauthorized card -> 3 beeps and the starter button does nothing; (2) valid card -> 1 beep, button starts within 10 s; (3) after 10 s the button does nothing; (4) with the engine running, key ON, wait > 10 s and let the controller reset: engine continues. |
| SAF-07 | Docs and app "About" describe the product as a DIY secondary starter inhibitor, not a certified safety system. |

Additional rule: no firmware change shall add any output other than the relay-in-starter-circuit, buzzer, and diagnostics without a new safety review.

## 10. Non-functional verification specification (NFR-13 to NFR-27)

| ID | Target | Measurement method |
|---|---|---|
| NFR-13 | Ready <= 3 s after stable power | Timestamp from supply stable to "ready" serial log line; repeat 10 times. |
| NFR-14 | Decision + first beep start <= 500 ms | Serial log timestamps UID available -> beep start; 20 trials, max <= 500 ms. |
| NFR-15 | Relay OFF <= 100 ms after deadline | Logic analyzer on GPIO23 or relay contact vs. tap time; 10 trials. If no analyzer: serial timestamps (relay-off call time) <= 20 ms after deadline plus relay mechanical time from datasheet. |
| NFR-16 | Concurrency | During ARMED and a 3-beep pattern, send 50 `PING` commands and tap cards; no missed responses, timer accuracy within 100 ms. |
| NFR-17 | Response <= 2 s | App/terminal timestamps over 100 commands; 99th percentile <= 2 s. |
| NFR-18 | Current targets at 12 V input | Key-ON idle <= 200 mA; Bluetooth connected + relay ON <= 300 mA; peak <= 450 mA; key-OFF = 0 mA. Record results in `/docs/`. The fuse (1 A) shall hold with margin >= 2x the measured peak. |
| NFR-19 | Storage integrity | 200 power-cut-during-write trials (cut power during `RENAME` loop); every boot ends with either the old or new valid record set, or an explicit STORAGE_FAULT; never an empty DB reported as provisioned. |
| NFR-20/21/22 | Platform | Record Android version/SDK, Arduino IDE/core versions in `/docs/`. |
| NFR-23 to NFR-27 | Layout/ignore | Fresh clone builds both projects, ignored outputs absent from the repository, secret scan clean. |

## 11. Test specification

Instrumentation: bench supply 12 V (current display), multimeter, logic analyzer or oscilloscope (preferred), serial monitor, a lamp or LED load across relay contacts, Android phone. "Valid card" = enrolled card; "unknown card" = never enrolled.

| Test | Procedure | Pass criterion |
|---|---|---|
| T-01 | 20 power cycles and 10 resets with relay contacts and buzzer monitored | Relay never closes; no beep; no contact glitch > 1 ms |
| T-02 | Tap valid, then unknown card (hold each on the reader for 3 s) | One decision per presentation; 1 beep + relay ON; 3 beeps + no relay change |
| T-03 | Arm; time relay OFF; during window send `PING` and re-tap | Relay OFF at 10 s (+0/+100 ms); responses continue |
| T-04 | Enroll 3 cards, cut power, restore; also power-cut stress per NFR-19 | Cards, flags, credentials intact; no corruption |
| T-05 | Tap without enrollment; empty DB; first enrollment; try 3rd master and removing/demoting only master | No writes from taps; empty DB taps = 3 beeps; first card master; errors `MASTER_LIMIT`/`LAST_MASTER`; data unchanged |
| T-06 | Disconnect PN532 SDA while running; reconnect | ERROR(NFC_FAULT) within ~15 s (3 failures x 5 s health period or earlier poll failures); relay OFF; `STATUS nfc=FAULT`; auto recovery; `ENROLL` -> `NFC_FAULT` |
| T-07 | Disconnect phone during enrollment and during ARMED | Enrollment discarded, no record; ARMED expires at the original deadline; session ended |
| T-08 | USB serial: run buzzer commands; try `on` with production build; try card admin by serial | Patterns work, non-blocking; `on` ignored in production; no card admin over serial; `BENCH_COMMANDS=1` build allows `on`/`off` |
| T-09 | `STATUS` in each state | Fields per §5.15 correct |
| T-10 | Pair in Android settings, open app, connect | Connect, `HELLO` returns protocol 1 |
| T-11 | Login `admin/admin`; try `LIST`; change credentials; retry old credential | `MUST_CHANGE` until `SETCRED`; old credential fails; new succeeds |
| T-12 | Inspect NVS dump, USB logs, app logs, app files | No plaintext password; no secrets logged; remember-credential value ciphertext only |
| T-13 | Add/remove cards then compare app list with controller; disconnect mid-session | List matches controller; stale banner on disconnect |
| T-14 | Enroll success; cancel; 30 s timeout; app-kill during enroll | Correct events; no record unless `ENROLLED`; no leftover enrollment after reconnect |
| T-15 | Add new card; add the same card again | 1 beep and list entry; duplicate = 3 beeps + error text; list unchanged |
| T-16 | Remove non-master; remove master (wrong then right credentials); only-master removal; 3rd master | Per AR-12 to AR-16; master removal needs fresh credentials; reauth is single-use |
| T-17 | Send: unknown, lowercase `on`, empty-arg, 300-byte line, binary byte, partial line left 6 s | Each yields correct `ERR`; no state change; firmware remains responsive |
| T-18 | Verify framing with CRLF and LF; command coverage; `OK` only after commit (power cut right after `OK`) | Records match all `OK` responses after reboot |
| T-19 | Wrong passwords x5 and x10; replay captured `AUTH` proof; reuse a consumed challenge; idle 5 min; try connect without bond | Lockout 30 s then 60 s; replay fails (`NO_CHALLENGE`/`BAD_CREDENTIALS`); session expires with `EVT SESSION_END IDLE`; unbonded link refused or encrypted per O1 |
| T-20 | Every command before auth; invalid argument sweep; view About screen | `UNAUTH` for all but allowed commands; strict `BAD_ARG`; disclosure text present |
| T-21 | Bench starter-circuit mock (lamp load): unauth/auth/expiry; verify no connection to run circuits; installation inspection checklist | Matches §4.4; lamp lit only in ARMED |
| T-22 | Reset, brownout (12 V -> 6 V pulses), and 12 V -> 8 V 300 ms dip with run-circuit mock powered separately | Relay OFF after any reset; run circuit unaffected; document whether the dip resets the ESP32 (T-22b) |
| T-23 | Inspect supply chain, measure key-OFF draw, check voltages, temperatures | Matches §4.2-4.3; zero key-OFF draw; regulator <= 80 C |
| T-24 | NFR-13/14/16/17 procedures | Targets met |
| T-25 | NFR-18 procedure | Targets met; results recorded |
| T-26 | Clean build of firmware in Arduino IDE and app in Android Studio; install by USB | Both build; no emulator; versions recorded |
| T-27 | Fresh clone layout test | Per NFR-23 to NFR-27 |
| T-28 | Auth test vectors (§6.10) on firmware and app | Values match exactly |

Release gate: PRD §13.1 plus T-28.

## 12. Implementation order

1. **M0:** create folders, `.gitignore`, move baseline sketches to `hardware/bench/`.
2. **M1:** wire modules; run §4.9; read PN532; confirm pull-ups and strapping safety.
3. **M2:** firmware core (boot, GPIO safety, NFC, FSM, buzzer, storage) with a USB-only debug enrollment shim that exists only when `BENCH_COMMANDS = 1`.
4. **M3:** Bluetooth framing, auth, commands, events; validate with a generic Bluetooth serial terminal and test vectors.
5. **M4:** Android app per §7; iterate on a physical phone.
6. **M5:** execute T-01 to T-28 on the bench.
7. **M6:** installation per §4.8 and SAF-06.

## 13. Traceability matrix

| PRD ID(s) | Spec section |
|---|---|
| FR-01, FR-02, FR-03 | §4.1, §4.5, §5.4, §5.5 |
| FR-04, FR-05, FR-06, FR-16 | §5.5, §5.6, §5.8 (T3-T7) |
| FR-07 | §5.3, §5.7 |
| FR-08, FR-19, FR-20 | §5.4, §5.9, §5.12 |
| FR-09, FR-10, FR-11, FR-12, FR-13 | §5.8 (T8-T15), §5.11, §5.12 |
| FR-14, FR-15, FR-18 | §5.6, §5.8, §5.13, §5.15 |
| FR-17 | §5.1, §5.7, §5.14 |
| AR-01, AR-02 | §7.2, §7.4 (1) |
| AR-03, AR-04, AR-05 | §7.4 (2, 3), §7.7, §6.4 |
| AR-06, AR-07, AR-19, AR-20 | §7.4 (4), §7.5 |
| AR-08 to AR-11, AR-18 | §7.4 (6), §7.5 |
| AR-12 to AR-16 | §7.4 (5, 7), §7.5 |
| AR-17 | §7.5, §7.6 |
| BT-01, BT-07 | §6.1 |
| BT-02, BT-10, BT-11, BT-12 | §6.2, §6.3, §6.7 |
| BT-03, BT-04, BT-16 | §6.3, §6.5, §6.7 |
| BT-05, BT-06, BT-08, BT-09, BT-14 | §5.11, §6.4, §6.5, §5.8 |
| BT-13, BT-15 | §5.9, §5.12, §5.3 |
| SEC-01 to SEC-13 | §8 (and §5.10, §5.11, §6.4) |
| SAF-01 to SAF-07 | §9 (and §4.4) |
| NFR-01 to NFR-05 | §4.2, §4.3 |
| NFR-06, NFR-11 | §4.1, §4.6, D1 |
| NFR-07, NFR-08, NFR-09, NFR-10, NFR-12 | §4.4, §4.8, §4.9 |
| NFR-13 to NFR-19 | §5.3, §5.4, §5.9, §10 |
| NFR-20 to NFR-22 | §3.2, §7.1 |
| NFR-23 to NFR-27 | §3.1 |
| T-01 to T-27 | §11 (T-28 added by this spec) |

## 14. Remaining open items

| # | Item | Interim position |
|---|---|---|
| O1 | Confirm SSP encryption works with the chosen ESP32 core and the target phone; decide on an optional pairing window | Required before M3 completion; no insecure fallback |
| O2 | Expansion board DC input rating and regulator type | Verify §4.2.1 before powering at 9 V |
| O3 | Honda Beat model/year starter-circuit wire identification | Must be done on the bike, §4.4.3 |
| O4 | Buzzer module supply rail used in the baseline test | Reuse the same rail, §4.5 |
| O5 | Exact ESP32 core version used by the baseline sketches | Pin 2.0.17 if unknown |
| O6 | Final Android application id and minimum phone model | Placeholder `com.bikenfc.app`; minSdk 26 |
| O7 | Final current limits | Targets in §10 until measurements are available |

## Inputs checklist for implementation

- [ ] Baseline sketches copied into `hardware/bench/` (buzzer helper tone frequency recorded).
- [ ] PN532 switch setting photographed and pull-ups confirmed.
- [ ] Expansion board DC input rating confirmed (O2).
- [ ] ESP32 core version recorded (O5).
- [ ] SSP encryption verified (O1).
- [ ] Android phone model and Android version recorded.
- [ ] Honda Beat wiring diagram obtained for the starter circuit (O3).
