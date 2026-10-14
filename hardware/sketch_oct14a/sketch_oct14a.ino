/*
  Honda Beat NFC starter immobilizer - primary flow (playground)

  How it works:
    - Key ON  -> relay is OFF (starter button blocked).
    - Registered card   -> 1 beep, relay ON for 10 seconds, then OFF again.
    - Unregistered card -> 3 beeps, relay stays OFF.
    - Registered cards are saved in flash memory (kept after power loss), max 20.

  Wiring:
    Relay  -> GPIO 23 (HIGH = relay ON)
    Buzzer -> GPIO 19 (LOW-level trigger: constant HIGH = silent, constant LOW = beep)
    PN532  -> I2C, SDA = GPIO 21, SCL = GPIO 22

  USB serial commands (115200 baud), used until the Bluetooth app exists:
    enroll  -> register a new card (tap it within 30 seconds)
    list    -> show all registered cards
    clear   -> delete all registered cards

  Bluetooth commands (newline):
    PING, STATUS, LIST, ENROLL, CANCEL
*/

#include <Wire.h>
#include <Adafruit_PN532.h>
#include <Preferences.h>
#include <BluetoothSerial.h>

// ---------- Pins ----------
const int RELAY_PIN  = 23;
const int BUZZER_PIN = 19;
#define PN532_SDA 21
#define PN532_SCL 22

// ---------- Settings ----------
const unsigned long RELAY_ON_DURATION_MS    = 10000;  // how long the relay stays ON after a valid card
const unsigned long ENROLL_TIMEOUT_MS       = 30000;  // how long we wait for a new card in enroll mode
const unsigned long SAME_CARD_IGNORE_MS     = 800;    // a card held on the reader counts as one tap
const unsigned long NFC_RETRY_INTERVAL_MS   = 5000;   // how often we retry if the PN532 was not found
const unsigned long ENROLL_PATTERN_GAP_MS   = 300;
const int           MAX_CARDS               = 20;

const int PWM_RESOLUTION_BITS = 8;
const int PWM_MAX_VALUE       = 255;      // full duty = constant HIGH = buzzer silent

// ---------- Card storage ----------
struct Card {
  uint8_t uidLength;   // 4 or 7 bytes
  uint8_t uidBytes[7];
};

enum RegisterCardResult {
  REGISTER_OK,
  REGISTER_DUPLICATE,
  REGISTER_FULL
};

Card registeredCards[MAX_CARDS];
int  registeredCardCount = 0;

// ---------- Objects ----------
Adafruit_PN532 nfc(-1, -1, &Wire);   // no IRQ / RESET pins wired
Preferences flashStorage;
BluetoothSerial bluetoothSerial;

// ---------- NFC state ----------
bool nfcIsReady = false;
unsigned long nextNfcRetryTime = 0;

uint8_t previousCardUid[7];
uint8_t previousCardUidLength = 0;
unsigned long previousCardSeenTime = 0;

// ---------- Relay state ----------
bool relayIsOnTimerRunning = false;
unsigned long relayOffTime = 0;       // when the relay must turn OFF

// ---------- Enroll state ----------
bool isEnrolling = false;
unsigned long enrollEndTime = 0;      // when enroll mode gives up
unsigned long nextEnrollBeepTime = 0;

// ---------- Bluetooth state ----------
String bluetoothInputLine = "";
const char *BLUETOOTH_DEVICE_NAME = "honda-beat-secure-BT";


// ====================================================
// Relay
// ====================================================

// Turn the relay ON (starter button allowed)
void relayOn() {
  digitalWrite(RELAY_PIN, HIGH);
}

// Turn the relay OFF (starter button blocked)
void relayOff() {
  digitalWrite(RELAY_PIN, LOW);
}


// ====================================================
// Buzzer
// ====================================================

// Silence the buzzer (constant HIGH)
void buzzerOff() {
  ledcWrite(BUZZER_PIN, PWM_MAX_VALUE);
}

// Sound the buzzer (constant LOW = loudest)
void buzzerPlain() {
  ledcWrite(BUZZER_PIN, 0);
}

// Play one plain LOW-driven beep, then leave the buzzer silent for offMs.
void beepMs(int onMs, int offMs = 100) {
  buzzerPlain();
  delay(onMs);
  buzzerOff();
  delay(offMs);
}

// 1 beep (success)
void beepOnce() {
  beepMs(150, 0);
}

// 3 beeps (error / unknown card)
void beepThreeTimes() {
  beepMs(150, 120);
  beepMs(150, 120);
  beepMs(150, 0);
}

