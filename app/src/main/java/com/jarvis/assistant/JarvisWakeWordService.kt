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
    private var audioManager: AudioManager? = null
    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            val mediaIsPlaying = configs.orEmpty().any {
                it.playerState == AudioPlaybackConfiguration.PLAYER_STATE_STARTED
            }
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
            .setContentText("Say “Hey JARVIS” while media is paused. Listening pauses during playback.")
            .addAction(R.drawable.ic_jarvis, "Stop", stopIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            !SpeechRecognizer.isRecognitionAvailable(this)) {
            stopSelf()
            return
        }
        recognizer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(this))
            SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        else SpeechRecognizer.createSpeechRecognizer(this)
        audioManager = getSystemService(AudioManager::class.java)
        audioManager?.registerAudioPlaybackCallback(playbackCallback, handler)
        val activePlayback = audioManager?.activePlaybackConfigurations.orEmpty()
        pausedForMedia = activePlayback.any { it.playerState == AudioPlaybackConfiguration.PLAYER_STATE_STARTED }
        if (!pausedForMedia) listenAgain()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun listenAgain() {
        if (listening || recognizer == null || pausedForMedia) return
        listening = true
        val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 650L)
        }
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                listening = false
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    stopSelf()
                } else if (!pausedForMedia) {
                    handler.postDelayed({ listenAgain() }, if (error == SpeechRecognizer.ERROR_CLIENT) 1500 else 900)
                }
            }
            override fun onResults(results: android.os.Bundle?) {
                listening = false
                val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                val normalized = heard.lowercase(Locale.ROOT)
                val wakePrefix = when {
                    normalized.startsWith("hey jarvis") -> "hey jarvis"
                    normalized.startsWith("jarvis") -> "jarvis"
                    else -> null
                }
                if (wakePrefix != null) {
                    val command = heard.substring(wakePrefix.length).trim().trimStart(',', ':')
                    awaitingCommand = command.isBlank()
                    val launch = Intent(this@JarvisWakeWordService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(EXTRA_WAKE_COMMAND, command)
                    startActivity(launch)
                    if (command.isNotBlank()) {
                        stopSelf()
                    } else {
                        // Listen for one follow-up command, then release the microphone.
                        handler.postDelayed({ listenAgain() }, 3200)
                    }
                } else if (awaitingCommand && heard.isNotBlank()) {
                    awaitingCommand = false
                    val launch = Intent(this@JarvisWakeWordService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(EXTRA_WAKE_COMMAND, heard)
                    startActivity(launch)
                    stopSelf()
                } else if (!pausedForMedia) {
                    handler.postDelayed({ listenAgain() }, 350)
                }
            }
            override fun onPartialResults(partialResults: android.os.Bundle?) {}
            override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
        })
        runCatching { recognizer?.startListening(speechIntent) }.onFailure {
            listening = false
            handler.postDelayed({ listenAgain() }, 1200)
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
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.jarvis.assistant.STOP_WAKE_LISTENING"
        const val EXTRA_WAKE_COMMAND = "jarvis_wake_command"
        private const val CHANNEL_ID = "jarvis_wake_listener"
        private const val NOTIFICATION_ID = 7401
    }
}
