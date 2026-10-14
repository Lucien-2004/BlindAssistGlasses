# BlindAssist Android BLE 相機 App

影像格式是 **JPEG，不是 JSON**。原始韌體僅輸出 Serial 診斷文字；現在加入
BLE JPEG 傳輸。Android App 可掃描配套相機、連線、訂閱影像通知、重組分包、
解碼並顯示 320 × 240 JPEG，以及顯示實際平均顯示 FPS。
目標 10 FPS，影像大小、手機與無線環境可能使實際 FPS 更低；尚未進行實機測量。
本次不包含 YOLO／LLM 等 on-device AI 模型。

## 使用

1. 將 `esp32/BlindAssist_ESP32/BlindAssist_ESP32.ino` 燒錄至 XIAO ESP32S3 Sense。
   Arduino ESP32 core 使用 3.3.5，PSRAM 選 OPI，Partition Scheme 選 Default with spiffs（3MB APP）。
2. 安裝 `android/app/build/outputs/apk/debug/app-debug.apk` 至 Android 8.0 以上手機。
3. 開啟藍牙，開啟 BlindAssist，按「掃描 BLE 相機」，允許附近裝置權限。
   Android 11 以下需允許定位且開啟系統定位，才能掃描 BLE。
4. 選取 `BlindAssist Camera`。App 訂閱完成後韌體開始傳送 JPEG，畫面顯示影像與 FPS。
   韌體的 Serial 診斷仍為 115200 baud。
5. 離開 App 畫面會中斷連線，回到畫面後請重新掃描。一次連接一台手機。

不需網路服務。BLE 連線與真實相機串流尚需實機驗證，編譯／單元測試不能代替它們。

## BLE binary protocol v1

- Service UUID: `d79a5000-8a2c-4b89-a452-79cc982acf15`
- JPEG notify characteristic: `d79a5001-8a2c-4b89-a452-79cc982acf15`
- CCCD: `00002902-0000-1000-8000-00805f9b34fb`，寫入 `01 00` 訂閱。
- 整數皆為 unsigned little-endian。手機要求 MTU 247；韌體依協商值分包，最高使用 247。
- 影像上限 256 KiB，解析度固定 320 × 240；每張影像先送 header，再送 data notifications。

| Offset | Header notification（16 bytes） | Data notification（12 + payload bytes） |
| --- | --- | --- |
| 0 | `BA`，協定識別 | `BA` |
| 1 | `01`，協定版本 | `01` |
| 2 | `00`，影像 header | `01`，JPEG chunk |
| 3 | `00`，保留 | `00` |
| 4–7 | frame ID（uint32） | frame ID（uint32） |
| 8–11 | JPEG 完整 byte length（uint32） | 此 chunk 的 JPEG byte offset（uint32） |
| 12–13 | width（uint16） | JPEG payload 開始 |
| 14–15 | height（uint16） | JPEG payload 繼續 |

最大 payload = `min(MTU, 247) - 3 - 12`。
App 只接收連續 offset；缺包、重複 chunk、長度超限或超過 3 秒即捨棄該 frame。
舊 frame ID 被忽略，新 header 取代未完成的舊影像；不會混用兩張 JPEG。
完成後檢查 `FF D8`／`FF D9`，再實際解碼並核對影像尺寸。
通知沒有應用層重送機制；丟失影像會等待下一張。韌體每包間隔 2 ms，傳送耗時超過
100 ms 時不再額外延遲，因此不保證達到 10 FPS。

## 離線資料檢視

App 保留 JSON／文字匯入和 JPEG 檔案預覽。JSON 只用於通用格式檢視，不是相機
傳輸協定；Android JSON 解析器接受的內容不代表任意 ESP32 欄位都有效。
Serial 範例與檔案匯入明確標示為非即時裝置資料。
文字上限 256 KiB、JPEG 檔案上限 5 MiB，檔案預覽最長邊約 1280 px。
檔案透過 Android 系統選擇器取得，無需儲存空間權限。

## 建置

```bash
source /workspace/setup/activate.sh
cd /workspace/BlindAssistGlasses/android
bash gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --no-daemon --max-workers=2
```

ESP32 建置（輸出放在 checkout 外）：

```bash
source /workspace/setup/activate.sh
arduino-cli compile --fqbn 'esp32:esp32:XIAO_ESP32S3:PSRAM=opi,PartitionScheme=default_8MB' \
  --jobs 2 --build-path /workspace/build/esp32 \
  /workspace/BlindAssistGlasses/esp32/BlindAssist_ESP32
```
