// d1mini_sensors: Wemos D1 mini (ESP8266) sensor board for the ClearPath glasses.
//
// Reads the centre ultrasonic sensor, MPU6050 (fall detection) and HMC5883L (heading), and sends
// the results over Wi-Fi (TCP) to the XIAO ESP32S3 camera board (xiao_cam_hub), which forwards
// them to the phone app together with the camera images.
//
//   D1 mini ──TCP 8890──▶ XIAO ESP32S3 ──TCP 8888──▶ Android app
//            ◀── 1 byte: '1' = app connected, '0' = app gone (fall detection only runs while '1')
//
// Packets are the app's own format (docs/esp32_protocol.md):
//   0xBA 0xC1 | type | length uint32 LE | payload
//   0x10 sonar 3 x uint16 cm (left, centre, right; 0xFFFF = no echo)
//   0x20 FALL float32 g   0x21 IMU float32 x, y   0x22 OBSTACLE uint16 cm
//   0x23 HEADING float32 degrees + uint8 (0 N, 1 E, 2 S, 3 W)
//
// Arduino IDE: install "esp8266 by ESP8266 Community", board "LOLIN(WEMOS) D1 R2 & mini".
// Serial Monitor 115200. Commands: n / e / s / w = record compass direction, c = clear, p = print.

#include <ESP8266WiFi.h>
#include <WiFiUdp.h>
#include <Wire.h>
#include <math.h>
#include "config.h"

static const uint8_t TYPE_ULTRASONIC = 0x10;
static const uint8_t TYPE_FALL       = 0x20;
static const uint8_t TYPE_IMU        = 0x21;
static const uint8_t TYPE_OBSTACLE   = 0x22;
static const uint8_t TYPE_HEADING    = 0x23;
static const uint16_t NO_ECHO = 0xFFFF;

WiFiClient hub;
WiFiUDP udp;
IPAddress hubIp;
bool hubIpKnown = false;
bool appOn = false;   // told by the XIAO

// ===================================== Sonar ======================================

uint16_t sonarCm = NO_ECHO;

uint16_t measureCm() {
  digitalWrite(SONAR_TRIG, LOW);  delayMicroseconds(4);
  digitalWrite(SONAR_TRIG, HIGH); delayMicroseconds(12);
  digitalWrite(SONAR_TRIG, LOW);
  unsigned long us = pulseIn(SONAR_ECHO, HIGH, (unsigned long)SONAR_MAX_CM * 58UL + 2000UL);
  if (us == 0) return NO_ECHO;
  uint32_t cm = us / 58;
  return (cm == 0 || cm > SONAR_MAX_CM) ? NO_ECHO : (uint16_t)cm;
}

// ================================ I2C: MPU6050 + compass ============================

uint8_t mpu = 0;
enum Compass { NONE, QMC5883L, QMC5883P, HMC5883L } compass = NONE;

bool wr(uint8_t a, uint8_t r, uint8_t v) {
  Wire.beginTransmission(a); Wire.write(r); Wire.write(v);
  return Wire.endTransmission() == 0;
}
bool rd(uint8_t a, uint8_t r, uint8_t* b, int n) {
  Wire.beginTransmission(a); Wire.write(r);
  if (Wire.endTransmission(false) != 0) return false;
  if (Wire.requestFrom((int)a, n) != n) return false;
  for (int i = 0; i < n; i++) b[i] = Wire.read();
  return true;
}
bool present(uint8_t a) { Wire.beginTransmission(a); return Wire.endTransmission() == 0; }

void setupMpu() {
  for (uint8_t a : {(uint8_t)0x68, (uint8_t)0x69}) {
    uint8_t who;
    if (rd(a, 0x75, &who, 1)) {
      mpu = a;
      wr(a, 0x6B, 0x00);  // wake up
      wr(a, 0x1C, 0x00);  // +-2 g
      Serial.printf("MPU6050 found at 0x%02X\n", a);
      return;
    }
  }
  Serial.println("MPU6050 NOT found - check SDA=D2, SCL=D1, 3V3, GND");
}

