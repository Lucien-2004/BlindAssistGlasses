package com.blindassist.app

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Bundle
import android.os.Build
import android.os.SystemClock
import android.Manifest
import android.content.pm.PackageManager
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.RejectedExecutionException

class MainActivity : AppCompatActivity() {
    private lateinit var input: EditText
    private lateinit var result: TextView
    private lateinit var image: ImageView
    private val worker = Executors.newSingleThreadExecutor()
    private var pendingRequest = 0
    private lateinit var ble: BleCameraClient
    private lateinit var bleStatus: TextView
    private lateinit var devices: LinearLayout
    private val decoding = AtomicBoolean(false)
    private var frameCount = 0
    private var rateStart = 0L
    @Volatile private var displayEpoch = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "BlindAssist 相機"
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }
        scroll.addView(content)
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        fun label(text: String, size: Float = 16f) = TextView(this).apply {
            this.text = text
            textSize = size
            setPadding(0, dp(8), 0, dp(8))
            content.addView(this)
        }
        label("BLE 相機", 24f)
        label("相機影像：JPEG · 320 × 240 · BLE\n請先在 XIAO ESP32S3 Sense 燒錄配套韌體。目標 10 FPS，實際速度以下方量測為準。AI 辨識尚未加入。")
        bleStatus = label("尚未連線相機")
        devices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(Button(this).apply {
            text = "掃描 BLE 相機"
            setOnClickListener { scanCamera() }
        })
        content.addView(Button(this).apply {
            text = "中斷連線"
            setOnClickListener {
                displayEpoch++
                safely { ble.disconnect() }
                devices.removeAllViews()
                bleStatus.text = "已中斷連線"
            }
        })
        content.addView(devices)
        ble = BleCameraClient(this,
            { message -> runOnUiThread { if (!isDestroyed) bleStatus.text = message } },
            { device -> runOnUiThread {
                if (!isDestroyed) devices.addView(Button(this).apply {
                    @Suppress("MissingPermission")
                    val name = device.name ?: "BlindAssist 相機"
                    text = "$name\n${device.address}"
                    setOnClickListener {
                        displayEpoch++
                        devices.removeAllViews()
                        frameCount = 0; rateStart = SystemClock.elapsedRealtime()
                        safely { ble.connect(device) }
                    }
                })
            } },
            { frame -> showFrame(frame) })
        image = ImageView(this).apply {
            adjustViewBounds = true
            minimumHeight = dp(240)
            contentDescription = "相機影像預覽；尚未進行影像辨識"
        }
        content.addView(image, LinearLayout.LayoutParams(-1, -2))
        label("離線資料檢視（選用）", 20f)
        input = EditText(this).apply {
            id = View.generateViewId()
            hint = "貼上 JSON 或 ESP32 Serial 診斷文字"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
            maxLines = 12
            textSize = 15f
            setText(savedInstanceState?.getString("input") ?: "")
        }
        content.addView(input)
        fun button(title: String, action: () -> Unit) {
            content.addView(Button(this).apply {
                text = title
                isAllCaps = false
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        button("檢查文字資料") { inspect() }
        button("載入 Serial 範例（非裝置資料）") {
            input.setText("-------- New Frame --------\nResolution : 320 x 240\nJPEG size  : 12345 bytes\nJPEG header: FF D8\nJPEG end   : FF D9")
            inspect()
        }
        button("匯入 JSON／文字檔") { choose(TEXT_REQUEST, arrayOf("application/json", "text/*")) }
        button("匯入 JPEG 影像") { choose(IMAGE_REQUEST, arrayOf("image/jpeg")) }
        result = label(savedInstanceState?.getString("result") ?: "等待資料。", 16f).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }

    private fun inspect() {
        val text = input.text.toString().trim()
        result.text = try {
            require(text.isNotEmpty()) { "請先貼上或匯入資料" }
            require(text.length <= TEXT_LIMIT) { "文字資料過大，最多支援 256 KiB" }
            if (text.startsWith("{") || text.startsWith("[")) {
                val tokener = JSONTokener(text)
                val value = tokener.nextValue()
                require(tokener.nextClean() == '\u0000') { "JSON 後面含有額外資料" }
                val formatted = when (value) {
                    is JSONObject -> value.toString(2)
                    is JSONArray -> value.toString(2)
                    else -> throw IllegalArgumentException("JSON 必須是物件或陣列")
                }
                "JSON 可解析（Android JSON 解析器）\n欄位與傳輸協定尚未確認。\n\n$formatted"
            } else {
                val frame = SerialFrame.parse(text)
                "Serial 影像診斷\n解析度：${frame.width} × ${frame.height}\n大小：${frame.bytes} bytes\nJPEG 標記：${if (frame.hasJpegMarkers) "符合 FF D8／FF D9" else "異常"}\n\n這些文字只有中繼資料，不含可顯示的影像，也不能證明完整 JPEG 可解碼。"
            }
        } catch (e: Exception) {
            "資料檢查失敗：${e.message ?: "無法解析"}"
        } catch (_: StackOverflowError) {
            "資料檢查失敗：JSON 巢狀層級過深"
        }
    }

    private fun safely(action: () -> Unit) {
        try { action() } catch (_: SecurityException) {
            bleStatus.text = "藍牙權限已撤銷，請重新允許"
        } catch (e: IllegalStateException) {
            bleStatus.text = "藍牙無法使用：${e.message}"
        }
    }

    private fun scanCamera() {
        val permissions = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (permissions.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            requestPermissions(permissions, 100)
        } else {
            displayEpoch++
            devices.removeAllViews()
            safely { ble.startScan() }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED })
            scanCamera()
        else if (requestCode == 100) bleStatus.text = "需要藍牙／定位權限才能掃描相機"
    }

    private fun showFrame(frame: FrameAssembler.Frame) {
        if (!decoding.compareAndSet(false, true)) return
        val epoch = displayEpoch
        try { worker.execute {
            var posted = false
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size, bounds)
                if (bounds.outWidth != frame.width || bounds.outHeight != frame.height) return@execute
                val bitmap = BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size) ?: return@execute
                runOnUiThread {
                    if (isDestroyed || isFinishing || displayEpoch != epoch || !ble.hasConnection()) bitmap.recycle() else {
                        image.setImageBitmap(bitmap)
                        frameCount++
                        val elapsed = SystemClock.elapsedRealtime() - rateStart
                        val fps = if (elapsed > 0) frameCount * 1000.0 / elapsed else 0.0
                        bleStatus.text = "正在接收 · ${frame.width} × ${frame.height}\n${frame.jpeg.size} bytes · 已顯示 $frameCount 張 · 平均 %.1f FPS".format(fps)
                    }
                    decoding.set(false)
                }
                posted = true
            } finally { if (!posted) decoding.set(false) }
        } } catch (_: RejectedExecutionException) { decoding.set(false) }
    }

    private fun choose(request: Int, types: Array<String>) {
        pendingRequest = request
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (request == IMAGE_REQUEST) "image/jpeg" else "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, types)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, request)
    }

    @Deprecated("Uses document picker request codes")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK || requestCode !in arrayOf(TEXT_REQUEST, IMAGE_REQUEST)) return
        val uri = data?.data ?: return
        result.text = "正在讀取檔案…"
        worker.execute {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use {
                    readBounded(it, if (requestCode == IMAGE_REQUEST) IMAGE_LIMIT else TEXT_LIMIT)
                } ?: throw IllegalArgumentException("無法開啟檔案")
                if (requestCode == TEXT_REQUEST) {
                    val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
                    runOnUiThread { if (!isDestroyed) { input.setText(text); inspect() } }
                } else {
                    require(bytes.size >= 4 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte()) {
                        "檔案不是 JPEG"
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "無法解碼 JPEG" }
                    val options = BitmapFactory.Options()
                    options.inSampleSize = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize > 1280) {
                        options.inSampleSize *= 2
                    }
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        ?: throw IllegalArgumentException("無法解碼 JPEG")
                    runOnUiThread {
                        if (isDestroyed) { bitmap.recycle() } else {
                            image.setImageBitmap(bitmap)
                            result.text = "JPEG 解碼成功\n${bounds.outWidth} × ${bounds.outHeight}\n${bytes.size} bytes\n來源：匯入檔案（非即時 ESP32 傳輸）"
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { if (!isDestroyed) result.text = "匯入失敗：${e.message}" }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("input", input.text.toString())
        outState.putString("result", if (pendingRequest == IMAGE_REQUEST) "請重新匯入 JPEG 影像。" else result.text.toString())
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        safely { ble.disconnect() }
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        displayEpoch++
        safely { ble.disconnect() }
        devices.removeAllViews()
        bleStatus.text = "畫面離開，連線已停止；回來後請重新掃描"
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TEXT_REQUEST = 1
        private const val IMAGE_REQUEST = 2
        private const val TEXT_LIMIT = 256 * 1024
        private const val IMAGE_LIMIT = 5 * 1024 * 1024

        internal fun readBounded(stream: InputStream, limit: Int): ByteArray {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                require(output.size() + read <= limit) { "檔案超過大小限制" }
                output.write(buffer, 0, read)
            }
            return output.toByteArray()
        }
    }
}
