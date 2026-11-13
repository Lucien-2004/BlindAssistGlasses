// esp32-cam: firmware GOP cho kinh ClearPath (Seeed XIAO ESP32S3 Sense).
// Gop tu 4 project:
//   - BlindAssistGlasses/esp32/BlindAssist_ESP32 (+ clearpath_glasses): camera 320x240 JPEG
//   - BlindAssistGlasses/esp32/mid_sonar_test: sonar giua TRIG D6 / ECHO D7
//   - BlindAssistGlasses/esp32/imu_compass_test (+ compass_direction_test): MPU6050 + la ban
//   - diedao: phat hien nga, GIU NGUYEN cach hoat dong (chi chay khi app da ket noi,
//     y doi > 0.6 g trong 0.2 s -> "ops ops ops" + goi FALL 0x20, goi IMU 0x21 moi 0.1 s)
//
// App ket noi giong kinh: app > 影像來源 > 眼鏡（Wi-Fi） > de trong IP (tu tim qua beacon)
// hoac nhap IP in ra o Serial (cong TCP 8888).
// Goi tin: 0xBA 0xC1 | type | do dai uint32 LE | payload
//   0x01 JPEG camera            0x10 sonar 3 x uint16 cm (trai, giua, phai; 0xFFFF = khong co)
//   0x20 FALL  float32 (g)      0x21 IMU  float32 x, y (g)
//   0x22 OBSTACLE uint16 cm (MOI): vat lai gan sonar -> app noi 「前方有障礙物，請小心」
//   0x23 HEADING float32 do (0 = Bac, 90 = Dong...) + uint8 huong 0=Bac 1=Dong 2=Nam 3=Tay (MOI)
//        -> app gui huong cua ESP (khong phai cua dien thoai) len server
//
// Arduino IDE: board "XIAO_ESP32S3", Tools > PSRAM > "OPI PSRAM", Tools > USB CDC On Boot: Enabled.
// Serial Monitor 115200. Lenh: n / e / s / w = ghi lai huong la ban (dat kinh nam ngang, quay ve
// huong do roi go chu); c = xoa; p = in gia tri do hien tai.

#include <WiFi.h>
#include <WiFiUdp.h>
#include <Wire.h>
#include <math.h>
#include "esp_camera.h"
#include "config.h"

// Chan camera XIAO ESP32S3 Sense (giong camera_pins.h CAMERA_MODEL_XIAO_ESP32S3).
#define PWDN_GPIO_NUM  -1
#define RESET_GPIO_NUM -1
#define XCLK_GPIO_NUM  10
#define SIOD_GPIO_NUM  40
#define SIOC_GPIO_NUM  39
#define Y9_GPIO_NUM    48
#define Y8_GPIO_NUM    11
#define Y7_GPIO_NUM    12
#define Y6_GPIO_NUM    14
#define Y5_GPIO_NUM    16
#define Y4_GPIO_NUM    18
#define Y3_GPIO_NUM    17
#define Y2_GPIO_NUM    15
#define VSYNC_GPIO_NUM 38
#define HREF_GPIO_NUM  47
#define PCLK_GPIO_NUM  13

static const uint8_t TYPE_JPEG_LEFT  = 0x01;
static const uint8_t TYPE_ULTRASONIC = 0x10;
static const uint8_t TYPE_FALL       = 0x20;
static const uint8_t TYPE_IMU        = 0x21;
static const uint8_t TYPE_OBSTACLE   = 0x22;
static const uint8_t TYPE_HEADING    = 0x23;
static const uint16_t NO_ECHO = 0xFFFF;

WiFiServer server(TCP_PORT);
WiFiClient app;
WiFiUDP udp;
bool cameraOk = false;

// ===================================== Camera =====================================

