/*
  Honda Beat NFC starter immobilizer - primary flow (playground)

  How it works:
    - Key ON  -> relay is OFF (starter button blocked).
    - Registered card   -> 1 beep, relay ON for 10 seconds, then OFF again.
    - Unregistered card -> 3 beeps, relay stays OFF.
    - Registered cards are saved in flash memory (kept after power loss), max 20.
    - Odometer -> saved to flash, can be updated and read via Bluetooth app.

  Wiring:
    Relay  -> GPIO 23 (HIGH = relay ON)
    Buzzer -> GPIO 19 (LOW-level trigger: constant HIGH = silent, constant LOW = beep)
    PN532  -> I2C, SDA = GPIO 21, SCL = GPIO 22

  USB serial command:
    list    -> show registered cards (card changes require Bluetooth login)

  Bluetooth commands (newline):
    PING, HELLO, CHALLENGE, AUTH, REAUTH, SETCRED, STATUS, LIST,
    RELAYON, ENROLL, CANCEL, REMOVE, SETMASTER, OTA_UPDATE, LOGOUT,
    SETODO <value>, GETODO, SETOIL <value>, GETOIL
*/

#include <Wire.h>
#include <Adafruit_PN532.h>
#include <Preferences.h>
#include <BluetoothSerial.h>
#include <WiFi.h>
#include <WebServer.h>
#include <DNSServer.h>
#include <Update.h>
#include <mbedtls/md.h>
#include <mbedtls/pkcs5.h>
#include <esp_system.h>
#include "config.h"

// ---------- Pins ----------
const int RELAY_PIN  = 23;
const int BUZZER_PIN = 19;
#define PN532_SDA 21
#define PN532_SCL 22

// ---------- Settings ----------
const unsigned long RELAY_ON_DURATION_MS    = 10000;  // how long the relay stays ON after a valid card
const unsigned long ENROLL_TIMEOUT_MS       = 15000;  // how long we wait for a new card in enroll mode
const unsigned long SAME_CARD_IGNORE_MS     = 800;    // a card held on the reader counts as one tap
const unsigned long NFC_RETRY_INTERVAL_MS   = 5000;   // how often we retry if the PN532 was not found
const unsigned long ENROLL_PATTERN_GAP_MS   = 500;
const unsigned long BLUETOOTH_SESSION_TIMEOUT_MS = 300000;
const unsigned long BLUETOOTH_CHALLENGE_TIMEOUT_MS = 30000;
const unsigned long BLUETOOTH_REAUTH_TIMEOUT_MS = 60000;
const unsigned long LOGIN_LOCKOUT_MS = 30000;
const unsigned long LOGIN_LOCKOUT_MAX_MS = 300000;
const unsigned int PASSWORD_HASH_ITERATIONS = 10000;
const int           MAX_CARDS               = 20;
const int           MAX_MASTER_CARDS        = 2;
const char *FIRMWARE_VERSION = "1.0.3"; // Incremented version for oil and timestamp updates

// ---------- Card storage ----------
struct Card {
  uint8_t uidLength;   // 4 or 7 bytes
  uint8_t uidBytes[7];
  uint8_t isMaster;
};

struct CredentialData {
  uint8_t version;
  char username[17];
  uint8_t salt[16];
  uint8_t passwordHash[32];
  uint8_t mustChangePassword;
};

// ---------- Binary Struct Definitions ----------
struct __attribute__((__packed__)) OdometerData {
  uint32_t odoKm;        // 4 bytes
  uint32_t timestampSec; // 4 bytes
};

struct __attribute__((__packed__)) OilRecord {
  uint32_t odometerKm;    // 4 bytes
  uint32_t timestampSec;  // 4 bytes
  char notes[16];         // 16 bytes (up to 15 chars + '\0')
};

enum RegisterCardResult {
  REGISTER_OK,
  REGISTER_DUPLICATE,
  REGISTER_FULL
};

enum BluetoothLoginState {
  BLUETOOTH_NOT_AUTHENTICATED,
  BLUETOOTH_MUST_CHANGE_PASSWORD,
  BLUETOOTH_AUTHENTICATED
};

Card registeredCards[MAX_CARDS];
int  registeredCardCount = 0;

// ---------- State Variables ----------
uint32_t currentOdometer = 0;
uint32_t lastOdometerTimestamp = 0;
OilRecord lastOilRecord = {0, 0, ""};

// ---------- Objects ----------
Adafruit_PN532 nfc(-1, -1, &Wire);   // no IRQ / RESET pins wired
Preferences flashStorage;
BluetoothSerial bluetoothSerial;
WebServer otaWebServer(80);
DNSServer otaDnsServer;

bool otaModeActive = false;
bool otaRestartRequested = false;
bool otaUploadStarted = false;
bool otaUploadSucceeded = false;
bool otaUploadFailed = false;
unsigned long otaModeStartedAt = 0;
String otaUploadError = "";

const unsigned long OTA_MODE_TIMEOUT_MS = 600000;
const char *OTA_AP_SSID = "beat-secure-ota";
const char OTA_PAGE[] PROGMEM =
  "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
  "<title>ESP32 Firmware Update</title></head><body><h1>Firmware Update</h1>"
  "<form method='POST' action='/update' enctype='multipart/form-data'>"
  "<input type='file' name='firmware' accept='.bin' required>"
  "<button type='submit'>Install firmware</button></form></body></html>";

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
bool discardBluetoothLine = false;
const char *BLUETOOTH_DEVICE_NAME = ENV_BT_NAME;
const char *DEFAULT_USERNAME = "admin";
const char *DEFAULT_PASSWORD = "admin";
const size_t PASSWORD_SALT_LENGTH = 16;
const size_t PASSWORD_HASH_LENGTH = 32;
const size_t AUTH_NONCE_LENGTH = 16;

