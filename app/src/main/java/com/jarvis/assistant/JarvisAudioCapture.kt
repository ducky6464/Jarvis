package com.jarvis.assistant

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Records one speech turn from the microphone.
 * Audio stays on the device until the completed WAV is sent to JARVIS's Worker
 * for transcription. Recording ends after a short pause or a hard length limit.
 */
internal object JarvisAudioCapture {
    private const val SAMPLE_RATE = 16_000
    private const val FRAME_SAMPLES = 1_600 // 100 ms
    private const val MIN_SPEECH_RMS_THRESHOLD = 75.0
    private const val MAX_SPEECH_RMS_THRESHOLD = 520.0
    private const val END_SILENCE_MS = 600
    private const val NO_SPEECH_TIMEOUT_MS = 4_000
    private const val MAX_TURN_MS = 20_000

    suspend fun captureTurn(context: Context): ByteArray? = withContext(Dispatchers.IO) {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        require(minBuffer > 0) { "The microphone does not support 16 kHz recording." }

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer * 2, FRAME_SAMPLES * 2 * 4)
        )
        val output = ByteArrayOutputStream()
        val preRoll = ArrayDeque<ByteArray>()
        val samples = ShortArray(FRAME_SAMPLES)
        var started = false
        var quietMs = 0
        var noSpeechMs = 0
        var totalMs = 0
        var noiseFloorRms = 25.0
        var speechThreshold = MIN_SPEECH_RMS_THRESHOLD
        val coroutineContext = currentCoroutineContext()

        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) {
                "The microphone could not be initialized."
            }
            recorder.startRecording()
            while (totalMs < MAX_TURN_MS && (if (started) quietMs < END_SILENCE_MS else noSpeechMs < NO_SPEECH_TIMEOUT_MS)) {
                coroutineContext.ensureActive()
                val count = recorder.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
                if (count < 0) throw IllegalStateException("The microphone stopped while recording.")
                if (count == 0) continue
                totalMs += count * 1000 / SAMPLE_RATE

                var sumSquares = 0.0
                for (i in 0 until count) {
                    val value = samples[i].toDouble()
                    sumSquares += value * value
                }
                val rms = sqrt(sumSquares / count)
                val raw = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
                    for (i in 0 until count) putShort(samples[i])
                }.array()

                if (!started) {
                    preRoll.addLast(raw)
                    while (preRoll.size > 3) preRoll.removeFirst()
                    speechThreshold = (noiseFloorRms * 1.7 + 25.0)
                        .coerceIn(MIN_SPEECH_RMS_THRESHOLD, MAX_SPEECH_RMS_THRESHOLD)
                    if (rms >= speechThreshold) {
                        started = true
                        while (preRoll.isNotEmpty()) output.write(preRoll.removeFirst())
                        quietMs = 0
                    } else {
                        // Track room noise slowly so quiet speech is not rejected by a fixed high threshold.
                        noiseFloorRms = (noiseFloorRms * 0.92 + rms * 0.08).coerceIn(8.0, 300.0)
                        noSpeechMs += 100
                    }
                } else {
                    output.write(raw)
                    if (rms >= speechThreshold) quietMs = 0 else quietMs += 100
                }
            }
        } finally {
            runCatching { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
            recorder.release()
        }

        if (!started || output.size() < 1_600) return@withContext null
        val pcm = output.toByteArray()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size + 36)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(SAMPLE_RATE)
            putInt(SAMPLE_RATE * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
        }.array()
        header + pcm
    }
}
