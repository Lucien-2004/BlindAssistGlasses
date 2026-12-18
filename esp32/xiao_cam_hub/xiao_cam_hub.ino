// xiao_cam_hub: XIAO ESP32S3 Sense firmware for the two-board ClearPath glasses.
//
//   D1 mini (sonar + MPU6050 + compass) ──TCP 8890──▶ XIAO (camera) ──TCP 8888──▶ Android app
//                                        ◀── '1' / '0' = app connected / gone
//   Android app ──TCP 8888 (same connection)──▶ XIAO ──I2S──▶ MAX98357A speaker
//     0x30 AUDIO PCM 16-bit LE mono 16 kHz (the app's speech)   0x31 AUDIO_STOP (drop queued audio)
//   Built-in PDM mic ──▶ XIAO ──TCP 8888──▶ Android app
//     app sends 0x32 MIC_START / 0x33 MIC_STOP; glasses send 0x40 MIC (PCM 16-bit LE mono 16 kHz)
//
// The XIAO streams camera JPEGs (0x01) and forwards every sensor packet it receives from the
// D1 mini (0x10, 0x20, 0x21, 0x22, 0x23) to the app unchanged, so the app needs no change.
// Packet format: docs/esp32_protocol.md. D1 mini firmware: esp32/d1mini_sensors.
//
// App: 影像來源 > 眼鏡（Wi-Fi）> leave the IP blank (phone) or type the IP printed below (emulator).
// Arduino IDE: board "XIAO_ESP32S3", Tools > PSRAM > "OPI PSRAM". Serial Monitor 115200.

#include <WiFi.h>
#include <WiFiUdp.h>
#include <math.h>
#include <ESP_I2S.h>
#include "esp_camera.h"
#include "config.h"

// XIAO ESP32S3 Sense camera pins (same as camera_pins.h CAMERA_MODEL_XIAO_ESP32S3).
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
static const uint8_t TYPE_AUDIO      = 0x30;   // app -> glasses
static const uint8_t TYPE_AUDIO_STOP = 0x31;   // app -> glasses
static const uint8_t TYPE_MIC_START  = 0x32;   // app -> glasses
static const uint8_t TYPE_MIC_STOP   = 0x33;   // app -> glasses
static const uint8_t TYPE_MIC        = 0x40;   // glasses -> app
static const uint16_t NO_ECHO = 0xFFFF;
static const uint32_t AUDIO_RATE = 16000;