char adminUsername[17] = "admin";
uint8_t passwordSalt[PASSWORD_SALT_LENGTH];
uint8_t passwordHash[PASSWORD_HASH_LENGTH];
bool mustChangeDefaultPassword = true;
bool credentialsAreReady = false;

BluetoothLoginState bluetoothLoginState = BLUETOOTH_NOT_AUTHENTICATED;
bool bluetoothHasChallenge = false;
uint8_t bluetoothChallengeNonce[AUTH_NONCE_LENGTH];
unsigned long bluetoothChallengeExpiresAt = 0;
unsigned long bluetoothLastCommandTime = 0;
bool bluetoothNeedsReauthentication = false;
unsigned long bluetoothReauthenticationExpiresAt = 0;
uint8_t failedLoginAttempts = 0;
unsigned long loginLockedUntil = 0;
unsigned long currentLoginLockoutMs = LOGIN_LOCKOUT_MS;
bool bluetoothWasConnected = false;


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

// Verify the relay control GPIO remains in its safe OFF state without energizing it.
bool testRelayOutput() {
  relayOff();
  return digitalRead(RELAY_PIN) == LOW;
}


// ====================================================
// Buzzer
// ====================================================

// Silence the buzzer
void buzzerOff() {
  digitalWrite(BUZZER_PIN, HIGH); 
}

// Sound the buzzer
void buzzerPlain() {
  digitalWrite(BUZZER_PIN, LOW); 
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
  beepMs(500, 500);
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

  beepThreeTimes();
  nextEnrollBeepTime = millis() + ENROLL_PATTERN_GAP_MS;
}


// ====================================================
// Storage (Flash Memory)
// ====================================================

// Load odometer and oil values from flash
void loadOdometerFromFlash() {
  currentOdometer = flashStorage.getUInt("odometer", 0);
  lastOdometerTimestamp = flashStorage.getUInt("odo_time", 0);
}

void saveOdometerToFlash() {
  flashStorage.putUInt("odometer", currentOdometer);
  flashStorage.putUInt("odo_time", lastOdometerTimestamp);
}

void loadOilFromFlash() {
  if (flashStorage.getBytesLength("oil_record") == sizeof(OilRecord)) {
    flashStorage.getBytes("oil_record", &lastOilRecord, sizeof(OilRecord));
  } else {
    memset(&lastOilRecord, 0, sizeof(OilRecord));
  }
}

void saveOilToFlash() {
  flashStorage.putBytes("oil_record", &lastOilRecord, sizeof(OilRecord));
}

// Convert bytes to uppercase hexadecimal text.
void bytesToHex(const uint8_t *bytes, size_t byteCount, char *hexText) {
  const char hexDigits[] = "0123456789ABCDEF";
  for (size_t i = 0; i < byteCount; i++) {
    hexText[i * 2] = hexDigits[bytes[i] >> 4];
    hexText[i * 2 + 1] = hexDigits[bytes[i] & 0x0F];
  }
  hexText[byteCount * 2] = '\0';
}

// Convert uppercase or lowercase hexadecimal text to bytes.
bool hexToBytes(const String &hexText, uint8_t *bytes, size_t byteCount) {
  if (hexText.length() != byteCount * 2) {
    return false;
  }

  for (size_t i = 0; i < byteCount; i++) {
    char highChar = hexText[i * 2];
    char lowChar = hexText[i * 2 + 1];
    int highValue = (highChar >= '0' && highChar <= '9') ? highChar - '0' :
                    (highChar >= 'A' && highChar <= 'F') ? highChar - 'A' + 10 :
                    (highChar >= 'a' && highChar <= 'f') ? highChar - 'a' + 10 : -1;
    int lowValue = (lowChar >= '0' && lowChar <= '9') ? lowChar - '0' :
                   (lowChar >= 'A' && lowChar <= 'F') ? lowChar - 'A' + 10 :
                   (lowChar >= 'a' && lowChar <= 'f') ? lowChar - 'a' + 10 : -1;
    if (highValue < 0 || lowValue < 0) {
      return false;
    }
    bytes[i] = (uint8_t)((highValue << 4) | lowValue);
  }
  return true;
}

// Derive a stored password hash with PBKDF2-HMAC-SHA256.
bool derivePasswordHash(const char *password, const uint8_t *salt, uint8_t *result) {
  return mbedtls_pkcs5_pbkdf2_hmac_ext(
    MBEDTLS_MD_SHA256,
    (const unsigned char *)password,
    strlen(password),
    salt,
    PASSWORD_SALT_LENGTH,
    PASSWORD_HASH_ITERATIONS,
    PASSWORD_HASH_LENGTH,
    result
  ) == 0;
}

// Compare password proof values without stopping at the first different byte.
bool areBytesEqual(const uint8_t *first, const uint8_t *second, size_t byteCount) {
  uint8_t difference = 0;
  for (size_t i = 0; i < byteCount; i++) {
    difference |= first[i] ^ second[i];
  }
  return difference == 0;
}

// Count master cards currently stored.
int countMasterCards() {
  int masterCount = 0;
  for (int i = 0; i < registeredCardCount; i++) {
    if (registeredCards[i].isMaster) {
      masterCount++;
    }
  }
  return masterCount;
}

// Save all credential fields together as one flash record.
bool saveCredentialsToFlash() {
  CredentialData savedCredentials = {};
  savedCredentials.version = 1;
  strncpy(savedCredentials.username, adminUsername, sizeof(savedCredentials.username) - 1);
  memcpy(savedCredentials.salt, passwordSalt, sizeof(passwordSalt));
  memcpy(savedCredentials.passwordHash, passwordHash, sizeof(passwordHash));
  savedCredentials.mustChangePassword = mustChangeDefaultPassword ? 1 : 0;
  return flashStorage.putBytes("credentials", &savedCredentials,
                               sizeof(savedCredentials)) == sizeof(savedCredentials);
}