// waiting beeps
void beepWaiting() {
  beepMs(500, 500);
  beepMs(500, 500);
  beepMs(500, 0);
}

// Repeat the three-beep enrollment pattern with a 300 ms pause between patterns.
void updateEnrollBeep() {
  if (!isEnrolling) {
    return;
  }

  unsigned long now = millis();
  if ((long)(now - nextEnrollBeepTime) < 0) {
    return;
  }

  beepWaiting();
  nextEnrollBeepTime = millis() + ENROLL_PATTERN_GAP_MS;
}


// ====================================================
// Card storage (flash memory)
// ====================================================

// Save the card list into flash so it survives power loss
void saveCardsToFlash() {
  flashStorage.putUChar("count", registeredCardCount);
  flashStorage.putBytes("cards", registeredCards, sizeof(registeredCards));
}

// Load the card list from flash (empty list if nothing valid is saved)
void loadCardsFromFlash() {
  memset(registeredCards, 0, sizeof(registeredCards));
  registeredCardCount = flashStorage.getUChar("count", 0);

  bool dataLooksValid = (registeredCardCount <= MAX_CARDS) &&
                        (flashStorage.getBytesLength("cards") == sizeof(registeredCards));

  if (dataLooksValid) {
    flashStorage.getBytes("cards", registeredCards, sizeof(registeredCards));
  } else {
    registeredCardCount = 0;
  }
}

// Return the position of the card in the list, or -1 if it is not registered
int findCardIndex(const uint8_t *uid, uint8_t uidLength) {
  for (int i = 0; i < registeredCardCount; i++) {
    bool sameLength = (registeredCards[i].uidLength == uidLength);
    if (sameLength && memcmp(registeredCards[i].uidBytes, uid, uidLength) == 0) {
      return i;
    }
  }
  return -1;
}

// Print a card UID as hex, e.g. "6B C4 AA 55"
void printUid(const uint8_t *uid, uint8_t uidLength) {
  for (uint8_t i = 0; i < uidLength; i++) {
    if (uid[i] < 0x10) {
      Serial.print("0");
    }
    Serial.print(uid[i], HEX);
    Serial.print(" ");
  }
}

// Print a card UID as compact uppercase hex, e.g. "6BC4AA55"
void printUidCompactHex(Stream &output, const uint8_t *uid, uint8_t uidLength) {
  for (uint8_t i = 0; i < uidLength; i++) {
    if (uid[i] < 0x10) {
      output.print("0");
    }
    output.print(uid[i], HEX);
  }
}

// Start enroll mode. The next tapped card will be saved.
void startEnrollMode() {
  relayOff();
  relayIsOnTimerRunning = false;
  isEnrolling = true;
  enrollEndTime = millis() + ENROLL_TIMEOUT_MS;
  nextEnrollBeepTime = millis();
}

// Stop enroll mode without saving a card.
void cancelEnrollMode() {
  isEnrolling = false;
}


// ====================================================
// NFC
// ====================================================

// Start the PN532. Returns true if it answered.
bool startNfcReader() {
  nfc.begin();

  uint32_t firmwareVersion = nfc.getFirmwareVersion();
  if (!firmwareVersion) {
    return false;
  }

  nfc.SAMConfig();
  return true;
}

// Add a new card to the list (used in enroll mode)
RegisterCardResult registerNewCard(const uint8_t *uid, uint8_t uidLength) {
  if (findCardIndex(uid, uidLength) >= 0) {
    Serial.println("-> already registered");
    beepThreeTimes();
    return REGISTER_DUPLICATE;
  }

  if (registeredCardCount >= MAX_CARDS) {
    Serial.println("-> card list is full");
    beepThreeTimes();
    return REGISTER_FULL;
  }

  memset(&registeredCards[registeredCardCount], 0, sizeof(Card));
  registeredCards[registeredCardCount].uidLength = uidLength;
  memcpy(registeredCards[registeredCardCount].uidBytes, uid, uidLength);
  registeredCardCount = registeredCardCount + 1;

  saveCardsToFlash();
  Serial.println("-> registered");
  beepOnce();
  beepOnce();
  return REGISTER_OK;
}