static bool initCamera() {
  camera_config_t c = {};
  c.ledc_channel = LEDC_CHANNEL_0;
  c.ledc_timer = LEDC_TIMER_0;
  c.pin_d0 = Y2_GPIO_NUM; c.pin_d1 = Y3_GPIO_NUM; c.pin_d2 = Y4_GPIO_NUM; c.pin_d3 = Y5_GPIO_NUM;
  c.pin_d4 = Y6_GPIO_NUM; c.pin_d5 = Y7_GPIO_NUM; c.pin_d6 = Y8_GPIO_NUM; c.pin_d7 = Y9_GPIO_NUM;
  c.pin_xclk = XCLK_GPIO_NUM; c.pin_pclk = PCLK_GPIO_NUM;
  c.pin_vsync = VSYNC_GPIO_NUM; c.pin_href = HREF_GPIO_NUM;
  c.pin_sccb_sda = SIOD_GPIO_NUM; c.pin_sccb_scl = SIOC_GPIO_NUM;
  c.pin_pwdn = PWDN_GPIO_NUM; c.pin_reset = RESET_GPIO_NUM;
  c.xclk_freq_hz = 20000000;
  c.pixel_format = PIXFORMAT_JPEG;
  c.frame_size = FRAME_SIZE;
  c.jpeg_quality = JPEG_QUALITY;
  c.fb_count = 2;
  c.fb_location = CAMERA_FB_IN_PSRAM;
  c.grab_mode = CAMERA_GRAB_LATEST;
  if (!psramFound()) {   // giong BlindAssist_ESP32: khong co PSRAM thi dung DRAM
    Serial.println("PSRAM NOT found! (Tools > PSRAM > OPI PSRAM)");
    c.fb_count = 1;
    c.fb_location = CAMERA_FB_IN_DRAM;
    c.grab_mode = CAMERA_GRAB_WHEN_EMPTY;
  }
  esp_err_t err = esp_camera_init(&c);
  if (err != ESP_OK) {
    Serial.printf("Camera init failed: 0x%x\n", err);
    return false;
  }
  Serial.println("Camera OK: 320 x 240 JPEG");
  return true;
}

// ===================================== Sonar ======================================

static volatile uint16_t sonarCm[SONAR_COUNT];

static uint16_t measureCm(int trig, int echo) {
  digitalWrite(trig, LOW);  delayMicroseconds(4);
  digitalWrite(trig, HIGH); delayMicroseconds(12);
  digitalWrite(trig, LOW);
  unsigned long us = pulseIn(echo, HIGH, (unsigned long)SONAR_MAX_CM * 58UL + 2000UL);
  if (us == 0) return NO_ECHO;
  uint32_t cm = us / 58;
  return (cm == 0 || cm > SONAR_MAX_CM) ? NO_ECHO : (uint16_t)cm;
}

static void sonarTask(void*) {
  for (;;) {
    for (int i = 0; i < SONAR_COUNT; i++) {
      sonarCm[i] = SONAR_TRIG[i] < 0 ? NO_ECHO : measureCm(SONAR_TRIG[i], SONAR_ECHO[i]);
      vTaskDelay(pdMS_TO_TICKS(10));
    }
    vTaskDelay(pdMS_TO_TICKS(30));
  }
}

// ================================ I2C: MPU6050 + la ban =============================

uint8_t mpu = 0;
enum Compass { NONE, QMC5883L, QMC5883P, HMC5883L } compass = NONE;
int i2cSda = -1, i2cScl = -1;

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

// Giong diedao: thu GPIO4/5 roi GPIO5/6.
bool findMpu(int sda, int scl) {
  Wire.end();
  Wire.begin(sda, scl, 100000);
  for (uint8_t a : {(uint8_t)0x68, (uint8_t)0x69}) {
    uint8_t who;
    if (rd(a, 0x75, &who, 1)) {
      mpu = a; i2cSda = sda; i2cScl = scl;
      wr(a, 0x6B, 0x00);  // danh thuc
      wr(a, 0x1C, 0x00);  // +-2 g
      Serial.printf("Tim thay MPU6050 o 0x%02X, SDA=GPIO%d SCL=GPIO%d\n", a, sda, scl);
      return true;
    }
  }
  return false;
}

