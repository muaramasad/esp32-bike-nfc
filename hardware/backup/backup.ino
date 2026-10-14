/*
  ESP32 Relay + Buzzer (LOW-level trigger buzzer) + PN532 NFC (I2C)
  PWM attached once, never detached.
  Silence = constant HIGH (duty 100%), plain ON = constant LOW (duty 0).

  Commands: on, off, buzz, stop, sos, nokia, tempo180, tempo225

  NFC:
   - Authorized card -> relay ON + 1 beep + auto OFF after 30s
   - Other card      -> 3 beeps, relay unchanged
*/

#include <Wire.h>
#include <Adafruit_PN532.h>

const int RELAY_PIN  = 23;
const int BUZZER_PIN = 19;
const bool RELAY_ACTIVE_LOW = false;

// ---------- PN532 (I2C) ----------
#define PN532_SDA 21
#define PN532_SCL 22
Adafruit_PN532 nfc(-1, -1, &Wire);   // no IRQ / RESET wired
bool nfcReady = false;

// ---------- Auto-off timer ----------
const unsigned long RELAY_AUTO_OFF_MS = 10000;  // 30 seconds
unsigned long relayOnSince = 0;
bool relayAutoOffActive = false;

// ---------- Authorized card ----------
// CHANGE THIS to your card UID bytes from Serial Monitor.
const uint8_t AUTHORIZED_UID[] = { 0x6B, 0xC4, 0xAA, 0x55 };
const uint8_t AUTHORIZED_LEN   = sizeof(AUTHORIZED_UID);

const int PWM_RES  = 8;
const int PWM_MAX  = 255;   // (1 << PWM_RES) - 1

// ---------- Notes (Hz) ----------
#define NOTE_D4   294
#define NOTE_E4   330
#define NOTE_FS4  370
#define NOTE_GS4  415
#define NOTE_A4   440
#define NOTE_B4   494
#define NOTE_CS4  277
#define NOTE_CS5  554
#define NOTE_D5   587
#define NOTE_E5   659

// ---------- Extra notes (Hz) ----------
#define NOTE_C5   523
#define NOTE_D5   587
#define NOTE_E5   659
#define NOTE_F5   698
#define NOTE_G5   784
#define NOTE_A5   880
#define NOTE_B5   988
#define NOTE_C6   1047
#define NOTE_D6   1175

// ---------- Tempo ----------
int bpm = 180;
int beatMs()    { return 60000 / bpm; }
int shortNote() { return beatMs() / 2; }
int longNote()  { return beatMs(); }
int finalNote() { return beatMs() * 2; }

// ---------- Relay ----------
void relayOn()  { digitalWrite(RELAY_PIN, RELAY_ACTIVE_LOW ? LOW : HIGH); }
void relayOff() { digitalWrite(RELAY_PIN, RELAY_ACTIVE_LOW ? HIGH : LOW); }

// ---------- Buzzer (all via LEDC) ----------
void buzzerOff() {
  ledcWrite(BUZZER_PIN, PWM_MAX);   // constant HIGH = OFF
}

void buzzerPlain() {
  ledcWrite(BUZZER_PIN, 0);         // constant LOW = ON
}

void buzzerTone(int freq) {
  ledcChangeFrequency(BUZZER_PIN, freq, PWM_RES);
  ledcWrite(BUZZER_PIN, PWM_MAX / 2);   // 50% square wave
}

void beepMs(int onMs, int offMs = 100) {
  buzzerPlain();
  delay(onMs);
  buzzerOff();
  delay(offMs);
}

// ---------- SOS ----------
void playSOS() {
  beepMs(200); beepMs(200); beepMs(200);
  delay(200);
  beepMs(600); beepMs(600); beepMs(600);
  delay(200);
  beepMs(200); beepMs(200); beepMs(200);
  buzzerOff();
  Serial.println("SOS pattern played");
}

// ---------- Nokia ----------
void playNokia() {
  int notes[] = {
    NOTE_E5, NOTE_D5, NOTE_FS4, NOTE_GS4,
    NOTE_CS5, NOTE_B4, NOTE_D4, NOTE_E4,
    NOTE_B4, NOTE_A4, NOTE_CS4, NOTE_E4,
    NOTE_A4
  };

  int d[] = {
    shortNote(), shortNote(), longNote(), longNote(),
    shortNote(), shortNote(), longNote(), longNote(),
    shortNote(), shortNote(), longNote(), longNote(),
    finalNote()
  };

  for (int i = 0; i < 13; i++) {
    int playMs = d[i] * 85 / 100;
    int restMs = d[i] - playMs;

    buzzerTone(notes[i]);
    delay(playMs);

    buzzerOff();          // HIGH between notes (not LOW!)
    delay(restMs);
  }

  buzzerOff();
  Serial.print("Nokia melody played at BPM ");
  Serial.println(bpm);
}

