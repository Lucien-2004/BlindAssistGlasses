// xiao_cam_hub: settings for the XIAO ESP32S3 Sense (camera) in the two-board setup.
// The sensors live on the D1 mini (esp32/d1mini_sensors), which sends them here over Wi-Fi.
#pragma once

// ---- Wi-Fi: 2.4 GHz hotspot (phone, or the PC's Windows mobile hotspot) ---------------------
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

// ---- Ports ---------------------------------------------------------------------------------
#define TCP_PORT       8888   // the app connects here (Esp32StreamSource.DEFAULT_TCP_PORT)
#define SENSOR_PORT    8890   // the D1 mini connects here (XIAO_SENSOR_PORT in d1mini_sensors)
#define BEACON_PORT    8889   // "CLEARPATH 8888" every second: found by the app AND the D1 mini
#define SEND_STALL_MS  3000

// ---- Camera --------------------------------------------------------------------------------
#define TARGET_FPS     10
#define JPEG_QUALITY   12
#define FRAME_SIZE     FRAMESIZE_QVGA   // 320x240

// ---- Speaker: MAX98357A (線路圖/XIAO ESP32-S3.png) ------------------------------------------
// The app sends its speech here (packet 0x30, PCM 16-bit mono 16 kHz) instead of playing it on the phone.
#define SPK_BCLK   D0     // GPIO1
#define SPK_LRC    D1     // GPIO2
#define SPK_DIN    D2     // GPIO3
#define SPEAKER_VOLUME 80 // 0–100 %; lower it if the speaker distorts
#define AUDIO_BUFFER_SECONDS 30   // buffered speech (in PSRAM)
#define STARTUP_BEEP 1    // short beep at power-on to check the speaker wiring

// ---- Microphone: the XIAO Sense's built-in PDM mic (no wiring) -------------------------------
// The app turns it on while recording a question (0x32 start / 0x33 stop); the glasses then send
// 0x40 packets (PCM 16-bit mono 16 kHz, 100 ms each).
#define MIC_CLK   42
#define MIC_DATA  41
#define MIC_GAIN  2       // 4 clipped loud speech (peak 26k) and lifted the room noise to rms ~1400

// If no sensor data has arrived for this long, send "no echo" sonar packets so the app's
// 5-second silence timeout never fires even without the D1 mini (and without the camera).
#define SENSOR_SILENT_MS 1000
