// esp32-cam: cai dat cho kinh ClearPath (XIAO ESP32S3 Sense).
#pragma once

// ---- Wi-Fi (hotspot 2.4 GHz cua dien thoai) ------------------------------------------------
// Ten / mat khau hotspot de trong secrets.h cung thu muc (git bo qua file nay), vi du:
//   #define WIFI_SSID     "TenHotspot"
//   #define WIFI_PASSWORD "matkhau"
// Khong co secrets.h thi dung gia tri mau ben duoi (se khong ket noi duoc).
#if __has_include("secrets.h")
#include "secrets.h"
#endif
#ifndef WIFI_SSID
#define WIFI_SSID     "YOUR_HOTSPOT_NAME"
#define WIFI_PASSWORD "YOUR_HOTSPOT_PASSWORD"
#endif

// ---- Ket noi voi app (giong kinh / diedao) -------------------------------------------------
#define TCP_PORT       8888   // app ket noi vao day (Esp32StreamSource.DEFAULT_TCP_PORT)
#define BEACON_PORT    8889   // "CLEARPATH 8888" moi giay de app tu tim
#define SEND_STALL_MS  3000   // gui khong duoc trong 3 s = app da ngat

// ---- Camera ----------------------------------------------------------------------------------
#define TARGET_FPS     10
#define JPEG_QUALITY   12
#define FRAME_SIZE     FRAMESIZE_QVGA   // 320x240

// ---- Sonar (chi dung cam bien GIUA: TRIG D6 = GPIO43, ECHO D7 = GPIO44 qua cau chia ap) -----
// D6/D7 la UART0 -> Tools > USB CDC On Boot: Enabled, neu khong sonar khong chay.
#define SONAR_COUNT 3                                   // app van nhan 3 so: trai, giua, phai
static const int SONAR_TRIG[SONAR_COUNT] = {-1, 43, -1};
static const int SONAR_ECHO[SONAR_COUNT] = {-1, 44, -1};
#define SONAR_MAX_CM        400
#define SONAR_INTERVAL_MS   120

// Vat lai gan hon OBSTACLE_CM -> bao "co chuong ngai vat truoc mat ban, hay can than"
// va gui goi OBSTACLE (0x22) cho app -> app noi 「前方有障礙物，請小心」.
// Hai lan bao cach nhau it nhat OBSTACLE_REPEAT_MS (vat van con gan thi nhac lai sau chung do).
#define OBSTACLE_CM          100
#define OBSTACLE_REPEAT_MS   3000   // it nhat 3 s giua hai lan bao

// ---- I2C: MPU6050 + la ban (SDA D4 = GPIO5, SCL D5 = GPIO6; diedao thu GPIO4/5 truoc) ------
#define SDA_A 4
#define SCL_A 5
#define SDA_B 5
#define SCL_B 6

// ---- Phat hien nga: GIU NGUYEN diedao ------------------------------------------------------
#define Y_JUMP_G     0.6f   // y doi hon 0.6 g ...
#define WINDOW_MS    200    // ... trong 0.2 s -> nga
#define COOLDOWN_MS  2000   // bao xong doi 2 s
#define IMU_EVERY_MS 100    // goi IMU (0x21) moi 0.1 s, giu ket noi

// ---- La ban -> huong Dong/Tay/Nam/Bac gui cho app (app gui tiep len server) ----------------
// Gia tri tho do ngay 2026-11-12 22:50 (compass_direction_test): N 200, E 274, S 23, W 130.
// Do lai: dat kinh nam ngang, quay ve huong do, go n / e / s / w trong Serial Monitor.
#define COMPASS_REF_N 200
#define COMPASS_REF_E 274
#define COMPASS_REF_S 23
#define COMPASS_REF_W 130
#define HEADING_EVERY_MS 500