// Load credentials, or create the initial admin/admin credential on first boot.
void loadCredentialsFromFlash() {
  CredentialData savedCredentials = {};
  if (flashStorage.getBytesLength("credentials") == sizeof(savedCredentials) &&
      flashStorage.getBytes("credentials", &savedCredentials, sizeof(savedCredentials)) == sizeof(savedCredentials) &&
      savedCredentials.version == 1 &&
      savedCredentials.username[0] != '\0' &&
      savedCredentials.mustChangePassword <= 1) {
    memcpy(adminUsername, savedCredentials.username, sizeof(adminUsername));
    adminUsername[sizeof(adminUsername) - 1] = '\0';
    memcpy(passwordSalt, savedCredentials.salt, sizeof(passwordSalt));
    memcpy(passwordHash, savedCredentials.passwordHash, sizeof(passwordHash));
    mustChangeDefaultPassword = savedCredentials.mustChangePassword != 0;
    credentialsAreReady = true;
    return;
  }

  esp_fill_random(passwordSalt, sizeof(passwordSalt));
  if (!derivePasswordHash(DEFAULT_PASSWORD, passwordSalt, passwordHash)) {
    Serial.println("ERROR: could not create initial password hash");
    return;
  }
  strcpy(adminUsername, DEFAULT_USERNAME);
  mustChangeDefaultPassword = true;
  credentialsAreReady = saveCredentialsToFlash();
  if (!credentialsAreReady) {
    Serial.println("ERROR: could not save initial credentials");
  }
}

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
    for (int i = 0; i < registeredCardCount; i++) {
      if ((registeredCards[i].uidLength != 4 && registeredCards[i].uidLength != 7) ||
          registeredCards[i].isMaster > 1) {
        registeredCardCount = 0;
        memset(registeredCards, 0, sizeof(registeredCards));
        return;
      }
    }
    if (registeredCardCount > 0 && countMasterCards() == 0) {
      registeredCardCount = 0;
      memset(registeredCards, 0, sizeof(registeredCards));
    }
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
  nfc.begin(); // No return value to check

  uint32_t firmwareVersion = nfc.getFirmwareVersion();
  if (!firmwareVersion) {
    return false;
  }

  return nfc.SAMConfig();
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
  registeredCards[registeredCardCount].isMaster = (registeredCardCount == 0) ? 1 : 0;
  registeredCardCount = registeredCardCount + 1;

  saveCardsToFlash();
  Serial.println("-> registered");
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
// Bluetooth authentication and card commands
// ====================================================

// Get one space-separated word from a command line.
String getCommandWord(const String &commandLine, int wordNumber) {
  int currentWord = 0;
  int position = 0;

  while (position < commandLine.length()) {
    while (position < commandLine.length() && commandLine[position] == ' ') {
      position++;
    }
    if (position >= commandLine.length()) {
      break;
    }

    int wordStart = position;
    while (position < commandLine.length() && commandLine[position] != ' ') {
      position++;
    }
    if (currentWord == wordNumber) {
      return commandLine.substring(wordStart, position);
    }
    currentWord++;
  }

  return "";
}

// Count words in a command line.
int countCommandWords(const String &commandLine) {
  int wordCount = 0;
  int position = 0;

  while (position < commandLine.length()) {
    while (position < commandLine.length() && commandLine[position] == ' ') {
      position++;
    }
    if (position >= commandLine.length()) {
      break;
    }
    wordCount++;
    while (position < commandLine.length() && commandLine[position] != ' ') {
      position++;
    }
  }
  return wordCount;
}

// Check whether the Bluetooth session is still authenticated.
bool bluetoothSessionIsActive() {
  if (bluetoothLoginState == BLUETOOTH_NOT_AUTHENTICATED) {
    return false;
  }
  if ((long)(millis() - bluetoothLastCommandTime) >= (long)BLUETOOTH_SESSION_TIMEOUT_MS) {
    bluetoothLoginState = BLUETOOTH_NOT_AUTHENTICATED;
    bluetoothNeedsReauthentication = false;
    bluetoothHasChallenge = false;
    bluetoothSerial.println("EVT SESSION_END IDLE");
    return false;
  }
  return true;
}

// Create a one-time random challenge for login or re-authentication.
void sendBluetoothChallenge() {
  if (!credentialsAreReady) {
    bluetoothSerial.println("ERR STORAGE");
    return;
  }
  if ((long)(millis() - loginLockedUntil) < 0) {
    bluetoothSerial.print("ERR LOCKED ");
    bluetoothSerial.println((loginLockedUntil - millis() + 999) / 1000);
    return;
  }

  esp_fill_random(bluetoothChallengeNonce, sizeof(bluetoothChallengeNonce));
  bluetoothHasChallenge = true;
  bluetoothChallengeExpiresAt = millis() + BLUETOOTH_CHALLENGE_TIMEOUT_MS;

  char saltHex[PASSWORD_SALT_LENGTH * 2 + 1];
  char nonceHex[AUTH_NONCE_LENGTH * 2 + 1];
  bytesToHex(passwordSalt, sizeof(passwordSalt), saltHex);
  bytesToHex(bluetoothChallengeNonce, sizeof(bluetoothChallengeNonce), nonceHex);

  bluetoothSerial.print("OK CHALLENGE ");
  bluetoothSerial.print(PASSWORD_HASH_ITERATIONS);
  bluetoothSerial.print(" ");
  bluetoothSerial.print(saltHex);
  bluetoothSerial.print(" ");
  bluetoothSerial.println(nonceHex);
}