bool setupCompassOnce() {
  if (present(0x0D)) { wr(0x0D, 0x0B, 0x01); wr(0x0D, 0x09, 0x1D); compass = QMC5883L; Serial.println("La ban QMC5883L (0x0D)"); return true; }
  if (present(0x2C)) { wr(0x2C, 0x29, 0x06); wr(0x2C, 0x0B, 0x08); wr(0x2C, 0x0A, 0xCD); compass = QMC5883P; Serial.println("La ban QMC5883P (0x2C)"); return true; }
  if (present(0x1E)) { wr(0x1E, 0x00, 0x70); wr(0x1E, 0x01, 0x20); wr(0x1E, 0x02, 0x00); compass = HMC5883L; Serial.println("La ban HMC5883L (0x1E)"); return true; }
  return false;
}

void setupCompass() {
  if (setupCompassOnce()) return;
  if (mpu) {   // GY-87/GY-86: la ban nam sau MPU6050, bat bypass
    wr(mpu, 0x6A, 0x00);
    wr(mpu, 0x37, 0x02);
    delay(10);
    if (setupCompassOnce()) return;
  }
  Serial.println("KHONG tim thay la ban (0x0D / 0x2C / 0x1E) -> khong gui huong cho app");
}

bool readRawHeading(float* h) {
  uint8_t b[6]; int16_t x, y;
  if (compass == QMC5883L) { if (!rd(0x0D, 0x00, b, 6)) return false; x = b[1] << 8 | b[0]; y = b[3] << 8 | b[2]; }
  else if (compass == QMC5883P) { if (!rd(0x2C, 0x01, b, 6)) return false; x = b[1] << 8 | b[0]; y = b[3] << 8 | b[2]; }
  else if (compass == HMC5883L) { if (!rd(0x1E, 0x03, b, 6)) return false; x = b[0] << 8 | b[1]; y = b[4] << 8 | b[5]; }
  else return false;
  if (x == 0 && y == 0) return false;
  float v = atan2f(y, x) * 180 / PI; if (v < 0) v += 360;
  *h = v;
  return true;
}

// Gia tri tho cua 4 huong da do (N, E, S, W). NAN = chua do.
float ref[4] = {COMPASS_REF_N, COMPASS_REF_E, COMPASS_REF_S, COMPASS_REF_W};
const char* DIR_VN[4] = {"BAC", "DONG", "NAM", "TAY"};

static float wrap360(float a) { while (a < 0) a += 360; while (a >= 360) a -= 360; return a; }

// Doi gia tri tho -> huong that (0 = Bac, 90 = Dong, 180 = Nam, 270 = Tay),
// noi suy giua 4 diem da do (la ban gan loa / khung kinh bi lech khong deu).
float trueHeading(float raw) {
  for (int i = 0; i < 4; i++) if (isnan(ref[i])) return raw;   // chua do du -> dung gia tri tho
  for (int i = 0; i < 4; i++) {
    float a = ref[i], b = ref[(i + 1) % 4];
    float span = wrap360(b - a);
    float d = wrap360(raw - a);
    if (span > 1 && d <= span) return wrap360(i * 90 + d / span * 90);
  }
  return raw;   // 4 diem khong theo thu tu N->E->S->W: do lai
}

uint8_t directionIndex(float heading) { return (uint8_t)(((int)((heading + 45) / 90)) % 4); }

// ================================ IMU task (core 1) ===============================
// Doc MPU6050 moi 20 ms (giong diedao) tren task rieng de gui anh khong lam lech cua so 0.2 s.

static volatile bool appConnected = false;
static volatile bool resetFall = false;
static volatile bool fallPending = false;
static volatile float fallJump = 0;
static volatile float imuX = 0, imuY = 0;
static volatile float headingDeg = NAN;
static volatile float headingRaw = NAN;
SemaphoreHandle_t i2cLock;

