package com.archon.aiassistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground speech loop. Android's installed speech recognition provider converts
 * speech to text; ARCHON matches the saved wake phrase and dispatches basic commands.
 * Audio is not saved by this service. Recognition may use the device/network provider.
 */
class AssistantService : Service(), RecognitionListener, TextToSpeech.OnInitListener {
    private val handler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var listening = false
    private var awaitingCommand = false
    private var wakePhrase = "hey archon"

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "ARCHON assistant", NotificationManager.IMPORTANCE_LOW)
            )
        }
        wakePhrase = getSharedPreferences("archon_profile", MODE_PRIVATE)
            .getString("wake_phrase", "hey archon")?.trim()?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotBlank() } ?: "hey archon"
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification("Starting voice recognition…")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateNotification("No speech recognition service is available")
            stopSelf()
            return START_NOT_STICKY
        }
        if (running.compareAndSet(false, true)) {
            try {
                recognizer = SpeechRecognizer.createSpeechRecognizer(this).also {
                    it.setRecognitionListener(this)
                }
                updateNotification("Listening for “$wakePhrase”")
                startListening()
            } catch (_: Exception) {
                updateNotification("Could not start speech recognition")
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts?.language = Locale.getDefault()
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    handler.post { scheduleListening(350) }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    handler.post { scheduleListening(350) }
                }
            })
        }
    }

    private fun startListening() {
        if (!running.get() || listening || tts?.isSpeaking == true) return
        val speech = recognizer ?: return
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            listening = true
            speech.startListening(intent)
        } catch (_: Exception) {
            listening = false
            scheduleListening(1200)
        }
    }

    private fun scheduleListening(delayMs: Long = 650) {
        if (!running.get()) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ startListening() }, delayMs)
    }

    override fun onReadyForSpeech(params: android.os.Bundle?) {
        updateNotification(if (awaitingCommand) "Listening for your command" else "Waiting for “$wakePhrase”")
    }
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() { listening = false }
    override fun onError(error: Int) {
        listening = false
        if (running.get()) scheduleListening(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1400 else 700)
    }

    override fun onResults(results: android.os.Bundle?) {
        listening = false
        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val transcript = matches?.firstOrNull().orEmpty()
        if (transcript.isBlank()) {
            scheduleListening()
            return
        }
        processTranscript(transcript)
    }

    private fun processTranscript(raw: String) {
        val spoken = normalize(raw)
        val wake = normalize(wakePhrase)
        if (!awaitingCommand) {
            val wakeIndex = spoken.indexOf(wake)
            if (wakeIndex >= 0) {
                val remainder = spoken.substring(wakeIndex + wake.length).trim()
                awaitingCommand = true
                if (remainder.isNotBlank()) {
                    speak("Yes, I'm listening. $remainder")
                    handler.postDelayed({ if (running.get() && awaitingCommand) executeCommand(remainder) }, 1700)
                } else {
                    speak("Yes, I'm listening")
                }
            } else {
                scheduleListening()
            }
            return
        }
        executeCommand(spoken)
    }

    private fun executeCommand(command: String) {
        awaitingCommand = false
        when {
            command.contains("time") -> {
                val time = DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault()).format(Date())
                speak("The time is $time")
            }
            command.startsWith("open ") || command.startsWith("launch ") -> {
                val appName = command.removePrefix("open ").removePrefix("launch ").trim()
                openApp(appName)
            }
            command.contains("stop listening") || command.contains("turn off assistant") -> {
                speak("Stopping ARCHON")
                handler.postDelayed({ stopSelf() }, 1800)
            }
            else -> speak("I heard $command, but that command is not available yet")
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
        val launch = packages.firstNotNullOfOrNull { packageName ->
            try { packageManager.getLaunchIntentForPackage(packageName) } catch (_: Exception) { null }
        }
        if (launch == null) {
            speak("I couldn't find $name on this phone")
            return
        }
        try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launch)
            speak("Opening $name")
        } catch (_: Exception) {
            speak("I couldn't open $name")
        }
    }

    private fun normalize(value: String): String = value.lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private fun speak(message: String) {
        updateNotification(message)
        if (!ttsReady || tts == null) {
            scheduleListening(1800)
            return
        }
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "archon-${System.currentTimeMillis()}")
    }

    override fun onPartialResults(partialResults: android.os.Bundle?) {}
    override fun onEvent(eventType: Int, params: android.os.Bundle?) {}

    private fun buildNotification(message: String): Notification =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ARCHON is active").setContentText(message).setOngoing(true).build()
        else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("ARCHON is active").setContentText(message).setOngoing(true).build()
        }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
    }

    override fun onDestroy() {
        running.set(false)
        handler.removeCallbacksAndMessages(null)
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "archon_assistant"
        private const val NOTIFICATION_ID = 42
    }
}