// Verify an AUTH or REAUTH HMAC proof from the phone.
int verifyBluetoothProof(const String &username, const String &proofHex, const char *purpose) {
  bluetoothHasChallenge = false;

  if (username != adminUsername || proofHex.length() != PASSWORD_HASH_LENGTH * 2) {
    return 0;
  }

  uint8_t receivedProof[PASSWORD_HASH_LENGTH];
  if (!hexToBytes(proofHex, receivedProof, sizeof(receivedProof))) {
    return 0;
  }

  uint8_t message[AUTH_NONCE_LENGTH + 1 + 16 + 1 + 6];
  size_t messageLength = 0;
  memcpy(message, bluetoothChallengeNonce, AUTH_NONCE_LENGTH);
  messageLength += AUTH_NONCE_LENGTH;
  message[messageLength++] = ':';
  memcpy(message + messageLength, username.c_str(), username.length());
  messageLength += username.length();
  message[messageLength++] = ':';
  size_t purposeLength = strlen(purpose);
  memcpy(message + messageLength, purpose, purposeLength);
  messageLength += purposeLength;

  const mbedtls_md_info_t *hashInfo = mbedtls_md_info_from_type(MBEDTLS_MD_SHA256);
  uint8_t expectedProof[PASSWORD_HASH_LENGTH];
  if (hashInfo == nullptr ||
      mbedtls_md_hmac(hashInfo, passwordHash, sizeof(passwordHash),
                      message, messageLength, expectedProof) != 0) {
    return -1;
  }
  return areBytesEqual(receivedProof, expectedProof, sizeof(expectedProof)) ? 1 : 0;
}

// Record a failed login and start the temporary lockout at the limit.
void recordFailedLogin() {
  failedLoginAttempts++;
  if (failedLoginAttempts >= 5) {
    loginLockedUntil = millis() + currentLoginLockoutMs;
    if (currentLoginLockoutMs < LOGIN_LOCKOUT_MAX_MS) {
      currentLoginLockoutMs *= 2;
      if (currentLoginLockoutMs > LOGIN_LOCKOUT_MAX_MS) {
        currentLoginLockoutMs = LOGIN_LOCKOUT_MAX_MS;
      }
    }
    failedLoginAttempts = 0;
  }
  bluetoothSerial.println("ERR BAD_CREDENTIALS");
}

// Send current controller status over Bluetooth.
void sendBluetoothStatus() {
  unsigned long remainingArmedTimeMs = 0;
  if (relayIsOnTimerRunning && (long)(relayOffTime - millis()) > 0) {
    remainingArmedTimeMs = relayOffTime - millis();
  }

  bluetoothSerial.print("OK STATUS RELAY=");
  bluetoothSerial.print(relayIsOnTimerRunning ? "ON" : "OFF");
  bluetoothSerial.print(" NFC=");
  bluetoothSerial.print(nfcIsReady ? "READY" : "NOT_READY");
  bluetoothSerial.print(" ENROLL=");
  bluetoothSerial.print(isEnrolling ? "ON" : "OFF");
  bluetoothSerial.print(" CARDS=");
  bluetoothSerial.print(registeredCardCount);
  bluetoothSerial.print(" MASTERS=");
  bluetoothSerial.print(countMasterCards());
  bluetoothSerial.print(" MUST_CHANGE=");
  bluetoothSerial.print(mustChangeDefaultPassword ? 1 : 0);
  bluetoothSerial.print(" ARMED_MS=");
  bluetoothSerial.print(remainingArmedTimeMs);
  bluetoothSerial.print(" ODOMETER=");
  bluetoothSerial.println(currentOdometer);
}

void handleOtaPage() {
  otaWebServer.send_P(200, "text/html", OTA_PAGE);
}

void handleOtaNotFound() {
  String portalUrl = String("http://") + WiFi.softAPIP().toString() + "/";
  otaWebServer.sendHeader("Location", portalUrl, true);
  otaWebServer.send(302, "text/plain", "");
}

void handleOtaUpload() {
  HTTPUpload &upload = otaWebServer.upload();

  if (upload.status == UPLOAD_FILE_START) {
    otaUploadStarted = false;
    otaUploadSucceeded = false;
    otaUploadFailed = false;
    otaUploadError = "";

    String filename = upload.filename;
    filename.toLowerCase();
    if (!filename.endsWith(".bin")) {
      otaUploadFailed = true;
      otaUploadError = "Select a compiled .bin firmware file.";
      return;
    }

    otaUploadStarted = Update.begin(UPDATE_SIZE_UNKNOWN, U_FLASH);
    if (!otaUploadStarted) {
      otaUploadFailed = true;
      otaUploadError = Update.errorString();
    }
  } else if (upload.status == UPLOAD_FILE_WRITE) {
    if (otaUploadStarted && !otaUploadFailed &&
        Update.write(upload.buf, upload.currentSize) != upload.currentSize) {
      otaUploadFailed = true;
      otaUploadError = Update.errorString();
    }
  } else if (upload.status == UPLOAD_FILE_END) {
    if (otaUploadStarted && !otaUploadFailed) {
      otaUploadSucceeded = Update.end(true);
      if (!otaUploadSucceeded) {
        otaUploadFailed = true;
        otaUploadError = Update.errorString();
      }
    } else if (otaUploadStarted) {
      Update.abort();
    }
  } else if (upload.status == UPLOAD_FILE_ABORTED) {
    if (otaUploadStarted) {
      Update.abort();
    }
    otaUploadFailed = true;
    otaUploadError = "Upload was interrupted.";
  }
}

