package com.archon.aiassistant

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Base64
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** On-device owner speaker embedding enrollment and verification. */
object OwnerVoiceProfile {
    private const val SAMPLE_RATE = 16000
    private const val MODEL = "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
    private const val PROFILE_PREFS = "archon_profile"
    private const val PROFILE_KEY = "owner_voice_embedding"
    private const val THRESHOLD = 0.50f

    @Volatile private var extractor: SpeakerEmbeddingExtractor? = null

    private fun getExtractor(context: Context): SpeakerEmbeddingExtractor {
        extractor?.let { return it }
        return synchronized(this) {
            extractor ?: SpeakerEmbeddingExtractor(
                assetManager = context.applicationContext.assets,
                config = SpeakerEmbeddingExtractorConfig(
                    model = MODEL,
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                )
            ).also { extractor = it }
        }
    }

    fun capturePcm(context: Context, durationMs: Int): FloatArray {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        require(minBuffer > 0) { "16 kHz microphone recording is unavailable" }
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer * 2, SAMPLE_RATE)
        )
        check(recorder.state == AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            "Could not initialize microphone"
        }

        val requiredSamples = SAMPLE_RATE * durationMs / 1000
        val output = FloatArray(requiredSamples)
        val buffer = ShortArray(maxOf(800, minBuffer / 2))
        var offset = 0
        try {
            recorder.startRecording()
            val deadline = SystemClock.elapsedRealtime() + durationMs + 1500L
            while (offset < requiredSamples && SystemClock.elapsedRealtime() < deadline) {
                val count = recorder.read(buffer, 0, minOf(buffer.size, requiredSamples - offset))
                if (count < 0) throw IllegalStateException("Microphone read failed: $count")
                if (count == 0) continue
                for (i in 0 until count) output[offset + i] = buffer[i] / 32768.0f
                offset += count
            }
        } finally {
            try { recorder.stop() } catch (_: Exception) {}
            recorder.release()
        }
        check(offset >= SAMPLE_RATE * 2) { "Not enough voice audio captured. Please speak clearly and try again." }
        return if (offset == output.size) output else output.copyOf(offset)
    }

    fun createEmbedding(context: Context, samples: FloatArray): FloatArray {
        require(hasEnoughSpeech(samples)) {
            "No clear speech detected. Please speak the full sentence and try again."
        }
        val speech = trimSilence(samples)
        require(speech.size >= SAMPLE_RATE * 15 / 10) { "No clear speech detected. Please speak the full sentence and try again." }
        val model = getExtractor(context)
        val stream = model.createStream()
        try {
            stream.acceptWaveform(samples = speech, sampleRate = SAMPLE_RATE)
            stream.inputFinished()
            check(model.isReady(stream)) { "Could not analyze this voice sample. Please speak clearly." }
            return model.compute(stream)
        } finally {
            stream.release()
        }
    }

    fun clearEnrollment(context: Context) {
        context.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE).edit()
            .remove(PROFILE_KEY)
            .remove("owner_voice_ready")
            .remove("owner_embedding_0")
            .remove("owner_embedding_1")
            .remove("owner_embedding_2")
            .apply()
    }

    fun saveEnrollmentEmbedding(context: Context, index: Int, embedding: FloatArray) {
        require(index in 0..2)
        context.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE).edit()
            .putString("owner_embedding_$index", encode(embedding))
            .apply()
    }

    fun finalizeEnrollment(context: Context) {
        val prefs = context.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE)
        val embeddings = (0..2).map { index ->
            val encoded = prefs.getString("owner_embedding_$index", null)
                ?: throw IllegalStateException("Voice sample ${index + 1} is missing")
            decode(encoded)
        }
        val dimension = embeddings.first().size
        require(embeddings.all { it.size == dimension }) { "Voice model returned inconsistent profiles" }
        val average = FloatArray(dimension) { i ->
            embeddings.sumOf { it[i].toDouble() }.toFloat() / embeddings.size
        }
        val normalized = normalize(average)
        prefs.edit()
            .putString(PROFILE_KEY, encode(normalized))
            .putBoolean("owner_voice_ready", true)
            .apply()
    }

    fun isReady(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE)
        return prefs.getBoolean("owner_voice_ready", false) && prefs.contains(PROFILE_KEY)
    }

    fun verify(context: Context, samples: FloatArray): Boolean {
        val prefs = context.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getString(PROFILE_KEY, null) ?: return false
        val expected = decode(stored)
        val actual = normalize(createEmbedding(context, samples))
        if (actual.size != expected.size) return false
        val similarity = actual.indices.sumOf {
            actual[it].toDouble() * expected[it].toDouble()
        }.toFloat()
        android.util.Log.i("ARCHON", "Owner voice cosine similarity: $similarity")
        return similarity >= THRESHOLD
    }


    private fun hasEnoughSpeech(samples: FloatArray): Boolean {
        if (samples.size < SAMPLE_RATE * 3) return false
        val frameSize = SAMPLE_RATE / 50 // 20 ms
        val frameLevels = ArrayList<Float>()
        var peakRms = 0f
        var offset = 0
        while (offset < samples.size) {
            val end = minOf(samples.size, offset + frameSize)
            var energy = 0.0
            for (i in offset until end) {
                val value = samples[i].toDouble()
                energy += value * value
            }
            val rms = sqrt(energy / (end - offset)).toFloat()
            frameLevels.add(rms)
            if (rms > peakRms) peakRms = rms
            offset = end
        }

        // Estimate the room/microphone noise floor from the quieter fifth of frames.
        val sorted = frameLevels.sorted()
        val noiseFloor = sorted[(sorted.size * 0.20f).toInt().coerceIn(0, sorted.lastIndex)]
        val activeThreshold = maxOf(0.015f, noiseFloor * 2.5f)
        val voicedLevels = frameLevels.filter { it >= activeThreshold }
        val voicedFrames = voicedLevels.size
        val voicedRatio = voicedFrames.toFloat() / frameLevels.size.toFloat()
        val averageVoicedRms = voicedLevels.average().toFloat()
        val levelSpread = if (voicedLevels.isEmpty()) 0f else
            voicedLevels.maxOrNull()!! - voicedLevels.minOrNull()!!

        // Require sustained, clearly above-noise speech energy with changing articulation.
        // A fixed timer, quiet room hiss, or steady fan noise should not count as a sample.
        return voicedFrames >= 75 &&
            voicedRatio >= 0.25f &&
            peakRms >= 0.035f &&
            averageVoicedRms >= activeThreshold * 1.25f &&
            levelSpread >= 0.008f
    }

    private fun trimSilence(samples: FloatArray): FloatArray {
        val frameSize = SAMPLE_RATE / 100
        var first = -1
        var last = -1
        var offset = 0
        while (offset < samples.size) {
            val end = minOf(samples.size, offset + frameSize)
            var energy = 0.0
            for (i in offset until end) energy += samples[i].toDouble() * samples[i].toDouble()
            val rms = sqrt(energy / (end - offset)).toFloat()
            if (rms >= 0.015f) {
                if (first < 0) first = offset
                last = end
            }
            offset = end
        }
        if (first < 0 || last <= first) return FloatArray(0)
        val padding = SAMPLE_RATE / 5
        return samples.copyOfRange(maxOf(0, first - padding), minOf(samples.size, last + padding))
    }

    private fun normalize(values: FloatArray): FloatArray {
        val norm = sqrt(values.sumOf { it.toDouble() * it.toDouble() }).toFloat()
        require(norm > 0f) { "Voice embedding was empty" }
        return FloatArray(values.size) { values[it] / norm }
    }

    private fun encode(values: FloatArray): String {
        val bytes = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { bytes.putFloat(it) }
        return Base64.encodeToString(bytes.array(), Base64.NO_WRAP)
    }

    private fun decode(value: String): FloatArray {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        require(bytes.size % 4 == 0) { "Invalid saved owner voice profile" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.float }
    }
}