WiFiServer appServer(TCP_PORT);
WiFiServer sensorServer(SENSOR_PORT);
WiFiClient app;
WiFiClient sensor;   // the D1 mini
WiFiUDP udp;
bool cameraOk = false;
bool appConnected = false;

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
  if (!psramFound()) {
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

// ===================================== Speaker ====================================
// Single-producer (loop, from the app) / single-consumer (audioTask) ring buffer of samples.

I2SClass i2s(I2S_NUM_1);   // speaker; I2S0 is the only port with PDM RX, kept for the mic
bool speakerOk = false;
static int16_t* ring = nullptr;
static size_t ringCap = 0;                 // in samples
static volatile size_t ringHead = 0;       // written only by the producer
static volatile size_t ringTail = 0;       // written only by the consumer
static volatile bool clearReq = false;     // AUDIO_STOP: consumer jumps to clearTo
static volatile size_t clearTo = 0;
uint32_t audioBytes = 0;                   // received from the app, for [status]

static size_t ringFree() { return (ringTail + ringCap - ringHead - 1) % ringCap; }

static void ringPush(const uint8_t* pcm, uint32_t bytes) {
  if (!ring) return;
  size_t n = bytes / 2, room = ringFree();
  if (n > room) n = room;                  // buffer full: drop the rest
  size_t h = ringHead;
  for (size_t i = 0; i < n; i++) {
    ring[h] = (int16_t)(pcm[2 * i] | pcm[2 * i + 1] << 8);
    h = (h + 1) % ringCap;
  }
  ringHead = h;
}

static void ringClear() { clearTo = ringHead; clearReq = true; }

static void audioTask(void*) {
  const int FRAMES = 256;                  // 16 ms
  static int16_t out[FRAMES * 2];
  for (;;) {
    if (clearReq) { ringTail = clearTo; clearReq = false; }
    size_t t = ringTail, h = ringHead;
    int n = 0;
    while (n < FRAMES && t != h) {
      int32_t v = (int32_t)ring[t] * SPEAKER_VOLUME / 100;
      out[2 * n] = out[2 * n + 1] = (int16_t)v;   // same sound on L and R (MAX98357A plays (L+R)/2)
      t = (t + 1) % ringCap;
      n++;
    }
    ringTail = t;
    for (int i = n; i < FRAMES; i++) out[2 * i] = out[2 * i + 1] = 0;   // silence, no buzz
    i2s.write((uint8_t*)out, sizeof out);  // blocks until DMA has room: paces the loop
  }
}

static void beep(int ms, int hz) {
  size_t n = AUDIO_RATE * ms / 1000;
  uint8_t pcm[2 * 160];
  for (size_t i = 0; i < n; ) {
    int k = 0;
    for (; k < 160 && i < n; k++, i++) {
      int16_t v = (int16_t)(8000 * sinf(2 * PI * hz * i / AUDIO_RATE));
      pcm[2 * k] = v & 0xFF; pcm[2 * k + 1] = (v >> 8) & 0xFF;
    }
    ringPush(pcm, 2 * k);
  }
}

static bool initSpeaker() {
  ringCap = (size_t)AUDIO_RATE * AUDIO_BUFFER_SECONDS;
  ring = psramFound() ? (int16_t*)ps_malloc(ringCap * 2) : nullptr;
  if (!ring) { ringCap = AUDIO_RATE * 2; ring = (int16_t*)malloc(ringCap * 2); }   // 2 s without PSRAM
  if (!ring) { Serial.println("Speaker: no memory for the audio buffer"); return false; }
  i2s.setPins(SPK_BCLK, SPK_LRC, SPK_DIN);
  if (!i2s.begin(I2S_MODE_STD, AUDIO_RATE, I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO)) {
    Serial.println("Speaker: I2S init failed");
    return false;
  }
  xTaskCreatePinnedToCore(audioTask, "audio", 4096, nullptr, 3, nullptr, 0);
  Serial.printf("Speaker OK (MAX98357A on D0/D1/D2, %u s buffer)\n", (unsigned)(ringCap / AUDIO_RATE));
  return true;
}

// =================================== Microphone ===================================
// micTask always drains the PDM mic; while the app asked for it (micOn) the 100 ms blocks go into
// a small queue that loop() sends to the app (only loop() writes to the app socket).

I2SClass mic(I2S_NUM_0);
bool micOk = false;
static volatile bool micOn = false;
static const int MIC_BLOCK = 1600;            // samples = 100 ms
static const int MIC_SLOTS = 8;               // 0.8 s of slack if Wi-Fi stalls
static int16_t micBlocks[MIC_SLOTS][MIC_BLOCK];
static volatile int micHead = 0, micTail = 0; // SPSC: micTask writes head, loop writes tail
uint32_t micBlocksSent = 0;

// Loudness of the latest blocks (after gain), for the Serial Monitor.
static volatile float micLevelSumSq = 0;
static volatile uint32_t micLevelBlocks = 0;
static volatile int micLevelPeak = 0;
static volatile uint32_t micBlocksRead = 0;

// Serial test 'r': record LOCAL_REC_SECONDS from the mic, then play it on the speaker.
static const int LOCAL_REC_SECONDS = 3;
static int16_t* localBuf = nullptr;
static volatile int localRecPos = -1;          // -1 = idle; < size = recording
static volatile bool localRecDone = false;

static void micTask(void*) {
  static int16_t raw[MIC_BLOCK];
  static int16_t block[MIC_BLOCK];
  float dc = 0;
  bool dcPrimed = false;
  for (;;) {
    size_t got = mic.readBytes((char*)raw, sizeof raw);   // blocks ~100 ms
    int n = got / 2;
    if (n <= 0) { vTaskDelay(1); continue; }
    micBlocksRead++;
    if (!dcPrimed) { dc = raw[0]; dcPrimed = true; }
    // The DC filter runs all the time, so a recording does not start with the offset still in it
    // (that made the app's noise calibration think the room was loud and miss the speech).
    uint64_t sumSq = 0;
    int peak = 0;
    for (int i = 0; i < MIC_BLOCK; i++) {
      float s = i < n ? raw[i] : dc;
      dc += 0.001f * (s - dc);
      int32_t v = (int32_t)((s - dc) * MIC_GAIN);
      int16_t o = v > 32767 ? 32767 : v < -32768 ? -32768 : (int16_t)v;
      block[i] = o;
      sumSq += (int32_t)o * o;
      if (abs(o) > peak) peak = abs(o);
    }
    micLevelSumSq += (float)sumSq / MIC_BLOCK;
    micLevelBlocks++;
    if (peak > micLevelPeak) micLevelPeak = peak;

    if (localRecPos >= 0 && localBuf) {
      int size = AUDIO_RATE * LOCAL_REC_SECONDS;
      int k = min(MIC_BLOCK, size - localRecPos);
      memcpy(localBuf + localRecPos, block, k * 2);
      localRecPos += k;
      if (localRecPos >= size) { localRecPos = -1; localRecDone = true; }
    }

    if (!micOn) continue;
    int next = (micHead + 1) % MIC_SLOTS;
    if (next == micTail) continue;            // queue full: drop this block
    memcpy(micBlocks[micHead], block, sizeof block);
    micHead = next;
  }
}

// Prints the mic loudness since the last call: rms / peak after MIC_GAIN.
// The app counts speech from about rms 400; silence is usually well below 100.
static void printMicLevel(const char* tag) {
  uint32_t blocks = micLevelBlocks;
  float sum = micLevelSumSq;
  int peak = micLevelPeak;
  micLevelBlocks = 0; micLevelSumSq = 0; micLevelPeak = 0;
  Serial.printf("%s mic rms=%d peak=%d (blocks read %u)\n", tag,
                blocks ? (int)sqrtf(sum / blocks) : 0, peak, (unsigned)micBlocksRead);
}

static void startLocalRecording() {
  if (!micOk) { Serial.println("No mic"); return; }
  if (!localBuf) localBuf = (int16_t*)ps_malloc(AUDIO_RATE * LOCAL_REC_SECONDS * 2);
  if (!localBuf) { Serial.println("No memory for the test recording"); return; }
  printMicLevel("before:");
  Serial.printf(">> Recording %d s... talk to the glasses now\n", LOCAL_REC_SECONDS);
  localRecDone = false;
  localRecPos = 0;
}

static void finishLocalRecording() {
  if (!localRecDone) return;
  localRecDone = false;
  printMicLevel(">> Recorded:");
  Serial.println(">> Playing it back on the speaker");
  ringPush((const uint8_t*)localBuf, AUDIO_RATE * LOCAL_REC_SECONDS * 2);
}

static bool initMic() {
  mic.setPinsPdmRx(MIC_CLK, MIC_DATA);
  if (!mic.begin(I2S_MODE_PDM_RX, AUDIO_RATE, I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_MONO)) {
    Serial.println("Mic: PDM init failed");
    return false;
  }
  xTaskCreatePinnedToCore(micTask, "mic", 4096, nullptr, 2, nullptr, 0);
  Serial.println("Mic OK (built-in PDM, GPIO42/41)");
  return true;
}

static void micStart() {
  micTail = micHead; micOn = true;
  printMicLevel(">> Mic ON (app is recording), level just before:");
}
static void micStop() {
  if (micOn) {
    Serial.printf(">> Mic OFF (%u blocks sent)\n", (unsigned)micBlocksSent);
    printMicLevel("   level while recording:");
  }
  micOn = false; micBlocksSent = 0;
}

// ================================ Sending to the app ==============================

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

static void tellSensor() {   // let the D1 mini know whether the app is connected
  if (sensor && sensor.connected()) sensor.write(appConnected ? '1' : '0');
}

// Packets the app sends to the glasses (audio). Same framing as everything else.
struct AppParser {
  uint8_t head[7];
  int headN = 0;
  uint8_t payload[8192];
  uint32_t len = 0, got = 0;
  bool skip = false;   // payload too big for the buffer: read and drop it
} fromApp;

static void onAppPacket(uint8_t type, const uint8_t* p, uint32_t len) {
  if (type == TYPE_AUDIO) { audioBytes += len; ringPush(p, len); }
  else if (type == TYPE_AUDIO_STOP) ringClear();
  else if (type == TYPE_MIC_START) { if (micOk) micStart(); }
  else if (type == TYPE_MIC_STOP) micStop();
}

static void pumpApp() {
  static uint8_t buf[1024];
  while (app.available()) {
    int n = app.read(buf, sizeof buf);
    if (n <= 0) break;
    for (int i = 0; i < n; i++) {
      uint8_t b = buf[i];
      AppParser& r = fromApp;
      if (r.headN < 7) {
        if (r.headN == 0 && b != 0xBA) continue;
        if (r.headN == 1 && b != 0xC1) { r.headN = (b == 0xBA) ? 1 : 0; continue; }
        r.head[r.headN++] = b;
        if (r.headN < 7) continue;
        r.len = r.head[3] | r.head[4] << 8 | (uint32_t)r.head[5] << 16 | (uint32_t)r.head[6] << 24;
        r.got = 0;
        if (r.len > 512 * 1024) { r.headN = 0; continue; }   // garbage header: resync
        r.skip = r.len > sizeof r.payload;
      } else {
        if (!r.skip) r.payload[r.got] = b;
        r.got++;
      }
      if (r.headN == 7 && r.got == r.len) {
        r.headN = 0;
        if (!r.skip) onAppPacket(r.head[2], r.payload, r.len);
      }
    }
  }
}

static void dropApp(const char* why) {
  Serial.printf(">> App disconnected (%s)\n", why);
  app.stop();
  appConnected = false;
  fromApp.headN = 0;
  ringClear();   // the speech was for that app
  micStop();
  tellSensor();
}

// ================================ Receiving from the D1 mini =======================

// Same framing as the app protocol: 0xBA 0xC1 | type | len uint32 LE | payload.
struct Parser {
  uint8_t head[7];
  int headN = 0;
  uint8_t payload[32];
  uint32_t len = 0, got = 0;
} rx;

uint32_t lastSensorPacket = 0;
uint32_t sensorPackets = 0;
// Latest values, only for the Serial status line.
uint16_t lastSonar = NO_ECHO;
float lastHeading = NAN, lastX = 0, lastY = 0;

static bool forwardable(uint8_t t) {
  return t == TYPE_ULTRASONIC || t == TYPE_FALL || t == TYPE_IMU || t == TYPE_OBSTACLE || t == TYPE_HEADING;
}

// Returns false when forwarding to the app failed.
static bool onSensorPacket(uint8_t type, const uint8_t* p, uint32_t len) {
  lastSensorPacket = millis();
  sensorPackets++;
  if (type == TYPE_ULTRASONIC && len >= 4) lastSonar = p[2] | p[3] << 8;
  if (type == TYPE_HEADING && len >= 4) memcpy(&lastHeading, p, 4);
  if (type == TYPE_IMU && len >= 8) { memcpy(&lastX, p, 4); memcpy(&lastY, p + 4, 4); }
  if (type == TYPE_FALL) Serial.println("!! FALL from D1 mini -> app");
  if (type == TYPE_OBSTACLE && len >= 2) Serial.printf("!! OBSTACLE %u cm from D1 mini -> app\n", p[0] | p[1] << 8);
  if (!appConnected || !forwardable(type)) return true;
  return sendPacket(type, p, len);
}

static bool pumpSensor() {
  while (sensor.available()) {
    int b = sensor.read();
    if (b < 0) break;
    if (rx.headN < 7) {
      if (rx.headN == 0 && b != 0xBA) continue;
      if (rx.headN == 1 && b != 0xC1) { rx.headN = (b == 0xBA) ? 1 : 0; continue; }
      rx.head[rx.headN++] = (uint8_t)b;
      if (rx.headN == 7) {
        rx.len = rx.head[3] | rx.head[4] << 8 | (uint32_t)rx.head[5] << 16 | (uint32_t)rx.head[6] << 24;
        rx.got = 0;
        if (rx.len > sizeof rx.payload) { rx.headN = 0; continue; }   // bad packet: resync
      } else continue;
    } else {
      rx.payload[rx.got++] = (uint8_t)b;
    }
    if (rx.headN == 7 && rx.got == rx.len) {
      rx.headN = 0;
      if (!onSensorPacket(rx.head[2], rx.payload, rx.len)) return false;
    }
  }
  return true;
}

// ================================ Wi-Fi ===========================================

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
  Serial.printf("Connecting to Wi-Fi \"%s\"", WIFI_SSID);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  for (int i = 0; i < 40 && WiFi.status() != WL_CONNECTED; i++) { delay(250); Serial.print('.'); }
  Serial.println();
  if (WiFi.status() == WL_CONNECTED) {
    Serial.println("==============================================");
    Serial.printf(" XIAO IP = %s   (app port %u, D1 mini port %u)\n",
                  WiFi.localIP().toString().c_str(), TCP_PORT, SENSOR_PORT);
    Serial.println(" App: 影像來源 > 眼鏡（Wi-Fi） > blank (phone) or this IP (emulator)");
    Serial.println("==============================================");
  } else {
    Serial.printf("Wi-Fi NOT connected (status %d). Hotspot must be 2.4 GHz. Retrying.\n", WiFi.status());
  }
}

