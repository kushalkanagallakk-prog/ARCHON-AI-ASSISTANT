package com.archon.aiassistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the microphone actively open while the user has explicitly started
 * the assistant. Audio is read and discarded; wake-word recognition is a
 * separate component that still needs to be integrated.
 */
class AssistantService : Service() {
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
    private val running = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "ARCHON assistant", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification("Starting microphone…")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (!running.get()) startMicrophone()
        return START_STICKY
    }

    private fun startMicrophone() {
        try {
            val sampleRate = 16_000
            val minBuffer = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) {
                updateNotification("Microphone unavailable on this device")
                stopSelf()
                return
            }

            val bufferSize = maxOf(minBuffer * 2, 4096)
            val recorder = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .build()

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                updateNotification("Could not initialize microphone")
                stopSelf()
                return
            }

            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                recorder.release()
                updateNotification("Microphone did not start")
                stopSelf()
                return
            }

            audioRecord = recorder
            running.set(true)
            updateNotification("Microphone active • waiting for wake engine")

            audioThread = Thread({
                val buffer = ShortArray(bufferSize / 2)
                while (running.get()) {
                    val count = try {
                        recorder.read(buffer, 0, buffer.size)
                    } catch (_: SecurityException) {
                        AudioRecord.ERROR_INVALID_OPERATION
                    }
                    if (count == AudioRecord.ERROR_DEAD_OBJECT ||
                        count == AudioRecord.ERROR_INVALID_OPERATION
                    ) {
                        break
                    }
                    // Intentionally discard captured samples. No audio is saved or uploaded.
                }
                stopSelf()
            }, "ArchonMicrophone").apply {
                isDaemon = true
                start()
            }
        } catch (_: SecurityException) {
            updateNotification("Microphone permission is missing")
            stopSelf()
        } catch (_: Exception) {
            updateNotification("Microphone failed to start")
            stopSelf()
        }
    }

    private fun buildNotification(message: String): Notification {
        return if (Build.VERSION.SDK_INT >= 26) {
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
    }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(message))
    }

    override fun onDestroy() {
        running.set(false)
        try {
            audioRecord?.let {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop()
                it.release()
            }
        } catch (_: Exception) {
        }
        audioRecord = null
        audioThread = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "archon_assistant"
        private const val NOTIFICATION_ID = 42
    }
}
