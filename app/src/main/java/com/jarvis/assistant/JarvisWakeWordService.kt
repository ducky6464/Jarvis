package com.jarvis.assistant

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.PendingIntent
import android.content.Intent
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Opt-in wake phrase listener. It pauses microphone capture while another app
 * plays audio, and releases the microphone after handling one command.
 */
class JarvisWakeWordService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var awaitingCommand = false
    private var pausedForMedia = false
    private var commandInProgress = false
    private var wakeTriggeredForUtterance = false
    private var retryDelayMs = 700L
    private var audioManager: AudioManager? = null
    private var promptTts: TextToSpeech? = null
    private var promptTtsReady = false
    private var wakePromptActive = false

    private fun isMediaPlaying(): Boolean {
        // Use the public Android API rather than hidden playback-state methods.
        return audioManager?.isMusicActive == true
    }

    private fun normalizedWords(value: String): List<String> =
        value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9 ]"), " ")
            .trim().split(Regex("\\s+")).filter { it.isNotBlank() }

    private fun isJarvisWord(word: String): Boolean =
        word == "jarvis" || word == "travis" || editDistanceAtMostOne(word, "jarvis")

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) { i++; j++; continue }
            edits++
            if (edits > 1) return false
            if (a.length > b.length) i++ else if (b.length > a.length) j++ else { i++; j++ }
        }
        if (i < a.length || j < b.length) edits++
        return edits <= 1
    }

    private fun wakeCommandFrom(transcript: String): String? {
        val words = normalizedWords(transcript)
        if (words.isEmpty()) return null
        // Accept "Jarvis" by itself, "Hey Jarvis", and phrases where
        // the user says the wake name after a few introductory words.
        val wakeIndex = words.indexOfFirst { isJarvisWord(it) }
        if (wakeIndex < 0) return null
        return words.drop(wakeIndex + 1).joinToString(" ").trim()
    }

    private fun handleWakeTranscript(transcript: String) {
        if (wakeTriggeredForUtterance || pausedForMedia) return
        val command = wakeCommandFrom(transcript) ?: return
        wakeTriggeredForUtterance = true
        awaitingCommand = command.isBlank()
        if (command.isBlank()) {
            // A wake phrase by itself should not bring the chat UI to the foreground.
            speakWakePrompt()
        } else {
            launchCommand(command)
        }
    }
    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            val mediaIsPlaying = isMediaPlaying()
            if (mediaIsPlaying) {
                pausedForMedia = true
                if (listening) {
                    listening = false
                    runCatching { recognizer?.cancel() }
                }
            } else {
                pausedForMedia = false
                listenAgain()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val stopIntent = PendingIntent.getService(
            this, 7402,
            Intent(this, JarvisWakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("JARVIS is listening")
            .setContentText("Say “JARVIS” while media is paused. Listening pauses during playback.")
            .addAction(R.drawable.ic_jarvis, "Stop", stopIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        promptTts = TextToSpeech(applicationContext) { status ->
            promptTtsReady = status == TextToSpeech.SUCCESS
            if (promptTtsReady) {
                val britishVoice = promptTts?.voices
                    ?.filter { it.locale.language == "en" && it.locale.country == "GB" }
                    ?.maxByOrNull { it.quality }
                if (britishVoice != null) promptTts?.voice = britishVoice
                promptTts?.setSpeechRate(0.92f)
                promptTts?.setPitch(0.95f)
                promptTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == WAKE_PROMPT_ID) handler.post {
                            wakePromptActive = false
                            if (awaitingCommand && !pausedForMedia) listenAgain()
                        }
                    }
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == WAKE_PROMPT_ID) handler.post {
                            wakePromptActive = false
                            if (awaitingCommand && !pausedForMedia) listenAgain()
                        }
                    }
                })
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            !SpeechRecognizer.isRecognitionAvailable(this)) {
            stopSelf()
            return
        }
        // Prefer the device's configured recognition provider; forced offline mode
        // can be less accurate when the required language pack is missing.
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        audioManager = getSystemService(AudioManager::class.java)
        audioManager?.registerAudioPlaybackCallback(playbackCallback, handler)
        pausedForMedia = isMediaPlaying()
        if (!pausedForMedia) listenAgain()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                getSharedPreferences("jarvis_settings", MODE_PRIVATE).edit().putBoolean("wake_enabled", false).apply()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                // Manual voice input uses MainActivity's recognizer. Pause the
                // wake listener until that interaction's spoken reply completes.
                commandInProgress = true
                awaitingCommand = false
                listening = false
                runCatching { recognizer?.cancel() }
            }
            ACTION_RESUME -> {
                commandInProgress = false
                pausedForMedia = isMediaPlaying()
                if (!pausedForMedia) handler.postDelayed({ listenAgain() }, 500)
            }
        }
        return START_STICKY
    }

    private fun listenAgain() {
        if (listening || recognizer == null || pausedForMedia || wakePromptActive || commandInProgress) return
        if (isMediaPlaying()) {
            pausedForMedia = true
            return
        }
        listening = true
        wakeTriggeredForUtterance = false
        val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            // Prefer British English for the wake-name recognizer. Android may
            // fall back to the installed provider's supported locale/accent model.
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-GB")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-GB")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            // Longer silence windows reduce rapid recognizer restarts and mic-indicator flicker.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
        }
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                listening = false
                if (commandInProgress) return
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    stopSelf()
                } else if (!pausedForMedia && !isMediaPlaying() && !wakePromptActive) {
                    val delay = retryDelayMs
                    retryDelayMs = (retryDelayMs * 2).coerceAtMost(5000L)
                    handler.postDelayed({ listenAgain() }, delay)
                }
            }
            override fun onResults(results: android.os.Bundle?) {
                listening = false
                if (commandInProgress) return
                retryDelayMs = 700L
                if (wakeTriggeredForUtterance) {
                    if (awaitingCommand && !wakePromptActive && !pausedForMedia && !isMediaPlaying()) {
                        handler.postDelayed({ listenAgain() }, 450)
                    }
                    return
                }
                val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                if (awaitingCommand) {
                    val rawCommand = candidates.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                    val command = if (rawCommand.isBlank()) "" else {
                        wakeCommandFrom(rawCommand)?.takeIf { it.isNotBlank() } ?: rawCommand
                    }
                    if (command.isNotBlank()) {
                        awaitingCommand = false
                        launchCommand(command)
                        return
                    }
                    if (!wakePromptActive && !pausedForMedia && !isMediaPlaying()) {
                        handler.postDelayed({ listenAgain() }, 450)
                    }
                    return
                } else if (!wakeTriggeredForUtterance) {
                    candidates.firstNotNullOfOrNull { wakeCommandFrom(it) }?.let { command ->
                        handleWakeTranscript(if (command.isBlank()) "jarvis" else "jarvis $command")
                    }
                }
                if (!awaitingCommand && !wakeTriggeredForUtterance && !pausedForMedia && !isMediaPlaying()) {
                    handler.postDelayed({ listenAgain() }, 250)
                }
            }
            override fun onPartialResults(partialResults: android.os.Bundle?) {
                if (commandInProgress || awaitingCommand || wakeTriggeredForUtterance || pausedForMedia || isMediaPlaying()) return
                val candidates = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                // Trigger as soon as the recognizer partially hears the wake
                // name, even when the user has not spoken the command yet.
                candidates.firstNotNullOfOrNull { wakeCommandFrom(it) }?.let { command ->
                    handleWakeTranscript(if (command.isBlank()) "jarvis" else "jarvis $command")
                }
            }
            override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
        })
        runCatching { recognizer?.startListening(speechIntent) }.onFailure {
            listening = false
            if (!isMediaPlaying()) {
                val delay = retryDelayMs
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(5000L)
                handler.postDelayed({ listenAgain() }, delay)
            }
        }
    }

    private fun speakWakePrompt() {
        val engine = promptTts
        if (engine == null || !promptTtsReady) {
            wakePromptActive = false
            handler.postDelayed({ if (awaitingCommand && !pausedForMedia) listenAgain() }, 900)
            return
        }
        wakePromptActive = true
        val promptVolume = android.os.Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        val status = engine.speak(
            "I'm listening. What can I do for you?",
            TextToSpeech.QUEUE_FLUSH,
            promptVolume,
            WAKE_PROMPT_ID
        )
        if (status != TextToSpeech.SUCCESS) {
            wakePromptActive = false
            handler.postDelayed({ if (awaitingCommand && !pausedForMedia) listenAgain() }, 450)
        }
    }

    private fun launchCommand(command: String) {
        // Keep the foreground service alive. MainActivity resumes listening after
        // its spoken reply finishes, so the microphone is not shared by both screens.
        commandInProgress = true
        awaitingCommand = false
        listening = false
        runCatching { recognizer?.cancel() }
        val launch = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_WAKE_COMMAND, command)
        val opened = runCatching { startActivity(launch); true }.getOrDefault(false)
        if (!opened) {
            commandInProgress = false
            handler.postDelayed({ listenAgain() }, 900)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "JARVIS wake listening", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { audioManager?.unregisterAudioPlaybackCallback(playbackCallback) }
        audioManager = null
        runCatching { recognizer?.cancel() }
        recognizer?.destroy()
        recognizer = null
        promptTts?.stop()
        promptTts?.shutdown()
        promptTts = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.jarvis.assistant.STOP_WAKE_LISTENING"
        const val ACTION_PAUSE = "com.jarvis.assistant.PAUSE_WAKE_LISTENING"
        const val ACTION_RESUME = "com.jarvis.assistant.RESUME_WAKE_LISTENING"
        const val EXTRA_WAKE_COMMAND = "jarvis_wake_command"
        private const val CHANNEL_ID = "jarvis_wake_listener"
        private const val NOTIFICATION_ID = 7401
        private const val WAKE_PROMPT_ID = "jarvis-wake-prompt"
    }
}
