package com.jarvis.assistant

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.getFeatureConfig
import com.k2fsa.sherpa.onnx.getKeywordsFile
import com.k2fsa.sherpa.onnx.getKwsModelConfig
import kotlin.concurrent.thread

/**
 * Local, on-device JARVIS keyword detector.
 * Only the wake phrase is processed here. Speech commands are recorded after
 * activation and transcribed by the existing Cloudflare Worker.
 */
class JarvisWakeWordService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var listening = false
    @Volatile private var commandInProgress = false
    @Volatile private var pausedForMedia = false
    @Volatile private var initializing = false
    private var audioManager: AudioManager? = null
    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null
    private var recorder: AudioRecord? = null
    private var recordingThread: Thread? = null

    private fun isMediaPlaying(): Boolean = audioManager?.isMusicActive == true

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            pausedForMedia = isMediaPlaying()
            if (pausedForMedia) stopCapture() else startCaptureWhenReady()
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
            .setContentTitle("JARVIS is on standby")
            .setContentText("Say “JARVIS” to start a voice conversation.")
            .addAction(R.drawable.ic_jarvis, "Stop", stopIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        startForeground(NOTIFICATION_ID, notification)

        audioManager = getSystemService(AudioManager::class.java)
        audioManager?.registerAudioPlaybackCallback(playbackCallback, handler)
        pausedForMedia = isMediaPlaying()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return
        }
        initializeKeywordSpotter()
    }

    private fun initializeKeywordSpotter() {
        if (initializing || spotter != null) {
            startCaptureWhenReady()
            return
        }
        initializing = true
        thread(name = "jarvis-kws-init") {
            val created = runCatching {
                val type = 1 // English GigaSpeech keyword-spotting model
                KeywordSpotter(
                    assetManager = assets,
                    config = KeywordSpotterConfig(
                        featConfig = getFeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                        modelConfig = getKwsModelConfig(type = type)!!,
                        keywordsFile = getKeywordsFile(type = type)
                    )
                )
            }.getOrNull()
            handler.post {
                initializing = false
                if (created == null) {
                    stopSelf()
                    return@post
                }
                if (getSharedPreferences("jarvis_settings", MODE_PRIVATE).getBoolean("wake_enabled", false) ||
                    commandInProgress || !pausedForMedia
                ) {
                    spotter = created
                    startCaptureWhenReady()
                } else {
                    created.release()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                getSharedPreferences("jarvis_settings", MODE_PRIVATE).edit().putBoolean("wake_enabled", false).apply()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                commandInProgress = true
                stopCapture()
            }
            ACTION_RESUME -> {
                commandInProgress = false
                pausedForMedia = isMediaPlaying()
                if (!pausedForMedia) startCaptureWhenReady()
            }
        }
        return START_STICKY
    }

    private fun startCaptureWhenReady() {
        if (listening || commandInProgress || pausedForMedia || isMediaPlaying()) return
        if (!getSharedPreferences("jarvis_settings", MODE_PRIVATE).getBoolean("wake_enabled", false)) return
        val model = spotter
        if (model == null) {
            initializeKeywordSpotter()
            return
        }
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            stopSelf()
            return
        }
        val audio = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer * 2, FRAME_SAMPLES * 4)
        )
        if (audio.state != AudioRecord.STATE_INITIALIZED) {
            audio.release()
            handler.postDelayed({ startCaptureWhenReady() }, 1_500)
            return
        }
        val keywordStream = runCatching { model.createStream("jarvis") }.getOrNull()
        if (keywordStream == null) {
            audio.release()
            stopSelf()
            return
        }
        try {
            audio.startRecording()
        } catch (error: Exception) {
            keywordStream.release()
            audio.release()
            handler.postDelayed({ startCaptureWhenReady() }, 1_500)
            return
        }

        recorder = audio
        stream = keywordStream
        listening = true
        recordingThread = thread(name = "jarvis-keyword-listener") {
            val buffer = ShortArray(FRAME_SAMPLES)
            try {
                while (listening && !commandInProgress && !pausedForMedia) {
                    val count = audio.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (count <= 0) continue
                    val samples = FloatArray(count) { index -> buffer[index] / 32768.0f }
                    keywordStream.acceptWaveform(samples, sampleRate = SAMPLE_RATE)
                    while (model.isReady(keywordStream)) {
                        model.decode(keywordStream)
                        val result = model.getResult(keywordStream).keyword
                        if (result.isNotBlank()) {
                            handler.post { onWakeWordDetected() }
                            return@thread
                        }
                    }
                }
            } catch (_: Exception) {
                // The listener is restarted by the normal service state handler.
            }
        }
    }

    private fun onWakeWordDetected() {
        if (!listening || commandInProgress || pausedForMedia) return
        commandInProgress = true
        stopCapture()
        val launch = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_START_VOICE_SESSION, true)
        val opened = runCatching { startActivity(launch); true }.getOrDefault(false)
        if (!opened) {
            commandInProgress = false
            handler.postDelayed({ startCaptureWhenReady() }, 900)
        }
    }

    private fun stopCapture() {
        listening = false
        val activeThread = recordingThread
        recordingThread = null
        runCatching {
            if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder?.stop()
        }
        runCatching { recorder?.release() }
        recorder = null
        runCatching { stream?.release() }
        stream = null
        if (activeThread != null && activeThread !== Thread.currentThread()) {
            runCatching { activeThread.interrupt() }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "JARVIS wake listening", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopCapture()
        runCatching { audioManager?.unregisterAudioPlaybackCallback(playbackCallback) }
        audioManager = null
        spotter?.release()
        spotter = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.jarvis.assistant.STOP_WAKE_LISTENING"
        const val ACTION_PAUSE = "com.jarvis.assistant.PAUSE_WAKE_LISTENING"
        const val ACTION_RESUME = "com.jarvis.assistant.RESUME_WAKE_LISTENING"
        const val EXTRA_START_VOICE_SESSION = "jarvis_start_voice_session"
        const val EXTRA_WAKE_COMMAND = "jarvis_wake_command"
        private const val CHANNEL_ID = "jarvis_wake_listener"
        private const val NOTIFICATION_ID = 7401
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 1_600
    }
}