static void imuTask(void*) {
  const int N = WINDOW_MS / 20;
  float yHist[N];
  int yCount = 0, yPos = 0;
  unsigned long lastFall = 0, lastCompass = 0, lastErr = 0;
  for (;;) {
    vTaskDelay(pdMS_TO_TICKS(20));
    xSemaphoreTake(i2cLock, portMAX_DELAY);
    if (compass != NONE && millis() - lastCompass >= 100) {
      lastCompass = millis();
      float raw;
      if (readRawHeading(&raw)) { headingRaw = raw; headingDeg = trueHeading(raw); }
    }
    uint8_t b[6];
    bool ok = mpu && rd(mpu, 0x3B, b, 6);
    xSemaphoreGive(i2cLock);

    if (resetFall) { yCount = 0; resetFall = false; }
    if (!mpu) continue;
    if (!ok) { if (millis() - lastErr > 1000) { lastErr = millis(); Serial.println("Doc MPU6050 loi"); } continue; }
    float x = (int16_t)(b[0] << 8 | b[1]) / 16384.0f;
    float y = (int16_t)(b[2] << 8 | b[3]) / 16384.0f;
    imuX = x; imuY = y;
    if (!appConnected) continue;   // giong diedao: chi phat hien nga khi app da ket noi

    float lo = y, hi = y;
    for (int i = 0; i < yCount; i++) { lo = min(lo, yHist[i]); hi = max(hi, yHist[i]); }
    yHist[yPos] = y; yPos = (yPos + 1) % N; if (yCount < N) yCount++;

    if (hi - lo > Y_JUMP_G && millis() - lastFall > COOLDOWN_MS) {
      lastFall = millis();
      fallJump = hi - lo;
      fallPending = true;
      Serial.printf("ops ops ops   (y thay doi %.2f g trong %d ms)\n", hi - lo, WINDOW_MS);
    }
  }
}

// ================================ Wi-Fi + goi tin =================================

static bool writeAll(const uint8_t* data, uint32_t len) {
  uint32_t sent = 0, lastProgress = millis();
  while (sent < len) {
    size_t n = app.write(data + sent, len - sent);
    if (n > 0) { sent += n; lastProgress = millis(); continue; }
    if (!app.connected() || millis() - lastProgress > SEND_STALL_MS) return false;
    delay(5);
  }
  return true;
}

static bool sendPacket(uint8_t type, const void* data, uint32_t len) {
  if (!app || !app.connected()) return false;
  uint8_t head[7] = {0xBA, 0xC1, type,
                     (uint8_t)len, (uint8_t)(len >> 8), (uint8_t)(len >> 16), (uint8_t)(len >> 24)};
  return writeAll(head, 7) && (len == 0 || writeAll((const uint8_t*)data, len));
}

static void sendBeacon() {
  char msg[24];
  int n = snprintf(msg, sizeof msg, "CLEARPATH %d", TCP_PORT);
  IPAddress targets[2] = {WiFi.gatewayIP(), IPAddress(255, 255, 255, 255)};
  for (IPAddress& ip : targets) {
    udp.beginPacket(ip, BEACON_PORT);
    udp.write((const uint8_t*)msg, n);
    udp.endPacket();
  }
}

static void connectWifi() {
  if (WiFi.status() == WL_CONNECTED) return;
  WiFi.disconnect();
  delay(100);
  Serial.printf("Ket noi Wi-Fi \"%s\"", WIFI_SSID);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  for (int i = 0; i < 40 && WiFi.status() != WL_CONNECTED; i++) { delay(250); Serial.print('.'); }
  Serial.println();
  if (WiFi.status() == WL_CONNECTED) {
    Serial.println("==============================================");
    Serial.printf(" IP cua ESP = %s   (cong %u)\n", WiFi.localIP().toString().c_str(), TCP_PORT);
    Serial.println(" Tren app: 影像來源 > 眼鏡（Wi-Fi） > de TRONG (tu tim) hoac nhap IP nay > OK");
    Serial.println("==============================================");
  } else {
    Serial.printf("Wi-Fi CHUA ket noi (status %d). Hotspot phai la 2.4 GHz. Se thu lai.\n", WiFi.status());
  }
}

static void dropApp(const char* why) {
  Serial.printf(">> App ngat ket noi (%s). Tam dung phat hien nga.\n", why);
  app.stop();
  appConnected = false;
}