// ===================================== setup / loop ================================

void setup() {
  Serial.begin(115200);
  unsigned long t0 = millis();
  while (!Serial && millis() - t0 < 4000) delay(10);
  delay(300);
  Serial.println("\n===== xiao_cam_hub: camera + relay for the D1 mini sensors =====");

  cameraOk = initCamera();
  if (!cameraOk) Serial.println("Camera error -> still relaying the D1 mini sensors, no images");

  micOk = initMic();      // first: it needs I2S0
  speakerOk = initSpeaker();
  if (speakerOk && STARTUP_BEEP) beep(150, 1000);

  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);
  WiFi.setAutoReconnect(true);
  connectWifi();
  appServer.begin();
  appServer.setNoDelay(true);
  sensorServer.begin();
  sensorServer.setNoDelay(true);
  udp.begin(BEACON_PORT);
}

void loop() {
  static uint32_t lastBeacon = 0, lastFrame = 0, lastKeepAlive = 0, lastWifiTry = 0, lastStatus = 0;
  static uint32_t lastMicLevel = 0;
  uint32_t now = millis();

  // ---- Serial Monitor: r = record 3 s and play it back (mic + speaker test, no app needed),
  //      l = print the mic level now ----
  if (Serial.available()) {
    int c = tolower(Serial.read());
    if (c == 'r') startLocalRecording();
    else if (c == 'l') printMicLevel("now:");
  }
  finishLocalRecording();
  if (micOn && now - lastMicLevel >= 1000) { lastMicLevel = now; printMicLevel("   recording:"); }

  if (WiFi.status() != WL_CONNECTED) {
    appConnected = false;
    if (now - lastWifiTry > 5000) { lastWifiTry = now; connectWifi(); }
    delay(50);
    return;
  }

  if (now - lastBeacon > 1000) { lastBeacon = now; sendBeacon(); }

  // ---- D1 mini link (a new connection replaces the old one) ----
  WiFiClient s = sensorServer.accept();
  if (s) {
    if (sensor) sensor.stop();
    sensor = s;
    sensor.setNoDelay(true);
    rx.headN = 0;
    Serial.printf(">> D1 mini linked from %s\n", sensor.remoteIP().toString().c_str());
    tellSensor();
  }
  if (sensor && !sensor.connected()) {
    Serial.println(">> D1 mini link lost");
    sensor.stop();
  }

  // ---- App link (a new app replaces the old one) ----
  WiFiClient incoming = appServer.accept();
  if (incoming) {
    if (app) app.stop();
    app = incoming;
    app.setNoDelay(true);
    appConnected = true;
    fromApp.headN = 0;
    Serial.printf(">> App connected from %s\n", app.remoteIP().toString().c_str());
    tellSensor();
  }
  if (appConnected && !app.connected()) dropApp("connection lost");

  // ---- Status line every 2 s: shows that D1 mini data arrives ----
  if (now - lastStatus > 2000) {
    lastStatus = now;
    bool d1 = sensor && sensor.connected();
    Serial.printf("[status] app=%s  D1 mini=%s  packets=%u  sonar=%s  heading=%.0f  x=%.2f y=%.2f  audio=%u KB  (XIAO IP %s)\n",
                  appConnected ? "yes" : "no", d1 ? "linked" : "no", sensorPackets,
                  lastSonar == NO_ECHO ? "none" : String(lastSonar).c_str(),
                  lastHeading, lastX, lastY, (unsigned)(audioBytes / 1024), WiFi.localIP().toString().c_str());
  }

  if (sensor && sensor.connected() && !pumpSensor()) { dropApp("forward sensor failed"); return; }

  if (!appConnected) { delay(5); return; }

  pumpApp();   // speech from the app -> speaker

  // ---- Microphone blocks -> app ----
  while (micTail != micHead) {
    bool ok = sendPacket(TYPE_MIC, micBlocks[micTail], MIC_BLOCK * 2);
    micTail = (micTail + 1) % MIC_SLOTS;
    micBlocksSent++;
    if (!ok) { dropApp("send mic failed"); return; }
  }

  // ---- No D1 mini data: keep the app alive with "no echo" sonar ----
  if (now - lastSensorPacket > SENSOR_SILENT_MS && now - lastKeepAlive >= 120) {
    lastKeepAlive = now;
    uint16_t cm[3] = {NO_ECHO, NO_ECHO, NO_ECHO};
    if (!sendPacket(TYPE_ULTRASONIC, cm, sizeof cm)) { dropApp("send keep-alive failed"); return; }
  }

  // ---- Camera ----
  if (cameraOk && now - lastFrame >= 1000 / TARGET_FPS) {
    lastFrame = now;
    camera_fb_t* fb = esp_camera_fb_get();
    if (!fb) { Serial.println("Capture failed"); return; }
    bool ok = sendPacket(TYPE_JPEG_LEFT, fb->buf, fb->len);
    esp_camera_fb_return(fb);
    if (!ok) { dropApp("send image failed"); return; }
  }
  delay(1);
}
