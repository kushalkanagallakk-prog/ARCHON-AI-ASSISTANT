package com.archon.aiassistant

import ai.picovoice.porcupine.Porcupine
import ai.picovoice.porcupine.PorcupineManager
import ai.picovoice.porcupine.PorcupineManagerCallback
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ARCHON listening state machine:
 * Porcupine continuously detects the custom wake phrase on-device.
 * Only after a wake event do we briefly use Android speech-to-text for one command.
 * The recognizer is never looped to detect the wake phrase.
 */
class AssistantService : Service(), RecognitionListener, TextToSpeech.OnInitListener {
    private val handler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val modelExecutor = Executors.newSingleThreadExecutor()

    private var wakeManager: PorcupineManager? = null
    private var commandRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var commandActive = false
    private var wakePhrase = "hey archon"
    private var accessKey = ""
    private var modelFile: File? = null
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
        val notification = buildNotification("Starting wake-word engine…")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (running.compareAndSet(false, true)) {
            accessKey = SecureKeyStore(this).readPicovoiceKey().orEmpty()
            if (accessKey.isBlank()) {
                stopWithStatus("Add your Picovoice AccessKey in ARCHON Settings")
                return START_NOT_STICKY
            }
            prepareWakeModel()
        }
        return START_NOT_STICKY
    }

    private fun prepareWakeModel() {
        val file = File(filesDir, "archon-wake-word.ppn")
        modelFile = file
        val profile = getSharedPreferences("archon_profile", MODE_PRIVATE)
        val savedModelPhrase = profile.getString("wake_model_phrase", null)
        if (file.exists() && file.length() > 0L && savedModelPhrase == wakePhrase) {
            startWakeEngine()
            return
        }

        updateStatus("Creating your custom wake phrase model…")
        modelExecutor.execute {
            try {
                file.delete()
                Porcupine.trainWakeWordFromPhrase(accessKey, file.absolutePath, "en", wakePhrase)
                if (!file.exists() || file.length() == 0L) {
                    throw IllegalStateException("Wake-word model file was not created")
                }
                profile.edit().putString("wake_model_phrase", wakePhrase).apply()
                handler.post { if (running.get()) startWakeEngine() }
            } catch (_: Exception) {
                file.delete()
                handler.post {
                    stopWithStatus("Wake phrase setup failed. Check your AccessKey and internet.")
                }
            }
        }
    }

    private fun startWakeEngine() {
        if (!running.get() || commandActive || wakeManager != null) return
        val keywordFile = modelFile ?: return
        try {
            val manager = PorcupineManager.Builder()
                .setAccessKey(accessKey)
                .setKeywordPath(keywordFile.absolutePath)
                .setSensitivity(0.65f)
                .setErrorCallback { error ->
                    handler.post {
                        if (running.get()) {
                            stopWithStatus("Wake engine error: ${error.message ?: "audio failure"}")
                        }
                    }
                }
                .build(this, PorcupineManagerCallback {
                    handler.post { onWakePhraseDetected() }
                })
            wakeManager = manager
            manager.start()
            updateStatus("Listening for “$wakePhrase”")
        } catch (_: Exception) {
            releaseWakeEngine()
            stopWithStatus("Could not start wake-word engine. Check microphone access.")
        }
    }

    private fun onWakePhraseDetected() {
        if (!running.get() || commandActive) return
        commandActive = true
        releaseWakeEngine()
        updateStatus("Wake phrase detected")
        speak("Yes, I'm listening") {
            startCommandRecognition()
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
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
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
            command.contains("stop listening") || command.contains("turn off assistant") -> {
                speak("Stopping ARCHON") { stopSelf() }
            }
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
        val launchIntent = packages.firstNotNullOfOrNull { targetPackage ->
            try { packageManager.getLaunchIntentForPackage(targetPackage) } catch (_: Exception) { null }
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
            speak("Android did not allow me to open $name from the background") {
                resumeWakeListening()
            }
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
        val result = tts?.speak(
            message,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "archon-${System.currentTimeMillis()}"
        ) ?: TextToSpeech.ERROR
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

    override fun onReadyForSpeech(params: Bundle?) {
        updateStatus("Listening for your command")
    }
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
        if (transcript.isBlank()) {
            finishCommandWithMessage("I didn't catch that. Say your wake phrase again.")
        } else {
            executeCommand(transcript)
        }
    }

    override fun onError(error: Int) {
        destroyCommandRecognizer()
        if (running.get() && commandActive) {
            finishCommandWithMessage("I couldn't understand that command. Please try again.")
        }
    }

    private fun destroyCommandRecognizer() {
        try {
            commandRecognizer?.cancel()
            commandRecognizer?.destroy()
        } catch (_: Exception) {}
        commandRecognizer = null
    }

    private fun releaseWakeEngine() {
        val manager = wakeManager ?: return
        wakeManager = null
        try { manager.stop() } catch (_: Exception) {}
        try { manager.delete() } catch (_: Exception) {}
    }

    private fun buildNotification(message: String): Notification =
        if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("ARCHON is active")
                .setContentText(message)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("ARCHON is active")
                .setContentText(message)
                .setOngoing(true)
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
        try {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(message))
        } catch (_: Exception) {}
        sendBroadcast(
            Intent(ACTION_STATUS)
                .setPackage(packageName)
                .putExtra(EXTRA_STATUS, message)
        )
    }

    override fun onDestroy() {
        running.set(false)
        modelExecutor.shutdownNow()
        releaseWakeEngine()
        destroyCommandRecognizer()
        pendingSpeech = null
        speechContinuation = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        val finalStatus = if (preserveStopStatus) lastStatus else "Assistant stopped"
        getSharedPreferences("archon_runtime", MODE_PRIVATE).edit()
            .putString("assistant_status", finalStatus).apply()
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS, finalStatus))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STATUS = "com.archon.aiassistant.ACTION_STATUS"
        const val EXTRA_STATUS = "assistant_status"
        private const val CHANNEL = "archon_assistant"
        private const val NOTIFICATION_ID = 42
    }
}
