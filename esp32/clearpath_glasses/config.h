// ClearPath AI glasses — settings for the Seeed Studio XIAO ESP32S3 Sense.
#pragma once

// ---- Wi-Fi --------------------------------------------------------------------------------
// Turn on the phone's personal hotspot and put its name/password here. The phone app finds the
// glasses automatically (UDP beacon), so the glasses' IP does not need to be known.
// Note: the ESP32-S3 only supports 2.4 GHz — set the hotspot band to 2.4 GHz
// (on iPhone/Android: "Maximize compatibility" / "2.4 GHz").
// Put the real values in secrets.h (git-ignored) so passwords never get committed:
//   #define WIFI_SSID     "MyHotspot"
//   #define WIFI_PASSWORD "password"
#if __has_include("secrets.h")
#include "secrets.h"
#endif
#ifndef WIFI_SSID
#define WIFI_SSID     "YOUR_HOTSPOT_NAME"
#define WIFI_PASSWORD "YOUR_HOTSPOT_PASSWORD"
#endif

// ---- Streaming ----------------------------------------------------------------------------
#define TCP_PORT       8888   // must match Esp32StreamSource.DEFAULT_TCP_PORT
#define BEACON_PORT    8889   // must match Esp32Discovery.BEACON_PORT
#define TARGET_FPS     10
#define JPEG_QUALITY   12     // 0–63, lower = better quality / bigger frames (~8–15 KB at QVGA)
#define FRAME_SIZE     FRAMESIZE_QVGA  // 320×240, per the README spec
// A send that makes no progress for this long means the phone is really gone. Shorter stalls
// (Wi-Fi hiccups while the wearer turns their head) are waited out instead of dropping the link.
#define SEND_STALL_MS  3000

// ---- Ultrasonic sensors (left → centre → right) --------------------------------------------
// Use 3.3 V-compatible modules (HC-SR04P, RCWL-1601, US-100 in pulse mode). A classic 5 V
// HC-SR04 drives ECHO at 5 V and needs a voltage divider before it reaches the XIAO.
// Wiring of 2026-11-12: only the CENTRE sensor is used (TRIG D6, ECHO D7 through a divider).
// D0–D2 now drive the MAX98357A amp and D4/D5 are the I2C bus (MPU6050 + compass).
// D6/D7 are UART0, so set Tools > USB CDC On Boot: Enabled (Serial over USB), or the sensor fails.
// The phone still gets three readings (left, centre, right); a disabled sensor (-1 pin) always
// reports "no echo", so the app needs no change.
#define SONAR_COUNT 3
static const int SONAR_TRIG[SONAR_COUNT] = {-1, D6, -1};
static const int SONAR_ECHO[SONAR_COUNT] = {-1, D7, -1};
#define SONAR_MAX_CM       400  // further than this is reported as "no echo"
#define SONAR_INTERVAL_MS  120  // how often the reading set is sent to the phone