// ================================ Lenh Serial (la ban) ============================

static void printRefs() {
  Serial.print("La ban (gia tri tho):");
  for (int i = 0; i < 4; i++) {
    if (isnan(ref[i])) Serial.printf("  %s=?", DIR_VN[i]); else Serial.printf("  %s=%.0f", DIR_VN[i], ref[i]);
  }
  Serial.println();
}

static void handleSerial() {
  if (!Serial.available()) return;
  int c = tolower(Serial.read());
  int idx = c == 'n' ? 0 : c == 'e' ? 1 : c == 's' ? 2 : c == 'w' ? 3 : -1;
  if (idx >= 0) {
    if (compass == NONE) { Serial.println("Khong co la ban"); return; }
    float sx = 0, sy = 0; int n = 0;
    for (int i = 0; i < 10; i++) {
      float h; bool ok;
      xSemaphoreTake(i2cLock, portMAX_DELAY); ok = readRawHeading(&h); xSemaphoreGive(i2cLock);
      if (ok) { sx += cosf(h * PI / 180); sy += sinf(h * PI / 180); n++; }
      delay(30);
    }
    if (n) {
      ref[idx] = wrap360(atan2f(sy, sx) * 180 / PI);
      Serial.printf(">> da ghi %s = %.1f  (ghi lai so nay vao config.h COMPASS_REF_* de giu sau khi khoi dong lai)\n", DIR_VN[idx], ref[idx]);
    }
    printRefs();
  } else if (c == 'c') {
    for (int i = 0; i < 4; i++) ref[i] = NAN;
    Serial.println(">> da xoa 4 huong");
  } else if (c == 'p') {
    printRefs();
    Serial.printf("tho=%.1f  huong=%.1f (%s)  sonar giua=%u cm  x=%.2f y=%.2f\n", headingRaw, headingDeg,
                  isnan(headingDeg) ? "?" : DIR_VN[directionIndex(headingDeg)], sonarCm[1], imuX, imuY);
  }
}

// ===================================== setup / loop ================================

void setup() {
  Serial.begin(115200);
  unsigned long t0 = millis();
  while (!Serial && millis() - t0 < 4000) delay(10);
  delay(300);
  Serial.println("\n===== esp32-cam: camera + sonar + nga + la ban =====");

  i2cLock = xSemaphoreCreateMutex();
  for (int i = 0; i < SONAR_COUNT; i++) {
    sonarCm[i] = NO_ECHO;
    if (SONAR_TRIG[i] < 0) continue;
    pinMode(SONAR_TRIG[i], OUTPUT);
    digitalWrite(SONAR_TRIG[i], LOW);
    pinMode(SONAR_ECHO[i], INPUT);
  }

  cameraOk = initCamera();
  if (!cameraOk) Serial.println("Camera loi -> van chay sonar / nga / la ban, khong gui anh");

  if (!findMpu(SDA_A, SCL_A) && !findMpu(SDA_B, SCL_B)) {
    Serial.println("KHONG tim thay MPU6050 (da thu GPIO4/5 va GPIO5/6). Kiem tra day SDA/SCL, 3V3, GND.");
    Wire.end();
    Wire.begin(SDA_B, SCL_B, 100000);   // van tim la ban tren D4/D5
  }
  setupCompass();
  printRefs();

  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);
  WiFi.setAutoReconnect(true);
  connectWifi();
  server.begin();
  server.setNoDelay(true);
  udp.begin(BEACON_PORT);

  xTaskCreatePinnedToCore(sonarTask, "sonar", 4096, nullptr, 1, nullptr, 0);
  // Core 1 (cung core voi loop): khong chen vao pulseIn cua sonar tren core 0.
  xTaskCreatePinnedToCore(imuTask, "imu", 4096, nullptr, 2, nullptr, 1);
}

