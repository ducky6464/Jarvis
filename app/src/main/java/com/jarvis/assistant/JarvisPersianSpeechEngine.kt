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

/** Offline Persian (Farsi) voice using the bundled Piper Amir model. */
internal class JarvisPersianSpeechEngine(context: Context) {
    private val appContext = context.applicationContext
    @Volatile private var engine: OfflineTts? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var playbackGeneration: Long = 0

    suspend fun initialize() = withContext(Dispatchers.IO) {
        if (engine != null) return@withContext
        piperPhonemizeInitialize(appContext)
        val config = getOfflineTtsConfig(
            modelDir = "vits-piper-fa_IR-amir-medium-int8",
            modelName = "fa_IR-amir-medium.onnx",
            numThreads = 1
        )
        engine = OfflineTts(assetManager = appContext.assets, config = config)
    }

    suspend fun speak(text: String) = withContext(Dispatchers.IO) {
        val tts = engine ?: error("The JARVIS Farsi voice has not finished loading.")
        val generation = playbackGeneration
        val clean = text.trim().take(2_500)
        if (clean.isEmpty()) return@withContext
        val phonemes = piperPhonemizeText(clean, tts.lang())
            ?: error("The Farsi voice could not prepare that sentence.")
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
        check(minBuffer > 0) { "The phone could not prepare Farsi audio playback." }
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
            attributes, format, maxOf(minBuffer * 2, 8_192),
            AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE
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
                val written = track.write(generated.samples, offset, count, AudioTrack.WRITE_BLOCKING)
                if (generation != playbackGeneration || activeTrack !== track) return@withContext
                check(written > 0) { "Farsi audio playback stopped unexpectedly." }
                offset += written
            }
            if (activeTrack === track && track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
        } finally {
            if (activeTrack === track) activeTrack = null
            runCatching { track.release() }
        }
    }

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