void startOtaMode() {
  static const char passwordCharacters[] = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  char otaPassword[13];
  for (size_t i = 0; i < sizeof(otaPassword) - 1; i++) {
    otaPassword[i] = passwordCharacters[esp_random() % (sizeof(passwordCharacters) - 1)];
  }
  otaPassword[sizeof(otaPassword) - 1] = '\0';

  relayOff();
  relayIsOnTimerRunning = false;
  cancelEnrollMode();

  bluetoothSerial.print("OK OTA_UPDATE SSID=");
  bluetoothSerial.print(OTA_AP_SSID);
  bluetoothSerial.print(" PASSWORD=");
  bluetoothSerial.println(otaPassword);
  bluetoothSerial.flush();
  delay(150);
  bluetoothSerial.end();

  IPAddress otaIp(192, 168, 4, 1);
  if (!WiFi.mode(WIFI_AP) || !WiFi.softAPConfig(otaIp, otaIp, IPAddress(255, 255, 255, 0)) ||
      !WiFi.softAP(OTA_AP_SSID, otaPassword)) {
    Serial.println("OTA startup failed; restoring Bluetooth.");
    WiFi.softAPdisconnect(true);
    WiFi.mode(WIFI_OFF);
    bluetoothSerial.begin(BLUETOOTH_DEVICE_NAME);
    return;
  }

  if (!otaDnsServer.start(53, "*", otaIp)) {
    Serial.println("OTA captive DNS failed; restoring Bluetooth.");
    WiFi.softAPdisconnect(true);
    WiFi.mode(WIFI_OFF);
    bluetoothSerial.begin(BLUETOOTH_DEVICE_NAME);
    return;
  }

  otaWebServer.on("/", HTTP_GET, handleOtaPage);
  otaWebServer.on("/update", HTTP_POST, []() {
    if (otaUploadSucceeded) {
      otaWebServer.send(200, "text/plain", "Firmware installed. The device is rebooting.");
      otaRestartRequested = true;
    } else {
      String errorMessage = otaUploadError.length() ? otaUploadError : "No firmware file was uploaded.";
      otaWebServer.send(400, "text/plain", String("Firmware update failed: ") + errorMessage);
    }
  }, handleOtaUpload);
  otaWebServer.onNotFound(handleOtaNotFound);
  otaWebServer.begin();

  otaModeStartedAt = millis();
  otaModeActive = true;
  Serial.println("OTA portal active at http://192.168.4.1/");
}

// Send the registered card UIDs and master flags over Bluetooth.
void sendBluetoothCardList() {
  bluetoothSerial.print("OK LIST ");
  bluetoothSerial.println(registeredCardCount);

  for (int i = 0; i < registeredCardCount; i++) {
    bluetoothSerial.print("CARD ");
    printUidCompactHex(bluetoothSerial, registeredCards[i].uidBytes,
                       registeredCards[i].uidLength);
    bluetoothSerial.print(" MASTER=");
    bluetoothSerial.println(registeredCards[i].isMaster ? "1" : "0");
  }
  bluetoothSerial.println("END LIST");
}

// Remove one card, while preserving the at-least-one-master rule.
void removeCard(const String &uidHex) {
  uint8_t uidBytes[7];
  uint8_t uidLength;
  if (uidHex.length() == 8) {
    uidLength = 4;
  } else if (uidHex.length() == 14) {
    uidLength = 7;
  } else {
    bluetoothSerial.println("ERR BAD_ARG");
    return;
  }

  if (!hexToBytes(uidHex, uidBytes, uidLength)) {
    bluetoothSerial.println("ERR BAD_ARG");
    return;
  }

  int cardIndex = findCardIndex(uidBytes, uidLength);
  if (cardIndex < 0) {
    bluetoothSerial.println("ERR NOT_FOUND");
    return;
  }

  if (registeredCards[cardIndex].isMaster) {
    if (!bluetoothNeedsReauthentication ||
        (long)(millis() - bluetoothReauthenticationExpiresAt) >= 0) {
      bluetoothNeedsReauthentication = false;
      bluetoothSerial.println("ERR REAUTH_REQUIRED");
      return;
    }
    if (countMasterCards() <= 1) {
      bluetoothNeedsReauthentication = false;
      bluetoothSerial.println("ERR LAST_MASTER");
      return;
    }
    bluetoothNeedsReauthentication = false;
  }

  for (int i = cardIndex; i < registeredCardCount - 1; i++) {
    registeredCards[i] = registeredCards[i + 1];
  }
  registeredCardCount--;
  memset(&registeredCards[registeredCardCount], 0, sizeof(Card));
  saveCardsToFlash();
  beepOnce();
  bluetoothSerial.println("OK REMOVE");
}

// Change whether a card is a master, enforcing the one-to-two master limit.
void setCardMaster(const String &uidHex, const String &masterValue) {
  uint8_t uidBytes[7];
  uint8_t uidLength;
  if (uidHex.length() == 8) {
    uidLength = 4;
  } else if (uidHex.length() == 14) {
    uidLength = 7;
  } else {
    bluetoothSerial.println("ERR BAD_ARG");
    return;
  }

  if (!hexToBytes(uidHex, uidBytes, uidLength) ||
      (masterValue != "0" && masterValue != "1")) {
    bluetoothSerial.println("ERR BAD_ARG");
    return;
  }

  int cardIndex = findCardIndex(uidBytes, uidLength);
  if (cardIndex < 0) {
    bluetoothSerial.println("ERR NOT_FOUND");
    return;
  }

  bool makeMaster = masterValue == "1";
  if (makeMaster && !registeredCards[cardIndex].isMaster &&
      countMasterCards() >= MAX_MASTER_CARDS) {
    bluetoothSerial.println("ERR MASTER_LIMIT");
    return;
  }
  if (!makeMaster && registeredCards[cardIndex].isMaster &&
      countMasterCards() <= 1) {
    bluetoothSerial.println("ERR LAST_MASTER");
    return;
  }

  registeredCards[cardIndex].isMaster = makeMaster ? 1 : 0;
  saveCardsToFlash();
  bluetoothSerial.println("OK SETMASTER");
}

