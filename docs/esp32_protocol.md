# ESP32 → Android 傳輸協定

硬體：**Seeed Studio XIAO ESP32S3 Sense**（內建 OV2640/OV3660 鏡頭、8 MB PSRAM、2.4 GHz Wi-Fi、BLE 5）。
眼鏡端韌體：`esp32/clearpath_glasses/`　Android 端實作：`android/app/src/main/java/com/blindassist/app/camera/`

## 為什麼用 Wi-Fi，不用藍牙

- ESP32-S3 **沒有藍牙 Classic（SPP）**，只有 BLE。
- 320×240 JPEG 每張約 8–15 KB，10 FPS 需要約 100–150 KB/s；BLE 實際只有幾十 KB/s，跑不到 10 FPS。
- 所以影像與超聲波都走 Wi-Fi。

## 連線方式

```
手機開「個人熱點」(2.4 GHz)
        ▲  Wi-Fi
        │
XIAO ESP32S3 連上熱點 ──每秒廣播 UDP "CLEARPATH 8888" 到 port 8889──▶ 手機 App 收到後得知眼鏡 IP
        │
        └──── TCP port 8888（眼鏡當 server，手機連過去）──── 影像 + 超聲波封包
```

- 眼鏡的熱點名稱 / 密碼寫在 `esp32/clearpath_glasses/config.h`。
- App 選「影像來源 → 眼鏡（Wi-Fi）」，IP **留空**就會自動尋找；也可以手動輸入 IP。
- 熱點要設成 **2.4 GHz**（iPhone 打開「最大化相容性」；Android 在熱點設定選 2.4 GHz），ESP32-S3 不支援 5 GHz。
- 手機開熱點時仍可用行動網路查 Google Maps，不影響導航。

## 雙板架構：D1 mini（感測器）＋ XIAO（相機）

感測器（MPU6050、HMC5883L、中間超音波）改接在 D1 mini（接線：`線路圖/D1Mini_Sensor_Wiring.png`），
XIAO 只負責相機和喇叭。D1 mini 透過 Wi-Fi 把資料傳給 XIAO，再由 XIAO 轉送給 App，**App 不用改**。

```
D1 mini ──TCP 8890──▶ XIAO ESP32S3 ──TCP 8888──▶ App
        ◀── 1 byte：'1' = App 已連線（開始偵測跌倒）、'0' = App 斷線
```

- 韌體：`esp32/d1mini_sensors/`（開發板 LOLIN(WEMOS) D1 R2 & mini）、`esp32/xiao_cam_hub/`。
- 兩塊板子連同一個 2.4 GHz 熱點，各自在資料夾放 `secrets.h`（WIFI_SSID / WIFI_PASSWORD）。
- D1 mini 收到 XIAO 的 UDP 廣播就會自己找到 XIAO；收不到的話，在 `d1mini_sensors/config.h` 填 `XIAO_IP`。
- D1 mini 送給 XIAO 的封包格式和下面完全一樣（0x10、0x20–0x23），XIAO 原封不動轉給 App。
- XIAO 序列埠每 2 秒印一行 `[status]`，看得到 D1 mini 的連線狀態和收到的超音波、方向、IMU 數值。
- 沒有 Android 手機時：電腦開 Windows 行動熱點（2.4 GHz），模擬器的 App 手動輸入 XIAO 的 IP（模擬器收不到 UDP 廣播）。

## 眼鏡喇叭（App → 眼鏡）

眼鏡連線時，App 的語音（障礙物提醒、導航、AI 回答）不從手機播，改用同一條 TCP 連線傳給 XIAO，
由 MAX98357A 喇叭播出（接線：`線路圖/XIAO ESP32-S3.png`，BCLK D0、LRC D1、DIN D2）。眼鏡沒連線時照舊用手機播。

| type | 方向 | payload |
|---|---|---|
| `0x30` | App → 眼鏡 | 聲音：PCM 16-bit LE、單聲道、16 kHz，每包 4096 bytes（128 ms） |
| `0x31` | App → 眼鏡 | 停止：丟掉還沒播的聲音（緊急訊息插播時用），沒有 payload |

- App：`GlassesAudio.kt`（傳送）、`WavPcm.kt`（TTS 的 WAV 轉 16 kHz 單聲道）；`Speaker` 用 `synthesizeToFile` 產生語音。
- XIAO：收到的聲音存進 PSRAM 緩衝（30 秒），依序播放；開機時會「嗶」一聲，用來確認喇叭接線。
- 音量：`xiao_cam_hub/config.h` 的 `SPEAKER_VOLUME`（0–100）。

## 封包格式

```
+------+------+------+----------------------+-----------------+
| 0xBA | 0xC1 | type | length (uint32, LE)  | payload (length)|
+------+------+------+----------------------+-----------------+
```

