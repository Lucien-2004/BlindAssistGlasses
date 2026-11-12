// ClearPath AI glasses firmware — Seeed Studio XIAO ESP32S3 Sense.
//
// Streams 320×240 JPEG frames from the onboard camera and ultrasonic distances to the
// ClearPath Android app over Wi-Fi, using the packet format in docs/esp32_protocol.md.
//
// Arduino IDE: board "XIAO_ESP32S3", Tools → PSRAM → "OPI PSRAM" (required for the camera).
// Settings (hotspot name/password, sensor pins) live in config.h.

#include <WiFi.h>
#include <WiFiUdp.h>
#include "esp_camera.h"
#include "config.h"

// XIAO ESP32S3 Sense camera pins (OV2640 / OV3660 on the Sense expansion board).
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

// Packet types (docs/esp32_protocol.md).
static const uint8_t TYPE_JPEG_LEFT = 0x01;
static const uint8_t TYPE_ULTRASONIC = 0x10;
static const uint16_t NO_ECHO = 0xFFFF;

WiFiServer server(TCP_PORT);
WiFiClient phone;
WiFiUDP udp;

// Written by the sonar task on core 0, read by the streaming loop.
static volatile uint16_t sonarCm[SONAR_COUNT];

// ---------------------------------------------------------------------------------------------

static bool initCamera() {
  camera_config_t c = {};
  c.ledc_channel = LEDC_CHANNEL_0;
  c.ledc_timer = LEDC_TIMER_0;
  c.pin_d0 = Y2_GPIO_NUM;
  c.pin_d1 = Y3_GPIO_NUM;
  c.pin_d2 = Y4_GPIO_NUM;
  c.pin_d3 = Y5_GPIO_NUM;
  c.pin_d4 = Y6_GPIO_NUM;
  c.pin_d5 = Y7_GPIO_NUM;
  c.pin_d6 = Y8_GPIO_NUM;
  c.pin_d7 = Y9_GPIO_NUM;
  c.pin_xclk = XCLK_GPIO_NUM;
  c.pin_pclk = PCLK_GPIO_NUM;
  c.pin_vsync = VSYNC_GPIO_NUM;
  c.pin_href = HREF_GPIO_NUM;
  c.pin_sccb_sda = SIOD_GPIO_NUM;
  c.pin_sccb_scl = SIOC_GPIO_NUM;
  c.pin_pwdn = PWDN_GPIO_NUM;
  c.pin_reset = RESET_GPIO_NUM;
  c.xclk_freq_hz = 20000000;
  c.pixel_format = PIXFORMAT_JPEG;
  c.frame_size = FRAME_SIZE;
  c.jpeg_quality = JPEG_QUALITY;
  c.fb_count = 2;
  c.fb_location = CAMERA_FB_IN_PSRAM;
  c.grab_mode = CAMERA_GRAB_LATEST;  // always send the newest frame, never a stale one

  esp_err_t err = esp_camera_init(&c);
  if (err != ESP_OK) {
    Serial.printf("Camera init failed: 0x%x (is PSRAM set to OPI?)\n", err);
    return false;
  }
  return true;
}

// Measures one sensor; returns centimetres or NO_ECHO.
static uint16_t measureCm(int trig, int echo) {
  digitalWrite(trig, LOW);
  delayMicroseconds(2);
  digitalWrite(trig, HIGH);
  delayMicroseconds(10);
  digitalWrite(trig, LOW);
  // Sound travels ~58 µs per cm out and back.
  unsigned long us = pulseIn(echo, HIGH, (unsigned long)SONAR_MAX_CM * 58UL + 2000UL);
  if (us == 0) return NO_ECHO;
  uint32_t cm = us / 58;
  return (cm == 0 || cm > SONAR_MAX_CM) ? NO_ECHO : (uint16_t)cm;
}

// Fires the sensors one after another (never together, to avoid cross-talk).
static void sonarTask(void*) {
  for (;;) {
    for (int i = 0; i < SONAR_COUNT; i++) {
      sonarCm[i] = SONAR_TRIG[i] < 0 ? NO_ECHO : measureCm(SONAR_TRIG[i], SONAR_ECHO[i]);
      vTaskDelay(pdMS_TO_TICKS(10));  // let echoes die down before the next sensor
    }
    // With only one sensor fitted the loop is short; keep >= 60 ms between pings of the same
    // sensor so it does not hear the previous ping's late echo.
    vTaskDelay(pdMS_TO_TICKS(30));
  }
}

// write() returning 0 often only means the send buffer is momentarily full (a Wi-Fi hiccup, e.g.
// while the wearer turns their head and frames get bigger), not that the phone is gone. Keep
// trying until SEND_STALL_MS without progress; only then treat the link as dropped.
static bool writeAll(const uint8_t* data, uint32_t len) {
  uint32_t sent = 0;
  uint32_t lastProgress = millis();
  while (sent < len) {
    size_t n = phone.write(data + sent, len - sent);
    if (n > 0) {
      sent += n;
      lastProgress = millis();
      continue;
    }
    if (!phone.connected() || millis() - lastProgress > SEND_STALL_MS) return false;
    delay(5);
  }
  return true;
}

static bool sendPacket(uint8_t type, const uint8_t* data, uint32_t len) {
  uint8_t header[7] = {0xBA, 0xC1, type,
                       (uint8_t)len, (uint8_t)(len >> 8), (uint8_t)(len >> 16), (uint8_t)(len >> 24)};
  return writeAll(header, sizeof(header)) && writeAll(data, len);
}