// ---------- Walls Jingle ----------
void playWalls() {
  const int wallsBpm = 130;                 // adjust if needed
  const int beat = 60000 / wallsBpm;        // 1 beat (quarter note)
  const int halfBeat = beat / 2;            // 0.5 beat

  auto playNote = [&](int freq, int ms) {
    int playMs = ms * 85 / 100;
    int restMs = ms - playMs;
    buzzerTone(freq);
    delay(playMs);
    buzzerOff();
    delay(restMs);
  };

  auto restOnly = [&](int ms) {
    buzzerOff();
    delay(ms);
  };

  // M1: mi - sol - do  | 1 -> 0.5 -> 1.5 (+1 rest)
  playNote(NOTE_E5, beat * 1);
  playNote(NOTE_G5, halfBeat);
  playNote(NOTE_C5, beat + halfBeat);
  restOnly(beat * 1);

  // M2: la - do - fa   | 1 -> 0.5 -> 1.5 (+1 rest)
  playNote(NOTE_A5, beat * 1);
  playNote(NOTE_C6, halfBeat);
  playNote(NOTE_F5, beat + halfBeat);
  restOnly(beat * 1);

  // M3: si - si - do - re - do | 0.5 -> 0.5 -> 0.5 -> 0.5 -> 2
  playNote(NOTE_B5, halfBeat);
  playNote(NOTE_B5, halfBeat);
  playNote(NOTE_C6, halfBeat);
  playNote(NOTE_D6, halfBeat);
  playNote(NOTE_C6, beat * 2);

  // M4: mi - sol - do  | 1 -> 0.5 -> 1.5 (+1 rest)
  playNote(NOTE_E5, beat * 1);
  playNote(NOTE_G5, halfBeat);
  playNote(NOTE_C5, beat + halfBeat);
  restOnly(beat * 1);

  // M5: la - do - fa (la) | 1 -> 0.5 -> 1.5 (+0.5 rest) -> 0.5
  playNote(NOTE_A5, beat * 1);
  playNote(NOTE_C6, halfBeat);
  playNote(NOTE_F5, beat + halfBeat);
  restOnly(halfBeat);
  playNote(NOTE_A5, halfBeat);

  // M6: si - sol - la - si - re - do | 0.5 x5 then 1.5
  playNote(NOTE_B5, halfBeat);
  playNote(NOTE_G5, halfBeat);
  playNote(NOTE_A5, halfBeat);
  playNote(NOTE_B5, halfBeat);
  playNote(NOTE_D6, halfBeat);
  playNote(NOTE_C6, beat + halfBeat);

  buzzerOff();
  Serial.println("Walls (pianika version) played");
}

// ---------- NFC ----------
bool isAuthorized(const uint8_t *uid, uint8_t len) {
  if (len != AUTHORIZED_LEN) return false;
  for (uint8_t i = 0; i < len; i++) {
    if (uid[i] != AUTHORIZED_UID[i]) return false;
  }
  return true;
}

void checkNFC() {
  if (!nfcReady) return;

  uint8_t uid[7];
  uint8_t uidLength = 0;

  // 100 ms timeout keeps loop() responsive to serial commands
  if (nfc.readPassiveTargetID(PN532_MIFARE_ISO14443A, uid, &uidLength, 100)) {
    Serial.print("Card UID: ");
    for (uint8_t i = 0; i < uidLength; i++) {
      if (uid[i] < 0x10) Serial.print("0");
      Serial.print(uid[i], HEX);
      Serial.print(" ");
    }
    Serial.println();

    if (isAuthorized(uid, uidLength)) {
      relayOn();
      relayOnSince = millis();       // start/restart auto-off timer
      relayAutoOffActive = true;
      playWalls();               // 1 beep
      Serial.println("Authorized: Relay ON (auto-off in 30s)");
    } else {
      beepMs(150, 120);
      beepMs(150, 120);
      beepMs(150, 0);                // total 3 beeps
      Serial.println("Unauthorized: relay unchanged");
    }

    delay(800);   // avoid repeated reads of same card
  }
}

void checkRelayTimer() {
  if (relayAutoOffActive && (millis() - relayOnSince >= RELAY_AUTO_OFF_MS)) {
    relayOff();
    relayAutoOffActive = false;
    Serial.println("Auto-off: Relay OFF after 30s");
  }
}

void setup() {
  // Earliest possible OFF
  pinMode(BUZZER_PIN, OUTPUT);
  digitalWrite(BUZZER_PIN, HIGH);

  pinMode(RELAY_PIN, OUTPUT);
  relayOff();

  Serial.begin(115200);

  ledcAttach(BUZZER_PIN, 2000, PWM_RES);
  buzzerOff();

  Serial.println("Ready.");
  Serial.println("Commands: on, off, buzz, stop, sos, nokia, tempo180, tempo225");

  Wire.begin(PN532_SDA, PN532_SCL);
  Wire.setClock(100000);   // stable I2C speed
  nfc.begin();

  uint32_t version = nfc.getFirmwareVersion();
  if (!version) {
    Serial.println("PN532 NOT found. Check I2C mode, SDA/SCL, VCC, GND.");
  } else {
    Serial.print("PN532 found, firmware ");
    Serial.print((version >> 16) & 0xFF);
    Serial.print(".");
    Serial.println((version >> 8) & 0xFF);
    nfc.SAMConfig();
    nfcReady = true;
    Serial.println("Tap an NFC card...");
  }
}

void loop() {
  checkNFC();
  checkRelayTimer();

  if (Serial.available()) {
    String cmd = Serial.readStringUntil('\n');
    cmd.trim();
    cmd.toLowerCase();

    if (cmd == "on")            { relayOn();  relayAutoOffActive = false; Serial.println("Relay ON"); }
    else if (cmd == "off")      { relayOff(); relayAutoOffActive = false; Serial.println("Relay OFF"); }
    else if (cmd == "buzz")     { buzzerPlain(); Serial.println("Buzzer ON"); }
    else if (cmd == "stop")     { buzzerOff();   Serial.println("Buzzer OFF"); }
    else if (cmd == "sos")      { playSOS(); }
    else if (cmd == "nokia")    { playNokia(); }
    else if (cmd == "tempo180") { bpm = 180; Serial.println("Tempo set to 180 BPM"); }
    else if (cmd == "tempo225") { bpm = 225; Serial.println("Tempo set to 225 BPM"); }
    else Serial.println("Unknown command. Use: on, off, buzz, stop, sos, nokia, tempo180, tempo225");
  }
}