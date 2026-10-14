#include <Arduino.h>
#include "esp_camera.h"
#include "board_config.h"
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLE2902.h>
#include <atomic>
#include <algorithm>

static const char *SERVICE_UUID = "d79a5000-8a2c-4b89-a452-79cc982acf15";
static const char *IMAGE_UUID = "d79a5001-8a2c-4b89-a452-79cc982acf15";
static BLECharacteristic *imageCharacteristic;
static BLE2902 *subscription;
static std::atomic<bool> connected(false), restartAdvertising(false), sendFailed(false);
static std::atomic<uint16_t> negotiatedMtu(23);
static std::atomic<bool> nimbleSubscribed(false);
static bool cameraReady = false;
static uint32_t frameId = 0;

class CameraServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer *) override { negotiatedMtu = 23; connected = true; }
  void onDisconnect(BLEServer *) override {
    connected = false;
    negotiatedMtu = 23;
    subscription->setNotifications(false);
    nimbleSubscribed = false;
    restartAdvertising = true;
  }
#if defined(CONFIG_BLUEDROID_ENABLED)
  void onMtuChanged(BLEServer *, esp_ble_gatts_cb_param_t *param) override {
    negotiatedMtu = param->mtu.mtu;
  }
#elif defined(CONFIG_NIMBLE_ENABLED)
  void onMtuChanged(BLEServer *, ble_gap_conn_desc *, uint16_t mtu) override {
    negotiatedMtu = mtu;
  }
#endif
};

class ImageCallbacks : public BLECharacteristicCallbacks {
  void onStatus(BLECharacteristic *, Status status, uint32_t) override {
    if (status != SUCCESS_NOTIFY) sendFailed = true;
  }
#if defined(CONFIG_NIMBLE_ENABLED)
  void onSubscribe(BLECharacteristic *, ble_gap_conn_desc *, uint16_t value) override {
    nimbleSubscribed = (value & 1) != 0;
  }
#endif
};

static bool isSubscribed() {
#if defined(CONFIG_NIMBLE_ENABLED)
  return nimbleSubscribed.load();
#else
  return subscription->getNotifications();
#endif
}

static void writeLE(uint8_t *target, uint32_t value, size_t count) {
  for (size_t i = 0; i < count; ++i) target[i] = (value >> (8 * i)) & 0xff;
}

static bool sendPacket(uint8_t *packet, size_t length) {
  if (!connected || !isSubscribed()) return false;
  sendFailed = false;
  imageCharacteristic->setValue(packet, length);
  imageCharacteristic->notify();
  // Pace the host queue. Notifications have no application-level retransmission.
  delay(2);
  return connected && !sendFailed;
}

static void transmitFrame(camera_fb_t *fb) {
  if (!connected || !isSubscribed() || fb->len > 262144 ||
      fb->width != 320 || fb->height != 240) return;
  const uint32_t id = ++frameId;
  uint8_t packet[244] = {0xBA, 1, 0, 0};
  writeLE(packet + 4, id, 4);
  writeLE(packet + 8, fb->len, 4);
  writeLE(packet + 12, fb->width, 2);
  writeLE(packet + 14, fb->height, 2);
  if (!sendPacket(packet, 16)) return;
  packet[2] = 1;
  const size_t mtu = std::min<size_t>(247, std::max<size_t>(23, negotiatedMtu.load()));
  const size_t chunkSize = mtu - 3 - 12;
  for (size_t offset = 0; offset < fb->len; offset += chunkSize) {
    const size_t count = std::min(chunkSize, fb->len - offset);
    writeLE(packet + 8, offset, 4);
    memcpy(packet + 12, fb->buf + offset, count);
    if (!sendPacket(packet, count + 12)) return;
  }
}

