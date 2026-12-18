package com.blindassist.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.location.Geocoder
import android.location.Location
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputType
import android.util.Log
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.blindassist.app.ask.AiServerClient
import com.blindassist.app.ask.AnswerPlayer
import com.blindassist.app.ask.FrameForwarder
import com.blindassist.app.ask.UploadGate
import com.blindassist.app.ask.QuestionRecorder
import com.blindassist.app.camera.Esp32StreamSource
import com.blindassist.app.camera.FrameSink
import com.blindassist.app.camera.FrameSource
import com.blindassist.app.camera.GlassesAudio
import com.blindassist.app.camera.PhoneCameraSource
import com.blindassist.app.detect.Detection
import com.blindassist.app.detect.YoloDetector
import com.blindassist.app.guide.Obstacle
import com.blindassist.app.guide.ObstacleMonitor
import com.blindassist.app.nav.LatLng
import com.blindassist.app.nav.MapsClient
import com.blindassist.app.nav.Place
import com.blindassist.app.nav.Navigator
import com.blindassist.app.nav.SavedPlaceResolver
import com.blindassist.app.speech.Command
import com.blindassist.app.speech.CommandParser
import com.blindassist.app.speech.SourceChoice
import com.blindassist.app.speech.Speaker
import com.blindassist.app.speech.VoiceCommandListener
import com.blindassist.app.speech.WavPcm
import com.blindassist.app.ui.DetectionOverlayView
import com.blindassist.app.ui.LiveFrameAnnotator
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.cancellation.CancellationException

class MainActivity : AppCompatActivity(), ObstacleMonitor.Listener, VoiceCommandListener.Callback {

    private enum class SourceType { PHONE, WIFI }

    private lateinit var previewView: PreviewView
    private lateinit var overlay: DetectionOverlayView
    private lateinit var statusText: TextView
    private lateinit var sourceText: TextView
    private lateinit var perfText: TextView
    private lateinit var talkButton: Button
    private lateinit var askButton: Button

    private lateinit var speaker: Speaker
    private var detector: YoloDetector? = null
    private lateinit var monitor: ObstacleMonitor
    private lateinit var navigator: Navigator
    private lateinit var voice: VoiceCommandListener
    private var source: FrameSource? = null

    // Asking the AI server (BlindAssistDevice) about what is in front of the user.
    private lateinit var recorder: QuestionRecorder
    private lateinit var answerPlayer: AnswerPlayer
    private var beeper: ToneGenerator? = null
    @Volatile private var latestFrame: Bitmap? = null
    /** True from pressing 問問題 until the answer has finished (main thread only). */
    private var asking = false
    /** The recogniser is working on the recorded 問問題 question: its text goes to [answerQuestion]. */
    private var questionPending = false
    /** Bumped for every new question and on cancel, so late results of an abandoned question are ignored. */
    private var askGeneration = 0
    /** Bumped whenever a spoken question (「你想去哪裡？」…) is started or abandoned; stale callbacks check it. */
    private var promptToken = 0
    private var talkPrompting = false
    /** The next recognized speech answers 「要用眼鏡還是手機鏡頭？」 instead of being a command. */
    private var awaitingSource = false
    private var sourceDialog: AlertDialog? = null
    private var pendingRecordingStart: Runnable? = null

