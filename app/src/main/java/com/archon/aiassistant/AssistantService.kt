package com.archon.aiassistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.PendingIntent
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local sherpa-onnx keyword spotting runs on one AudioRecord stream.
 * Android speech recognition is opened only after a wake phrase, for one command.
 */
class AssistantService : Service(), RecognitionListener, TextToSpeech.OnInitListener {
    private val handler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val audioExecutor = Executors.newSingleThreadExecutor()
    private var spotter: KeywordSpotter? = null
    @Volatile private var wakeLoopActive = false
    @Volatile private var commandActive = false
    @Volatile private var activeRecord: AudioRecord? = null
    private var commandRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var wakePhrase = "hey archon"
    private var pendingSpeech: Pair<String, (() -> Unit)?>? = null
    private var speechContinuation: (() -> Unit)? = null
    private var lastStatus = "Assistant stopped"
    private var preserveStopStatus = false

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "ARCHON assistant", NotificationManager.IMPORTANCE_LOW)
            )
        }
        wakePhrase = getSharedPreferences("archon_profile", MODE_PRIVATE)
            .getString("wake_phrase", "hey archon")?.trim()
            ?.takeIf { it.isNotBlank() } ?: "hey archon"
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            preserveStopStatus = true
            updateStatus("Assistant stopped by you")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val notification = buildNotification("Starting ARCHON microphone service…")
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else startForeground(NOTIFICATION_ID, notification)
        } catch (error: Throwable) {
            Log.e("ARCHON", "Foreground service start failed", error)
            stopSelf()
            return START_NOT_STICKY
        }

        if (running.compareAndSet(false, true)) {
            updateStatus("Loading offline wake-word model…")
            // Load the native ONNX model off the UI thread to avoid freezing
            // or triggering an Activity startup timeout on slower phones.
            audioExecutor.execute {
                try {
                    val modelDir = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
                    val model = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = "$modelDir/encoder-epoch-12-avg-2-chunk-16-left-64.onnx",
                            decoder = "$modelDir/decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
                            joiner = "$modelDir/joiner-epoch-12-avg-2-chunk-16-left-64.onnx"
                        ),
                        tokens = "$modelDir/tokens.txt",
                        modelType = "zipformer2",
                        numThreads = 2,
                        provider = "cpu"
                    )
                    val loadedSpotter = KeywordSpotter(
                        assetManager = assets,
                        config = KeywordSpotterConfig(
                            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                            modelConfig = model,
                            keywordsScore = 1.5f,
                            keywordsThreshold = 0.35f
                        )
                    )
                    handler.post {
                        if (running.get()) {
                            spotter = loadedSpotter
                            startWakeEngine()
                        } else {
                            try { loadedSpotter.release() } catch (_: Exception) {}
                        }
                    }
                } catch (error: Throwable) {
                    Log.e("ARCHON", "Wake-word engine initialization failed", error)
                    handler.post {
                        stopWithStatus("Wake engine error: ${error.javaClass.simpleName}: ${error.message ?: "model initialization failed"}")
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startWakeEngine() {
        if (!running.get() || commandActive || wakeLoopActive) return
        try {
            val minBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBytes <= 0) throw IllegalStateException("Unsupported microphone format")
            val record = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBytes * 2, SAMPLE_RATE)
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                throw IllegalStateException("Microphone initialization failed")
            }
            val stream = spotter?.createStream(wakePhrase.uppercase(Locale.ROOT))
                ?: throw IllegalStateException("Wake model is not loaded")
            record.startRecording()
            activeRecord = record
            wakeLoopActive = true
            updateStatus("Listening offline for “$wakePhrase”")
            audioExecutor.execute { processWakeAudio(record, stream) }
        } catch (error: Throwable) {
            Log.e("ARCHON", "Microphone initialization failed", error)
            wakeLoopActive = false
            stopWithStatus("Microphone error: ${error.javaClass.simpleName}: ${error.message ?: "audio initialization failed"}")
        }
    }

    private fun processWakeAudio(record: AudioRecord, stream: OnlineStream) {
        val buffer = ShortArray(SAMPLE_RATE / 10)
        try {
            while (running.get() && wakeLoopActive && !commandActive) {
                val count = record.read(buffer, 0, buffer.size)
                if (count <= 0) continue
                val samples = FloatArray(count) { buffer[it] / 32768.0f }
                stream.acceptWaveform(samples, SAMPLE_RATE)
                val kws = spotter ?: break
                while (kws.isReady(stream)) {
                    kws.decode(stream)
                    val detected = kws.getResult(stream).keyword
                    if (detected.isNotBlank()) {
                        kws.reset(stream)
                        handler.post { onWakePhraseDetected() }
                        return
                    }
                }
            }
        } catch (_: Exception) {
            if (running.get() && wakeLoopActive) {
                handler.post { stopWithStatus("Offline wake listener stopped unexpectedly") }
            }
        } finally {
            try { stream.release() } catch (_: Exception) {}
            try { record.stop() } catch (_: Exception) {}
            try { record.release() } catch (_: Exception) {}
            if (activeRecord === record) activeRecord = null
        }
    }

    private fun onWakePhraseDetected() {
        if (!running.get() || commandActive) return
        commandActive = true
        wakeLoopActive = false
        try { activeRecord?.stop() } catch (_: Exception) {}
        updateStatus("Wake phrase detected")
        if (!OwnerVoiceProfile.isReady(this)) {
            finishCommandWithMessage("Owner voice profile is missing. Please enroll your voice again.")
            return
        }
        speak("Please say: I am the owner and I authorize ARCHON to listen to my commands") { verifyOwnerVoice() }
    }

    private fun verifyOwnerVoice() {
        updateStatus("Verifying owner voice…")
        audioExecutor.execute {
            val verified = try {
                val pcm = OwnerVoiceProfile.capturePcm(this, 4500)
                OwnerVoiceProfile.verify(this, pcm)
            } catch (error: Throwable) {
                Log.e("ARCHON", "Owner voice verification failed", error)
                false
            }
            handler.post {
                if (!running.get()) return@post
                if (verified) {
                    speak("Owner verified. I'm listening.") { startCommandRecognition() }
                } else {
                    finishCommandWithMessage("Voice not recognized. Access denied.")
                }
            }
        }
    }

    private fun startCommandRecognition() {
        if (!running.get()) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            finishCommandWithMessage("Speech recognition is unavailable on this phone.")
            return
        }
        try {
            commandRecognizer?.destroy()
            commandRecognizer = SpeechRecognizer.createSpeechRecognizer(this).also {
                it.setRecognitionListener(this)
            }
            val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            updateStatus("Listening for your command")
            commandRecognizer?.startListening(speechIntent)
        } catch (_: Exception) {
            finishCommandWithMessage("I couldn't start command recognition.")
        }
    }

    private fun finishCommandWithMessage(message: String) {
        destroyCommandRecognizer()
        speak(message) { resumeWakeListening() }
    }

    private fun resumeWakeListening() {
        if (!running.get()) return
        commandActive = false
        startWakeEngine()
    }

    private fun executeCommand(rawCommand: String) {
        val command = normalize(rawCommand)
        when {
            command.contains("stop listening") || command.contains("turn off assistant") ->
                speak("Stopping ARCHON") { stopSelf() }
            command.contains("time") -> {
                val time = DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault()).format(Date())
                speak("The time is $time") { resumeWakeListening() }
            }
            command.startsWith("open ") || command.startsWith("launch ") -> {
                val appName = command.removePrefix("open ").removePrefix("launch ").trim()
                openApp(appName)
            }
            else -> speak("I heard $command, but that command is not available yet") {
                resumeWakeListening()
            }
        }
    }

    private fun openApp(name: String) {
        val key = name.lowercase(Locale.ROOT)
        val packages = when {
            key.contains("youtube") -> listOf("com.google.android.youtube")
            key.contains("whatsapp") -> listOf("com.whatsapp")
            key.contains("chrome") || key.contains("browser") -> listOf("com.android.chrome")
            key.contains("settings") -> listOf("com.android.settings")
            key.contains("camera") -> listOf("com.android.camera2", "com.google.android.GoogleCamera")
            key.contains("maps") -> listOf("com.google.android.apps.maps")
            key.contains("instagram") -> listOf("com.instagram.android")
            key.contains("phone") || key.contains("dialer") -> listOf("com.google.android.dialer", "com.android.dialer")
            else -> emptyList()
        }
        val launchIntent = packages.firstNotNullOfOrNull { target ->
            try { packageManager.getLaunchIntentForPackage(target) } catch (_: Exception) { null }
        }
        if (launchIntent == null) {
            speak("I couldn't find $name on this phone") { resumeWakeListening() }
            return
        }
        try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            speak("Opening $name") { resumeWakeListening() }
        } catch (_: Exception) {
            speak("Android did not allow me to open $name from the background") { resumeWakeListening() }
        }
    }

    private fun normalize(value: String): String = value.lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private fun speak(message: String, afterSpeech: (() -> Unit)? = null) {
        updateStatus(message)
        if (!ttsReady || tts == null) {
            pendingSpeech = message to afterSpeech
            return
        }
        speakNow(message, afterSpeech)
    }

    private fun speakNow(message: String, afterSpeech: (() -> Unit)?) {
        speechContinuation = afterSpeech
        val result = tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null,
            "archon-${System.currentTimeMillis()}") ?: TextToSpeech.ERROR
        if (result == TextToSpeech.ERROR) {
            val continuation = speechContinuation
            speechContinuation = null
            handler.postDelayed({ continuation?.invoke() }, 900)
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        ttsReady = true
        tts?.language = Locale.getDefault()
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                handler.post {
                    val continuation = speechContinuation
                    speechContinuation = null
                    continuation?.invoke()
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                handler.post {
                    val continuation = speechContinuation
                    speechContinuation = null
                    continuation?.invoke()
                }
            }
        })
        val queued = pendingSpeech
        pendingSpeech = null
        if (queued != null) speakNow(queued.first, queued.second)
    }

    override fun onReadyForSpeech(params: Bundle?) { updateStatus("Listening for your command") }
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onPartialResults(partialResults: Bundle?) {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onResults(results: Bundle?) {
        val transcript = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull().orEmpty()
        destroyCommandRecognizer()
        if (transcript.isBlank()) finishCommandWithMessage("I didn't catch that. Please say your wake phrase again.")
        else executeCommand(transcript)
    }

    override fun onError(error: Int) {
        destroyCommandRecognizer()
        if (running.get() && commandActive) {
            finishCommandWithMessage("I couldn't understand that command. Please try again.")
        }
    }

    private fun destroyCommandRecognizer() {
        try { commandRecognizer?.cancel(); commandRecognizer?.destroy() } catch (_: Exception) {}
        commandRecognizer = null
    }

    private fun buildNotification(message: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val contentPendingIntent = PendingIntent.getActivity(
            this, 100, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, AssistantService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this, 101, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ARCHON is active")
            .setContentText(message)
            .setContentIntent(contentPendingIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPendingIntent)
            .build()
    }

    private fun stopWithStatus(message: String) {
        preserveStopStatus = true
        updateStatus(message)
        stopSelf()
    }

    private fun updateStatus(message: String) {
        lastStatus = message
        getSharedPreferences("archon_runtime", MODE_PRIVATE).edit()
            .putString("assistant_status", message).apply()
        try { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message)) } catch (_: Exception) {}
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS, message))
    }

    override fun onDestroy() {
        running.set(false)
        wakeLoopActive = false
        try { activeRecord?.stop() } catch (_: Exception) {}
        destroyCommandRecognizer()
        try { spotter?.release() } catch (_: Exception) {}
        spotter = null
        pendingSpeech = null
        speechContinuation = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        audioExecutor.shutdownNow()
        val finalStatus = if (preserveStopStatus) lastStatus else "Assistant stopped"
        getSharedPreferences("archon_runtime", MODE_PRIVATE).edit()
            .putString("assistant_status", finalStatus).apply()
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS, finalStatus))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STATUS = "com.archon.aiassistant.ACTION_STATUS"
        private const val ACTION_STOP = "com.archon.aiassistant.ACTION_STOP"
        const val EXTRA_STATUS = "assistant_status"
        private const val CHANNEL = "archon_assistant"
        private const val NOTIFICATION_ID = 42
        private const val SAMPLE_RATE = 16000
    }
}
