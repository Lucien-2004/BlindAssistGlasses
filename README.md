# BlindAssistGlasses

**BlindAssistGlasses** is an AI-powered assistive smart glasses project designed to help visually impaired users understand their surroundings.

The ESP32 camera captures images and transmits them to an Android device via Bluetooth. The Android application performs on-device AI processing and provides environmental information to the user through speech.

## System Architecture

```text
XIAO ESP32S3 Sense
      │
      │ Bluetooth
      │ JPEG
      ▼
Android App
      │
      ├── Image Receiver
      ├── YOLO Object Detection
      ├── Local LLM
      └── Text-to-Speech
              │
              ▼
             User
```

## Image Specification

| Item | Specification |
|---|---|
| Board | XIAO ESP32S3 Sense |
| Image Format | JPEG |
| Resolution | 320 × 240 |
| Target Frame Rate | 10 FPS |
| Transmission | Bluetooth Low Energy (BLE) |
| AI Processing | On-device |

## Project Goals

- [ ] Receive JPEG images from the ESP32 on Android
- [ ] Achieve a target transmission rate of 10 FPS
- [ ] Run YOLO object detection on the Android device
- [ ] Run a local LLM on the Android device
- [ ] Provide environmental information using Text-to-Speech
- [ ] Integrate the complete ESP32 → Android → AI → Speech pipeline

## Development Progress

### ESP32 Camera

- [x] Initialize XIAO ESP32S3 Sense camera
- [x] Capture images in JPEG format
- [x] Set image resolution to 320 × 240 (QVGA)
- [x] Store camera frame buffer in PSRAM
- [x] Verify complete JPEG data (`FF D8` → `FF D9`)
- [x] Implement BLE server (hardware validation pending)
- [x] Implement BLE JPEG transmission (hardware validation pending)
- [ ] Optimize image transmission frame rate

### Android App

- [x] Implement Android BLE camera connection (hardware validation pending)
- [x] Implement JPEG packet reconstruction
- [x] Implement received JPEG display
- [ ] Integrate YOLO object detection
- [ ] Integrate local LLM
- [ ] Integrate Text-to-Speech

## Project Structure

```text
BlindAssistGlasses/
├── android/       # Android application
├── esp32/         # ESP32 firmware
├── ai/            # AI models
├── docs/          # Documentation
└── README.md
```

## Status

🚧 Under Development

## Android BLE Camera App

See [setup, packet protocol, and usage](docs/data-inspector.md). The image payload is binary JPEG, not JSON. The 10 FPS rate is a target pending real-device measurement; AI integration remains future work.
