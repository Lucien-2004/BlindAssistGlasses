package com.blindassist.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.blindassist.app.camera.Esp32StreamSource
import com.blindassist.app.camera.FrameSource
import com.blindassist.app.camera.PhoneCameraSource
import com.blindassist.app.detect.Detection
import com.blindassist.app.detect.YoloDetector
import com.blindassist.app.guide.Obstacle
import com.blindassist.app.guide.ObstacleMonitor
import com.blindassist.app.nav.MapsClient
import com.blindassist.app.nav.Navigator
import com.blindassist.app.speech.Command
import com.blindassist.app.speech.CommandParser
import com.blindassist.app.speech.Speaker
import com.blindassist.app.speech.VoiceCommandListener
import com.blindassist.app.ui.DetectionOverlayView

class MainActivity : AppCompatActivity(), ObstacleMonitor.Listener, VoiceCommandListener.Callback {

    private enum class SourceType { PHONE, WIFI }

    private lateinit var previewView: PreviewView
    private lateinit var overlay: DetectionOverlayView
    private lateinit var statusText: TextView
    private lateinit var sourceText: TextView
    private lateinit var perfText: TextView
    private lateinit var talkButton: Button

    private lateinit var speaker: Speaker
    private var detector: YoloDetector? = null
    private lateinit var monitor: ObstacleMonitor
    private lateinit var navigator: Navigator
    private lateinit var voice: VoiceCommandListener
    private var source: FrameSource? = null

    private val prefs by lazy { getSharedPreferences("clearpath", MODE_PRIVATE) }
    private var sourceType: SourceType
        get() = SourceType.entries.getOrElse(prefs.getInt("source", 0)) { SourceType.PHONE }
        set(value) = prefs.edit().putInt("source", value.ordinal).apply()
    private var wifiHost: String
        get() = prefs.getString("wifi_host", "")!!
        set(value) = prefs.edit().putString("wifi_host", value).apply()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { restartSource() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        previewView = findViewById(R.id.previewView)
        overlay = findViewById(R.id.overlay)
        statusText = findViewById(R.id.statusText)
        sourceText = findViewById(R.id.sourceText)
        perfText = findViewById(R.id.perfText)
        talkButton = findViewById(R.id.talkButton)

        speaker = Speaker(this)
        detector = try {
            YoloDetector(this)
        } catch (e: Exception) {
            setStatus(getString(R.string.model_missing))
            null
        }
        monitor = ObstacleMonitor(detector, speaker, this)
        navigator = Navigator(this, MapsClient(this, BuildConfig.MAPS_API_KEY), speaker, lifecycleScope) { msg ->
            runOnUiThread { statusText.text = msg }
        }
        voice = VoiceCommandListener(this, this)

        talkButton.setOnClickListener {
            if (voice.listening) voice.cancel() else startListening()
        }
        findViewById<Button>(R.id.describeButton).setOnClickListener { describeScene() }
        findViewById<Button>(R.id.stopNavButton).setOnClickListener { navigator.stop() }
        findViewById<Button>(R.id.sourceButton).setOnClickListener { chooseSource() }

        speaker.speak(getString(R.string.welcome))
    }

    override fun onStart() {
        super.onStart()
        ensurePermissionsAndStart()
    }

    private fun ensurePermissionsAndStart() {
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) restartSource() else permissionLauncher.launch(missing.toTypedArray())
    }

    override fun onStop() {
        super.onStop()
        // Also drops a pending automatic retry, so recognition never restarts in the background.
        voice.cancel()
        source?.stop()
        source = null
    }

    override fun onDestroy() {
        super.onDestroy()
        navigator.stop(announce = false)
        voice.destroy()
        monitor.shutdown()
        detector?.close()
        speaker.shutdown()
    }

    // --- Frame source ---------------------------------------------------------------------------

    private fun requiredPermissions(): List<String> {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION)
        when (sourceType) {
            SourceType.PHONE -> perms += Manifest.permission.CAMERA
            SourceType.WIFI -> {}
        }
        return perms
    }

    private fun restartSource() {
        source?.stop()
        overlay.clear()
        val type = sourceType
        val phone = type == SourceType.PHONE
        previewView.visibility = if (phone) View.VISIBLE else View.GONE
        overlay.showFrame = !phone
        source = when (type) {
            SourceType.PHONE -> PhoneCameraSource(this, this, previewView)
            SourceType.WIFI -> Esp32StreamSource.wifi(this, wifiHost)
        }.also { it.start(monitor) }
    }

    private fun chooseSource() {
        val labels = arrayOf(
            getString(R.string.source_phone), getString(R.string.source_wifi),
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_source)
            .setSingleChoiceItems(labels, sourceType.ordinal) { dialog, which ->
                dialog.dismiss()
                val type = SourceType.entries[which]
                if (type == SourceType.WIFI) askWifiHost() else applySource(type)
            }
            .show()
    }

    private fun askWifiHost() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(wifiHost)
            hint = getString(R.string.wifi_host_hint)
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = android.widget.FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.wifi_host_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                wifiHost = input.text.toString().trim()
                applySource(SourceType.WIFI)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applySource(type: SourceType) {
        sourceType = type
        ensurePermissionsAndStart()
    }

    // --- ObstacleMonitor.Listener (worker thread) --------------------------------------------

    override fun onResult(frame: Bitmap, detections: List<Detection>, obstacles: List<Obstacle>, inferenceMs: Long) {
        overlay.update(frame, obstacles)
        perfText.post { perfText.text = "YOLO $inferenceMs ms" }
    }

    override fun onStatus(message: String) {
        runOnUiThread { sourceText.text = message }
        // Connection changes matter to someone who cannot see the screen.
        if (sourceType != SourceType.PHONE) speaker.speak(message.substringBefore('（'), Speaker.Priority.NORMAL)
    }

    // --- Voice commands ---------------------------------------------------------------------------

    private fun startListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        voice.start()
    }

    override fun onListeningChanged(listening: Boolean) {
        monitor.paused = listening
        speaker.suppressed = listening
        if (listening) speaker.stop()
        talkButton.setText(if (listening) R.string.listening else R.string.talk)
    }

    override fun onText(text: String) {
        setStatus("你說：$text")
        when (val cmd = CommandParser.parse(text)) {
            is Command.Navigate -> navigator.navigateTo(cmd.destination, cmd.nearest)
            Command.StopNavigation -> navigator.stop()
            Command.DescribeScene -> describeScene()
            Command.Repeat -> navigator.repeatInstruction()
            Command.Help -> speaker.speak(getString(R.string.help))
            is Command.Unknown -> speaker.speak("聽不懂「${cmd.text}」。${getString(R.string.help)}")
        }
    }

    override fun onFailure(message: String) {
        setStatus(message)
        speaker.speak(message)
    }

    private fun describeScene() {
        val text = monitor.describeScene()
        setStatus(text)
        speaker.speak(text, Speaker.Priority.URGENT)
    }

    private fun setStatus(text: String) {
        statusText.text = text
    }
}