| type | 內容 | payload |
|---|---|---|
| `0x01` | 鏡頭 JPEG | 一張完整 JPEG（320×240，品質 12） |
| `0x02` | 第二顆鏡頭 JPEG | 保留給雙目測距（需要第二片 XIAO），App 目前尚未使用 |
| `0x10` | 超聲波距離 | N 個 uint16 LE，單位公分，順序 **左 → 中 → 右**；沒有回波填 `0xFFFF` |
| `0x20` | 跌倒 | float32 LE：0.2 秒內 y 軸變化（g）。App 說「小心」並 POST `/api/caution` 給伺服器 |
| `0x21` | IMU | 2 × float32 LE（x, y，單位 g），每 0.1 秒一次，順便保持連線 |
| `0x22` | 前方障礙物 | uint16 LE 公分。中間超聲波 < 100 cm 時送（仍很近則每 3 秒再送），App 說「前方有障礙物，請小心」 |
| `0x23` | 方向（眼鏡羅盤） | float32 LE 角度（0 = 北、90 = 東、180 = 南、270 = 西）+ uint8（0 北 1 東 2 南 3 西），每 0.5 秒 |

整合韌體（相機 + 超聲波 + 跌倒 + 羅盤）：`StudioProjects/esp32-cam/esp32-cam.ino`。
`0x20`/`0x21` 已用於跌倒 / IMU，下面「規劃中」的麥克風若要做，請改用其他 type。

### App 送給伺服器

- `POST /api/location`：多了 `heading`、`direction`、`headingSource:"esp32"`（方向來自眼鏡羅盤，不用手機的；
  3 秒內沒收到眼鏡方向就不帶這三個欄位）：
  `{"latitude":24.9907820,"longitude":121.3465250,"heading":92.0,"direction":"東","headingSource":"esp32","source":"android-app"}`
- `POST /api/caution`（跌倒時送一次）：
  `{"event":"fall","message":"使用者可能跌倒","sizeG":0.85,"time":1763000000000,"latitude":24.9907820,"longitude":121.3465250,"heading":92.0,"direction":"東","source":"android-app","sensor":"esp32"}`
  - `time`：手機的 Unix 時間（毫秒）；`latitude`/`longitude`/`heading`/`direction` 不知道時為 `null`。
  - 伺服器回任何 2xx 即可。

- payload 上限 512 KB，超過會被視為壞封包並重新同步。
- 超聲波每 120 ms 送一次；App 只採用 1.5 秒內的讀數。
- 影像要正向（不需旋轉）。若鏡頭裝反，在韌體用 `s->set_vflip()` / `set_hmirror()` 修正。

## 眼鏡麥克風（`xiao_cam_hub`）

XIAO ESP32S3 Sense 內建 PDM 麥克風（GPIO42 CLK、GPIO41 DATA），不用另外接線。眼鏡連線時，「問問題」改用眼鏡麥克風錄音。

| type | 方向 | payload |
|---|---|---|
| `0x32` | App → 眼鏡 | 開始錄音，沒有 payload |
| `0x33` | App → 眼鏡 | 停止錄音，沒有 payload |
| `0x40` | 眼鏡 → App | 麥克風聲音：PCM 16-bit LE、單聲道、16 kHz，每包 100 ms（1600 個樣本 = 3200 bytes） |

- 只在 App 要錄音時才送，平常不佔頻寬。
- 嗶聲從眼鏡喇叭播出，播完才開始錄音，避免錄到喇叭的聲音。
- 「問問題」不使用 AI 伺服器：眼鏡錄到的問題交給 Android 內建語音辨識（`RecognizerIntent.EXTRA_AUDIO_SOURCE`，需要 Android 13 以上）轉成文字；是指令（導航、停止導航…）就執行，其他問題（「前面有什麼」「這是什麼」）用 YOLO 的辨識結果回答。舊版送 AI 伺服器的程式備份在 `backup/MainActivity.kt.before-remove-ai-ask`。
- 麥克風太小聲時，調高 `xiao_cam_hub/config.h` 的 `MIC_GAIN`。
- 導航語音指令（「說話」）仍用手機麥克風：Android 內建語音辨識只能聽手機自己的麥克風。

## 超聲波接線（XIAO ESP32S3 Sense）

Sense 擴充板的鏡頭、麥克風、SD 卡已佔用其他腳位，D0–D5 可自由使用：

| 感測器 | TRIG | ECHO |
|---|---|---|
| 左 | D0 | D1 |
| 中 | D2 | D3 |
| 右 | D4 | D5 |

- 請用 **3.3 V 相容**的模組（HC-SR04P、RCWL-1601）。傳統 HC-SR04 的 ECHO 是 5 V，要加分壓電阻（例如 1 kΩ + 2 kΩ）才能接 XIAO，否則可能燒腳位。
- 三顆感測器輪流量測，避免互相干擾。

## 燒錄

1. Arduino IDE → 開發板管理員安裝 **esp32 by Espressif**（3.x）。
2. 開發板選 **XIAO_ESP32S3**，**Tools → PSRAM → OPI PSRAM**（沒開鏡頭會初始化失敗）。
3. 修改 `config.h` 的熱點名稱與密碼，上傳。
4. 序列埠監看視窗（115200）會顯示取得的 IP 與「Phone connected」。

## 沒有硬體時測試

`esp32/tools/fake_glasses.py` 會假裝成眼鏡（含 UDP 廣播）：

```
python esp32/tools/fake_glasses.py 某張照片.jpg --sonar=-1,80,-1
```

手機與電腦在同一個 Wi-Fi 下，App 選「眼鏡（Wi-Fi）」留空即可。