void loop() {
  static uint32_t lastBeacon = 0, lastFrame = 0, lastSonar = 0, lastImu = 0, lastHeading = 0;
  static uint32_t lastWifiTry = 0, lastWait = 0, lastObstacle = 0;
  uint32_t now = millis();

  handleSerial();

  // ---- Sonar: vat lai gan -> bao (Serial) va gui OBSTACLE cho app ----
  uint16_t mid = sonarCm[1];
  bool close = mid != NO_ECHO && mid < OBSTACLE_CM;
  bool obstacleNow = false;
  // It phai cach nhau OBSTACLE_REPEAT_MS: sonar hay mat tieng vong mot lan (65535), neu bao lai
  // ngay khi "gan lai" thi se lap lien tuc.
  if (close && now - lastObstacle >= OBSTACLE_REPEAT_MS) {
    lastObstacle = now;
    obstacleNow = true;
    Serial.printf("!! Co chuong ngai vat truoc mat ban, hay can than (%u cm)\n", mid);
  }

  if (WiFi.status() != WL_CONNECTED) {
    if (appConnected) appConnected = false;
    if (now - lastWifiTry > 5000) { lastWifiTry = now; connectWifi(); }
    delay(50);
    return;
  }

  if (now - lastBeacon > 1000) { lastBeacon = now; sendBeacon(); }   // giong diedao: luon phat

  // App moi luon thay app cu (accept(): nhan ca app chua gui gi).
  WiFiClient incoming = server.accept();
  if (incoming) {
    if (app) app.stop();
    app = incoming;
    app.setNoDelay(true);
    resetFall = true;      // bat dau lai, tranh bao nga nham
    fallPending = false;
    appConnected = true;
    Serial.printf(">> App da ket noi tu %s. Bat dau phat hien nga.\n", app.remoteIP().toString().c_str());
  }
  if (appConnected && !app.connected()) dropApp("mat ket noi");

  if (!appConnected) {
    if (now - lastWait > 2000) {
      lastWait = now;
      Serial.printf("Dang cho app ket noi... (IP ESP = %s, cong %u)\n", WiFi.localIP().toString().c_str(), TCP_PORT);
    }
    delay(20);
    return;
  }

  // ---- Nga: uu tien cao nhat ----
  if (fallPending) {
    fallPending = false;
    float jump = fallJump;
    if (sendPacket(TYPE_FALL, &jump, 4)) Serial.println("  -> da gui FALL cho app");
    else { dropApp("gui FALL that bai"); return; }
  }

  if (obstacleNow) {
    if (sendPacket(TYPE_OBSTACLE, &mid, 2)) Serial.println("  -> da gui OBSTACLE cho app");
    else { dropApp("gui OBSTACLE that bai"); return; }
  }

  if (now - lastImu >= IMU_EVERY_MS) {   // giu ket noi (app ngat neu 5 s khong co du lieu)
    lastImu = now;
    float xy[2] = {imuX, imuY};
    if (!sendPacket(TYPE_IMU, xy, sizeof xy)) { dropApp("gui IMU that bai"); return; }
  }

  if (now - lastHeading >= HEADING_EVERY_MS && !isnan(headingDeg)) {
    lastHeading = now;
    uint8_t p[5];
    float h = headingDeg;
    memcpy(p, &h, 4);
    p[4] = directionIndex(h);
    if (!sendPacket(TYPE_HEADING, p, 5)) { dropApp("gui HEADING that bai"); return; }
  }

  if (now - lastSonar >= SONAR_INTERVAL_MS) {
    lastSonar = now;
    uint16_t cm[SONAR_COUNT];
    for (int i = 0; i < SONAR_COUNT; i++) cm[i] = sonarCm[i];
    if (!sendPacket(TYPE_ULTRASONIC, cm, sizeof cm)) { dropApp("gui sonar that bai"); return; }
  }

  if (cameraOk && now - lastFrame >= 1000 / TARGET_FPS) {
    lastFrame = now;
    camera_fb_t* fb = esp_camera_fb_get();
    if (!fb) { Serial.println("Chup anh loi"); return; }
    bool ok = sendPacket(TYPE_JPEG_LEFT, fb->buf, fb->len);
    esp_camera_fb_return(fb);
    if (!ok) { dropApp("gui anh that bai"); return; }
  }
  delay(1);
}