// Decide what to do when a card is tapped
void handleCardTap(const uint8_t *uid, uint8_t uidLength) {
  Serial.print("Card UID: ");
  printUid(uid, uidLength);

  // Enroll mode: the tapped card is added to the list
  if (isEnrolling) {
    isEnrolling = false;
    RegisterCardResult result = registerNewCard(uid, uidLength);
    if (result == REGISTER_OK) {
      bluetoothSerial.print("EVT ENROLL OK ");
      printUidCompactHex(bluetoothSerial, uid, uidLength);
      bluetoothSerial.println();
    } else if (result == REGISTER_DUPLICATE) {
      bluetoothSerial.println("EVT ENROLL DUPLICATE");
    } else if (result == REGISTER_FULL) {
      bluetoothSerial.println("EVT ENROLL FULL");
    }
    return;
  }

  // Normal mode: registered card turns the relay ON
  if (findCardIndex(uid, uidLength) >= 0) {
    relayOn();
    relayIsOnTimerRunning = true;
    relayOffTime = millis() + RELAY_ON_DURATION_MS;
    beepOnce();
    Serial.println("-> valid card: relay ON for 10 seconds");
  } else {
    beepThreeTimes();
    Serial.println("-> unknown card: relay stays OFF");
  }
}

// Look for a card on the reader. Call it on every loop().
void checkNfcReader() {
  unsigned long now = millis();

  // If the PN532 was not found, try again every few seconds
  if (!nfcIsReady) {
    if ((long)(now - nextNfcRetryTime) >= 0) {
      nextNfcRetryTime = now + NFC_RETRY_INTERVAL_MS;
      nfcIsReady = startNfcReader();
      if (nfcIsReady) {
        Serial.println("PN532 ready");
      } else {
        Serial.println("PN532 NOT found. Check I2C mode, SDA/SCL, VCC, GND.");
      }
    }
    return;
  }

  // Wait up to 100 ms for a card
  uint8_t uid[7];
  uint8_t uidLength = 0;
  bool cardFound = nfc.readPassiveTargetID(PN532_MIFARE_ISO14443A, uid, &uidLength, 100);
  if (!cardFound) {
    return;
  }

  // Same card still on the reader? Then it is not a new tap.
  bool sameCardAsBefore = (uidLength == previousCardUidLength) &&
                          (memcmp(uid, previousCardUid, uidLength) == 0);
  bool isNewTap = !sameCardAsBefore || (now - previousCardSeenTime) >= SAME_CARD_IGNORE_MS;

  memcpy(previousCardUid, uid, uidLength);
  previousCardUidLength = uidLength;
  previousCardSeenTime = now;

  if (isNewTap) {
    handleCardTap(uid, uidLength);
  }
}


// ====================================================
// Timers
// ====================================================

// Turn the relay OFF after 10 seconds, and stop enroll mode after 30 seconds
void checkTimers() {
  unsigned long now = millis();

  if (relayIsOnTimerRunning && (long)(now - relayOffTime) >= 0) {
    relayOff();
    relayIsOnTimerRunning = false;
    Serial.println("Relay OFF (10 seconds passed)");
  }

  if (isEnrolling && (long)(now - enrollEndTime) >= 0) {
    cancelEnrollMode();
    Serial.println("Enroll timeout");
    bluetoothSerial.println("EVT ENROLL TIMEOUT");
  }
}

// ====================================================
// Bluetooth commands (read-only)
// ====================================================

// Send current status over Bluetooth
void sendBluetoothStatus() {
  unsigned long now = millis();
  unsigned long remainingArmedTimeMs = 0;

  if (relayIsOnTimerRunning && (long)(relayOffTime - now) > 0) {
    remainingArmedTimeMs = relayOffTime - now;
  }

  bluetoothSerial.print("OK STATUS ");
  bluetoothSerial.print("RELAY=");
  bluetoothSerial.print(relayIsOnTimerRunning ? "ON" : "OFF");
  bluetoothSerial.print(" NFC=");
  bluetoothSerial.print(nfcIsReady ? "READY" : "NOT_READY");
  bluetoothSerial.print(" ENROLL=");
  bluetoothSerial.print(isEnrolling ? "ON" : "OFF");
  bluetoothSerial.print(" CARDS=");
  bluetoothSerial.print(registeredCardCount);
  bluetoothSerial.print(" ARMED_MS=");
  bluetoothSerial.println(remainingArmedTimeMs);
}

// Send card list over Bluetooth
void sendBluetoothCardList() {
  bluetoothSerial.print("OK LIST ");
  bluetoothSerial.println(registeredCardCount);

  for (int i = 0; i < registeredCardCount; i++) {
    bluetoothSerial.print("CARD ");
    printUidCompactHex(bluetoothSerial, registeredCards[i].uidBytes, registeredCards[i].uidLength);
    bluetoothSerial.println();
  }

  bluetoothSerial.println("END LIST");
}