void setup() {
  Serial.begin(115200);
  Serial.setDebugOutput(true);

  delay(2000);

  Serial.println();
  Serial.println("============================");
  Serial.println("BlindAssist ESP32 Starting");
  Serial.println("============================");

  // =========================
  // Camera configuration
  // =========================
  camera_config_t config = {};

  config.ledc_channel = LEDC_CHANNEL_0;
  config.ledc_timer = LEDC_TIMER_0;

  config.pin_d0 = Y2_GPIO_NUM;
  config.pin_d1 = Y3_GPIO_NUM;
  config.pin_d2 = Y4_GPIO_NUM;
  config.pin_d3 = Y5_GPIO_NUM;
  config.pin_d4 = Y6_GPIO_NUM;
  config.pin_d5 = Y7_GPIO_NUM;
  config.pin_d6 = Y8_GPIO_NUM;
  config.pin_d7 = Y9_GPIO_NUM;

  config.pin_xclk = XCLK_GPIO_NUM;
  config.pin_pclk = PCLK_GPIO_NUM;
  config.pin_vsync = VSYNC_GPIO_NUM;
  config.pin_href = HREF_GPIO_NUM;

  config.pin_sccb_sda = SIOD_GPIO_NUM;
  config.pin_sccb_scl = SIOC_GPIO_NUM;

  config.pin_pwdn = PWDN_GPIO_NUM;
  config.pin_reset = RESET_GPIO_NUM;

  config.xclk_freq_hz = 20000000;

  // Follow the working CameraWebServer example
  config.frame_size = FRAMESIZE_QVGA;
  config.pixel_format = PIXFORMAT_JPEG;

  config.grab_mode = CAMERA_GRAB_WHEN_EMPTY;
  config.fb_location = CAMERA_FB_IN_PSRAM;
  config.jpeg_quality = 12;
  config.fb_count = 1;

  // =========================
  // PSRAM configuration
  // =========================
  if (psramFound()) {

    Serial.println("PSRAM found!");

    config.jpeg_quality = 10;
    config.fb_count = 2;
    config.grab_mode = CAMERA_GRAB_LATEST;

  } else {

    Serial.println("PSRAM NOT found!");

    config.frame_size = FRAMESIZE_QVGA;
    config.fb_location = CAMERA_FB_IN_DRAM;
  }

  // =========================
  // Initialize camera
  // =========================
  esp_err_t err = esp_camera_init(&config);

  if (err != ESP_OK) {
    Serial.printf(
      "Camera init failed with error 0x%x\n",
      err
    );
    return;
  }

  // =========================
  // Get camera sensor
  // =========================
  sensor_t *s = esp_camera_sensor_get();

  if (s == nullptr) {
    Serial.println("Failed to get camera sensor!");
    return;
  }

  // Change actual capture resolution to QVGA
  // QVGA = 320 x 240
  s->set_framesize(s, FRAMESIZE_QVGA);

  Serial.println("Camera initialized!");
  Serial.println("Resolution: 320 x 240");
  Serial.println("Format: JPEG");
  cameraReady = true;
  BLEDevice::init("BlindAssist Camera");
  BLEDevice::setMTU(247);
  BLEServer *server = BLEDevice::createServer();
  server->setCallbacks(new CameraServerCallbacks());
  BLEService *service = server->createService(SERVICE_UUID);
  imageCharacteristic = service->createCharacteristic(IMAGE_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  subscription = new BLE2902();
  imageCharacteristic->addDescriptor(subscription);
  imageCharacteristic->setCallbacks(new ImageCallbacks());
  service->start();
  BLEAdvertising *advertising = BLEDevice::getAdvertising();
  advertising->addServiceUUID(SERVICE_UUID);
  advertising->setScanResponse(true);
  advertising->start();
  Serial.println("BLE camera ready; JPEG binary protocol v1 (not JSON)");
}


void loop() {
  if (!cameraReady) { delay(1000); return; }
  if (restartAdvertising.exchange(false)) BLEDevice::startAdvertising();
  const uint32_t started = millis();

  // Capture image
  camera_fb_t *fb = esp_camera_fb_get();

  if (!fb) {
    Serial.println("Camera capture failed!");
    delay(1000);
    return;
  }

  Serial.println();
  Serial.println("-------- New Frame --------");

  Serial.printf(
    "Resolution : %d x %d\n",
    fb->width,
    fb->height
  );

  Serial.printf(
    "JPEG size  : %u bytes\n",
    fb->len
  );

  // Check JPEG start
  if (fb->len >= 2) {

    Serial.printf(
      "JPEG header: %02X %02X\n",
      fb->buf[0],
      fb->buf[1]
    );

    // Check JPEG end
    Serial.printf(
      "JPEG end   : %02X %02X\n",
      fb->buf[fb->len - 2],
      fb->buf[fb->len - 1]
    );
  }

  transmitFrame(fb);

  // Return framebuffer to camera
  esp_camera_fb_return(fb);

  // Target 10 FPS; transfer/capture may take longer than 100 ms.
  const uint32_t elapsed = millis() - started;
  if (elapsed < 100) delay(100 - elapsed);
}