// Handle one Bluetooth command after checking authentication requirements.
void handleBluetoothCommand(String commandLine) {
  commandLine.trim();
  if (commandLine.length() == 0) {
    return;
  }

  String command = getCommandWord(commandLine, 0);
  command.toUpperCase();
  int wordCount = countCommandWords(commandLine);
  bool sessionActive = bluetoothSessionIsActive();

  if (command == "PING" && wordCount == 1) {
    bluetoothSerial.println("OK PING");
    return;
  }
  if (command == "HELLO" && wordCount == 1) {
    bluetoothSerial.print("OK HELLO 1 ");
    bluetoothSerial.print(FIRMWARE_VERSION);
    bluetoothSerial.print(" ");
    bluetoothSerial.println(mustChangeDefaultPassword ? 1 : 0);
    return;
  }
  if (command == "CHALLENGE" && wordCount == 1) {
    sendBluetoothChallenge();
    return;
  }
  if ((command == "AUTH" || command == "REAUTH") && wordCount == 3) {
    if ((long)(millis() - loginLockedUntil) < 0) {
      bluetoothSerial.println("ERR LOCKED");
      return;
    }
    if (command == "REAUTH" && !sessionActive) {
      bluetoothSerial.println("ERR UNAUTH");
      return;
    }
    String username = getCommandWord(commandLine, 1);
    String proof = getCommandWord(commandLine, 2);
    const char *purpose = (command == "AUTH") ? "AUTH" : "REAUTH";
    if (!bluetoothHasChallenge ||
        (long)(millis() - bluetoothChallengeExpiresAt) >= 0) {
      bluetoothHasChallenge = false;
      bluetoothSerial.println("ERR NO_CHALLENGE");
      return;
    }

    int proofResult = verifyBluetoothProof(username, proof, purpose);
    if (proofResult < 0) {
      bluetoothSerial.println("ERR INTERNAL");
      return;
    }
    if (proofResult == 0) {
      recordFailedLogin();
      return;
    }

    failedLoginAttempts = 0;
    currentLoginLockoutMs = LOGIN_LOCKOUT_MS;
    bluetoothLastCommandTime = millis();
    if (command == "AUTH") {
      bluetoothLoginState = mustChangeDefaultPassword ?
        BLUETOOTH_MUST_CHANGE_PASSWORD : BLUETOOTH_AUTHENTICATED;
      bluetoothSerial.println(mustChangeDefaultPassword ?
        "OK AUTH LIMITED" : "OK AUTH AUTHED");
    } else {
      bluetoothNeedsReauthentication = true;
      bluetoothReauthenticationExpiresAt = millis() + BLUETOOTH_REAUTH_TIMEOUT_MS;
      bluetoothSerial.println("OK REAUTH 60");
    }
    return;
  }
  if (command == "LOGOUT" && wordCount == 1) {
    bluetoothLoginState = BLUETOOTH_NOT_AUTHENTICATED;
    bluetoothNeedsReauthentication = false;
    bluetoothHasChallenge = false;
    cancelEnrollMode();
    bluetoothSerial.println("OK LOGOUT");
    return;
  }

  if (!sessionActive) {
    bluetoothSerial.println("ERR UNAUTH");
    return;
  }
  bluetoothLastCommandTime = millis();

  if (command == "STATUS" && wordCount == 1) {
    sendBluetoothStatus();
  } else if (command == "OTA_UPDATE" && wordCount == 1) {
    if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
      bluetoothSerial.println("ERR MUST_CHANGE");
    } else if (bluetoothLoginState != BLUETOOTH_AUTHENTICATED) {
      bluetoothSerial.println("ERR UNAUTH");
    } else if (isEnrolling) {
      bluetoothSerial.println("ERR ENROLL_ACTIVE");
    } else {
      startOtaMode();
    }
  } else if (command == "RELAYON" && wordCount == 1) {
    if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
      bluetoothSerial.println("ERR MUST_CHANGE");
    } else if (isEnrolling) {
      bluetoothSerial.println("ERR ENROLL_ACTIVE");
    } else {
      relayOn();
      beepOnce();
      relayIsOnTimerRunning = true;
      relayOffTime = millis() + RELAY_ON_DURATION_MS;
      bluetoothSerial.println("OK RELAY_ON 10");
    }
  } else if (command == "SETCRED" && wordCount == 4) {
    if (!bluetoothNeedsReauthentication ||
        (long)(millis() - bluetoothReauthenticationExpiresAt) >= 0) {
      bluetoothNeedsReauthentication = false;
      bluetoothSerial.println("ERR REAUTH_REQUIRED");
      return;
    }
    String newUsername = getCommandWord(commandLine, 1);
    String newSaltHex = getCommandWord(commandLine, 2);
    String newHashHex = getCommandWord(commandLine, 3);
    uint8_t newSalt[PASSWORD_SALT_LENGTH];
    uint8_t newHash[PASSWORD_HASH_LENGTH];
    if (newUsername.length() < 3 || newUsername.length() > 16 ||
        !hexToBytes(newSaltHex, newSalt, sizeof(newSalt)) ||
        !hexToBytes(newHashHex, newHash, sizeof(newHash))) {
      bluetoothSerial.println("ERR BAD_ARG");
      return;
    }

    uint8_t defaultHash[PASSWORD_HASH_LENGTH];
    if (!derivePasswordHash(DEFAULT_PASSWORD, newSalt, defaultHash)) {
      bluetoothSerial.println("ERR INTERNAL");
      return;
    }
    if (areBytesEqual(newHash, defaultHash, sizeof(newHash))) {
      bluetoothSerial.println("ERR DEFAULT_CREDENTIAL");
      return;
    }

    char previousUsername[sizeof(adminUsername)];
    uint8_t previousSalt[PASSWORD_SALT_LENGTH];
    uint8_t previousHash[PASSWORD_HASH_LENGTH];
    bool previousMustChange = mustChangeDefaultPassword;
    memcpy(previousUsername, adminUsername, sizeof(adminUsername));
    memcpy(previousSalt, passwordSalt, sizeof(passwordSalt));
    memcpy(previousHash, passwordHash, sizeof(passwordHash));

    newUsername.toCharArray(adminUsername, sizeof(adminUsername));
    memcpy(passwordSalt, newSalt, sizeof(passwordSalt));
    memcpy(passwordHash, newHash, sizeof(passwordHash));
    mustChangeDefaultPassword = false;
    if (!saveCredentialsToFlash()) {
      memcpy(adminUsername, previousUsername, sizeof(adminUsername));
      memcpy(passwordSalt, previousSalt, sizeof(passwordSalt));
      memcpy(passwordHash, previousHash, sizeof(passwordHash));
      mustChangeDefaultPassword = previousMustChange;
      bluetoothNeedsReauthentication = false;
      bluetoothSerial.println("ERR STORAGE");
      return;
    }
    credentialsAreReady = true;
    bluetoothNeedsReauthentication = false;
    bluetoothLoginState = BLUETOOTH_AUTHENTICATED;
    bluetoothSerial.println("OK SETCRED");
  } else if (command == "LIST" && wordCount == 1) {
    if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
      bluetoothSerial.println("ERR MUST_CHANGE");
    } else {
      sendBluetoothCardList();
    }
  } else if (command == "ENROLL" && wordCount == 1) {
    if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
      bluetoothSerial.println("ERR MUST_CHANGE");
    } else if (!nfcIsReady) {
      bluetoothSerial.println("ERR NFC_NOT_READY");
    } else if (isEnrolling) {
      bluetoothSerial.println("ERR ENROLL_ALREADY_ACTIVE");
    } else {
      startEnrollMode();
      bluetoothSerial.println("OK ENROLL 30");
    }
  } else if (command == "CANCEL" && wordCount == 1) {
    if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
      bluetoothSerial.println("ERR MUST_CHANGE");
    } else if (!isEnrolling) {
      bluetoothSerial.println("ERR NOT_ENROLLING");
    } else {
      cancelEnrollMode();
      bluetoothSerial.println("OK CANCEL");
    }
  } else if (command == "REMOVE" && wordCount == 2) {
    if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
      bluetoothSerial.println("ERR MUST_CHANGE");
    } else {
      removeCard(getCommandWord(commandLine, 1));
    }
  } else if (command == "SETMASTER" && wordCount == 3) {
    if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
      bluetoothSerial.println("ERR MUST_CHANGE");
    } else {
      setCardMaster(getCommandWord(commandLine, 1), getCommandWord(commandLine, 2));
    }
  } else if (command == "SETODO" && (wordCount == 2 || wordCount == 3)) {
    if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
      bluetoothSerial.println("ERR MUST_CHANGE");
    } else {
      OdometerData newOdo;
      String arg1 = getCommandWord(commandLine, 1);
      
      if (wordCount == 2 && arg1.length() == 16) {
        // Hex binary input
        if (hexToBytes(arg1, (uint8_t*)&newOdo, sizeof(OdometerData))) {
            currentOdometer = newOdo.odoKm;
            lastOdometerTimestamp = newOdo.timestampSec;
            saveOdometerToFlash();
            bluetoothSerial.print("OK SETODO ");
            bluetoothSerial.println(arg1);
        } else {
            bluetoothSerial.println("ERR BAD_ARG");
        }
      } else if (wordCount == 3) {
        // Space-separated decimal fallback
        String arg2 = getCommandWord(commandLine, 2);
        currentOdometer = (uint32_t)arg1.toInt();
        lastOdometerTimestamp = (uint32_t)arg2.toInt();
        newOdo.odoKm = currentOdometer;
        newOdo.timestampSec = lastOdometerTimestamp;
        saveOdometerToFlash();
        
        char hexOut[17];
        bytesToHex((uint8_t*)&newOdo, sizeof(OdometerData), hexOut);
        bluetoothSerial.print("OK SETODO ");
        bluetoothSerial.println(hexOut);
      } else {
        bluetoothSerial.println("ERR BAD_ARG");
      }
    }
  } else if (command == "GETODO" && wordCount == 1) {
    if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
      bluetoothSerial.println("ERR MUST_CHANGE");
    } else {
        OdometerData odo;
        odo.odoKm = currentOdometer;
        odo.timestampSec = lastOdometerTimestamp;
        char hexOut[17];
        bytesToHex((uint8_t*)&odo, sizeof(OdometerData), hexOut);
        bluetoothSerial.print("OK GETODO ");
        bluetoothSerial.println(hexOut);
    }
  } else if (command == "SETOIL" && (wordCount == 2 || wordCount == 4)) {
      if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
          bluetoothSerial.println("ERR MUST_CHANGE");
      } else {
          String arg1 = getCommandWord(commandLine, 1);
          
          if (wordCount == 2 && arg1.length() == 48) {
              // Hex binary input
              if (hexToBytes(arg1, (uint8_t*)&lastOilRecord, sizeof(OilRecord))) {
                  // Ensure string is null terminated just in case
                  lastOilRecord.notes[15] = '\0'; 
                  saveOilToFlash();
                  bluetoothSerial.print("OK SETOIL ");
                  bluetoothSerial.println(arg1);
              } else {
                  bluetoothSerial.println("ERR BAD_ARG");
              }
          } else if (wordCount == 4) {
              // Space-separated fallback: SETOIL <odo> <time> <notes>
              String arg2 = getCommandWord(commandLine, 2);
              String arg3 = getCommandWord(commandLine, 3);
              
              lastOilRecord.odometerKm = (uint32_t)arg1.toInt();
              lastOilRecord.timestampSec = (uint32_t)arg2.toInt();
              memset(lastOilRecord.notes, 0, sizeof(lastOilRecord.notes));
              strncpy(lastOilRecord.notes, arg3.c_str(), 15);
              
              saveOilToFlash();
              
              char hexOut[49];
              bytesToHex((uint8_t*)&lastOilRecord, sizeof(OilRecord), hexOut);
              bluetoothSerial.print("OK SETOIL ");
              bluetoothSerial.println(hexOut);
          } else {
              bluetoothSerial.println("ERR BAD_ARG");
          }
      }
  } else if (command == "GETOIL" && wordCount == 1) {
      if (bluetoothLoginState == BLUETOOTH_MUST_CHANGE_PASSWORD) {
          bluetoothSerial.println("ERR MUST_CHANGE");
      } else {
          char hexOut[49];
          bytesToHex((uint8_t*)&lastOilRecord, sizeof(OilRecord), hexOut);
          bluetoothSerial.print("OK GETOIL ");
          bluetoothSerial.println(hexOut);
      }
  } else {
    bluetoothSerial.println("ERR UNKNOWN_CMD");
  }
}