// Handle one Bluetooth line command: PING, STATUS, LIST, ENROLL, CANCEL
void handleBluetoothCommand(String commandLine) {
  commandLine.trim();
  if (commandLine.length() == 0) {
    return;
  }

  String upperCommand = commandLine;
  upperCommand.toUpperCase();

  if (upperCommand == "PING") {
    bluetoothSerial.println("OK PING");
  } else if (upperCommand == "STATUS") {
    sendBluetoothStatus();
  } else if (upperCommand == "LIST") {
    sendBluetoothCardList();
  } else if (upperCommand == "ENROLL") {
    if (!nfcIsReady) {
      bluetoothSerial.println("ERR NFC_NOT_READY");
      return;
    }
    if (isEnrolling) {
      bluetoothSerial.println("ERR ENROLL_ALREADY_ACTIVE");
      return;
    }
    startEnrollMode();
    bluetoothSerial.println("OK ENROLL 30");
  } else if (upperCommand == "CANCEL") {
    if (!isEnrolling) {
      bluetoothSerial.println("ERR NOT_ENROLLING");
      return;
    }
    cancelEnrollMode();
    bluetoothSerial.println("OK CANCEL");
  } else {
    bluetoothSerial.println("ERR UNKNOWN_CMD");
  }
}

// Read Bluetooth lines and process commands
void checkBluetooth() {
  while (bluetoothSerial.available()) {
    char incomingChar = (char)bluetoothSerial.read();

    if (incomingChar == '\r') {
      continue;
    }

    if (incomingChar == '\n') {
      handleBluetoothCommand(bluetoothInputLine);
      bluetoothInputLine = "";
      continue;
    }

    if (bluetoothInputLine.length() < 128) {
      bluetoothInputLine += incomingChar;
    }
  }
}


// ====================================================
// USB serial commands
// ====================================================

// Run one typed command: enroll, list or clear
void handleSerialCommand(String command) {
  command.trim();
  command.toLowerCase();

  if (command == "enroll") {
    if (!nfcIsReady) {
      Serial.println("NFC reader not ready");
      return;
    }
    startEnrollMode();
    Serial.println("Tap the new card within 30 seconds...");

  } else if (command == "list") {
    Serial.print("Cards: ");
    Serial.println(registeredCardCount);
    for (int i = 0; i < registeredCardCount; i++) {
      Serial.print(i + 1);
      Serial.print(": ");
      printUid(registeredCards[i].uidBytes, registeredCards[i].uidLength);
      Serial.println();
    }

  } else if (command == "clear") {
    registeredCardCount = 0;
    memset(registeredCards, 0, sizeof(registeredCards));
    saveCardsToFlash();
    beepOnce();
    Serial.println("All cards cleared");

  } else if (command.length() > 0) {
    Serial.println("Commands: enroll, list, clear");
  }
}

// Read a typed line from the USB serial monitor, if there is one
void checkSerial() {
  if (Serial.available()) {
    String command = Serial.readStringUntil('\n');
    handleSerialCommand(command);
  }
}


// ====================================================
// Setup and loop
// ====================================================

// Runs once at power-up
void setup() {
  // Earliest possible safe state: buzzer silent, relay OFF
  pinMode(BUZZER_PIN, OUTPUT);
  digitalWrite(BUZZER_PIN, HIGH);

  pinMode(RELAY_PIN, OUTPUT);
  relayOff();

  Serial.begin(115200);

  ledcAttach(BUZZER_PIN, 2000, PWM_RESOLUTION_BITS);
  buzzerOff();

  flashStorage.begin("bike", false);
  loadCardsFromFlash();

  Wire.begin(PN532_SDA, PN532_SCL);
  Wire.setClock(100000);   // stable I2C speed

  bluetoothSerial.begin(BLUETOOTH_DEVICE_NAME);

  nfcIsReady = startNfcReader();
  nextNfcRetryTime = millis() + NFC_RETRY_INTERVAL_MS;

  Serial.println("Ready.");
  if (nfcIsReady) {
    Serial.println("PN532 ready");
  } else {
    Serial.println("PN532 NOT found. Check I2C mode, SDA/SCL, VCC, GND.");
  }
  Serial.print("Cards stored: ");
  Serial.println(registeredCardCount);
  if (registeredCardCount == 0) {
    Serial.println("No cards yet: type 'enroll' and tap a card.");
  }
  Serial.println("Commands: enroll, list, clear");
  Serial.print("Bluetooth SPP ready: ");
  Serial.println(BLUETOOTH_DEVICE_NAME);
}

// Runs again and again after setup()
void loop() {
  checkNfcReader();
  checkTimers();
  checkBluetooth();
  checkSerial();
  updateEnrollBeep();
}
