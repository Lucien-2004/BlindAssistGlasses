#include <Arduino.h>
#include "esp_camera.h"
#include "board_config.h"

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
  camera_config_t config;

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
  config.frame_size = FRAMESIZE_UXGA;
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

    config.frame_size = FRAMESIZE_SVGA;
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
}


void loop() {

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

  // Return framebuffer to camera
  esp_camera_fb_return(fb);

  // Test at approximately 1 FPS
  delay(1000);
}