    // Keeps the AI server's last frame fresh so the team's web frontend shows a live view.
    @Volatile private var frameForwarder: FrameForwarder<Bitmap>? = null
    // Latest YOLO result, drawn into the live frames so the dashboard shows the same boxes.
    @Volatile private var liveObstacles: List<Obstacle> = emptyList()
    @Volatile private var liveObstaclesAt = 0L
    // Same idea for the phone's GPS position (the glasses have no GPS).
    @Volatile private var locationForwarder: FrameForwarder<Location>? = null
    /** Last GPS fix, for the /api/caution report when the glasses see a fall. */
    @Volatile private var lastLocation: Location? = null
    /** Facing direction from the glasses' compass (the phone's own compass is not used). */
    @Volatile private var espHeading: Float? = null
    @Volatile private var espHeadingAt = 0L
    private val fusedLocation by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let {
                lastLocation = it
                locationForwarder?.offer(it)
            }
        }
    }
    private var forwardClient: AiServerClient? = null
    private var forwardExecutor: ExecutorService? = null
    private var locationExecutor: ExecutorService? = null

    private val prefs by lazy { getSharedPreferences("clearpath", MODE_PRIVATE) }
    private var sourceType: SourceType
        get() = SourceType.entries.getOrElse(prefs.getInt("source", 0)) { SourceType.PHONE }
        set(value) = prefs.edit().putInt("source", value.ordinal).apply()
    private var wifiHost: String
        get() = prefs.getString("wifi_host", "")!!
        set(value) = prefs.edit().putString("wifi_host", value).apply()
    /** Set by long-pressing 問問題; AI_SERVER_URL in local.properties is the default. */
    private var aiServerUrl: String
        get() = prefs.getString("ai_server_url", null) ?: BuildConfig.AI_SERVER_URL
        set(value) = prefs.edit().putString("ai_server_url", value).apply()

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
        val savedPlaces = SavedPlaceResolver({ AiServerClient.normalizeBaseUrl(aiServerUrl) })
        navigator = Navigator(
            this, MapsClient(this, BuildConfig.MAPS_API_KEY), speaker, lifecycleScope, savedPlaces,
            heading = { freshEspHeading() },
        ) { msg ->
            runOnUiThread { statusText.text = msg }
        }
        voice = VoiceCommandListener(this, this)
        recorder = QuestionRecorder()
        answerPlayer = AnswerPlayer(this)
        beeper = try { ToneGenerator(AudioManager.STREAM_MUSIC, 80) } catch (e: RuntimeException) { null }
        askButton = findViewById(R.id.askButton)
        // The middle button used to be 問問題; it now walks the user home (long-press still sets the server).
        askButton.setOnClickListener { onHomePressed() }
        askButton.setOnLongClickListener { askServerUrl(); true }

        // 「前面有什麼」 and 「停止導航」 have no buttons any more; both are voice commands on the talk button.
        talkButton.setOnClickListener { onTalkPressed() }
        findViewById<Button>(R.id.sourceButton).setOnClickListener { onSourcePressed() }

        speaker.speak(getString(R.string.welcome))
    }

    override fun onStart() {
        super.onStart()
        ensurePermissionsAndStart()
        startFrameForwarding()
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
        promptToken++
        talkPrompting = false
        awaitingSource = false
        voice.cancel()
        source?.stop()
        source = null
        stopFrameForwarding()
        cancelQuestion()
    }

    override fun onDestroy() {
        super.onDestroy()
        navigator.stop(announce = false)
        voice.destroy()
        cancelQuestion()
        beeper?.release()
        monitor.shutdown()
        detector?.close()
        speaker.shutdown()
    }

    // --- Frame source ---------------------------------------------------------------------------

    private fun requiredPermissions(): List<String> {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION)
        // Without it Android 17+ silently drops traffic to the glasses and the AI server (connections time out).
        if (Build.VERSION.SDK_INT >= ANDROID_17) perms += PERMISSION_LOCAL_NETWORK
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
        }.also { it.start(liveUploadingSink()) }
    }

    /**
     * Passes frames to the obstacle monitor, and uploads each one as it arrives — before YOLO, so
     * the live view is not limited to the detector's speed (~100 ms per frame).
     */
    private fun liveUploadingSink() = object : FrameSink {
        override fun onFrame(frame: Bitmap) {
            frameForwarder?.offer(frame)
            monitor.onFrame(frame)
        }
        override fun onUltrasonic(distancesCm: IntArray) = monitor.onUltrasonic(distancesCm)
        override fun onStatus(message: String) = monitor.onStatus(message)
        override fun onFall(sizeG: Float) {
            reportCaution(sizeG)
            runOnUiThread { onFallAlert(sizeG) }
        }
        override fun onObstacleAlert(distanceCm: Int) {
            monitor.glassesWarnSonar = true
            runOnUiThread { showObstacleAlert(distanceCm) }
        }
        override fun onHeading(degrees: Float, name: String) {
            espHeading = degrees
            espHeadingAt = SystemClock.elapsedRealtime()
            // Turning the head should turn the dashboard arrow without waiting for the next GPS
            // fix: resend the last position when the heading moved enough (the gate keeps it ≤ 1/s).
            val sent = lastSentHeading
            val diff = if (sent == null) 360f else Math.abs(((degrees - sent + 540f) % 360f) - 180f)
            if (diff >= HEADING_RESEND_DEG) {
                lastLocation?.let { loc ->
                    if (locationForwarder?.offer(loc) == true) lastSentHeading = degrees
                }
            }
        }
    }

    /** The glasses' heading if it arrived in the last [HEADING_MAX_AGE_MS]; otherwise null. */
    private fun freshEspHeading(): Float? =
        espHeading?.takeIf { SystemClock.elapsedRealtime() - espHeadingAt <= HEADING_MAX_AGE_MS }

    /**
     * 影像來源: asks 「要用眼鏡還是手機鏡頭？」 aloud and listens for the answer, and shows the same
     * choice on screen for anyone who can see it. Whichever answers first wins.
     */
    private fun onSourcePressed() {
        if (voice.listening) voice.cancel()
        sourceDialog?.dismiss()
        val labels = arrayOf(
            getString(R.string.source_phone), getString(R.string.source_wifi),
        )
        sourceDialog = AlertDialog.Builder(this)
            .setTitle(R.string.choose_source)
            .setSingleChoiceItems(labels, sourceType.ordinal) { dialog, which ->
                dialog.dismiss()
                cancelSourceQuestion()
                val type = SourceType.entries[which]
                if (type == SourceType.WIFI) askWifiHost() else applySource(type)
            }
            .setOnDismissListener { sourceDialog = null }
            .show()
        val token = ++promptToken
        setStatus(getString(R.string.source_question))
        speaker.prompt(getString(R.string.source_question)) {
            if (token != promptToken || sourceDialog == null) return@prompt
            awaitingSource = true
            startListening(keepPrompt = true)
        }
    }

    private fun cancelSourceQuestion() {
        promptToken++
        if (awaitingSource) {
            awaitingSource = false
            if (voice.listening) voice.cancel()
        }
    }

    /** The spoken answer to 「要用眼鏡還是手機鏡頭？」. */
    private fun onSourceAnswer(text: String) {
        awaitingSource = false
        val glasses = SourceChoice.parse(text)
        if (glasses == null) {
            speaker.speak(getString(R.string.source_not_understood))
            return
        }
        val type = if (glasses) SourceType.WIFI else SourceType.PHONE
        sourceDialog?.dismiss()
        // By voice there is no address to type: the glasses are found automatically (or the saved address is used).
        applySource(type)
        speaker.speak(getString(if (type == SourceType.WIFI) R.string.source_set_wifi else R.string.source_set_phone))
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
        latestFrame = frame
        liveObstacles = obstacles
        liveObstaclesAt = SystemClock.elapsedRealtime()
        overlay.update(frame, obstacles)
        perfText.post { perfText.text = "YOLO $inferenceMs ms" }
    }

    override fun onUrgentWhileMuted() {
        val vibrator = getSystemService(Vibrator::class.java) ?: return
        vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 250, 120, 250), -1))
    }

    override fun onStatus(message: String) {
        runOnUiThread { sourceText.text = message }
        // Connection changes matter to someone who cannot see the screen.
        if (sourceType != SourceType.PHONE) speaker.speak(message.substringBefore('（'), Speaker.Priority.NORMAL)
    }

    // --- Voice commands ---------------------------------------------------------------------------

    /**
     * 說話: asks 「你想去哪裡？」 first, then listens. Pressing again while it asks cancels; pressing
     * again while it listens means "I'm done talking": what was said so far is recognised.
     * (It used to cancel there too, which threw the words away and showed 語音辨識失敗 code 5.)
     */
    private fun onTalkPressed() {
        if (voice.listening && !talkPrompting) {
            voice.finish()
            return
        }
        if (voice.listening || talkPrompting) {
            promptToken++
            talkPrompting = false
            speaker.stop()
            voice.cancel()
            talkButton.setText(R.string.talk)
            return
        }
        cancelSourceQuestion()
        if (asking) cancelQuestion()
        answerPlayer.stop()
        val token = ++promptToken
        talkPrompting = true
        setStatus(getString(R.string.talk_question))
        speaker.prompt(getString(R.string.talk_question)) {
            if (token != promptToken) return@prompt
            talkPrompting = false
            startListening()
        }
    }

    private fun startListening(keepPrompt: Boolean = false) {
        if (!keepPrompt) awaitingSource = false
        // The big button always wins: drop any question in progress (including its beep delay and a
        // pending answer) so a question and a voice command never share the microphone.
        if (asking) cancelQuestion()
        answerPlayer.stop()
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
        talkButton.setText(if (listening && !questionPending) R.string.listening else R.string.talk)
    }

    override fun onText(text: String) {
        if (questionPending) {
            questionPending = false
            asking = false
            return answerQuestion(text)
        }
        setStatus("你說：$text")
        if (awaitingSource) return onSourceAnswer(text)
        runCommand(CommandParser.parse(text), text)
    }

    private fun runCommand(command: Command, text: String) {
        when (val cmd = command) {
            is Command.Navigate ->
                if (!cmd.nearest && cmd.destination.lowercase() in HOME_WORDS) goHome()
                else navigator.navigateTo(cmd.destination, cmd.nearest)
            Command.StopNavigation -> navigator.stop()
            Command.DescribeScene -> describeScene()
            Command.Repeat -> navigator.repeatInstruction()
            Command.Help -> speaker.speak(getString(R.string.help))
            is Command.Unknown -> {
                // 說話 asked 「你想去哪裡？」, so a bare answer (「便利商店」) is the destination. The
                // recogniser often hears 「去」 as 「在」 (「去便利商店」 → 「在便利商店」): drop it.
                val dest = CommandParser.bareDestination(text)
                if (dest != null) navigator.navigateTo(dest, nearest = false)
                else speaker.speak("聽不懂「${cmd.text}」。${getString(R.string.help)}")
            }
        }
    }

    override fun onFailure(message: String) {
        if (questionPending) {
            questionPending = false
            return finishAsk(message)
        }
        awaitingSource = false
        setStatus(message)
        speaker.speak(message)
    }

    // --- Fall alert from the glasses ----------------------------------------------------------------

    /**
     * The glasses' MPU6050 saw a sudden change (possible fall). This wins over everything else:
     * whatever the user was doing (being asked a question, speaking, asking the AI, listening to
     * an answer) is dropped so 「小心」 is heard clearly, and the phone vibrates in case it is not.
     */
    private fun onFallAlert(sizeG: Float) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        Log.i(TAG, "Fall alert from the glasses (change ${"%.2f".format(sizeG)} g)")
        promptToken++
        talkPrompting = false
        cancelSourceQuestion()
        sourceDialog?.dismiss()
        if (voice.listening) voice.cancel()
        if (asking) cancelQuestion()
        answerPlayer.stop()
        talkButton.setText(R.string.talk)
        setStatus(getString(R.string.fall_status))
        speaker.speak(getString(R.string.fall_warning), Speaker.Priority.URGENT)
        getSystemService(Vibrator::class.java)?.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 600, 200, 600, 200, 600), -1)
        )
    }

    /**
     * Tells the AI server a fall happened: POST <server>/api/caution (JSON from
     * [AiServerClient.cautionJson]). Runs on its own thread; does nothing without a server address.
     */
    private fun reportCaution(sizeG: Float) {
        val url = AiServerClient.normalizeBaseUrl(aiServerUrl)
        if (url.isEmpty()) {
            Log.w(TAG, "Fall seen but no AI server set; /api/caution not sent")
            return
        }
        val loc = lastLocation
        val body = AiServerClient.cautionJson(
            sizeG, System.currentTimeMillis(), loc?.latitude, loc?.longitude, freshEspHeading(),
        ).toByteArray()
        Thread({
            try {
                val reply = AiServerClient(url, readTimeoutMs = FORWARD_READ_TIMEOUT_MS).sendCaution(body)
                Log.i(TAG, "Fall reported to $url/api/caution, server replied: $reply")
            } catch (e: Exception) {
                Log.w(TAG, "Fall report to /api/caution failed: ${e.message}")
            }
        }, "caution-upload").start()
    }

    /**
     * The glasses' middle sonar saw something close: say 「前方有障礙物，請小心」 at once.
     * While the microphone is open (a voice command such as 「去…」, or a question being recorded), while
     * the app is asking the user something, or while an AI question/answer is in progress, it only
     * vibrates: speaking would go into the microphone and cut off the prompt, so the command or
     * question could not be understood.
     */
    private fun showObstacleAlert(distanceCm: Int) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        Log.i(TAG, "Obstacle alert from the glasses ($distanceCm cm)")
        val busy = monitor.paused || monitor.voiceMuted || voice.listening || talkPrompting ||
            awaitingSource || asking || askQuiet
        if (busy) {
            getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(300, 255))
            return
        }
        setStatus(getString(R.string.obstacle_warning) + if (distanceCm > 0) "（$distanceCm 公分）" else "")
        speaker.speak(getString(R.string.obstacle_warning), Speaker.Priority.URGENT)
    }

    /** 導航到家: drops whatever the user was doing and starts the walk home. */
    private fun onHomePressed() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
            return
        }
        promptToken++
        talkPrompting = false
        if (voice.listening) voice.cancel()
        talkButton.setText(R.string.talk)
        cancelSourceQuestion()
        if (asking) cancelQuestion()
        answerPlayer.stop()
        speaker.stop()
        goHome()
    }

    private fun goHome() {
        setStatus(getString(R.string.home_status))
        navigator.navigateToFixed(HOME)
    }

    private fun describeScene() {
        val text = monitor.describeScene()
        setStatus(text)
        speaker.speak(text, Speaker.Priority.URGENT)
    }

    private fun setStatus(text: String) {
        statusText.text = text
    }

    // --- 問問題 (no AI server) ----------------------------------------------------------------------
    // Press 問問題 → 「你想問什麼？」 → beep → the user asks (「前面有什麼」) → recording stops by itself
    // (the glasses' microphone while they are connected) → Android's recogniser turns it into text →
    // a command (導航, 停止導航, ...) is carried out; anything else is answered with what the camera
    // sees (YOLO). Press again to stop recording early. Long-press still sets the server address used
    // for fall reports and location.
    // The version that sent the question to the AI server: backup/MainActivity.kt.before-remove-ai-ask

    private fun onAskPressed() {
        if (recorder.isRecording) {
            recorder.stop()
            return
        }
        if (asking) {
            // Waiting for (or listening to) an answer: pressing again cancels it, so nobody gets stuck.
            cancelQuestion()
            finishAsk(getString(R.string.ask_cancelled))
            return
        }
        val missing = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= ANDROID_17) add(PERMISSION_LOCAL_NETWORK)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        if (voice.listening) voice.cancel()
        cancelSourceQuestion()
        talkPrompting = false
        answerPlayer.stop()
        setAskQuiet(true)   // no obstacle warnings from here until the answer has sunk in
        val generation = ++askGeneration
        asking = true
        askButton.setText(R.string.ask_recording)
        setStatus(getString(R.string.ask_question))
        // Ask first, then go quiet and beep: the microphone must not record the question being asked.
        speaker.prompt(getString(R.string.ask_question)) {
            if (generation != askGeneration || !asking) return@prompt
            setQuietForMicrophone(true)
            setStatus(getString(R.string.ask_recording_status))
            // The beep tells someone who cannot see the screen when to start talking. With the
            // glasses it plays on their speaker, and recording waits until it is over (their
            // microphone sits right next to it).
            val glassesBeepMs = if (GlassesAudio.connected) GlassesAudio.beep() else -1L
            if (glassesBeepMs < 0) beeper?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            val start = Runnable {
                pendingRecordingStart = null
                if (generation == askGeneration && asking && !recorder.isRecording) {
                    recorder.start { result -> runOnUiThread { onQuestionRecorded(generation, result) } }
                }
            }
            pendingRecordingStart = start
            askButton.postDelayed(start, if (glassesBeepMs >= 0) glassesBeepMs + GLASSES_BEEP_GAP_MS else BEEP_LEAD_MS)
        }
    }

    private fun onQuestionRecorded(generation: Int, result: QuestionRecorder.Result) {
        // A recording that was cancelled after it finished, but before this ran, is dropped here.
        if (generation != askGeneration || !asking) return
        setQuietForMicrophone(false)
        askButton.setText(R.string.ask)
        when (result) {
            QuestionRecorder.Result.NoSpeech -> finishAsk(getString(R.string.ask_no_speech))
            is QuestionRecorder.Result.Failed -> finishAsk(result.message)
            is QuestionRecorder.Result.Speech -> recognizeQuestion(result.wav)
        }
    }

    /** Turns the recorded question into text; the answer comes from [onText] → [answerQuestion]. */
    private fun recognizeQuestion(wav: ByteArray) {
        val pcm = WavPcm.toMonoPcm(wav, QuestionRecorder.SAMPLE_RATE)
            ?: return finishAsk(getString(R.string.ask_play_failed))
        setStatus(getString(R.string.ask_recognizing))
        questionPending = true
        voice.recognizeRecorded(pcm, QuestionRecorder.SAMPLE_RATE)
    }

    /**
     * The recognised question. Commands (「帶我去…」「停止導航」) are carried out; anything else
     * (「前面有什麼」「這是什麼」「有沒有人」) is answered with what the camera sees, the only thing
     * the app can answer without the AI server.
     */
    private fun answerQuestion(text: String) {
        askButton.setText(R.string.ask)
        val cmd = CommandParser.parse(text)
        if (cmd is Command.Unknown) {
            val answer = monitor.describeScene()
            setStatus("你問：$text\n$answer")
            // Warnings stay quiet until the answer has been said, plus a moment to take it in.
            speaker.prompt(answer) { endAskQuietSoon() }
        } else {
            setStatus("你問：$text")
            runCommand(cmd, text)
            endAskQuietSoon()
        }
    }

    private fun finishAsk(message: String) {
        asking = false
        speaker.suppressed = false
        monitor.urgentOnly = false
        setAskQuiet(true)
        setStatus(message)
        speaker.prompt(message) { endAskQuietSoon() }
    }

    // ---- Quiet while asking: obstacle warnings do not talk over 問問題 -----------------------------

    /**
     * True from pressing 問問題 until [ASK_QUIET_GRACE_MS] after its answer was said. Obstacle
     * warnings (camera and the glasses' sonar) then only vibrate, so the question and the answer are
     * not cut off and the user has a moment to take the answer in. A fall still interrupts.
     */
    private var askQuiet = false
    private val endAskQuiet = Runnable { setAskQuiet(false) }

    private fun setAskQuiet(quiet: Boolean) {
        askButton.removeCallbacks(endAskQuiet)
        askQuiet = quiet
        monitor.voiceMuted = quiet
    }

    private fun endAskQuietSoon() {
        askButton.removeCallbacks(endAskQuiet)
        askButton.postDelayed(endAskQuiet, ASK_QUIET_GRACE_MS)
    }

    /** Drops a question in progress, e.g. when the app goes to the background. */
    private fun cancelQuestion() {
        askGeneration++
        pendingRecordingStart?.let { askButton.removeCallbacks(it) }
        pendingRecordingStart = null
        recorder.cancel()
        if (questionPending) {
            questionPending = false
            voice.cancel()
        }
        answerPlayer.stop()
        speaker.suppressed = false
        setAskQuiet(false)
        monitor.urgentOnly = false
        if (asking) {
            asking = false
            setQuietForMicrophone(false)
            askButton.setText(R.string.ask)
        }
    }

    /** Same quiet mode as while listening to a voice command: no warnings into the microphone. */
    private fun setQuietForMicrophone(quiet: Boolean) {
        monitor.paused = quiet
        speaker.suppressed = quiet
        if (quiet) speaker.stop()
    }

    private fun askServerUrl() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(aiServerUrl)
            hint = getString(R.string.ai_server_hint)
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = android.widget.FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.ai_server_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                aiServerUrl = input.text.toString().trim()
                val url = AiServerClient.normalizeBaseUrl(aiServerUrl)
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) startFrameForwarding()
                setStatus(if (url.isEmpty()) getString(R.string.ai_server_cleared) else getString(R.string.ai_server_set, url))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // --- Live frames for the web frontend --------------------------------------------------------

    /**
     * While an AI server is set, upload frames to /api/videoframe as they arrive, up to 30 per
     * second (see [FrameForwarder]), and the GPS position every 3 s. Runs only while the app is
     * visible, like the camera itself.
     */
    private fun startFrameForwarding() {
        stopFrameForwarding()
        val url = AiServerClient.normalizeBaseUrl(aiServerUrl)
        if (url.isEmpty()) return
        // Storing a frame is instant on the server; don't wait the 90 s a question may take.
        val client = AiServerClient(url, readTimeoutMs = FORWARD_READ_TIMEOUT_MS)
        val executor = Executors.newSingleThreadExecutor()
        forwardClient = client
        forwardExecutor = executor
        frameForwarder = FrameForwarder(
            encode = { it.toLiveJpeg() },
            upload = client::sendLiveFrame,
            executor = executor,
            nowMs = SystemClock::elapsedRealtime,
            onError = { Log.d(TAG, "Live frame upload failed: ${it.message}") },
        )
        startLocationUpload(client)
    }

    @Volatile private var locationUsesTelemetry = false
    @Volatile private var lastSentHeading: Float? = null
    private var addressCache: Pair<Location, String>? = null

    /**
     * Street address for /api/telemetry (the server requires one). Looked up again only after
     * moving [ADDRESS_REFRESH_M]; falls back to the coordinates when there is no geocoder or network.
     * Runs on the location upload thread.
     */
    private fun addressFor(loc: Location): String {
        addressCache?.let { (at, text) -> if (at.distanceTo(loc) < ADDRESS_REFRESH_M) return text }
        val text = try {
            @Suppress("DEPRECATION")
            Geocoder(this, java.util.Locale.TAIWAN).getFromLocation(loc.latitude, loc.longitude, 1)
                ?.firstOrNull()?.getAddressLine(0).orEmpty()
        } catch (e: Exception) {
            Log.d(TAG, "Geocoder failed: ${e.message}")
            ""
        }
        val result = text.ifBlank { "%.6f, %.6f".format(java.util.Locale.US, loc.latitude, loc.longitude) }
        addressCache = loc to result
        return result
    }

    /** The phone's battery 0–100 (the server's telemetry requires a value). */
    private fun phoneBatteryPercent(): Int =
        getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.takeIf { it in 0..100 } ?: 100

    /** Sends the phone's GPS position to /api/location about every [LOCATION_EVERY_MS]. */
    @SuppressLint("MissingPermission") // checked just below; requested at startup
    private fun startLocationUpload(client: AiServerClient) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        // Its own thread, so a burst of frame uploads never delays the position.
        val executor = Executors.newSingleThreadExecutor()
        locationExecutor = executor
        locationForwarder = FrameForwarder(
            // With the glasses' heading: /api/telemetry (the dashboard's map arrow turns with it).
            // Without (glasses not connected): /api/location as before. encode and upload run
            // back to back on this one executor, so the path chosen in encode is the one used.
            encode = { loc ->
                val heading = freshEspHeading()
                locationUsesTelemetry = heading != null
                if (heading != null) {
                    AiServerClient.telemetryJson(
                        loc.latitude, loc.longitude, addressFor(loc), heading, phoneBatteryPercent(),
                    ).toByteArray()
                } else {
                    AiServerClient.locationJson(loc.latitude, loc.longitude).toByteArray()
                }
            },
            upload = { if (locationUsesTelemetry) client.sendTelemetryJson(it) else client.sendLocationJson(it) },
            executor = executor,
            nowMs = SystemClock::elapsedRealtime,
            // At most once a second: GPS fixes (every ~3 s) plus resends when the glasses turn.
            gate = UploadGate(minIntervalMs = HEADING_MIN_INTERVAL_MS),
            onError = { Log.d(TAG, "Location upload failed: ${it.message}") },
        )
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, LOCATION_EVERY_MS)
            .setMinUpdateIntervalMillis(LOCATION_MIN_INTERVAL_MS)
            .build()
        try {
            fusedLocation.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
        } catch (e: SecurityException) {
            Log.w(TAG, "No location permission; location upload disabled", e)
            locationForwarder = null
        }
    }

    private fun stopFrameForwarding() {
        frameForwarder = null
        locationForwarder = null
        fusedLocation.removeLocationUpdates(locationCallback)
        forwardClient?.cancel()
        forwardClient = null
        forwardExecutor?.shutdownNow()
        forwardExecutor = null
        locationExecutor?.shutdownNow()
        locationExecutor = null
    }

    /**
     * Smaller JPEG for the live view: at most [LIVE_WIDTH] wide (the glasses' own 320×240), so 30
     * frames a second stay light on the hotspot, with the latest obstacle boxes drawn in. Frames
     * go out before YOLO, so the boxes are from the previous detection (~0.1–0.2 s old), the same
     * lag as the on-screen overlay. Boxes older than [LIVE_BOXES_MAX_AGE_MS] are left out.
     * 問問題 keeps the sharper, box-free [toJpeg].
     */
    private fun Bitmap.toLiveJpeg(): ByteArray {
        val fresh = SystemClock.elapsedRealtime() - liveObstaclesAt <= LIVE_BOXES_MAX_AGE_MS
        val annotated = LiveFrameAnnotator.annotate(this, if (fresh) liveObstacles else emptyList(), LIVE_WIDTH)
        val out = ByteArrayOutputStream()
        annotated.compress(Bitmap.CompressFormat.JPEG, LIVE_JPEG_QUALITY, out)
        annotated.recycle()
        return out.toByteArray()
    }

    /** JPEG for the AI server, at most [MAX_UPLOAD_WIDTH] wide (the glasses send 320×240 anyway). */
    private fun Bitmap.toJpeg(): ByteArray {
        val scaled = if (width > MAX_UPLOAD_WIDTH) {
            Bitmap.createScaledBitmap(this, MAX_UPLOAD_WIDTH, height * MAX_UPLOAD_WIDTH / width, true)
        } else {
            this
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
        if (scaled !== this) scaled.recycle()
        return out.toByteArray()
    }

    companion object {
        private const val TAG = "ClearPath"
        /**
         * 家 for now: 銘傳大學桃園校區, 333桃園市龜山區山頂里德明路5號. Coordinates from Google Places
         * (「銘傳大學(桃園校區)」), fixed here so the home button needs no place search.
         */
        private val HOME = Place("家", "333桃園市龜山區山頂里德明路5號", LatLng(24.9844808, 121.3423518))
        /** What 「回家」 / "go home" parse to (CommandParser). */
        private val HOME_WORDS = setOf("家", "home")
        private const val BEEP_LEAD_MS = 250L
        /** After the glasses' beep has played, wait this long before their microphone records. */
        private const val GLASSES_BEEP_GAP_MS = 150L
        /** After 問問題 has been answered, obstacle warnings stay quiet this much longer. */
        private const val ASK_QUIET_GRACE_MS = 3_000L
        private const val MAX_UPLOAD_WIDTH = 640
        private const val FORWARD_READ_TIMEOUT_MS = 3_000
        private const val LIVE_WIDTH = 320
        private const val LIVE_JPEG_QUALITY = 70
        private const val LIVE_BOXES_MAX_AGE_MS = 1_000L
        private const val LOCATION_EVERY_MS = 3_000L
        private const val LOCATION_MIN_INTERVAL_MS = 2_500L
        /** The glasses send their heading twice a second; older than this means the link is gone. */
        private const val HEADING_MAX_AGE_MS = 3_000L
        private const val ADDRESS_REFRESH_M = 30f
        /** Heading change that resends the position, and the fastest rate it may go out at. */
        private const val HEADING_RESEND_DEG = 5f
        private const val HEADING_MIN_INTERVAL_MS = 1_000L
        private const val ANDROID_17 = 37
        private const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
