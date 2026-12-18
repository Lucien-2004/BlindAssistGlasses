// d1mini_sensors: settings for the Wemos D1 mini (ESP8266) sensor board.
// Wiring: 線路圖/D1Mini_Sensor_Wiring.png
#pragma once

// ---- Wi-Fi: the SAME 2.4 GHz hotspot as the XIAO glasses ------------------------------------
// Put the real values in secrets.h next to this file:
//   #define WIFI_SSID     "MyHotspot"
//   #define WIFI_PASSWORD "password"
#if __has_include("secrets.h")
#include "secrets.h"
#endif
#ifndef WIFI_SSID
#define WIFI_SSID     "YOUR_HOTSPOT_NAME"
#define WIFI_PASSWORD "YOUR_HOTSPOT_PASSWORD"
#endif

// ---- Link to the XIAO (camera board) -------------------------------------------------------
// Leave XIAO_IP empty to find the XIAO by its UDP beacon "CLEARPATH 8888" (port 8889).
// If the hotspot does not pass broadcasts between devices, type the XIAO's IP here.
#define XIAO_IP          ""
#define XIAO_SENSOR_PORT 8890   // must match SENSOR_PORT in xiao_cam_hub/config.h
#define BEACON_PORT      8889

// ---- Pins (D1 mini) ------------------------------------------------------------------------
// I2C: SDA = D2 (GPIO4), SCL = D1 (GPIO5) — MPU6050 + HMC5883L share the bus.
#define I2C_SDA 4
#define I2C_SCL 5
// Centre ultrasonic: TRIG = D6 (GPIO12), ECHO = D7 (GPIO13) through the 10k/20k divider.
#define SONAR_TRIG 12
#define SONAR_ECHO 13
#define SONAR_MAX_CM      400
#define SONAR_INTERVAL_MS 120

// ---- Obstacle warning ----------------------------------------------------------------------
#define OBSTACLE_CM        100    // closer than this -> OBSTACLE (0x22) -> app says 「前方有障礙物，請小心」
#define OBSTACLE_REPEAT_MS 3000

// ---- Fall detection (same as esp32-cam / diedao) -------------------------------------------
#define Y_JUMP_G     0.6f   // y changes more than 0.6 g ...
#define WINDOW_MS    200    // ... within 0.2 s -> fall
#define COOLDOWN_MS  2000
#define IMU_EVERY_MS 100

// ---- Compass calibration: raw readings when facing N, E, S, W ------------------------------
// Copied from esp32-cam; the D1 mini is mounted differently, so re-measure:
// lay the glasses flat, face each direction, type n / e / s / w in the Serial Monitor (115200),
// then copy the printed numbers here. NAN = use the raw heading.
#define COMPASS_REF_N 200
#define COMPASS_REF_E 274
#define COMPASS_REF_S 23
#define COMPASS_REF_W 130
#define HEADING_EVERY_MS 500