// Clear app authentication when the phone disconnects and read newline-delimited commands.
void checkBluetooth() {
  bool clientConnected = bluetoothSerial.hasClient();
  if (bluetoothWasConnected && !clientConnected) {
    bluetoothLoginState = BLUETOOTH_NOT_AUTHENTICATED;
    bluetoothNeedsReauthentication = false;
    bluetoothHasChallenge = false;
    cancelEnrollMode();
    bluetoothInputLine = "";
    discardBluetoothLine = false;
  }
  bluetoothWasConnected = clientConnected;

  while (bluetoothSerial.available()) {
    char incomingChar = (char)bluetoothSerial.read();
    if (incomingChar == '\r') {
      continue;
    }
    if (incomingChar == '\n') {
      if (discardBluetoothLine) {
        bluetoothSerial.println("ERR TOO_LONG");
      } else {
        handleBluetoothCommand(bluetoothInputLine);
      }
      bluetoothInputLine = "";
      discardBluetoothLine = false;
    } else if (bluetoothInputLine.length() < 256) {
      if (!discardBluetoothLine) {
        bluetoothInputLine += incomingChar;
      }
    } else {
      bluetoothInputLine = "";
      discardBluetoothLine = true;
    }
  }
}


// ====================================================
// USB serial commands
// ====================================================