bool setupCompassOnce() {
  if (present(0x1E)) { wr(0x1E, 0x00, 0x70); wr(0x1E, 0x01, 0x20); wr(0x1E, 0x02, 0x00); compass = HMC5883L; Serial.println("Compass HMC5883L (0x1E)"); return true; }
  // Many "HMC5883L" boards actually carry a QMC chip.
  if (present(0x0D)) { wr(0x0D, 0x0B, 0x01); wr(0x0D, 0x09, 0x1D); compass = QMC5883L; Serial.println("Compass QMC5883L (0x0D)"); return true; }
  if (present(0x2C)) { wr(0x2C, 0x29, 0x06); wr(0x2C, 0x0B, 0x08); wr(0x2C, 0x0A, 0xCD); compass = QMC5883P; Serial.println("Compass QMC5883P (0x2C)"); return true; }
  return false;
}

void setupCompass() {
  if (setupCompassOnce()) return;
  if (mpu) {   // GY-86/GY-87: compass behind the MPU6050, enable bypass
    wr(mpu, 0x6A, 0x00);
    wr(mpu, 0x37, 0x02);
    delay(10);
    if (setupCompassOnce()) return;
  }
  Serial.println("Compass NOT found (0x1E / 0x0D / 0x2C) - no heading sent");
}

bool readRawHeading(float* h) {
  uint8_t b[6]; int16_t x, y;
  if (compass == HMC5883L) { if (!rd(0x1E, 0x03, b, 6)) return false; x = b[0] << 8 | b[1]; y = b[4] << 8 | b[5]; }
  else if (compass == QMC5883L) { if (!rd(0x0D, 0x00, b, 6)) return false; x = b[1] << 8 | b[0]; y = b[3] << 8 | b[2]; }
  else if (compass == QMC5883P) { if (!rd(0x2C, 0x01, b, 6)) return false; x = b[1] << 8 | b[0]; y = b[3] << 8 | b[2]; }
  else return false;
  if (x == 0 && y == 0) return false;
  float v = atan2f(y, x) * 180 / PI; if (v < 0) v += 360;
  *h = v;
  return true;
}

float ref[4] = {COMPASS_REF_N, COMPASS_REF_E, COMPASS_REF_S, COMPASS_REF_W};
const char* DIR_NAME[4] = {"N", "E", "S", "W"};

float wrap360(float a) { while (a < 0) a += 360; while (a >= 360) a -= 360; return a; }

// Raw reading -> true heading (0 = N, 90 = E ...), interpolated between the 4 measured points.
float trueHeading(float raw) {
  for (int i = 0; i < 4; i++) if (isnan(ref[i])) return raw;
  for (int i = 0; i < 4; i++) {
    float a = ref[i], b = ref[(i + 1) % 4];
    float span = wrap360(b - a);
    float d = wrap360(raw - a);
    if (span > 1 && d <= span) return wrap360(i * 90 + d / span * 90);
  }
  return raw;
}

uint8_t directionIndex(float heading) { return (uint8_t)(((int)((heading + 45) / 90)) % 4); }

// ================================ IMU + fall detection ============================

const int N_HIST = WINDOW_MS / 20;
float yHist[N_HIST];
int yCount = 0, yPos = 0;
float imuX = 0, imuY = 0;
float headingRaw = NAN, headingDeg = NAN;
bool fallPending = false;
float fallJump = 0;
uint32_t lastFall = 0;

void readImu() {
  uint8_t b[6];
  if (!mpu || !rd(mpu, 0x3B, b, 6)) return;
  imuX = (int16_t)(b[0] << 8 | b[1]) / 16384.0f;
  imuY = (int16_t)(b[2] << 8 | b[3]) / 16384.0f;
  if (!appOn) return;   // like diedao: detect falls only while the app is connected

  float lo = imuY, hi = imuY;
  for (int i = 0; i < yCount; i++) { lo = min(lo, yHist[i]); hi = max(hi, yHist[i]); }
  yHist[yPos] = imuY; yPos = (yPos + 1) % N_HIST; if (yCount < N_HIST) yCount++;

  if (hi - lo > Y_JUMP_G && millis() - lastFall > COOLDOWN_MS) {
    lastFall = millis();
    fallJump = hi - lo;
    fallPending = true;
    Serial.printf("FALL! (y changed %.2f g within %d ms)\n", hi - lo, WINDOW_MS);
  }
}

// ================================ Wi-Fi + link to XIAO ============================

void connectWifi() {
  Serial.printf("Connecting to Wi-Fi \"%s\"", WIFI_SSID);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  for (int i = 0; i < 40 && WiFi.status() != WL_CONNECTED; i++) { delay(250); Serial.print('.'); }
  Serial.println();
  if (WiFi.status() == WL_CONNECTED)
    Serial.printf("Wi-Fi OK, D1 mini IP = %s\n", WiFi.localIP().toString().c_str());
  else
    Serial.println("Wi-Fi NOT connected (hotspot must be 2.4 GHz). Retrying.");
}