// Tells the phone where we are: "CLEARPATH <port>" to the hotspot (gateway) and to broadcast.
static void sendBeacon() {
  char msg[24];
  int n = snprintf(msg, sizeof(msg), "CLEARPATH %d", TCP_PORT);
  IPAddress targets[2] = {WiFi.gatewayIP(), IPAddress(255, 255, 255, 255)};
  for (IPAddress& ip : targets) {
    udp.beginPacket(ip, BEACON_PORT);
    udp.write((const uint8_t*)msg, n);
    udp.endPacket();
  }
}

// Says why a connection failed, and which networks the glasses can actually see, so a wrong
// name, a 5 GHz-only hotspot or a wrong password is obvious from the Serial Monitor.
static void explainWifiFailure(wl_status_t status) {
  if (status == WL_NO_SSID_AVAIL) {
    Serial.printf("  \"%s\" not found. It must be 2.4 GHz, switched on and nearby; the name is case-sensitive.\n", WIFI_SSID);
  } else if (status == WL_CONNECT_FAILED) {
    Serial.println("  Network found but the connection was refused: check the password in secrets.h.");
  } else {
    Serial.printf("  Status %d (no answer from the network yet).\n", (int)status);
  }
  int n = WiFi.scanNetworks();
  Serial.printf("  2.4 GHz networks the glasses can see (%d):\n", n);
  for (int i = 0; i < n && i < 15; i++) {
    Serial.printf("    \"%s\"  signal %d dBm%s\n", WiFi.SSID(i).c_str(), WiFi.RSSI(i),
                  WiFi.SSID(i) == WIFI_SSID ? "  <- this one" : "");
  }
  WiFi.scanDelete();
}

static void connectWifi() {
  if (WiFi.status() == WL_CONNECTED) return;
  // Stop the previous attempt first, or ESP32 refuses with "sta is connecting, cannot set config".
  WiFi.disconnect();
  delay(100);
  Serial.printf("Connecting to Wi-Fi \"%s\"", WIFI_SSID);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  for (int i = 0; i < 40 && WiFi.status() != WL_CONNECTED; i++) {
    delay(250);
    Serial.print('.');
  }
  wl_status_t status = WiFi.status();
  if (status == WL_CONNECTED) {
    Serial.printf("\nWi-Fi OK, IP %s\n", WiFi.localIP().toString().c_str());
  } else {
    Serial.println("\nWi-Fi not available yet, will retry");
    explainWifiFailure(status);
  }
}

// ---------------------------------------------------------------------------------------------

void setup() {
  Serial.begin(115200);
  delay(500);
  Serial.println("ClearPath glasses starting");

  for (int i = 0; i < SONAR_COUNT; i++) {
    sonarCm[i] = NO_ECHO;
    if (SONAR_TRIG[i] < 0) continue;  // sensor not fitted
    pinMode(SONAR_TRIG[i], OUTPUT);
    digitalWrite(SONAR_TRIG[i], LOW);
    pinMode(SONAR_ECHO[i], INPUT);
    sonarCm[i] = NO_ECHO;
  }

  if (!initCamera()) {
    delay(3000);
    ESP.restart();
  }

  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);  // power save adds large latency spikes to streaming
  WiFi.setAutoReconnect(true);
  connectWifi();

  server.begin();
  server.setNoDelay(true);
  xTaskCreatePinnedToCore(sonarTask, "sonar", 4096, nullptr, 1, nullptr, 0);
}

void loop() {
  static uint32_t lastBeacon = 0, lastFrame = 0, lastSonar = 0, lastWifiTry = 0;
  uint32_t now = millis();

  if (WiFi.status() != WL_CONNECTED) {
    if (now - lastWifiTry > 5000) {
      lastWifiTry = now;
      connectWifi();
    }
    delay(50);
    return;
  }

  // A new connection always wins: after the phone reconnects, the old socket may still look
  // "connected" until a write fails.
  WiFiClient incoming = server.accept();
  if (incoming) {
    if (phone) phone.stop();
    phone = incoming;
    phone.setNoDelay(true);
    Serial.printf("Phone connected from %s\n", phone.remoteIP().toString().c_str());
  }
  if (!phone || !phone.connected()) {
    if (now - lastBeacon > 1000) {
      lastBeacon = now;
      sendBeacon();
    }
    delay(20);
    return;
  }

  if (now - lastSonar >= SONAR_INTERVAL_MS) {
    lastSonar = now;
    uint16_t cm[SONAR_COUNT];
    for (int i = 0; i < SONAR_COUNT; i++) cm[i] = sonarCm[i];  // ESP32 is little-endian, as the protocol wants
    if (!sendPacket(TYPE_ULTRASONIC, (const uint8_t*)cm, sizeof(cm))) {
      Serial.println("Phone disconnected");
      phone.stop();
      return;
    }
  }

  if (now - lastFrame >= 1000 / TARGET_FPS) {
    lastFrame = now;
    camera_fb_t* fb = esp_camera_fb_get();
    if (!fb) {
      Serial.println("Frame capture failed");
      return;
    }
    bool ok = sendPacket(TYPE_JPEG_LEFT, fb->buf, fb->len);
    esp_camera_fb_return(fb);
    if (!ok) {
      Serial.println("Phone disconnected");
      phone.stop();
    }
  }
  delay(1);
}