// Run the read-only USB command: list
void handleSerialCommand(String command) {
  command.trim();
  command.toLowerCase();

  if (command == "list") {
    Serial.print("Cards: ");
    Serial.println(registeredCardCount);
    for (int i = 0; i < registeredCardCount; i++) {
      Serial.print(i + 1);
      Serial.print(": ");
      printUid(registeredCards[i].uidBytes, registeredCards[i].uidLength);
      Serial.print(registeredCards[i].isMaster ? " MASTER" : "");
      Serial.println();
    }
    Serial.println("--- Current Status ---");
    Serial.print("Odometer: ");
    Serial.print(currentOdometer);
    Serial.print(" km (Updated: ");
    Serial.print(lastOdometerTimestamp);
    Serial.println(")");
    
    Serial.println("--- Last Oil Change ---");
    Serial.print("Odometer: ");
    Serial.print(lastOilRecord.odometerKm);
    Serial.print(" km (Time: ");
    Serial.print(lastOilRecord.timestampSec);
    Serial.println(")");
    Serial.print("Notes: ");
    Serial.println(lastOilRecord.notes[0] != '\0' ? lastOilRecord.notes : "N/A");
    
  } else if (command == "version") {
    Serial.print("Firmware version: ");
    Serial.println(FIRMWARE_VERSION);
    Serial.println("Protocol version: 1");
  } else if (command.length() > 0) {
    Serial.println("USB commands: version, list (use authenticated Bluetooth for card changes)");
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

  flashStorage.begin("bike", false);
  loadCardsFromFlash();
  loadCredentialsFromFlash();
  loadOdometerFromFlash(); // Load odometer and timestamp on startup
  loadOilFromFlash();      // Load oil record on startup

  Wire.begin(PN532_SDA, PN532_SCL);
  Wire.setClock(100000);   // stable I2C speed

  bluetoothSerial.begin(BLUETOOTH_DEVICE_NAME);

  bool relayGpioIsSafe = testRelayOutput();
  Serial.print("SELFTEST RELAY_GPIO=");
  Serial.println(relayGpioIsSafe ? "PASS (OFF; physical relay unverified)" : "FAIL");

  nfcIsReady = startNfcReader();
  nextNfcRetryTime = millis() + NFC_RETRY_INTERVAL_MS;

  Serial.println("Ready.");
  if (nfcIsReady) {
    Serial.println("SELFTEST NFC=PASS (PN532 firmware and SAM configuration)");
  } else {
    Serial.println("SELFTEST NFC=FAIL. Check I2C mode, SDA/SCL, VCC, GND.");
  }
  Serial.print("Cards stored: ");
  Serial.println(registeredCardCount);
  if (registeredCardCount == 0) {
    Serial.println("No cards yet: connect over Bluetooth and authenticate to enroll the first master card.");
  }
  Serial.print("Odometer: ");
  Serial.println(currentOdometer);

  Serial.println("USB command: list");
  Serial.print("Bluetooth SPP ready: ");
  Serial.println(BLUETOOTH_DEVICE_NAME);
}

// Runs again and again after setup()
void loop() {
  if (otaModeActive) {
    otaDnsServer.processNextRequest();
    otaWebServer.handleClient();
    if (otaRestartRequested) {
      delay(500);
      ESP.restart();
    }
    if ((unsigned long)(millis() - otaModeStartedAt) >= OTA_MODE_TIMEOUT_MS) {
      Serial.println("OTA mode timed out; restarting normally.");
      ESP.restart();
    }
    return;
  }

  checkNfcReader();
  checkTimers();
  checkBluetooth();
  if (otaModeActive) {
    return;
  }
  checkSerial();
  updateEnrollBeep();
}
