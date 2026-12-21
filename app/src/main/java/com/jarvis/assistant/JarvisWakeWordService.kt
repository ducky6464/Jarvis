package com.jarvis.assistant

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.getFeatureConfig
import com.k2fsa.sherpa.onnx.getKwsModelConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Local, on-device JARVIS keyword detector.
 * Only the wake phrase is processed here. Speech commands are recorded after
 * activation and transcribed by the existing Cloudflare Worker.
 */
class JarvisWakeWordService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var listening = false
    @Volatile private var commandInProgress = false
    @Volatile private var initializing = false
    private var spotter: KeywordSpotter? = null
    @Volatile private var verifierSpotter: KeywordSpotter? = null
    @Volatile private var stream: OnlineStream? = null
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var recordingThread: Thread? = null
    @Volatile private var destroyed = false
    @Volatile private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        updateWakeStatus("Starting wake-word detector")
        createNotificationChannel()
        startForeground(
            NOTIFICATION_ID,
            buildWakeNotification("Starting the on-device wake-word detector.")
        )
        foregroundStarted = true

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            getSharedPreferences("jarvis_settings", MODE_PRIVATE).edit().putBoolean("wake_enabled", false).apply()
            updateWakeStatus("Stopped: microphone permission is missing")
            android.util.Log.e("JARVIS_WAKE", "Wake listening stopped because microphone permission is missing.")
            stopSelf()
            return
        }
        initializeKeywordSpotter()
    }

    private fun initializeKeywordSpotter() {
        if (initializing) return
        if (spotter != null) {
            startCaptureWhenReady()
            return
        }
        initializing = true
        thread(name = "jarvis-kws-init") {
            var loadFailure: Throwable? = null
            val created = runCatching {
                val firstStage = createKeywordSpotter(0.15f)
                try {
                    // A second, stricter local pass verifies the same buffered wake audio.
                    // It is only run after stage one fires, so it adds little standby work.
                    firstStage to createKeywordSpotter(0.30f)
                } catch (failure: Throwable) {
                    firstStage.release()
                    throw failure
                }
            }.onFailure { failure ->
                loadFailure = failure
                android.util.Log.e("JARVIS_WAKE", "Offline wake-word detector initialization failed", failure)
            }.getOrNull()
            handler.post {
                initializing = false
                if (destroyed) {
                    runCatching { created?.first?.release() }
                    runCatching { created?.second?.release() }
                    return@post
                }
                if (created == null) {
                    val reason = loadFailure?.message?.take(140).orEmpty()
                    failWakeListener(
                        if (reason.isBlank()) "The offline wake-word model could not be loaded."
                        else "The offline wake-word model could not be loaded: $reason",
                        loadFailure
                    )
                    return@post
                }
                spotter = created.first
                verifierSpotter = created.second
                updateWakeStatus("Two-stage on-device wake detector ready")
                startCaptureWhenReady()
            }
        }
    }

    private fun createKeywordSpotter(threshold: Float): KeywordSpotter {
        val modelDir = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
        val modelConfig = getKwsModelConfig(type = 1)!!
        // The mobile archive uses quantized encoder and joiner files, while its decoder remains regular ONNX.
        modelConfig.transducer.encoder = "$modelDir/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        modelConfig.transducer.decoder = "$modelDir/decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
        modelConfig.transducer.joiner = "$modelDir/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        val keywordFile = "$modelDir/jarvis-keywords.txt"
        listOf(
            "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
            "decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
            "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
            "tokens.txt",
            "jarvis-keywords.txt"
        ).forEach { fileName -> assets.open("$modelDir/$fileName").use { } }
        return KeywordSpotter(
            assetManager = assets,
            config = KeywordSpotterConfig(
                featConfig = getFeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = modelConfig,
                keywordsFile = keywordFile,
                keywordsScore = 1.5f,
                keywordsThreshold = threshold,
                maxActivePaths = 4,
                numTrailingBlanks = 2
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                getSharedPreferences("jarvis_settings", MODE_PRIVATE).edit().putBoolean("wake_enabled", false).apply()
                updateWakeStatus("Off")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                commandInProgress = true
                stopCapture()
                updateWakeStatus("Paused for an active voice session")
            }
            ACTION_RESUME -> {
                commandInProgress = false
                handler.removeCallbacks(wakeHandoffTimeout)
                getSystemService(NotificationManager::class.java).cancel(RESULT_NOTIFICATION_ID)
                updateWakeStatus("Restarting wake-word listener")
                startCaptureWhenReady()
            }
        }
        return START_STICKY
    }

    private fun startCaptureWhenReady() {
        if (destroyed || listening || recordingThread?.isAlive == true || commandInProgress) return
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
            failWakeListener("This phone could not start 16 kHz microphone capture.")
            return
        }
        val audio = runCatching {
            AudioRecord(
                // Match sherpa-onnx's Android keyword-spotting sample input source.
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer * 2, FRAME_SAMPLES * 4)
            )
        }.onFailure { android.util.Log.e("JARVIS_WAKE", "AudioRecord creation failed", it) }.getOrNull()
        if (audio == null) {
            failWakeListener("Android could not create the wake-word microphone recorder.")
            return
        }
        if (audio.state != AudioRecord.STATE_INITIALIZED) {
            audio.release()
            failWakeListener("Android did not initialize the wake-word microphone recorder.")
            return
        }
        val keywordStream = runCatching { model.createStream() }
            .onFailure { failWakeListener("The offline wake-word detector could not create its audio stream.", it) }
            .getOrNull()
        if (keywordStream == null) {
            audio.release()
            return
        }
        try {
            audio.startRecording()
        } catch (error: Exception) {
            keywordStream.release()
            audio.release()
            failWakeListener("Android refused to start microphone recording.", error)
            return
        }

        recorder = audio
        stream = keywordStream
        listening = true
        updateWakeStatus("Listening for Hey JARVIS")
        recordingThread = thread(name = "jarvis-keyword-listener") {
            var wakeDetected = false
            var wakeAudioPath: String? = null
            var lastHeartbeatAt = System.currentTimeMillis()
            var rmsFrameTotal = 0.0
            var rmsFrameCount = 0
            var rmsPeak = 0.0
            val workerThread = Thread.currentThread()
            val buffer = ShortArray(FRAME_SAMPLES)
            val recentFrames = ArrayDeque<ShortArray>()
            try {
                while (listening && !commandInProgress) {
                    val count = audio.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (count < 0) {
                        if (listening && !commandInProgress && !destroyed) {
                            throw IllegalStateException("Android microphone read failed ($count).")
                        }
                        break
                    }
                    if (count == 0) continue
                    val now = System.currentTimeMillis()
                    if (now - lastHeartbeatAt >= 10_000L) {
                        val averageRms = if (rmsFrameCount > 0) {
                            (rmsFrameTotal / rmsFrameCount).toInt()
                        } else 0
                        val peakRms = rmsPeak.toInt()
                        android.util.Log.i(
                            "JARVIS_WAKE",
                            "Microphone heartbeat: average frame RMS=$averageRms, peak frame RMS=$peakRms"
                        )
                        updateWakeStatus(
                            "Listening for Hey JARVIS · mic average $averageRms, peak $peakRms"
                        )
                        rmsFrameTotal = 0.0
                        rmsFrameCount = 0
                        rmsPeak = 0.0
                        lastHeartbeatAt = now
                    }
                    var sumSquares = 0.0
                    for (index in 0 until count) {
                        val sample = buffer[index].toDouble()
                        sumSquares += sample * sample
                    }
                    val frameRms = sqrt(sumSquares / count)
                    rmsFrameTotal += frameRms
                    rmsFrameCount += 1
                    rmsPeak = maxOf(rmsPeak, frameRms)

                    val frame = buffer.copyOf(count)
                    recentFrames.addLast(frame)
                    while (recentFrames.size > 18) recentFrames.removeFirst()
                    val samples = FloatArray(count) { index -> buffer[index] / 32768.0f }
                    keywordStream.acceptWaveform(samples, sampleRate = SAMPLE_RATE)
                    while (model.isReady(keywordStream)) {
                        model.decode(keywordStream)
                        val result = model.getResult(keywordStream).keyword
                        if (result.isNotBlank()) {
                            // Stage two replays the short, in-memory audio window through a
                            // stricter local detector. No standby audio is saved or uploaded.
                            val verifier = verifierSpotter
                            val confirmed = if (verifier == null) {
                                false
                            } else {
                                val verificationStream = runCatching { verifier.createStream() }.getOrNull()
                                if (verificationStream == null) {
                                    false
                                } else {
                                    try {
                                        recentFrames.forEach { recentFrame ->
                                            val replay = FloatArray(recentFrame.size) { index -> recentFrame[index] / 32768.0f }
                                            verificationStream.acceptWaveform(replay, sampleRate = SAMPLE_RATE)
                                            while (verifier.isReady(verificationStream)) verifier.decode(verificationStream)
                                        }
                                        verifier.getResult(verificationStream).keyword.isNotBlank()
                                    } catch (verificationError: Exception) {
                                        android.util.Log.w("JARVIS_WAKE", "Second-stage wake verification failed", verificationError)
                                        false
                                    } finally {
                                        runCatching { verificationStream.release() }
                                    }
                                }
                            }
                            if (!confirmed) {
                                android.util.Log.i("JARVIS_WAKE", "Stage one candidate rejected by stricter local verification.")
                                break
                            }
                            commandInProgress = true
                            android.util.Log.i("JARVIS_WAKE", "Both wake-word detection stages confirmed Hey JARVIS.")
                            // Preserve the rolling audio because the command may have
                            // started before the detector finished confirming "JARVIS".
                            wakeAudioPath = runCatching {
                                captureWakeCommandAudio(audio, recentFrames.toList())?.absolutePath
                            }.onFailure {
                                android.util.Log.e("JARVIS_WAKE", "Could not capture the command after the wake phrase", it)
                            }.getOrNull()
                            wakeDetected = true
                            break
                        }
                    }
                }
            } catch (error: Exception) {
                android.util.Log.w("JARVIS_WAKE", "Wake-word audio loop stopped", error)
                if (!destroyed) {
                    commandInProgress = false
                    updateWakeStatus("Error: microphone listener stopped (${error.javaClass.simpleName})")
                    JarvisErrorReporter.report(
                        this@JarvisWakeWordService,
                        "Wake-word listener",
                        error,
                        "Check microphone access and Android audio capture. JARVIS will attempt to restart the listener automatically.",
                        stage = "audio_loop"
                    )
                }
            } finally {
                // The listener thread owns its native stream and AudioRecord. StopCapture
                // only signals it; releasing these objects here avoids racing native decode.
                listening = false
                runCatching {
                    if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop()
                }
                runCatching { audio.release() }
                runCatching { keywordStream.release() }
                if (recorder === audio) recorder = null
                if (stream === keywordStream) stream = null
                if (recordingThread === workerThread) recordingThread = null
                if (destroyed) {
                    runCatching { spotter?.release() }
                    spotter = null
                    runCatching { verifierSpotter?.release() }
                    verifierSpotter = null
                }
                handler.post {
                    if (destroyed) return@post
                    if (wakeDetected) {
                        onWakeWordDetected(wakeAudioPath)
                    } else if (!commandInProgress &&
                        getSharedPreferences("jarvis_settings", MODE_PRIVATE)
                            .getBoolean("wake_enabled", false)
                    ) {
                        handler.postDelayed({ startCaptureWhenReady() }, 700)
                    }
                }
            }
        }
    }

    private fun captureWakeCommandAudio(audio: AudioRecord, preWakeFrames: List<ShortArray>): File? {
        val pcm = ByteArrayOutputStream()
        fun writeFrame(frame: ShortArray, count: Int = frame.size) {
            val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (index in 0 until count) bytes.putShort(frame[index])
            pcm.write(bytes.array())
        }
        preWakeFrames.forEach { writeFrame(it) }
        val frame = ShortArray(FRAME_SAMPLES)
        // The rolling pre-wake buffer can already contain the beginning or all
        // of the command (for example, "Hey JARVIS, open YouTube"). Treat that
        // buffered speech as the start of the utterance, then allow a full 2 seconds
        // of silence after detection so a short pause after the wake phrase does
        // not cut off the command. New speech resets the silence timer.
        var speechSeen = preWakeFrames.isNotEmpty()
        var quietMs = 0
        var noSpeechMs = 0
        var totalMs = 0
        var noiseFloor = 24.0
        while (totalMs < 8_000 && (if (speechSeen) quietMs < 2_000 else noSpeechMs < 3_500)) {
            val count = audio.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
            if (count < 0) break
            if (count == 0) continue
            totalMs += count * 1000 / SAMPLE_RATE
            var sumSquares = 0.0
            for (index in 0 until count) {
                val sample = frame[index].toDouble()
                sumSquares += sample * sample
            }
            val rms = sqrt(sumSquares / count)
            if (!speechSeen && rms < 85.0) noiseFloor = (noiseFloor * .9 + rms * .1).coerceIn(8.0, 300.0)
            val threshold = maxOf(85.0, noiseFloor * 1.8)
            if (rms >= threshold) {
                speechSeen = true
                quietMs = 0
            } else if (speechSeen) {
                quietMs += 100
            } else {
                noSpeechMs += 100
            }
            writeFrame(frame, count)
        }
        if (!speechSeen || pcm.size() < 3_200) return null
        val raw = pcm.toByteArray()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(raw.size + 36)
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
            putInt(raw.size)
        }.array()
        return runCatching {
            File(cacheDir, "jarvis-wake-command.wav").apply { writeBytes(header + raw) }
        }.getOrNull()
    }

    private fun onWakeWordDetected(commandAudioPath: String?) {
        if (!commandInProgress) return
        updateWakeStatus("Wake phrase detected; processing command")
        android.util.Log.i("JARVIS_WAKE", "On-device keyword spotter detected the wake phrase.")
        stopCapture()
        if (!commandAudioPath.isNullOrBlank()) {
            serviceScope.launch {
                val audioFile = File(commandAudioPath)
                val transcript = runCatching {
                    val bytes = withContext(Dispatchers.IO) { audioFile.readBytes() }
                    CloudAiClient.transcribeWav(bytes, languageCode = null)
                }.onFailure {
                    android.util.Log.w("JARVIS_WAKE", "Background wake command transcription failed", it)
                    JarvisErrorReporter.report(
                        this@JarvisWakeWordService,
                        "Wake command transcription",
                        it,
                        "Check the Worker Whisper endpoint and network connection.",
                        stage = "transcription"
                    )
                }.getOrNull()
                if (!transcript.isNullOrBlank()) {
                    android.util.Log.i("JARVIS_WAKE", "Wake request transcribed; handing it to the main AI tool router.")
                    audioFile.delete()
                    val assistantArgs = android.os.Bundle().apply {
                        putBoolean(MainActivity.EXTRA_ASSISTANT_OVERLAY, true)
                        putString(EXTRA_WAKE_COMMAND, transcript)
                    }
                    if (!JarvisVoiceInteractionService.requestAssistantSession(assistantArgs)) {
                        // The Android assistant role has not been granted yet. Keep
                        // the existing notification handoff as a compatibility fallback.
                        showWakeHandoffNotification(null, transcript)
                    } else {
                        updateWakeStatus("Assistant voice session active")
                    }
                } else {
                    handoffWakeAudioToApp(commandAudioPath)
                }
            }
            return
        }
        handoffWakeAudioToApp(commandAudioPath)
    }

    private fun handoffWakeAudioToApp(commandAudioPath: String?) {
        val assistantArgs = android.os.Bundle().apply {
            putBoolean(MainActivity.EXTRA_ASSISTANT_OVERLAY, true)
            if (commandAudioPath.isNullOrBlank()) {
                putBoolean(EXTRA_START_VOICE_SESSION, true)
            } else {
                putString(EXTRA_WAKE_AUDIO_PATH, commandAudioPath)
            }
        }
        if (!JarvisVoiceInteractionService.requestAssistantSession(assistantArgs)) {
            showWakeHandoffNotification(commandAudioPath)
        } else {
            updateWakeStatus("Assistant voice session active")
        }
    }

    private fun stopCapture() {
        listening = false
        val activeThread = recordingThread
        val activeRecorder = recorder
        runCatching {
            if (activeRecorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) activeRecorder.stop()
        }
        if (activeThread?.isAlive == true && activeThread !== Thread.currentThread()) {
            // The listener thread releases its AudioRecord and native stream in finally.
            // Do not free a stream while Sherpa-ONNX may still be decoding it.
            runCatching { activeThread.interrupt() }
            return
        }
        runCatching { activeRecorder?.release() }
        recorder = null
        runCatching { stream?.release() }
        stream = null
        recordingThread = null
    }

    private val wakeHandoffTimeout = object : Runnable {
        override fun run() {
            if (!commandInProgress || destroyed) return
            if (JarvisAppVisibility.isVisible()) {
                handler.postDelayed(this, 5_000)
                return
            }
            getSystemService(NotificationManager::class.java).cancel(RESULT_NOTIFICATION_ID)
            commandInProgress = false
            updateWakeStatus("Wake handoff timed out; restarting listener")
            // The user did not open the handoff. Remove its temporary recording and
            // return to standby so one missed notification cannot disable wake listening.
            runCatching { File(cacheDir, "jarvis-wake-command.wav").delete() }
            handler.postDelayed({ startCaptureWhenReady() }, 700)
        }
    }

    private fun showWakeHandoffNotification(commandAudioPath: String?, commandText: String? = null) {
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (!commandText.isNullOrBlank()) {
            openIntent.putExtra(EXTRA_WAKE_COMMAND, commandText)
        } else if (commandAudioPath.isNullOrBlank()) {
            openIntent.putExtra(EXTRA_START_VOICE_SESSION, true)
        } else {
            openIntent.putExtra(EXTRA_WAKE_AUDIO_PATH, commandAudioPath)
        }
        val openPendingIntent = PendingIntent.getActivity(
            this, RESULT_NOTIFICATION_ID, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, RESULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("JARVIS heard you")
            .setContentText(
                when {
                    !commandText.isNullOrBlank() -> "Tap to open JARVIS and run: " + commandText.take(80)
                    commandAudioPath.isNullOrBlank() -> "Tap and repeat your command."
                    else -> "Tap to continue your voice conversation."
                }
            )
            .setContentIntent(openPendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        getSystemService(NotificationManager::class.java).notify(RESULT_NOTIFICATION_ID, notification)
        handler.removeCallbacks(wakeHandoffTimeout)
        handler.postDelayed(wakeHandoffTimeout, WAKE_HANDOFF_TIMEOUT_MS)
    }

    private fun buildWakeNotification(status: String): android.app.Notification {
        val stopIntent = PendingIntent.getService(
            this, 7402,
            Intent(this, JarvisWakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("JARVIS wake-word listener")
            .setContentText(status.take(110))
            .addAction(R.drawable.ic_jarvis, "Stop", stopIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun updateWakeStatus(status: String) {
        getSharedPreferences("jarvis_settings", MODE_PRIVATE).edit()
            .putString("wake_status", status)
            .putLong("wake_status_updated_at", System.currentTimeMillis())
            .apply()
        if (foregroundStarted && !destroyed) {
            runCatching {
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, buildWakeNotification(status))
            }.onFailure {
                android.util.Log.w("JARVIS_WAKE", "Could not update wake-listener notification", it)
            }
        }
    }

    private fun failWakeListener(message: String, error: Throwable? = null) {
        updateWakeStatus("Error: " + message.take(180))
        if (error != null) android.util.Log.e("JARVIS_WAKE", message, error)
        else android.util.Log.e("JARVIS_WAKE", message)
        JarvisErrorReporter.report(
            this,
            "Wake-word service",
            error ?: IllegalStateException(message),
            "Check the wake-word model assets, microphone permission, and Android foreground-service state.",
            stage = "service_initialization"
        )
        getSharedPreferences("jarvis_settings", MODE_PRIVATE)
            .edit().putBoolean("wake_enabled", false).apply()
        handler.post {
            Toast.makeText(this, "Hey JARVIS stopped: $message", Toast.LENGTH_LONG).show()
        }
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "JARVIS wake listening", NotificationManager.IMPORTANCE_LOW)
            )
            manager.createNotificationChannel(
                NotificationChannel(RESULT_CHANNEL_ID, "JARVIS wake responses", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    override fun onDestroy() {
        destroyed = true
        if (getSharedPreferences("jarvis_settings", MODE_PRIVATE).getBoolean("wake_enabled", false)) {
            val failure = IllegalStateException("Wake listener service stopped unexpectedly.")
            updateWakeStatus("Error: wake listener service stopped unexpectedly")
            JarvisErrorReporter.report(
                this,
                "Wake-word listener shutdown",
                failure,
                "Check Android microphone foreground-service restrictions, battery settings, and the latest wake-word diagnostic.",
                stage = "unexpected_shutdown"
            )
        }
        handler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        getSystemService(NotificationManager::class.java).cancel(RESULT_NOTIFICATION_ID)
        stopCapture()
        if (recordingThread?.isAlive != true) {
            runCatching { spotter?.release() }
            spotter = null
            runCatching { verifierSpotter?.release() }
            verifierSpotter = null
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun restoreAfterVoiceSession(context: android.content.Context, reason: String) {
            val prefs = context.getSharedPreferences("jarvis_settings", MODE_PRIVATE)
            if (!prefs.getBoolean("wake_enabled", false)) return
            val intent = Intent(context, JarvisWakeWordService::class.java).setAction(ACTION_RESUME)
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }.onFailure { error ->
                android.util.Log.e("JARVIS_WAKE", "Could not restore wake listener after $reason", error)
                prefs.edit()
                    .putString("wake_status", "Error: could not restore wake listener after voice session (${error.javaClass.simpleName})")
                    .putLong("wake_status_updated_at", System.currentTimeMillis())
                    .apply()
                JarvisErrorReporter.report(
                    context.applicationContext,
                    "Wake listener recovery",
                    error,
                    "Check microphone permission and Android foreground microphone access.",
                    stage = "voice_session_recovery"
                )
            }
        }

        const val ACTION_STOP = "com.jarvis.assistant.STOP_WAKE_LISTENING"
        const val ACTION_PAUSE = "com.jarvis.assistant.PAUSE_WAKE_LISTENING"
        const val ACTION_RESUME = "com.jarvis.assistant.RESUME_WAKE_LISTENING"
        const val EXTRA_START_VOICE_SESSION = "jarvis_start_voice_session"
        const val EXTRA_WAKE_COMMAND = "jarvis_wake_command"
        const val EXTRA_WAKE_AUDIO_PATH = "jarvis_wake_audio_path"
        private const val CHANNEL_ID = "jarvis_wake_listener"
        private const val RESULT_CHANNEL_ID = "jarvis_wake_results"
        private const val NOTIFICATION_ID = 7401
        private const val RESULT_NOTIFICATION_ID = 7403
        private const val WAKE_HANDOFF_TIMEOUT_MS = 60_000L
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 1_600
    }
}
