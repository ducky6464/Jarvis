package com.jarvis.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Bundled British English voice. It does not depend on Android's installed
 * speech engine or a separate voice-service account.
 */
internal class JarvisSpeechEngine(context: Context) {
    private val appContext = context.applicationContext
    @Volatile private var engine: OfflineTts? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var playbackGeneration: Long = 0

    suspend fun initialize() = withContext(Dispatchers.IO) {
        if (engine != null) return@withContext
        piperPhonemizeInitialize(appContext)
        val modelDir = "vits-piper-en_GB-southern_english_male-medium-int8"
        val config = getOfflineTtsConfig(
            modelDir = modelDir,
            modelName = "en_GB-southern_english_male-medium.onnx",
            numThreads = 2
        )
        engine = OfflineTts(assetManager = appContext.assets, config = config)
    }

    suspend fun speak(text: String) = withContext(Dispatchers.IO) {
        val tts = engine ?: error("The JARVIS British voice has not finished loading.")
        val generation = playbackGeneration
        val clean = text.trim().take(2_500)
        if (clean.isEmpty()) return@withContext

        val phonemes = piperPhonemizeText(clean, tts.lang())
            ?: error("The British voice could not prepare that sentence.")
        val codepoints = try {
            Array(phonemes.numSentences) { index -> phonemes.getPhonemes(index) }
        } finally {
            phonemes.close()
        }

        val generated = tts.generateWithConfig(
            "",
            GenerationConfig(sid = 0, speed = 0.94f, phonemeCodepoints = codepoints)
        )
        if (generated.samples.isEmpty() || generation != playbackGeneration) return@withContext

        val minBuffer = AudioTrack.getMinBufferSize(
            generated.sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        check(minBuffer > 0) { "The phone could not prepare audio playback." }

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setSampleRate(generated.sampleRate)
            .build()
        val track = AudioTrack(
            attributes,
            format,
            maxOf(minBuffer * 2, 8_192),
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE
        )
        if (generation != playbackGeneration) {
            track.release()
            return@withContext
        }
        activeTrack = track
        try {
            track.setVolume(1.0f)
            track.play()
            var offset = 0
            while (offset < generated.samples.size) {
                val count = minOf(4_096, generated.samples.size - offset)
                val written = track.write(
                    generated.samples,
                    offset,
                    count,
                    AudioTrack.WRITE_BLOCKING
                )
                if (generation != playbackGeneration || activeTrack !== track) return@withContext
                check(written > 0) { "Audio playback stopped unexpectedly." }
                offset += written
            }
            if (activeTrack === track && track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
        } finally {
            if (activeTrack === track) activeTrack = null
            runCatching { track.release() }
        }
    }

    /** Stops current playback so a user can take the next voice turn immediately. */
    fun stop() {
        playbackGeneration++
        val track = activeTrack
        activeTrack = null
        if (track == null) return
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
    }

    fun close() {
        stop()
        engine?.release()
        engine = null
    }
}