// Listen for the XIAO's beacon "CLEARPATH <port>".
void listenBeacon() {
  int n = udp.parsePacket();
  if (n <= 0) return;
  char msg[32];
  int len = udp.read(msg, sizeof msg - 1);
  msg[len < 0 ? 0 : len] = 0;
  if (strncmp(msg, "CLEARPATH ", 10) != 0) return;
  if (!hubIpKnown || hubIp != udp.remoteIP()) {
    hubIp = udp.remoteIP();
    hubIpKnown = true;
    Serial.printf("Found XIAO at %s (beacon)\n", hubIp.toString().c_str());
  }
}

void dropHub(const char* why) {
  Serial.printf(">> Link to XIAO lost (%s)\n", why);
  hub.stop();
  appOn = false;
}

bool sendPacket(uint8_t type, const void* data, uint32_t len) {
  if (!hub.connected()) return false;
  uint8_t pkt[7 + 16];
  if (len > 16) return false;
  pkt[0] = 0xBA; pkt[1] = 0xC1; pkt[2] = type;
  pkt[3] = (uint8_t)len; pkt[4] = (uint8_t)(len >> 8); pkt[5] = (uint8_t)(len >> 16); pkt[6] = (uint8_t)(len >> 24);
  memcpy(pkt + 7, data, len);
  return hub.write(pkt, 7 + len) == 7 + len;   // one write = one TCP segment (NoDelay)
}

// ================================ Serial commands (compass) =======================

void printRefs() {
  Serial.print("Compass refs (raw):");
  for (int i = 0; i < 4; i++) {
    if (isnan(ref[i])) Serial.printf("  %s=?", DIR_NAME[i]); else Serial.printf("  %s=%.0f", DIR_NAME[i], ref[i]);
  }
  Serial.println();
}

void handleSerial() {
  if (!Serial.available()) return;
  int c = tolower(Serial.read());
  int idx = c == 'n' ? 0 : c == 'e' ? 1 : c == 's' ? 2 : c == 'w' ? 3 : -1;
  if (idx >= 0) {
    if (compass == NONE) { Serial.println("No compass"); return; }
    float sx = 0, sy = 0; int n = 0;
    for (int i = 0; i < 10; i++) {
      float h;
      if (readRawHeading(&h)) { sx += cosf(h * PI / 180); sy += sinf(h * PI / 180); n++; }
      delay(30);
    }
    if (n) {
      ref[idx] = wrap360(atan2f(sy, sx) * 180 / PI);
      Serial.printf(">> recorded %s = %.1f (copy into config.h COMPASS_REF_* to keep it)\n", DIR_NAME[idx], ref[idx]);
    }
    printRefs();
  } else if (c == 'c') {
    for (int i = 0; i < 4; i++) ref[i] = NAN;
    Serial.println(">> cleared the 4 directions");
  } else if (c == 'p') {
    printRefs();
    Serial.printf("raw=%.1f heading=%.1f (%s)  sonar=%u cm  x=%.2f y=%.2f  XIAO=%s app=%s\n",
                  headingRaw, headingDeg, isnan(headingDeg) ? "?" : DIR_NAME[directionIndex(headingDeg)],
                  sonarCm, imuX, imuY, hub.connected() ? "linked" : "no", appOn ? "on" : "off");
  }
}

// ===================================== setup / loop ================================

void setup() {
  Serial.begin(115200);
  delay(300);
  Serial.println("\n===== d1mini_sensors: sonar + fall + compass -> XIAO =====");

  pinMode(SONAR_TRIG, OUTPUT);
  digitalWrite(SONAR_TRIG, LOW);
  pinMode(SONAR_ECHO, INPUT);

  Wire.begin(I2C_SDA, I2C_SCL);
  Wire.setClock(100000);
  setupMpu();
  setupCompass();
  printRefs();

  if (strlen(XIAO_IP) > 0 && hubIp.fromString(XIAO_IP)) {
    hubIpKnown = true;
    Serial.printf("XIAO IP from config.h: %s\n", XIAO_IP);
  }

  WiFi.mode(WIFI_STA);
  WiFi.setSleepMode(WIFI_NONE_SLEEP);
  WiFi.setAutoReconnect(true);
  connectWifi();
  udp.begin(BEACON_PORT);
}

