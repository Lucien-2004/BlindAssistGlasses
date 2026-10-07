# BlindAssistGlasses

**BlindAssistGlasses** is an AI-powered assistive smart glasses project designed to help visually impaired users understand their surroundings.

The ESP32 camera captures images and transmits them to an Android device via Bluetooth. The Android application performs on-device AI processing and provides environmental information to the user through speech.

## System Architecture

```text
ESP32 Camera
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
| Image Format | JPEG |
| Resolution | 320 × 240 |
| Target Frame Rate | 10 FPS |
| Transmission | Bluetooth |
| AI Processing | On-device |

## Project Goals

- [ ] Receive JPEG images from the ESP32 on Android
- [ ] Support 320 × 240 image transmission
- [ ] Achieve a target transmission rate of 10 FPS
- [ ] Run YOLO object detection on the Android device
- [ ] Run a local LLM on the Android device
- [ ] Provide environmental information using Text-to-Speech
- [ ] Integrate the complete ESP32 → Android → AI → Speech pipeline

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

 Under Development