void loop() {
  static uint32_t lastImuRead = 0, lastCompass = 0, lastSonarRead = 0;
  static uint32_t lastImuSend = 0, lastHeadingSend = 0, lastSonarSend = 0, lastObstacle = 0;
  static uint32_t lastHubTry = 0, lastWifiTry = 0, lastStatus = 0;
  uint32_t now = millis();

  handleSerial();

  // ---- Sensors ----
  if (now - lastImuRead >= 20) { lastImuRead = now; readImu(); }
  if (compass != NONE && now - lastCompass >= 100) {
    lastCompass = now;
    float raw;
    if (readRawHeading(&raw)) { headingRaw = raw; headingDeg = trueHeading(raw); }
  }
  if (now - lastSonarRead >= SONAR_INTERVAL_MS) { lastSonarRead = now; sonarCm = measureCm(); }

  bool obstacleNow = false;
  if (sonarCm != NO_ECHO && sonarCm < OBSTACLE_CM && now - lastObstacle >= OBSTACLE_REPEAT_MS) {
    lastObstacle = now;
    obstacleNow = true;
    Serial.printf("!! Obstacle ahead (%u cm)\n", sonarCm);
  }

  // ---- Wi-Fi ----
  if (WiFi.status() != WL_CONNECTED) {
    if (hub.connected()) dropHub("Wi-Fi lost");
    if (now - lastWifiTry > 5000) { lastWifiTry = now; connectWifi(); }
    delay(10);
    return;
  }
  listenBeacon();

  // ---- Link to XIAO ----
  if (!hub.connected()) {
    if (appOn) dropHub("closed");
    if (now - lastStatus > 3000) {
      lastStatus = now;
      if (!hubIpKnown) Serial.println("Waiting for the XIAO beacon... (or set XIAO_IP in config.h)");
    }
    if (hubIpKnown && now - lastHubTry > 2000) {
      lastHubTry = now;
      hub.setTimeout(1000);
      if (hub.connect(hubIp, XIAO_SENSOR_PORT)) {
        hub.setNoDelay(true);
        Serial.printf(">> Linked to XIAO %s:%d\n", hubIp.toString().c_str(), XIAO_SENSOR_PORT);
      } else {
        Serial.printf("Cannot reach XIAO %s:%d, retrying\n", hubIp.toString().c_str(), XIAO_SENSOR_PORT);
      }
    }
    delay(5);
    return;
  }

  // Messages from the XIAO: '1' = app connected, '0' = app gone.
  while (hub.available()) {
    int c = hub.read();
    if (c == '1' && !appOn) { appOn = true; yCount = 0; fallPending = false; Serial.println(">> App connected (via XIAO): fall detection ON"); }
    if (c == '0' && appOn)  { appOn = false; Serial.println(">> App gone: fall detection OFF"); }
  }

  // ---- Send to XIAO ----
  if (fallPending) {
    fallPending = false;
    float j = fallJump;
    if (!sendPacket(TYPE_FALL, &j, 4)) { dropHub("send FALL failed"); return; }
  }
  if (obstacleNow) {
    uint16_t cm = sonarCm;
    if (!sendPacket(TYPE_OBSTACLE, &cm, 2)) { dropHub("send OBSTACLE failed"); return; }
  }
  if (now - lastImuSend >= IMU_EVERY_MS) {
    lastImuSend = now;
    float xy[2] = {imuX, imuY};
    if (!sendPacket(TYPE_IMU, xy, sizeof xy)) { dropHub("send IMU failed"); return; }
  }
  if (now - lastHeadingSend >= HEADING_EVERY_MS && !isnan(headingDeg)) {
    lastHeadingSend = now;
    uint8_t p[5];
    float h = headingDeg;
    memcpy(p, &h, 4);
    p[4] = directionIndex(h);
    if (!sendPacket(TYPE_HEADING, p, 5)) { dropHub("send HEADING failed"); return; }
  }
  if (now - lastSonarSend >= SONAR_INTERVAL_MS) {
    lastSonarSend = now;
    uint16_t cm[3] = {NO_ECHO, sonarCm, NO_ECHO};   // only the centre sensor is fitted
    if (!sendPacket(TYPE_ULTRASONIC, cm, sizeof cm)) { dropHub("send sonar failed"); return; }
  }
  delay(1);
}
