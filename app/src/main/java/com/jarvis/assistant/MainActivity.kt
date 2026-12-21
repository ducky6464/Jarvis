package com.jarvis.assistant

import android.Manifest
import android.app.role.RoleManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.media.AudioManager
import android.provider.Settings.System as SystemSettings
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.util.Base64
import java.io.ByteArrayOutputStream
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.AlarmClock
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.net.HttpURLConnection
import java.net.URL

private const val GENERATED_IMAGE_PREFIX = "JARVIS_GENERATED_IMAGE:"
private const val VOICE_SESSION_STARTED_PREFIX = "JARVIS_VOICE_SESSION_STARTED"
private const val VOICE_SESSION_ENDED_PREFIX = "JARVIS_VOICE_SESSION_ENDED"

private object JarvisVoiceSessionState {
    @Volatile var active: Boolean = false
}

private object JarvisVoiceOverlayState {
    var dismissRevision by mutableIntStateOf(0)
        private set
    fun dismissImage() { dismissRevision++ }
}

private data class ChatMessage(
    val text: String,
    val fromUser: Boolean,
    val visualPayload: JarvisVisualPayload? = null,
    val generatedImage: Bitmap? = null
)

private fun containsPersianCharacters(value: String): Boolean =
    value.any { it.code in 0x0600..0x06FF }

private fun assistantMessage(reply: String): ChatMessage {
    if (reply.startsWith(GENERATED_IMAGE_PREFIX)) {
        val image = runCatching {
            val bytes = Base64.decode(reply.removePrefix(GENERATED_IMAGE_PREFIX), Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
        return if (image != null) ChatMessage("Generated image", false, generatedImage = image)
        else ChatMessage("The image was generated, but Android could not display it.", false)
    }
    val visual = JarvisVisualSearch.decode(reply)
    return if (visual == null) ChatMessage(reply, false)
    else ChatMessage(visual.summary, false, visual)
}

private data class JarvisSavedChat(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val messages: List<ChatMessage>
)

/** Private on-device chat history. Message text is stored locally; transient image bitmaps are not. */
private object JarvisChatHistoryStore {
    private const val PREFS = "jarvis_chat_history"
    private const val KEY_SESSIONS = "sessions_json"
    private const val MAX_SESSIONS = 40
    private const val MAX_MESSAGES_PER_SESSION = 160

    fun load(context: android.content.Context): List<JarvisSavedChat> = runCatching {
        val raw = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getString(KEY_SESSIONS, null) ?: return emptyList()
        val root = org.json.JSONArray(raw)
        buildList {
            for (i in 0 until root.length()) {
                val item = root.optJSONObject(i) ?: continue
                val id = item.optString("id")
                if (id.isBlank()) continue
                val storedMessages = item.optJSONArray("messages") ?: org.json.JSONArray()
                val messages = buildList {
                    for (j in 0 until storedMessages.length()) {
                        val message = storedMessages.optJSONObject(j) ?: continue
                        val text = message.optString("text").take(6000)
                        if (text.isNotBlank()) add(ChatMessage(text, message.optBoolean("fromUser")))
                    }
                }
                if (messages.isNotEmpty()) {
                    add(
                        JarvisSavedChat(
                            id = id,
                            title = item.optString("title", "New chat").take(64),
                            updatedAt = item.optLong("updatedAt", 0L),
                            messages = messages
                        )
                    )
                }
            }
        }.sortedByDescending { it.updatedAt }.take(MAX_SESSIONS)
    }.getOrDefault(emptyList())

    fun save(
        context: android.content.Context,
        id: String,
        messages: List<ChatMessage>
    ): List<JarvisSavedChat> {
        val stableMessages = messages
            .filter { it.text.isNotBlank() && it.text != "Thinking…" && it.text != "Reading file…" }
            .takeLast(MAX_MESSAGES_PER_SESSION)
        if (stableMessages.none { it.fromUser }) return load(context)

        val title = stableMessages.firstOrNull { it.fromUser }?.text
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(64)
            ?.ifBlank { "New chat" } ?: "New chat"
        val updated = JarvisSavedChat(id, title, System.currentTimeMillis(), stableMessages)
        val sessions = (load(context).filterNot { it.id == id } + updated)
            .sortedByDescending { it.updatedAt }
            .take(MAX_SESSIONS)

        val root = org.json.JSONArray()
        sessions.forEach { session ->
            val jsonMessages = org.json.JSONArray()
            session.messages.forEach { message ->
                jsonMessages.put(
                    org.json.JSONObject()
                        .put("text", message.text.take(6000))
                        .put("fromUser", message.fromUser)
                )
            }
            root.put(
                org.json.JSONObject()
                    .put("id", session.id)
                    .put("title", session.title)
                    .put("updatedAt", session.updatedAt)
                    .put("messages", jsonMessages)
            )
        }
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putString(KEY_SESSIONS, root.toString()).apply()
        return sessions
    }
}

private fun conversationPairsFromChat(messages: List<ChatMessage>): List<Pair<String, String>> {
    val pairs = mutableListOf<Pair<String, String>>()
    var pendingUser: String? = null
    messages.forEach { message ->
        if (message.fromUser) {
            pendingUser = message.text
        } else {
            val user = pendingUser
            if (!user.isNullOrBlank() && message.text != "Thinking…" && message.text != "Reading file…") {
                pairs += user.take(1200) to message.text.take(1600)
                pendingUser = null
            }
        }
    }
    return pairs.takeLast(8)
}
private data class JarvisAction(val type: String, val value: String, val needsConfirmation: Boolean)
private data class JarvisResponse(val reply: String, val action: JarvisAction?)


private fun conciseVoiceReply(reply: String): String {
    val cleaned = reply.replace(Regex("""\s+"""), " ").trim()
    if (cleaned.length <= 280) return cleaned
    val sentences = Regex("""(?<=[.!?])\s+""").split(cleaned).filter { it.isNotBlank() }
    return sentences.take(2).joinToString(" ").take(280).ifBlank { cleaned.take(280) }
}

private fun isJarvisProgressUpdate(reply: String): Boolean {
    val finalLine = reply.lineSequence().lastOrNull()?.trim().orEmpty()
    return finalLine == "Working on that…" ||
        finalLine == "Checking the channel's latest public upload…"
}

open class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsFailed = false
    private var pendingSpeech: String? = null
    private var pendingSpeechUtteranceId: String = "jarvis-reply"
    private var wakeResumePending = false
    private var speechCallback: ((String) -> Unit)? = null
    private var speechShouldResumeWake = true
    private var activeSpeechCaptureJob: Job? = null
    private var speechCaptureGeneration = 0
    private val cloudSpeechPlayer by lazy(LazyThreadSafetyMode.NONE) { JarvisCloudSpeechPlayer(this) }
    private val pendingSpeechCallbacks = mutableMapOf<String, () -> Unit>()
    private var speechUtteranceSequence = 0
    private var speechGeneration = 0
    private var activeSpeechJob: Job? = null
    private var pendingAction by mutableStateOf<JarvisAction?>(null)
    private var pendingReply: ((String) -> Unit)? = null
    private var notificationLines by mutableStateOf(emptyList<String>())
    private var pendingWakeCommand by mutableStateOf<String?>(null)
    private var pendingStartMic by mutableStateOf(false)
    private var pendingStartVoiceSession by mutableStateOf(false)
    private var pendingVisualMode by mutableStateOf(false)
    private var pendingWakeAudioPath by mutableStateOf<String?>(null)
    private var pendingScreenImageUri by mutableStateOf<Uri?>(null)
    private var assistantOverlayMode by mutableStateOf(false)
    private var startWakeAfterPermission = false
    private var startWakeAfterNotificationPermission = false
    // Recent turns are held in memory only and discarded when the process ends.
    private val recentConversation = mutableListOf<Pair<String, String>>()

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (startWakeAfterNotificationPermission) {
            startWakeAfterNotificationPermission = false
            if (granted) {
                startWakeListeningService()
            } else {
                Toast.makeText(this, "Allow notifications so Hey JARVIS can hand commands back to the app while it is in the background.", Toast.LENGTH_LONG).show()
            }
        }
    }
    private val calendarPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Toast.makeText(this, if (granted) "Calendar access enabled" else "Calendar access was not enabled", Toast.LENGTH_SHORT).show()
    }
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            if (startWakeAfterPermission) {
                startWakeAfterPermission = false
                startWakeListeningService()
            } else {
                pauseWakeListenerForManualSpeech { startSpeechRecognition(resumeWakeAfterTurn = speechShouldResumeWake) }
            }
        } else {
            startWakeAfterPermission = false
            speechCallback?.invoke("Microphone permission was denied.")
            speechCallback = null
        }
    }

    override fun onStart() {
        super.onStart()
        JarvisAppVisibility.activityStarted()
    }

    override fun onStop() {
        JarvisAppVisibility.activityStopped()
        super.onStop()
    }

    open override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        assistantOverlayMode = intent?.getBooleanExtra(EXTRA_ASSISTANT_OVERLAY, false) == true
        pendingWakeCommand = intent?.getStringExtra(JarvisWakeWordService.EXTRA_WAKE_COMMAND)
        wakeResumePending = !pendingWakeCommand.isNullOrBlank()
        pendingStartMic = intent?.getBooleanExtra(EXTRA_START_MIC, false) == true
        pendingStartVoiceSession = intent?.getBooleanExtra(JarvisWakeWordService.EXTRA_START_VOICE_SESSION, false) == true
        pendingVisualMode = intent?.getBooleanExtra(EXTRA_START_VISUAL_MODE, false) == true
        pendingWakeAudioPath = intent?.getStringExtra(JarvisWakeWordService.EXTRA_WAKE_AUDIO_PATH)
        wakeResumePending = !pendingStartVoiceSession && !pendingWakeCommand.isNullOrBlank()
        pendingScreenImageUri = intent?.getStringExtra(JarvisVoiceSession.EXTRA_SCREENSHOT_PATH)?.let { Uri.fromFile(java.io.File(it)) }
        tts = TextToSpeech(this, this)
        brain = JarvisBrain(applicationContext)
        automation = JarvisAutomation(applicationContext)
        connections = JarvisConnections(applicationContext)
        predictor = JarvisPredictor(applicationContext)
        utilities = JarvisUtilities(applicationContext)
        refreshNotifications()
        setContent {
            SelectionContainer {
                JarvisScreen(
                notifications = notificationLines,
                visualModeStart = pendingVisualMode,
                onVisualModeConsumed = { pendingVisualMode = false },
                pendingAction = pendingAction,
                onSend = { text, imageUri, fastVoice, callback -> handleMessage(text, imageUri, callback, fastVoice) },
                onConversationLoaded = { turns ->
                    synchronized(recentConversation) {
                        recentConversation.clear()
                        recentConversation.addAll(turns.takeLast(8))
                    }
                },
                onFileSelected = { uri, callback -> summarizeDocument(uri, callback) },
                onImportChatGPT = { uri, callback ->
                    scope.launch {
                        val result = runCatching { withContext(Dispatchers.IO) { ChatGPTArchiveStore.importArchive(applicationContext, uri) } }
                        callback(result.fold(
                            { "Imported ${it.conversations} ChatGPT conversations and ${it.messages} messages. They are encrypted and stored locally on this phone." },
                            { "ChatGPT history import failed: ${it.message ?: "unknown error"}" }
                        ))
                    }
                },
                onSpeak = { text -> speak(text) },
                onSpeakAndThen = { text, after -> speak(text, after) },
                onStopSpeaking = { stopCurrentSpeech() },
                onCancelListening = { cancelSpeechCapture() },
                onMic = { callback ->
                    speechShouldResumeWake = true
                    speechCallback = callback
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        pauseWakeListenerForManualSpeech { startSpeechRecognition() }
                    } else microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                },
                onSessionMic = { callback ->
                    speechShouldResumeWake = false
                    speechCallback = callback
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        pauseWakeListenerForManualSpeech { startSpeechRecognition(resumeWakeAfterTurn = false) }
                    } else {
                        microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                onConfirm = { runPendingAction() },
                onCancel = { pendingAction = null; pendingReply = null },
                onNotifications = { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                onCalendarAccess = {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) Toast.makeText(this, "Calendar access is already enabled", Toast.LENGTH_SHORT).show()
                    else calendarPermission.launch(Manifest.permission.READ_CALENDAR)
                },
                onRequestNotifications = {
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                },
                onAssistantRole = { requestAssistantRole() },
                onAccessibility = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                wakeCommand = pendingWakeCommand,
                onWakeCommandConsumed = { pendingWakeCommand = null },
                voiceSessionStart = pendingStartVoiceSession,
                onVoiceSessionConsumed = { pendingStartVoiceSession = false },
                onVoiceSessionEnd = {
                    if (assistantOverlayMode) JarvisVoiceInteractionService.hideAssistantSession()
                    resumeWakeListenerAfterVoiceSession()
                    if (assistantOverlayMode) finish()
                },
                wakeAudioPath = pendingWakeAudioPath,
                onWakeAudioConsumed = { pendingWakeAudioPath = null },
                onTranscribeWakeAudio = { path, callback -> transcribeWakeAudio(path, callback) },
                startMic = pendingStartMic,
                onStartMicConsumed = { pendingStartMic = false },
                initialImageUri = pendingScreenImageUri,
                onInitialImageConsumed = { pendingScreenImageUri = null },
                onWakeStart = { startWakeListening() },
                onWakeStop = { stopWakeListening() },
                assistantOverlay = assistantOverlayMode
                )
            }
        }
    }

    open override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingWakeCommand = intent.getStringExtra(JarvisWakeWordService.EXTRA_WAKE_COMMAND)
        pendingStartVoiceSession = intent.getBooleanExtra(JarvisWakeWordService.EXTRA_START_VOICE_SESSION, false)
        pendingVisualMode = intent.getBooleanExtra(EXTRA_START_VISUAL_MODE, false)
        pendingWakeAudioPath = intent.getStringExtra(JarvisWakeWordService.EXTRA_WAKE_AUDIO_PATH)
        wakeResumePending = !pendingStartVoiceSession && !pendingWakeCommand.isNullOrBlank()
        pendingStartMic = intent.getBooleanExtra(EXTRA_START_MIC, false)
        pendingScreenImageUri = intent.getStringExtra(JarvisVoiceSession.EXTRA_SCREENSHOT_PATH)?.let { Uri.fromFile(java.io.File(it)) }
        assistantOverlayMode = intent.getBooleanExtra(EXTRA_ASSISTANT_OVERLAY, assistantOverlayMode)
    }

    private fun startWakeListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startWakeListeningService()
        } else {
            startWakeAfterPermission = true
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startWakeListeningService() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            startWakeAfterNotificationPermission = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        getSharedPreferences("jarvis_settings", MODE_PRIVATE).edit().putBoolean("wake_enabled", true).apply()
        val service = Intent(this, JarvisWakeWordService::class.java).setAction(JarvisWakeWordService.ACTION_RESUME)
        runCatching {
            ContextCompat.startForegroundService(this, service)
        }.onSuccess {
            Toast.makeText(this, "Hey JARVIS listening is starting. Keep the JARVIS notification visible.", Toast.LENGTH_LONG).show()
        }.onFailure { error ->
            getSharedPreferences("jarvis_settings", MODE_PRIVATE).edit()
                .putBoolean("wake_enabled", false)
                .putString("wake_status", "Error: could not start the microphone listener (${error.javaClass.simpleName})")
                .putLong("wake_status_updated_at", System.currentTimeMillis())
                .apply()
            JarvisErrorReporter.report(
                applicationContext,
                "Wake-word service start",
                error,
                "Check microphone permission and Android's microphone foreground-service access.",
                stage = "service_start"
            )
            Toast.makeText(this, "Couldn't start Hey JARVIS listening: ${error.message ?: "Android blocked the microphone service"}.", Toast.LENGTH_LONG).show()
            android.util.Log.e("JARVIS_WAKE", "Could not start wake-word service", error)
        }
    }

    private fun stopWakeListening() {
        getSharedPreferences("jarvis_settings", MODE_PRIVATE).edit().putBoolean("wake_enabled", false).apply()
        startService(Intent(this, JarvisWakeWordService::class.java).setAction(JarvisWakeWordService.ACTION_STOP))
    }

    private fun pauseWakeListenerForManualSpeech(onPaused: () -> Unit) {
        val enabled = getSharedPreferences("jarvis_settings", MODE_PRIVATE).getBoolean("wake_enabled", false)
        if (!enabled) {
            onPaused()
            return
        }
        wakeResumePending = true
        runCatching {
            startService(Intent(this, JarvisWakeWordService::class.java).setAction(JarvisWakeWordService.ACTION_PAUSE))
        }
        // Let the service cancel its recognizer before MainActivity claims the microphone.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(onPaused, 150)
    }

    private fun resumeWakeListenerIfNeeded() {
        if (!wakeResumePending) return
        wakeResumePending = false
        val enabled = getSharedPreferences("jarvis_settings", MODE_PRIVATE).getBoolean("wake_enabled", false)
        if (!enabled) return
        runCatching {
            startService(Intent(this, JarvisWakeWordService::class.java).setAction(JarvisWakeWordService.ACTION_RESUME))
        }
    }

    private fun resumeWakeListenerAfterVoiceSession() {
        wakeResumePending = false
        val enabled = getSharedPreferences("jarvis_settings", MODE_PRIVATE).getBoolean("wake_enabled", false)
        if (!enabled) return
        runCatching {
            startService(Intent(this, JarvisWakeWordService::class.java).setAction(JarvisWakeWordService.ACTION_RESUME))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshNotifications()
    }

    private fun refreshNotifications() {
        notificationLines = JarvisNotificationStore.latest(8)
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        ttsFailed = !ttsReady
        if (ttsReady) {
            applyStandardEnglishVoiceIfAvailable()
            tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                private fun complete(utteranceId: String?) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        val callback = utteranceId?.let { pendingSpeechCallbacks.remove(it) }
                        callback?.invoke()
                        if (utteranceId == "jarvis-reply") resumeWakeListenerIfNeeded()
                    }
                }
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = complete(utteranceId)
                override fun onError(utteranceId: String?) = complete(utteranceId)
            })
            pendingSpeech?.let { queued ->
                val queuedId = pendingSpeechUtteranceId
                pendingSpeech = null
                if (speakNow(queued, queuedId) != TextToSpeech.SUCCESS) {
                    pendingSpeechCallbacks.remove(queuedId)?.invoke()
                }
            }
        } else {
            pendingSpeech = null
            val callbacks = pendingSpeechCallbacks.values.toList()
            pendingSpeechCallbacks.clear()
            callbacks.forEach { it() }
            resumeWakeListenerIfNeeded()
        }
    }
    private fun cancelSpeechCapture() {
        speechCaptureGeneration++
        activeSpeechCaptureJob?.cancel()
        activeSpeechCaptureJob = null
        speechCallback = null
    }

    private fun startSpeechRecognition(resumeWakeAfterTurn: Boolean = true) {
        val callback = speechCallback ?: return
        speechCallback = null
        speechCaptureGeneration++
        val generation = speechCaptureGeneration
        activeSpeechCaptureJob?.cancel()
        activeSpeechCaptureJob = scope.launch {
            var phrase = ""
            try {
                val wav = JarvisAudioCapture.captureTurn(this@MainActivity)
                    ?: throw IllegalStateException("I didn't hear speech. Please try again.")
                phrase = CloudAiClient.transcribeWav(wav, languageCode = null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                JarvisErrorReporter.report(
                    applicationContext,
                    "Voice capture and transcription",
                    error,
                    "Check microphone permission, audio capture, and Worker Whisper availability.",
                    stage = "speech_turn"
                )
                Toast.makeText(
                    this@MainActivity,
                    error.message?.take(140) ?: "JARVIS couldn't understand that recording.",
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                if (generation == speechCaptureGeneration) activeSpeechCaptureJob = null
            }
            if (generation != speechCaptureGeneration) return@launch
            callback(phrase)
            if (phrase.isBlank() && resumeWakeAfterTurn) resumeWakeListenerIfNeeded()
        }
    }

    private fun transcribeWakeAudio(path: String, callback: (String) -> Unit) {
        scope.launch {
            var phrase = ""
            try {
                val wav = withContext(Dispatchers.IO) {
                    val file = java.io.File(path)
                    try { file.readBytes() } finally { file.delete() }
                }
                val speechTag = getSharedPreferences("jarvis_settings", MODE_PRIVATE)
                    .getString("speech_language", "en-GB") ?: "en-GB"
                phrase = CloudAiClient.transcribeWav(wav, whisperLanguageCodeForTag(speechTag))
                    .replace(Regex("""(?i)^\s*(?:hey\s+)?jarvis[\s,.:;!?-]*"""), "")
                    .trim()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("JARVIS", "Wake command transcription failed", failure)
                JarvisErrorReporter.report(
                    applicationContext,
                    "Wake command transcription",
                    failure,
                    "Check Worker Whisper availability and the captured wake-command audio.",
                    stage = "wake_transcription"
                )
                Toast.makeText(this@MainActivity, failure.message?.take(120) ?: "JARVIS couldn't hear the wake command.", Toast.LENGTH_SHORT).show()
            }
            callback(phrase)
        }
    }

    private fun whisperLanguageCodeForTag(tag: String): String =
        tag.substringBefore("-").lowercase(Locale.ROOT).takeIf {
            it in setOf(
                "af", "am", "ar", "as", "az", "ba", "be", "bg", "bn", "bo", "br", "bs",
                "ca", "cs", "cy", "da", "de", "el", "en", "es", "et", "eu", "fa", "fi",
                "fo", "fr", "gl", "gu", "ha", "haw", "he", "hi", "hr", "ht", "hu", "hy",
                "id", "is", "it", "ja", "jw", "ka", "kk", "km", "kn", "ko", "la", "lb",
                "ln", "lo", "lt", "lv", "mg", "mi", "mk", "ml", "mn", "mr", "ms", "mt",
                "my", "ne", "nl", "nn", "no", "oc", "pa", "pl", "ps", "pt", "ro", "ru",
                "sa", "sd", "si", "sk", "sl", "sn", "so", "sq", "sr", "su", "sv", "sw",
                "ta", "te", "tg", "th", "tk", "tl", "tr", "tt", "uk", "ur", "uz", "vi",
                "yi", "yo", "zh"
            )
        } ?: "en"

    // Offline-first chat. When the local model is installed, prompts stay on this device.
    private lateinit var brain: JarvisBrain
    private lateinit var automation: JarvisAutomation
    private lateinit var connections: JarvisConnections
    private lateinit var predictor: JarvisPredictor
    private lateinit var utilities: JarvisUtilities

    private fun handleMessage(text: String, imageUri: Uri?, callback: (String) -> Unit, fastVoice: Boolean = false) {
        predictor.record(text.trim().lowercase(Locale.ROOT))

        val commandText = text
        scope.launch {
            val imageData = imageUri?.let { runCatching { encodeImage(it) }.getOrNull() }
            if (imageUri != null && imageData == null) {
                callback("I couldn't read that image. Try choosing another picture.")
                return@launch
            }
            val normalizedAiRequest = commandText.trim()
            val isResearchRequest = Regex("""(?i)\b(research|investigate|deep dive|find sources about)\b""").containsMatchIn(normalizedAiRequest)
            val isMultiAgentRequest = Regex("""(?i)\b(multi[- ]agent|use your agents|agent team|multiple agents)\b""").containsMatchIn(normalizedAiRequest)
            val isSimulationRequest = Regex("""(?i)\b(simulate|simulation|model what happens|what would happen if)\b""").containsMatchIn(normalizedAiRequest)
            val isCodeDebugRequest = Regex("""(?i)\b(debug this code|debug my code|review this code|find bugs in|fix this code|analyze this code)\b""").containsMatchIn(normalizedAiRequest)
            val isRealityCheckRequest = Regex("""(?i)\b(fact check|fact-check|verify this claim|check if this is true|is this actually true|reality check)\b""").containsMatchIn(normalizedAiRequest)
            val capabilityPrompt = JarvisCapabilityCatalog.promptFor(commandText)
            val aiPrompt = when {
                capabilityPrompt != null -> capabilityPrompt
                isMultiAgentRequest ->
                    "JARVIS_MULTI_AGENT: Coordinate five specialist roles: researcher, planner, analyst, implementer, and critical reviewer. Each role contributes concise findings. The reviewer checks unsupported claims, missing steps, and contradictions. Combine the work into one practical answer. Be honest: this is a structured multi-role reasoning workflow in one AI request, not separate background models. User task: $commandText"
                Regex("""(?i)\b(fact check|fact-check|verify this claim|check if this is true|is this actually true|reality check)\b""").containsMatchIn(normalizedAiRequest) ->
                    "JARVIS_REALITY_CHECK: Verify the user's claim using the available web-search tool. Search authoritative sources, distinguish evidence from uncertainty, and do not claim verification without returned sources. Claim: $commandText"
                isResearchRequest ->
                    "JARVIS_RESEARCH: Produce a source-grounded report from supplied search excerpts. Separate facts from uncertainty, include source titles and URLs, compare evidence, and state what remains unconfirmed. Never invent sources or claim broader web coverage than supplied. Research request: $commandText"
                isSimulationRequest ->
                    "JARVIS_SIMULATION: Build a transparent scenario model. State assumptions, variables, step-by-step logic, plausible outcomes, uncertainty, and what could change the result. This is a reasoning-based simulation, not a real experiment or guaranteed prediction. Do not model harmful attacks or dangerous procedures. Scenario: $commandText"
                isCodeDebugRequest ->
                    "JARVIS_CODE_DEBUGGER: Review supplied code as a static code review. Identify likely bugs, explain why, propose corrected code or a focused patch, and list tests to run. Never claim code was executed or compiled unless a tool actually did so. If credentials appear, tell the user to replace them and do not repeat them. Code request: $commandText"
                Regex("""(?i)^(?:create|build|make) (?:me )?(?:an? )?(?:android )?app\b.*""").matches(commandText.trim()) ->
                    "JARVIS_APP_BUILDER: Design a starter Android app. Give a project structure, key screens, a simple data model, and a compact Kotlin + Jetpack Compose example. Do not claim it was compiled, installed, or published. User request: $commandText"
                Regex("""(?i).*(?:playlist|songs like|recommend music|music recommendations).*""").matches(commandText.trim()) ->
                    "Act as JARVIS Music Intelligence. Recommend music that matches the request, explain the choices briefly, and organize a short playlist. Do not claim to identify audio you cannot access. Request: $commandText"
                Regex("""(?i)^(?:teach me|explain to me|help me learn|learning mode)\b.*""").matches(commandText.trim()) ->
                    "Act as JARVIS Learning Mode. Teach the requested topic in small steps using simple explanations, examples, and a short check for understanding. Avoid giving a huge lecture. Request: $commandText"
                Regex("""(?i)^(?:plan|start|create|build|organize) (?:a )?(?:project|mission)\b.*""").matches(commandText.trim()) ->
                    "Act as JARVIS Mission Control. Turn the goal into a practical numbered plan, identify the first action, track constraints, and do not claim to execute tasks that the app cannot actually perform. Goal: $commandText"
                else -> "Reply in the same language as the user's message whenever possible. Understand multilingual text and answer naturally. Request: $commandText"
            }
            val ageGroup = getSharedPreferences("jarvis_settings", MODE_PRIVATE).getString("age_group", "under18") ?: "under18"
            val response = runCatching {
                runToolAgent(aiPrompt, ageGroup, imageData, fastVoice, imageUri)
            }.getOrElse { failure ->
                JarvisErrorReporter.report(
                    applicationContext,
                    if (imageData != null) "Image analysis" else "Cloud AI request",
                    failure,
                    "Check the JARVIS Worker logs, free model allowance, network connection, and the selected model response."
                )
                "I couldn't reach JARVIS AI: ${failure.message ?: "unknown error"}. A technical diagnostic report was sent without your chat or image."
            }
            if (response.startsWith(GENERATED_IMAGE_PREFIX)) {
                addConversationTurn(text, "Generated an image.")
                callback(response)
                return@launch
            }
            if (response == VOICE_SESSION_STARTED_PREFIX) {
                addConversationTurn(text, "Voice chat is starting.")
                callback(response)
                return@launch
            }
            if (response == VOICE_SESSION_ENDED_PREFIX) {
                addConversationTurn(text, "Voice session ended.")
                callback(response)
                return@launch
            }
            val visualResult = JarvisVisualSearch.decode(response)
            if (visualResult != null) {
                addConversationTurn(text, visualResult.summary)
                callback(response)
                return@launch
            }
            addConversationTurn(text, response)
            if (pendingAction != null) pendingReply = callback
            callback(response)
        }
    }



    /**
     * Runs a bounded model-driven tool loop. The model chooses tools; Android
     * validates permissions and executes only the locally implemented actions.
     */
    private suspend fun runToolAgent(
        prompt: String,
        ageGroup: String,
        imageData: String?,
        fastVoice: Boolean,
        imageUri: Uri?
    ): String {
        val toolMessages = org.json.JSONArray()
        val responseMode = if (fastVoice) "voice" else null
        var nextRoundImageData: String? = null
        for (step in 0 until 8) {
            val imageForRound = if (step == 0) imageData else nextRoundImageData
            nextRoundImageData = null
            val response = CloudAiClient.replyWithTools(
                message = prompt,
                history = conversationSnapshot(),
                ageGroup = ageGroup,
                toolMessages = toolMessages,
                allowTools = true,
                imageData = imageForRound,
                responseMode = responseMode
            )
            if (response.toolCalls.isEmpty()) {
                return response.reply.ifBlank { "JARVIS did not receive a final answer from the AI service." }
            }
            val assistantMessage = response.assistantToolMessage
                ?: return "JARVIS received an incomplete tool request and stopped safely."
            toolMessages.put(assistantMessage)
            for (call in response.toolCalls) {
                val toolResult = runCatching {
                    executeAiToolCall(call.name, org.json.JSONObject(call.arguments), imageUri)
                }.getOrElse { failure ->
                    val safeFailure = IllegalStateException(
                        "Android tool ${call.name} failed (${failure.javaClass.simpleName})."
                    )
                    JarvisErrorReporter.report(
                        applicationContext,
                        "Android tool ${call.name}",
                        safeFailure,
                        "Check the Android permission, app availability, and Accessibility service for this tool.",
                        stage = "tool_${call.name}"
                    )
                    "Tool failed safely: " + (failure.message ?: "Android could not complete the action.")
                }
                if (call.name == "get_screen_context") {
                    val screenshot = runCatching {
                        JarvisScreenContext.screenshotCopy()
                            ?: JarvisAccessibilityService.captureCurrentScreenBitmap()
                    }.getOrNull()
                    if (screenshot != null) {
                        nextRoundImageData = runCatching { encodeBitmap(screenshot) }.getOrNull()
                        screenshot.recycle()
                    }
                }
                if (toolResult == VOICE_SESSION_STARTED_PREFIX ||
                    toolResult == VOICE_SESSION_ENDED_PREFIX ||
                    toolResult.startsWith(GENERATED_IMAGE_PREFIX) ||
                    JarvisVisualSearch.decode(toolResult) != null
                ) return toolResult
                toolMessages.put(
                    org.json.JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", call.id)
                        .put("content", toolResult.take(if (call.name == "search_chatgpt_history") 12000 else 3000))
                )
            }
        }
        // Give the model one final turn to explain completed steps without
        // allowing an unbounded chain of repeated tool calls.
        val finalResponse = CloudAiClient.replyWithTools(
            message = prompt,
            history = conversationSnapshot(),
            ageGroup = ageGroup,
            toolMessages = toolMessages,
            allowTools = false,
            responseMode = responseMode
        )
        return finalResponse.reply.ifBlank {
            "I completed the available tool steps, but the AI did not provide a final summary."
        }
    }


    private fun isRestrictedTeenToolTarget(value: String): Boolean {
        val target = value.lowercase(Locale.ROOT)
        val restrictedPatterns = listOf(
            Regex("""\b(porn(?:ography)?|xxx|hentai|adult porn|adult video sites?)\b"""),
            Regex("""\b(casino|sportsbook|sports betting|online betting|gambling site|slot machine sites?)\b"""),
            Regex("""\b(?:buy|purchase|order|shop for|find|locate|where to get|download|use|how to use)\b.{0,50}\b(?:firearm|gun|rifle|pistol|ammunition|ammo|explosive|bomb|grenade|taser|pepper spray|switchblade)\b"""),
            Regex("""\b(?:buy|purchase|order|find|where to get|how to use|use|consume|access)\b.{0,50}\b(?:vape|nicotine|cigarette|tobacco|marijuana|weed|cannabis|thc|alcohol|beer|liquor|recreational drugs?)\b"""),
            Regex("""\b(?:blackout|choking|fire|pass.?out|skull.?breaker) challenge\b""")
        )
        return restrictedPatterns.any { it.containsMatchIn(target) }
    }

    private suspend fun executeAiToolCall(
        name: String,
        args: org.json.JSONObject,
        imageUri: Uri?
    ): String {
        fun requiredText(key: String, maxLength: Int = 180): String {
            val value = args.optString(key).trim()
            require(value.isNotBlank() && value.length <= maxLength) { "The $key value is missing or too long." }
            return value
        }
        return when (name) {
            "launch_app" -> {
                val appName = requiredText("app_name", 80)
                if (isRestrictedTeenToolTarget(appName)) "I can't use app tools to access restricted content."
                else executeAction(JarvisAction("open_app", appName, false))
            }
            "search_in_app" -> {
                val appName = requiredText("app_name", 80)
                val query = requiredText("query", 160)
                if (isRestrictedTeenToolTarget(appName) || isRestrictedTeenToolTarget(query)) {
                    return "I can't use app tools to access restricted content."
                }
                val launchResult = executeAction(JarvisAction("open_app", appName, false))
                if (launchResult != "Action completed.") return launchResult
                if (!JarvisAccessibilityService.isEnabled()) {
                    return "Opened $appName, but JARVIS needs its Accessibility service enabled to search the app's visible screen. Enable JARVIS under Android Accessibility settings and try again."
                }
                delay(1_200)
                val searchTap = JarvisAccessibilityService.execute("tap_search")
                if (!searchTap.startsWith("Tapped", ignoreCase = true)) {
                    return "Opened $appName, but couldn't reach its search control. $searchTap"
                }
                delay(450)
                val typeResult = JarvisAccessibilityService.execute("type", query)
                if (!typeResult.startsWith("Entered", ignoreCase = true)) {
                    return "Opened $appName and reached search, but couldn't enter the query. $typeResult"
                }
                delay(250)
                val submitResult = JarvisAccessibilityService.execute("submit_search")
                if (!submitResult.startsWith("Submitted", ignoreCase = true) &&
                    !submitResult.startsWith("The search text was entered", ignoreCase = true)
                ) {
                    return "Entered the query in $appName, but couldn't submit or read its live search results. $submitResult"
                }
                delay(1_100)
                val visible = JarvisScreenContext.snapshot().take(4_500)
                if (visible.isBlank()) {
                    return "Searched for '$query' in $appName. Android has not exposed the results text yet, so I cannot safely choose a profile."
                }
                "Searched for '$query' in $appName. These are the visible results for me to inspect: $visible"
            }
            "open_website" -> {
                val address = requiredText("url", 2048)
                if (isRestrictedTeenToolTarget(address)) return "I can't use browser tools to access restricted content."
                val uri = Uri.parse(address)
                require(uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) {
                    "Only HTTP and HTTPS websites can be opened."
                }
                require(!uri.host.isNullOrBlank()) { "That website address is invalid." }
                startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                "Opened " + uri.host + " in the browser."
            }
            "search_web" -> {
                val query = requiredText("query")
                if (isRestrictedTeenToolTarget(query)) "I can't use browser tools to access restricted content."
                else runConnectedAction(JarvisAction("browser_agent", query, false))
            }
            "search_youtube" -> {
                val query = requiredText("query")
                if (isRestrictedTeenToolTarget(query)) "I can't use YouTube tools to access restricted content."
                else executeAction(JarvisAction("youtube_search", query, false))
            }
            "find_latest_youtube_video" -> {
                val creator = requiredText("creator", 100)
                if (isRestrictedTeenToolTarget(creator)) "I can't use YouTube tools to access restricted content."
                else fetchAndOpenLatestYouTubeVideo(creator)
            }
            "get_screen_context" -> {
                val assistantCanRead = JarvisVoiceInteractionService.hasActiveAssistantSession()
                val accessibilityCanRead = JarvisAccessibilityService.isEnabled()
                if (!assistantCanRead && !accessibilityCanRead) {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    "Screen access is off. Enable JARVIS in Android Accessibility settings, or use JARVIS as the default Android assistant and ask again."
                } else {
                    val assistText = if (assistantCanRead) {
                        JarvisVoiceInteractionService.refreshVisibleScreenContext()
                    } else ""
                    JarvisScreenContext.snapshot().ifBlank {
                        assistText.ifBlank { "No readable text is available from the current app screen." }
                    }
                }
            }
            "control_screen" -> {
                val action = requiredText("action", 30).lowercase(Locale.ROOT)
                val value = args.optString("value").take(500)
                if (isRestrictedTeenToolTarget(value)) return "I can't use screen tools to access restricted content."
                if (action == "tap" && Regex("""(?i)\b(send|submit|post|delete|remove|purchase|buy|pay|transfer|confirm|approve|publish|place order)\b""").containsMatchIn(value)) {
                    pendingAction = JarvisAction("screen_control", "tap|$value", true)
                    return "This screen action needs your approval. Review the pending action and tap Confirm to continue, or Cancel to stop."
                }
                val allowed = setOf("tap", "type", "scroll_down", "scroll_up", "back", "home", "recents", "notifications", "quick_settings")
                require(action in allowed) { "That screen action is not supported." }
                if (action in setOf("tap", "type")) require(value.isNotBlank()) { "The screen action needs a visible label or text." }
                JarvisAccessibilityService.execute(action, value)
            }
            "open_phone_dialer" -> {
                val phoneNumber = args.optString("phone_number").trim().take(40)
                require(phoneNumber.isBlank() || Regex("""^\+?[0-9 ()-]{3,40}$""").matches(phoneNumber)) {
                    "That phone number is not valid."
                }
                val dialUri = if (phoneNumber.isBlank()) Uri.parse("tel:")
                    else Uri.fromParts("tel", phoneNumber, null)
                startActivity(Intent(Intent.ACTION_DIAL, dialUri))
                if (phoneNumber.isBlank()) "Opened the phone dialer. No call was placed."
                else "Opened the phone dialer with the number filled in. No call was placed."
            }
            "open_android_settings" -> executeAction(JarvisAction("open_settings", "", false))
            "control_connected_pc" -> {
                val operation = requiredText("operation", 20).lowercase(Locale.ROOT)
                require(operation in setOf("show_status", "open_url", "lock", "mute", "unmute", "volume_up", "volume_down")) {
                    "That connected-PC operation is not supported."
                }
                if (operation == "open_url") {
                    val url = requiredText("url", 2000)
                    if (isRestrictedTeenToolTarget(url)) return "I can't use the connected PC to access restricted content."
                    val uri = Uri.parse(url)
                    require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank()) {
                        "The PC companion only accepts valid HTTPS links."
                    }
                    connections.pcCommand("open_url:$url")
                } else {
                    connections.pcCommand(operation)
                }
            }
            "open_emergency_dialer" -> executeAction(JarvisAction("emergency_dialer", "", false))
            "open_saved_emergency_contact" -> {
                val number = connections.emergencyNumber()
                    ?: return "No emergency contact number is saved in JARVIS settings."
                executeAction(JarvisAction("emergency_contact", number, false))
            }
            "maps_directions" -> {
                val destination = requiredText("destination", 200)
                if (isRestrictedTeenToolTarget(destination)) return "I can't open directions to restricted content."
                executeAction(JarvisAction("maps_search", destination, false))
            }
            "phone_finder" -> {
                val operation = args.optString("operation").trim().lowercase(Locale.ROOT)
                require(operation in setOf("start", "stop")) { "Choose start or stop for the phone finder." }
                executeAction(JarvisAction("phone_finder", operation, false))
            }
            "set_reminder" -> {
                val localDateTime = requiredText("local_date_time", 32)
                val message = requiredText("message", 180)
                val parsed = java.time.LocalDateTime.parse(
                    localDateTime,
                    java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME
                )
                val whenMillis = parsed.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                executeAction(JarvisAction("set_reminder", "$whenMillis|$message", false))
            }
            "compose_sms" -> {
                val phoneNumber = requiredText("phone_number", 40)
                val message = requiredText("message", 1000)
                require(Regex("""^\+?[0-9 ()-]{3,40}$""").matches(phoneNumber)) {
                    "That phone number is not valid."
                }
                executeAction(JarvisAction("send_sms", "$phoneNumber|$message", false))
            }
            "open_file_picker" -> executeAction(JarvisAction("open_files", "", false))
            "get_local_time" -> {
                val now = Date()
                val date = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(now)
                val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(now)
                "Current local date: $date. Current local time: $time. Time zone: ${java.util.TimeZone.getDefault().id}."
            }
            "identify_playing_media" -> {
                refreshNotifications()
                val media = notificationLines.firstOrNull { line ->
                    listOf("spotify", "youtube music", "pandora", "soundcloud", "amazon music", "media").any { line.contains(it, true) }
                }
                media ?: "I couldn't identify currently playing music from the notifications available to JARVIS. I cannot directly listen to the phone's audio."
            }
            "get_device_status" -> JarvisSystemIntelligence.snapshot(this)
            "get_weather" -> connections.weather(requiredText("city", 100))
            "get_notifications" -> {
                refreshNotifications()
                notificationLines.take(8).joinToString("\n").ifBlank {
                    "No recent notifications are available. Check that JARVIS has Notification Access."
                }
            }
            "daily_briefing" -> {
                refreshNotifications()
                connections.dailyBriefing(notificationLines)
            }
            "set_timer" -> {
                val seconds = args.optInt("seconds", -1)
                require(seconds in 1..86400) { "Timer duration must be between 1 second and 24 hours." }
                executeAction(JarvisAction("set_timer", seconds.toString(), false))
            }
            "set_alarm" -> {
                val hour = args.optInt("hour", -1)
                val minute = args.optInt("minute", -1)
                require(hour in 0..23 && minute in 0..59) { "The alarm time is invalid." }
                val label = args.optString("label").take(80).ifBlank { "JARVIS alarm" }
                executeAction(JarvisAction("set_alarm", String.format(Locale.ROOT, "%02d:%02d|%s", hour, minute, label), false))
            }
            "set_volume" -> {
                val percent = args.optInt("percent", -1)
                require(percent in 0..100) { "Volume must be between 0 and 100 percent." }
                executeAction(JarvisAction("set_volume", percent.toString(), false))
            }
            "set_brightness" -> {
                val percent = args.optInt("percent", -1)
                require(percent in 1..100) { "Brightness must be between 1 and 100 percent." }
                executeAction(JarvisAction("set_brightness", percent.toString(), false))
            }
            "read_clipboard" -> automation.readClipboardOnRequest()
            "home_assistant" -> connections.homeAssistant(
                requiredText("service", 40),
                requiredText("entity_id", 80)
            )

            "visual_search" -> {
                val query = requiredText("query", 200)
                if (isRestrictedTeenToolTarget(query)) return "I can't search for restricted content."
                val visual = JarvisVisualSearch.search(query)
                JarvisVisualSearch.encode(visual)
            }
            "generate_image" -> {
                val prompt = requiredText("prompt", 2048)
                val bytes = CloudAiClient.generateImage(prompt)
                GENERATED_IMAGE_PREFIX + Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
            "dismiss_image" -> {
                JarvisVoiceOverlayState.dismissImage()
                "The displayed image was dismissed."
            }
            "edit_image" -> {
                val referenceUri = imageUri ?: throw IllegalArgumentException("Attach an image before asking JARVIS to edit it.")
                val prompt = requiredText("prompt", 2048)
                val referenceImage = encodeImage(referenceUri, maxSide = 511)
                val bytes = CloudAiClient.editImage(prompt, referenceImage)
                GENERATED_IMAGE_PREFIX + Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
            "translate_text" -> {
                val sourceText = requiredText("text", 2500)
                val targetLanguage = requiredText("target_language", 100)
                val sourceLanguage = args.optString("source_language").trim().take(100).takeIf { it.isNotBlank() }
                val ageGroup = getSharedPreferences("jarvis_settings", MODE_PRIVATE)
                    .getString("age_group", "under18") ?: "under18"
                CloudAiClient.translateText(sourceText, targetLanguage, sourceLanguage, ageGroup)
            }
            "set_speech_language" -> {
                val requested = requiredText("language", 80)
                val tag = languageTagFor(requested)
                val locale = Locale.forLanguageTag(tag)
                getSharedPreferences("jarvis_settings", MODE_PRIVATE)
                    .edit().putString("speech_language", tag).apply()
                val voiceAvailable = (tts?.isLanguageAvailable(locale) ?: TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE
                if (voiceAvailable) "Speech recognition and spoken replies are now set to $tag."
                else "Speech recognition is set to $tag. This phone does not currently have a matching local speech voice."
            }
            "start_voice_session" -> {
                pendingStartVoiceSession = true
                VOICE_SESSION_STARTED_PREFIX
            }
            "end_voice_session" -> {
                if (JarvisVoiceSessionState.active) VOICE_SESSION_ENDED_PREFIX
                else "There is no active continuous voice session to end."
            }
            "speak_text" -> speakRequestedPhrase(requiredText("text", 500))
            "run_diagnostics" -> JarvisDiagnostics.report(this, ttsReady)
            "local_utility" -> utilities.process(requiredText("request", 300))
                ?: "That request is not supported by JARVIS's local calculator, converter, or task list."
            "search_chatgpt_history" -> ChatGPTArchiveStore.search(this, requiredText("query", 300))
            "manage_memory" -> {
                val result = brain.process(requiredText("request", 500))
                if (result.handled) result.reply else "That memory or skill operation is not supported."
            }
            "manage_routines" -> {
                val result = automation.process(requiredText("request", 500))
                if (!result.handled) "That routine operation is not supported."
                else if (result.steps.isEmpty()) result.reply
                else result.reply + "\n" + executeSafeSteps(result.steps)
            }
            "run_phrase_shortcut" -> {
                val requestedPhrase = requiredText("request", 180)
                val command = brain.resolveLearnedPhrase(requestedPhrase)
                    ?: return "I couldn't find an exact saved phrase shortcut for that request."
                require(!command.equals(requestedPhrase, ignoreCase = true)) {
                    "That saved shortcut would call itself, so JARVIS stopped it."
                }
                val ageGroup = getSharedPreferences("jarvis_settings", MODE_PRIVATE)
                    .getString("age_group", "under18") ?: "under18"
                runToolAgent(command, ageGroup, null, false, null)
            }
            "run_saved_skill" -> {
                val name = requiredText("name", 80)
                val steps = brain.resolveSkill("run skill $name")
                    ?: throw IllegalArgumentException("I couldn't find a saved skill named $name.")
                if (steps.isEmpty()) "That skill is missing or no longer passes JARVIS's safe-step checks."
                else executeSafeSteps(steps)
            }
            "clear_conversation_context" -> {
                synchronized(recentConversation) { recentConversation.clear() }
                "Cleared JARVIS's short-term conversation context."
            }
            "list_capabilities" ->
                JarvisCapabilityCatalog.directoryText() +
                    "\n\nANDROID FEATURES ALREADY IN THE APP\n" +
                    "Voice wake word and multi-turn voice sessions; online xKiro voice with Android TTS backup; live camera/image understanding; visual web-reference search; web search links; app launching; supported phone settings; alarms, timers and reminders; private on-device memory; routines; task lists; calculator and unit conversion; notifications and calendar briefing; accessibility-based screen guidance; and optional Home Assistant or PC companion connections. Some features need Android permissions or connection setup."
            "suggest_next_action" -> predictor.suggestion()
            else -> "That AI tool is not installed in this JARVIS build."
        }
    }

    private suspend fun executeSafeSteps(steps: List<String>): String {
        if (steps.isEmpty() || steps.size > 5) return "JARVIS stopped because the saved workflow did not contain a valid number of steps."
        val ageGroup = getSharedPreferences("jarvis_settings", MODE_PRIVATE)
            .getString("age_group", "under18") ?: "under18"
        val results = mutableListOf<String>()
        for ((index, step) in steps.withIndex()) {
            val result = runToolAgent(step, ageGroup, null, false, null)
            results.add((index + 1).toString() + ". " + result)
            if (result.startsWith(GENERATED_IMAGE_PREFIX) ||
                result.contains("could not complete", ignoreCase = true) ||
                result.contains("stopped safely", ignoreCase = true)) break
        }
        return results.joinToString("\n")
    }

    private fun summarizeDocument(uri: Uri, callback: (String) -> Unit) {
        scope.launch {
            val extracted = runCatching { withContext(Dispatchers.IO) { connections.readTextDocument(contentResolver, uri) } }
            if (extracted.isFailure) { callback(extracted.exceptionOrNull()?.message ?: "Couldn't read that file."); return@launch }
            val content = extracted.getOrThrow()
            if (content.isBlank()) { callback("That file appears to be empty or contains no readable text."); return@launch }
            val ageGroup = getSharedPreferences("jarvis_settings", MODE_PRIVATE).getString("age_group", "under18") ?: "under18"
            val result = runCatching { CloudAiClient.reply("Summarize this document clearly. Include its main points and important details. Do not invent missing information.\n\nDOCUMENT TEXT:\n" + content, conversationSnapshot(), ageGroup, documentMode = true) }
            callback(result.getOrElse { "I couldn't summarize the file: ${it.message ?: "AI request failed"}" })
        }
    }

    private suspend fun runConnectedAction(action: JarvisAction): String = when (action.type) {
        "web_ai_search" -> connections.searchAndSummarize(action.value) { prompt ->
            val ageGroup = getSharedPreferences("jarvis_settings", MODE_PRIVATE).getString("age_group", "under18") ?: "under18"
            CloudAiClient.reply(prompt, conversationSnapshot(), ageGroup)
        }
        "browser_agent" -> {
            val searchUri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(action.value))
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, searchUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            connections.researchAndSummarize(action.value) { prompt ->
                val ageGroup = getSharedPreferences("jarvis_settings", MODE_PRIVATE).getString("age_group", "under18") ?: "under18"
                CloudAiClient.reply("JARVIS_RESEARCH: $prompt", conversationSnapshot(), ageGroup)
            }.let { "Browser search opened. Initial source-based summary:\n$it\n\nThe browser is open for you to inspect results; JARVIS does not click pages or submit forms automatically." }
        }
        "weather" -> connections.weather(action.value)
        "home_assistant" -> {
            val parts = action.value.split("|", limit = 2)
            if (parts.size != 2) "Use an entity ID such as light.kitchen." else connections.homeAssistant(parts[0], parts[1])
        }
        "pc_command" -> connections.pcCommand(action.value)
        "daily_briefing" -> connections.dailyBriefing(JarvisNotificationStore.latest(5))
        else -> "That connected action is not supported."
    }

    private fun encodeBitmap(source: Bitmap): String {
        val maxSide = 1280
        val scale = minOf(1f, maxSide.toFloat() / maxOf(source.width, source.height))
        val bitmap = if (scale < 1f) Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1), (source.height * scale).toInt().coerceAtLeast(1), true) else source
        val bytes = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 78, bytes)
        if (bitmap !== source) bitmap.recycle()
        return "data:image/jpeg;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    private fun decodeScaledImage(uri: Uri, maxSide: Int): Bitmap {
        require(maxSide in 128..2048)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        } ?: throw IllegalArgumentException("Image could not be opened.")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("The selected file is not a supported image.")
        }

        var sampleSize = 1
        while (maxOf(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) > maxSide * 2) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, options)
        } ?: throw IllegalArgumentException("The selected image could not be decoded.")

        val scale = minOf(1f, maxSide.toFloat() / maxOf(decoded.width, decoded.height))
        if (scale >= 1f) return decoded
        return try {
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true
            ).also { scaled ->
                if (scaled !== decoded) decoded.recycle()
            }
        } catch (failure: Throwable) {
            decoded.recycle()
            throw failure
        }
    }

    private suspend fun encodeImage(uri: Uri, maxSide: Int = 1280): String = withContext(Dispatchers.IO) {
        require(maxSide in 128..1280)
        val bitmap = decodeScaledImage(uri, maxSide)
        try {
            val bytes = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 78, bytes) && bytes.size() > 0) {
                "The selected image could not be compressed."
            }
            "data:image/jpeg;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        } finally {
            bitmap.recycle()
        }
    }

    private fun addConversationTurn(user: String, assistant: String) {
        synchronized(recentConversation) {
            recentConversation.add(user.take(1200) to assistant.take(1600))
            while (recentConversation.size > 8) recentConversation.removeAt(0)
        }
    }

    private fun updateLastAssistantResponse(assistant: String) {
        synchronized(recentConversation) {
            val lastIndex = recentConversation.lastIndex
            if (lastIndex >= 0) {
                val last = recentConversation[lastIndex]
                recentConversation[lastIndex] = last.first to assistant.take(1600)
            }
        }
    }

    private fun conversationSnapshot(): List<Pair<String, String>> =
        synchronized(recentConversation) { recentConversation.toList() }

    private fun executeAction(action: JarvisAction): String {
        return try {
            when (action.type) {
                "open_settings" -> startActivity(Intent(Settings.ACTION_SETTINGS))
                "read_clipboard" -> return automation.readClipboardOnRequest()
                "phone_finder" -> return if (action.value == "stop") JarvisPhoneFinder.stop() else JarvisPhoneFinder.start(this)
                "emergency_dialer" -> startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:911")))
                "emergency_contact" -> startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", action.value, null)))
                "maps_search" -> {
                    val uri = Uri.parse("https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(action.value))
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                }
                "open_accessibility_settings" -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))                "screen_control" -> {
                    if (!JarvisAccessibilityService.isEnabled()) {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        return "Enable JARVIS screen control in Accessibility settings, then repeat your command."
                    }
                    val parts = action.value.split("|", limit = 2)
                    return JarvisAccessibilityService.execute(parts[0], parts.getOrElse(1) { "" })
                }
                "open_youtube" -> {
                    val launch = packageManager.getLaunchIntentForPackage("com.google.android.youtube")
                    if (launch != null) {
                        startActivity(launch)
                    } else {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com"))
                            .addCategory(Intent.CATEGORY_BROWSABLE))
                    }
                    return "Opened YouTube."
                }
                "web_search" -> {
                    if (action.value.isBlank()) return "No search query was provided."
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(action.value))))
                }
                "youtube_search" -> {
                    if (action.value.isBlank()) return "Tell me which video to find on YouTube."
                    val uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(action.value))
                    val appIntent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.youtube")
                    val openedInApp = runCatching { startActivity(appIntent); true }.getOrDefault(false)
                    if (!openedInApp) {
                        val browserIntent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
                        val openedInBrowser = runCatching { startActivity(browserIntent); true }.getOrDefault(false)
                        if (!openedInBrowser) return "I couldn't open YouTube. Check that YouTube or a web browser is installed."
                    }
                    return "Opened YouTube results for ${action.value}. Choose the matching video."
                }
                "open_random_app" -> {
                    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    val candidates = packageManager.queryIntentActivities(launcherIntent, 0)
                        .filter { it.activityInfo.packageName != "com.jarvis.assistant" }
                    val chosen = candidates.randomOrNull() ?: return "No other launchable app was found."
                    startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setClassName(chosen.activityInfo.packageName, chosen.activityInfo.name))
                }
                "open_app" -> {
                    if (action.value.isBlank()) return "Tell me which app to open."
                    val requested = action.value.trim().lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), "")
                    val aliases = mapOf("snap" to "com.snapchat.android", "snapchat" to "com.snapchat.android", "youtube" to "com.google.android.youtube", "yt" to "com.google.android.youtube")
                    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    val candidates = packageManager.queryIntentActivities(launcherIntent, 0)
                    val match = candidates.firstOrNull {
                        it.loadLabel(packageManager).toString().lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), "") == requested
                    } ?: candidates.firstOrNull {
                        val label = it.loadLabel(packageManager).toString().lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), "")
                        label.startsWith(requested) || requested.startsWith(label)
                    } ?: candidates.firstOrNull {
                        val label = it.loadLabel(packageManager).toString().lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), "")
                        label.contains(requested) || requested.contains(label)
                    }
                    val packageName = aliases[requested] ?: match?.activityInfo?.packageName
                        ?: return "I couldn't find an installed app named ${action.value}. Check that it is installed."
                    val activityName = match?.takeIf { it.activityInfo.packageName == packageName }?.activityInfo?.name
                    val launch = if (activityName != null) {
                        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(packageName, activityName)
                    } else {
                        packageManager.getLaunchIntentForPackage(packageName)
                            ?: return "Android couldn't launch ${action.value}. Check that it is installed."
                    }
                    startActivity(launch)
                }
                "set_timer" -> {
                    val seconds = action.value.toIntOrNull() ?: return "The timer duration was invalid."
                    if (seconds !in 1..86400) return "Timer must be between 1 second and 24 hours."
                    val timerIntent = Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                        .putExtra(AlarmClock.EXTRA_MESSAGE, "JARVIS timer")
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    if (timerIntent.resolveActivity(packageManager) == null) return "No compatible clock app is installed."
                    startActivity(timerIntent)
                }
                "set_reminder" -> {
                    val parts = action.value.split("|", limit = 2)
                    if (parts.size != 2) return "The reminder details were invalid."
                    val whenMillis = parts[0].toLongOrNull() ?: return "The reminder time was invalid."
                    if (whenMillis <= System.currentTimeMillis() || whenMillis > System.currentTimeMillis() + 365L*24*60*60*1000) return "Reminder must be within the next year."
                    val reminderIntent = Intent(this, JarvisReminderReceiver::class.java).putExtra("message", parts[1].take(180))
                    val pending = PendingIntent.getBroadcast(this, (whenMillis xor (whenMillis ushr 32)).toInt(), reminderIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, pending)
                }
                "set_volume" -> {
                    val percent = action.value.toIntOrNull() ?: return "The volume level was invalid."
                    if (percent !in 0..100) return "Volume must be between 0 and 100 percent."
                    val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                    val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, (maximum * percent / 100.0).toInt(), 0)
                }
                "set_brightness" -> {
                    val percent = action.value.toIntOrNull() ?: return "The brightness level was invalid."
                    if (percent !in 1..100) return "Brightness must be between 1 and 100 percent."
                    if (!SystemSettings.canWrite(this)) {
                        startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
                        return "Allow JARVIS to modify system settings, then repeat the brightness command."
                    }
                    SystemSettings.putInt(contentResolver, SystemSettings.SCREEN_BRIGHTNESS, (255 * percent / 100).coerceIn(1,255))
                }
                "send_sms" -> {
                    val parts = action.value.split("|", limit = 2)
                    if (parts.size != 2 || parts[0].isBlank() || parts[0].length > 40) return "The message details were invalid."
                    startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(parts[0])}")).putExtra("sms_body", parts[1].take(1000)))
                    return "Opened your messaging app with the recipient and message filled in. Review it and press Send yourself."
                }
                "open_files" -> {
                    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
                    startActivity(picker)
                }
                "set_alarm" -> {
                    val parts = action.value.split("|", limit = 2)
                    if (parts.size != 2) return "The alarm time was not valid."
                    val time = parts[0].split(":")
                    if (time.size != 2) return "The alarm time was not valid."
                    val hour = time[0].toIntOrNull() ?: return "The alarm hour was not valid."
                    val minute = time[1].toIntOrNull() ?: return "The alarm minute was not valid."
                    if (hour !in 0..23 || minute !in 0..59) return "The alarm time was not valid."
                    val alarmIntent = Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, hour)
                        .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                        .putExtra(AlarmClock.EXTRA_MESSAGE, parts[1].take(80))
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    if (alarmIntent.resolveActivity(packageManager) == null) return "No compatible clock app is installed."
                    startActivity(alarmIntent)
                }
                else -> return "That action is not supported."
            }
            "Action completed."
        } catch (_: Exception) {
            "Android couldn't complete that action."
        }
    }

    private suspend fun fetchAndOpenLatestYouTubeVideo(creator: String): String {
        val normalizedCreator = creator.trim().removePrefix("@").lowercase(Locale.ROOT)
        if (normalizedCreator.isBlank()) return "Tell me the YouTube creator or channel name."
        // Known channel IDs avoid fragile search-page scraping for commonly requested creators.
        val knownChannelId = when (normalizedCreator.replace(Regex("""\s+"""), "")) {
            "wemmbu", "wemmbumc" -> "UCkzzNLnuM-VsATWC53ehwOQ"
            else -> null
        }
        val resolved = withContext(Dispatchers.IO) {
            var channelId: String? = knownChannelId
            var videoId: String? = null
            var channelTitle: String? = null
            try {
                if (channelId.isNullOrBlank()) {
                    val searchConnection = URL("https://www.youtube.com/results?search_query=" + Uri.encode("$creator official channel")).openConnection() as HttpURLConnection
                    val html = try {
                        searchConnection.connectTimeout = 10000
                        searchConnection.readTimeout = 10000
                        searchConnection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                        searchConnection.inputStream.bufferedReader().use { it.readText().take(2_000_000) }
                    } finally { searchConnection.disconnect() }
                    channelId = Regex("""(?:"channelId"|"browseId")\s*:\s*"(UC[A-Za-z0-9_-]{20,})"""").find(html)?.groupValues?.get(1)
                }
                if (!channelId.isNullOrBlank()) {
                    val feedConnection = URL("https://www.youtube.com/feeds/videos.xml?channel_id=" + Uri.encode(channelId)).openConnection() as HttpURLConnection
                    val xml = try {
                        feedConnection.connectTimeout = 10000
                        feedConnection.readTimeout = 10000
                        feedConnection.setRequestProperty("User-Agent", "JARVIS Android")
                        feedConnection.inputStream.bufferedReader().use { it.readText().take(1_000_000) }
                    } finally { feedConnection.disconnect() }
                    videoId = Regex("""<yt:videoId>([^<]+)</yt:videoId>""").find(xml)?.groupValues?.get(1)
                    channelTitle = Regex("""<title>([^<]+)</title>""").find(xml)?.groupValues?.get(1)
                }
            } catch (_: Exception) { }
            Triple(channelId, videoId, channelTitle)
        }
        val channelId = resolved.first
        val videoId = resolved.second
        val channelTitle = resolved.third ?: creator
        val destination = if (!videoId.isNullOrBlank()) {
            "https://www.youtube.com/watch?v=" + Uri.encode(videoId)
        } else if (!channelId.isNullOrBlank()) {
            "https://www.youtube.com/channel/$channelId/videos"
        } else {
            "https://www.youtube.com/results?search_query=" + Uri.encode("$creator latest video")
        }
        val appIntent = Intent(Intent.ACTION_VIEW, Uri.parse(destination)).setPackage("com.google.android.youtube")
        if (appIntent.resolveActivity(packageManager) != null) {
            startActivity(appIntent)
        } else {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(destination)))
        }
        return when {
            !videoId.isNullOrBlank() -> "Opened the newest public upload I found for $channelTitle."
            !channelId.isNullOrBlank() -> "I opened $channelTitle's Videos page because I couldn't read its latest-upload feed."
            else -> "I couldn't confirm the exact channel, so I opened YouTube results for $creator latest video."
        }
    }

    private fun runPendingAction() {
        val action = pendingAction ?: return
        pendingAction = null
        val result = executeAction(action)
        updateLastAssistantResponse(result)
        pendingReply?.invoke(result)
        pendingReply = null
    }

    private fun requestAssistantRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val manager = getSystemService(RoleManager::class.java)
            when {
                manager.isRoleHeld(RoleManager.ROLE_ASSISTANT) ->
                    Toast.makeText(this, "JARVIS is already your default assistant.", Toast.LENGTH_LONG).show()
                manager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) ->
                    startActivity(manager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
                else -> {
                    Toast.makeText(this, "Android did not offer the assistant role. Opening voice input settings.", Toast.LENGTH_LONG).show()
                    runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
                        .onFailure { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
                }
            }
        } else {
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
    }

    private fun languageTagFor(value: String): String {
        val normalized = value.trim().lowercase(Locale.ROOT)
        val names = mapOf(
            "english" to "en-US", "farsi" to "fa-IR", "persian" to "fa-IR",
            "iranian farsi" to "fa-IR", "dari" to "fa-AF", "afghan dari" to "fa-AF",
            "afghan persian" to "fa-AF", "spanish" to "es-ES", "arabic" to "ar-SA",
            "urdu" to "ur-PK", "hindi" to "hi-IN", "pashto" to "ps-AF",
            "french" to "fr-FR", "german" to "de-DE", "russian" to "ru-RU",
            "chinese" to "zh-CN", "mandarin" to "zh-CN", "japanese" to "ja-JP",
            "turkish" to "tr-TR", "italian" to "it-IT", "portuguese" to "pt-PT",
            "dutch" to "nl-NL", "polish" to "pl-PL", "swedish" to "sv-SE",
            "ukrainian" to "uk-UA", "indonesian" to "id-ID", "korean" to "ko-KR",
            "vietnamese" to "vi-VN", "thai" to "th-TH", "bengali" to "bn-BD",
            "tamil" to "ta-IN", "telugu" to "te-IN", "marathi" to "mr-IN",
            "gujarati" to "gu-IN", "nepali" to "ne-NP", "greek" to "el-GR",
            "hebrew" to "he-IL", "finnish" to "fi-FI", "danish" to "da-DK",
            "norwegian" to "no-NO", "czech" to "cs-CZ", "romanian" to "ro-RO",
            "hungarian" to "hu-HU", "malay" to "ms-MY", "swahili" to "sw-KE",
            "catalan" to "ca-ES", "afrikaans" to "af-ZA", "amharic" to "am-ET",
            "assamese" to "as-IN", "azerbaijani" to "az-AZ", "bashkir" to "ba",
            "belarusian" to "be-BY", "bulgarian" to "bg-BG", "tibetan" to "bo-CN",
            "breton" to "br", "bosnian" to "bs-BA", "welsh" to "cy-GB",
            "estonian" to "et-EE", "basque" to "eu-ES", "faroese" to "fo-FO",
            "galician" to "gl-ES", "hausa" to "ha-NG", "hawaiian" to "haw",
            "croatian" to "hr-HR", "haitian creole" to "ht-HT", "armenian" to "hy-AM",
            "icelandic" to "is-IS", "javanese" to "jw-ID", "georgian" to "ka-GE",
            "kazakh" to "kk-KZ", "khmer" to "km-KH", "kannada" to "kn-IN",
            "latin" to "la", "luxembourgish" to "lb-LU", "lingala" to "ln",
            "lao" to "lo-LA", "lithuanian" to "lt-LT", "latvian" to "lv-LV",
            "malagasy" to "mg-MG", "maori" to "mi-NZ", "macedonian" to "mk-MK",
            "malayalam" to "ml-IN", "mongolian" to "mn-MN", "maltese" to "mt-MT",
            "burmese" to "my-MM", "norwegian nynorsk" to "nn-NO", "occitan" to "oc",
            "punjabi" to "pa-IN", "sanskrit" to "sa-IN", "sindhi" to "sd",
            "sinhala" to "si-LK", "slovak" to "sk-SK", "slovenian" to "sl-SI",
            "shona" to "sn-ZW", "somali" to "so-SO", "albanian" to "sq-AL",
            "serbian" to "sr-RS", "sundanese" to "su-ID", "tajik" to "tg-TJ",
            "turkmen" to "tk-TM", "tagalog" to "tl-PH", "tatar" to "tt-RU",
            "uzbek" to "uz-UZ", "yiddish" to "yi", "yoruba" to "yo-NG"
        )
        return names[normalized] ?: value.trim()
    }
    private fun speak(text: String, afterSpeech: (() -> Unit)? = null) {
        speakWithCallback(text) {
            if (afterSpeech != null) afterSpeech() else resumeWakeListenerIfNeeded()
        }
    }

    private fun speakWithCallback(text: String, onComplete: () -> Unit) {
        val generation = ++speechGeneration
        activeSpeechJob?.cancel()
        activeSpeechJob = null
        cloudSpeechPlayer.stop()

        // Use Android's installed English voice directly. The previous cloud voice
        // had no documented voice-selection option and was overriding the UK TTS
        // preference, so users heard an unpredictable accent instead.
        val guardedCompletion = { if (generation == speechGeneration) onComplete() }
        val utteranceId = "jarvis-local-voice-" + (++speechUtteranceSequence)
        if (!ttsReady && !ttsFailed) {
            pendingSpeech = text
            pendingSpeechUtteranceId = utteranceId
            pendingSpeechCallbacks[utteranceId] = guardedCompletion
        } else if (ttsReady) {
            pendingSpeechCallbacks[utteranceId] = guardedCompletion
            if (speakNow(text, utteranceId) != TextToSpeech.SUCCESS) {
                pendingSpeechCallbacks.remove(utteranceId)
                guardedCompletion()
            }
        } else {
            guardedCompletion()
        }
    }

    private fun stopCurrentSpeech() {
        speechGeneration++
        activeSpeechJob?.cancel()
        activeSpeechJob = null
        pendingSpeech = null
        pendingSpeechCallbacks.clear()
        cloudSpeechPlayer.stop()
        runCatching { tts?.stop() }
    }

    private fun speakRequestedPhrase(text: String): String {
        speakWithCallback(text) { }
        return "Speaking: $text"
    }

    private fun applyStandardEnglishVoiceIfAvailable() {
        val engine = tts ?: return
        val britishVoice = engine.voices
            ?.filter { it.locale.language == "en" && it.locale.country == "GB" && !it.isNetworkConnectionRequired }
            ?.maxByOrNull { it.quality }
            ?: engine.voices
                ?.filter { it.locale.language == "en" && it.locale.country == "GB" }
                ?.maxByOrNull { it.quality }
        if (britishVoice != null) {
            engine.voice = britishVoice
        } else {
            // Keep the requested UK locale even when this engine exposes only its default voice.
            engine.language = Locale.UK
        }
    }

    private fun speakNow(text: String, utteranceId: String = "jarvis-reply"): Int {
        val engine = tts ?: return TextToSpeech.ERROR
        val voicePrefs = getSharedPreferences("jarvis_settings", MODE_PRIVATE)
        engine.setSpeechRate(voicePrefs.getFloat("speech_rate", 0.92f))
        engine.setPitch(voicePrefs.getFloat("speech_pitch", 1.0f))
        val locale = if (containsPersianCharacters(text)) Locale.forLanguageTag("fa-IR") else Locale.UK
        if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) engine.language = locale
        if (locale.language == "en") applyStandardEnglishVoiceIfAvailable()
        val volume = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
        return engine.speak(text.take(3000), TextToSpeech.QUEUE_FLUSH, volume, utteranceId)
    }
    override fun onDestroy() {
        scope.cancel()
        cloudSpeechPlayer.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ASSISTANT_OVERLAY = "jarvis_assistant_overlay"
        const val EXTRA_START_MIC = "jarvis_start_microphone_on_open"
        const val EXTRA_START_VISUAL_MODE = "jarvis_start_visual_mode"
    }
}

@Composable
private fun ReactorCore(modifier: Modifier = Modifier) {
    JarvisParticleGlobe(
        modifier = modifier,
        state = JarvisGlobeState.IDLE,
        compact = true
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JarvisScreen(
    notifications: List<String>,
    visualModeStart: Boolean,
    onVisualModeConsumed: () -> Unit,
    pendingAction: JarvisAction?,
    onSend: (String, Uri?, Boolean, (String) -> Unit) -> Unit,
    onConversationLoaded: (List<Pair<String, String>>) -> Unit,
    onFileSelected: (Uri, (String) -> Unit) -> Unit,
    onImportChatGPT: (Uri, (String) -> Unit) -> Unit,
    onSpeak: (String) -> Unit,
    onSpeakAndThen: (String, () -> Unit) -> Unit,
    onStopSpeaking: () -> Unit,
    onCancelListening: () -> Unit,
    onMic: ((String) -> Unit) -> Unit,
    onSessionMic: ((String) -> Unit) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onNotifications: () -> Unit,
    onCalendarAccess: () -> Unit,
    onRequestNotifications: () -> Unit,
    onAssistantRole: () -> Unit,
    onAccessibility: () -> Unit,
    wakeCommand: String?,
    onWakeCommandConsumed: () -> Unit,
    voiceSessionStart: Boolean,
    onVoiceSessionConsumed: () -> Unit,
    onVoiceSessionEnd: () -> Unit,
    wakeAudioPath: String?,
    onWakeAudioConsumed: () -> Unit,
    onTranscribeWakeAudio: (String, (String) -> Unit) -> Unit,
    initialImageUri: Uri?,
    onInitialImageConsumed: () -> Unit,
    onWakeStart: () -> Unit,
    onWakeStop: () -> Unit,
    startMic: Boolean,
    onStartMicConsumed: () -> Unit,
    assistantOverlay: Boolean = false
) {
    var input by remember { mutableStateOf("") }
    var selectedImage by remember { mutableStateOf<Uri?>(null) }
    val appContext = LocalContext.current
    val loadedChatSessions = remember { JarvisChatHistoryStore.load(appContext) }
    val savedChats = remember {
        mutableStateListOf<JarvisSavedChat>().apply { addAll(loadedChatSessions) }
    }
    val initialChat = remember { loadedChatSessions.firstOrNull() }
    var activeChatId by remember { mutableStateOf(initialChat?.id ?: UUID.randomUUID().toString()) }
    val messages = remember {
        mutableStateListOf<ChatMessage>().apply {
            addAll(initialChat?.messages ?: listOf(ChatMessage("JARVIS is online. Ask me anything.", false)))
        }
    }
    val historyFingerprint = messages.joinToString("\\u001F") {
        (if (it.fromUser) "U:" else "J:") + it.text
    }
    LaunchedEffect(activeChatId, historyFingerprint) {
        val updatedSessions = JarvisChatHistoryStore.save(appContext, activeChatId, messages.toList())
        savedChats.clear()
        savedChats.addAll(updatedSessions)
    }
    LaunchedEffect(Unit) {
        onConversationLoaded(conversationPairsFromChat(messages.toList()))
    }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    var drawerOpen by remember { mutableStateOf(false) }
    fun startNewChat() {
        activeChatId = UUID.randomUUID().toString()
        messages.clear()
        messages.add(ChatMessage("JARVIS is online. Ask me anything.", false))
        input = ""
        selectedImage = null
        onConversationLoaded(emptyList())
    }

    fun openSavedChat(chat: JarvisSavedChat) {
        activeChatId = chat.id
        messages.clear()
        messages.addAll(chat.messages)
        input = ""
        selectedImage = null
        onConversationLoaded(conversationPairsFromChat(chat.messages))
        drawerScope.launch { drawerState.close() }
    }

    val messageListState = rememberLazyListState()
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) messageListState.animateScrollToItem(messages.lastIndex)
    }
    val imagePicker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { selectedImage = it }
    var chatGptArchiveStatus by remember { mutableStateOf(ChatGPTArchiveStore.status(appContext)) }
    var showClearChatGPTArchive by remember { mutableStateOf(false) }
    val chatGptHistoryPicker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            chatGptArchiveStatus = "Importing ChatGPT history…"
            onImportChatGPT(uri) { result -> chatGptArchiveStatus = result }
        }
    }
    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            messages.add(ChatMessage("Summarize selected file", true))
            val responseIndex = messages.size
            messages.add(ChatMessage("Reading file…", false))
            onFileSelected(uri) { messages[responseIndex] = assistantMessage(it) }
        }
    }
    LaunchedEffect(initialImageUri) {
        if (initialImageUri != null) selectedImage = initialImageUri
        if (initialImageUri != null) onInitialImageConsumed()
    }
    var listening by remember { mutableStateOf(false) }
    var speaking by remember { mutableStateOf(false) }
    var thinking by remember { mutableStateOf(false) }
    var voiceOnlyMode by remember { mutableStateOf(assistantOverlay) }
    var displayedOverlayImage by remember { mutableStateOf<Bitmap?>(null) }
    val latestGeneratedImage = messages.lastOrNull { it.generatedImage != null }?.generatedImage
    LaunchedEffect(latestGeneratedImage) {
        if (latestGeneratedImage != null) {
            displayedOverlayImage = latestGeneratedImage
            delay(7_000L)
            if (displayedOverlayImage === latestGeneratedImage) displayedOverlayImage = null
        }
    }
    LaunchedEffect(JarvisVoiceOverlayState.dismissRevision) {
        if (JarvisVoiceOverlayState.dismissRevision > 0) displayedOverlayImage = null
    }
    var visualMode by remember { mutableStateOf(false) }
    var voiceSessionActive by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showWakeInfo by remember { mutableStateOf(false) }
    val agePrefs = remember { appContext.getSharedPreferences("jarvis_settings", android.content.Context.MODE_PRIVATE) }
    var wakeStatus by remember {
        mutableStateOf(agePrefs.getString("wake_status", "Listener has not started") ?: "Listener has not started")
    }
    var ageGroup by remember { mutableStateOf(agePrefs.getString("age_group", "under18") ?: "under18") }
    var ageMenuExpanded by remember { mutableStateOf(false) }
    var settingsSection by remember { mutableStateOf("General") }
    LaunchedEffect(showSettings, settingsSection) {
        if (showSettings && settingsSection == "Android") {
            while (true) {
                wakeStatus = agePrefs.getString("wake_status", "Listener has not started")
                    ?: "Listener has not started"
                delay(750L)
            }
        }
    }
    var accentColorName by remember { mutableStateOf(agePrefs.getString("accent_color", "Cyan") ?: "Cyan") }
    var backgroundThemeName by remember { mutableStateOf(agePrefs.getString("background_theme", "Midnight") ?: "Midnight") }
    val accentColor = when (accentColorName) {
        "Emerald" -> Color(0xFF83E8BB)
        "Violet" -> Color(0xFFB69CFF)
        "Amber" -> Color(0xFFFFC36B)
        else -> Color(0xFF54D6FF)
    }
    val screenBackground = when (backgroundThemeName) {
        "Ocean" -> Color(0xFF071624)
        "Forest" -> Color(0xFF061710)
        else -> Color(0xFF080D14)
    }
    var speechRate by remember { mutableFloatStateOf(agePrefs.getFloat("speech_rate", 1.1f)) }
    var speechPitch by remember { mutableFloatStateOf(agePrefs.getFloat("speech_pitch", 0.95f)) }
    var haUrl by remember { mutableStateOf(agePrefs.getString("ha_url_draft", "") ?: "") }
    var haToken by remember { mutableStateOf("") }
    var pcUrl by remember { mutableStateOf(agePrefs.getString("pc_url_draft", "") ?: "") }
    var pcToken by remember { mutableStateOf("") }
    var emergencyNumber by remember { mutableStateOf(JarvisConnections(appContext).emergencyNumber() ?: "") }

    lateinit var startSessionListening: () -> Unit
    lateinit var startVoiceSession: (String?) -> Unit

    fun stopVoiceSession() {
        if (!voiceSessionActive) return
        voiceSessionActive = false
        JarvisVoiceSessionState.active = false
        listening = false
        onCancelListening()
        thinking = false
        speaking = true
        onSpeakAndThen("Understood, Sir. I'll be standing by.") {
            speaking = false
            onVoiceSessionEnd()
        }
    }

    fun submitVoicePhrase(phrase: String, continueSession: Boolean = false) {
        if (phrase.isBlank()) return
        listening = false
        thinking = true
        messages.add(ChatMessage(phrase, true))
        val responseIndex = messages.size
        messages.add(ChatMessage("Thinking…", false))
        val image = selectedImage
        selectedImage = null
        onSend(phrase, image, true) { reply ->
            if (reply == VOICE_SESSION_ENDED_PREFIX) {
                messages[responseIndex] = ChatMessage("Returning to wake-word standby.", false)
                stopVoiceSession()
                return@onSend
            }
            if (reply == VOICE_SESSION_STARTED_PREFIX) {
                messages[responseIndex] = ChatMessage("I'm listening.", false)
                thinking = false
                speaking = false
                if (voiceSessionActive) startSessionListening()
                else startVoiceSession(null)
                return@onSend
            }
            val assistant = assistantMessage(reply)
            messages[responseIndex] = assistant
            if (isJarvisProgressUpdate(assistant.text)) {
                thinking = true
            } else {
                thinking = false
                if (continueSession && voiceSessionActive) {
                    speaking = true
                    onSpeakAndThen(conciseVoiceReply(assistant.text)) {
                        speaking = false
                        if (voiceSessionActive) startSessionListening()
                    }
                } else {
                    onSpeak(conciseVoiceReply(assistant.text))
                }
            }
        }
    }

    fun startVoiceInput() {
        listening = true
        onMic { phrase ->
            listening = false
            if (phrase.isBlank()) {
                messages.add(ChatMessage("I didn't catch that. Tap the core and try again.", false))
                onSpeak("I didn't catch that. Please try again.")
            } else {
                submitVoicePhrase(phrase)
            }
        }
    }

    startSessionListening = {
        if (voiceSessionActive) {
            speaking = false
            thinking = false
            listening = true
            onSessionMic { phrase ->
                listening = false
                if (voiceSessionActive) {
                    when {
                        phrase.isBlank() -> {
                            messages.add(ChatMessage("I didn't catch that. Please try again.", false))
                            speaking = true
                            onSpeakAndThen("I didn't catch that. Please try again.") {
                                speaking = false
                                if (voiceSessionActive) startSessionListening()
                            }
                        }
                        else -> submitVoicePhrase(phrase, continueSession = true)
                    }
                }
            }
        }
    }

    startVoiceSession = session@{ initialCommand ->
        if (voiceSessionActive) return@session
        voiceOnlyMode = true
        voiceSessionActive = true
        JarvisVoiceSessionState.active = true
        listening = false
        thinking = false
        if (!initialCommand.isNullOrBlank()) {
            submitVoicePhrase(initialCommand, continueSession = true)
        } else {
            speaking = true
            onSpeakAndThen("I'm here, Sir. How can I help?") {
                speaking = false
                if (voiceSessionActive) startSessionListening()
            }
        }
    }

    fun interruptAndListen() {
        if (!voiceSessionActive) return
        onStopSpeaking()
        speaking = false
        thinking = false
        startSessionListening()
    }

    LaunchedEffect(visualModeStart) {
        if (visualModeStart) {
            visualMode = true
            onVisualModeConsumed()
        }
    }

    LaunchedEffect(startMic) {
        if (startMic) {
            startVoiceInput()
            onStartMicConsumed()
        }
    }

    LaunchedEffect(voiceSessionStart) {
        if (voiceSessionStart) {
            startVoiceSession(null)
            onVoiceSessionConsumed()
        }
    }

    LaunchedEffect(wakeAudioPath) {
        val audioPath = wakeAudioPath
        if (!audioPath.isNullOrBlank()) {
            onWakeAudioConsumed()
            onTranscribeWakeAudio(audioPath) { command ->
                if (command.isNotBlank()) {
                    startVoiceSession(command)
                } else if (assistantOverlay) {
                    startVoiceSession(null)
                } else {
                    messages.add(ChatMessage("I heard the wake word, but missed the command. Listening again.", false))
                    startVoiceInput()
                }
            }
        }
    }

    LaunchedEffect(wakeCommand) {
        if (wakeCommand != null) {
            val command = wakeCommand.trim()
            if (assistantOverlay) {
                startVoiceSession(command.takeIf { it.isNotBlank() })
            } else if (command.isBlank()) {
                startVoiceSession(null)
            } else {
                messages.add(ChatMessage(command, true))
                val responseIndex = messages.size
                messages.add(ChatMessage("Thinking…", false))
                onSend(command, null, true) { reply ->
                    if (reply == VOICE_SESSION_STARTED_PREFIX) {
                        messages[responseIndex] = ChatMessage("Voice chat is listening.", false)
                    } else {
                        val assistant = assistantMessage(reply)
                        messages[responseIndex] = assistant
                        if (!isJarvisProgressUpdate(assistant.text)) onSpeak(assistant.text)
                    }
                }
            }
            onWakeCommandConsumed()
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = accentColor, background = screenBackground, surface = Color(0xFF111B27))) {
        if (assistantOverlay) {
            JarvisAssistantOverlay(
                image = displayedOverlayImage,
                speaking = speaking,
                listening = listening,
                thinking = thinking,
                sessionActive = voiceSessionActive,
                onInterrupt = { interruptAndListen() },
                onListen = { startSessionListening() },
                onEnd = { stopVoiceSession() }
            )
        } else {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = !voiceOnlyMode,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = Color(0xFF09131D),
                    drawerContentColor = Color(0xFFE8F4F8)
                ) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 14.dp)) {
                        Text("J.A.R.V.I.S", color = Color(0xFF83E8BB),
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp, modifier = Modifier.padding(start = 8.dp, top = 8.dp))
                        Text("YOUR ASSISTANT", color = Color(0xFF7895A7),
                            style = MaterialTheme.typography.labelSmall, letterSpacing = 1.5.sp,
                            modifier = Modifier.padding(start = 8.dp, bottom = 16.dp))
                        NavigationDrawerItem(
                            label = { Text("＋  New chat", fontWeight = FontWeight.SemiBold) },
                            selected = false,
                            onClick = {
                                startNewChat()
                                drawerScope.launch { drawerState.close() }
                            },
                            colors = NavigationDrawerItemDefaults.colors(
                                unselectedContainerColor = Color(0xFF10271F),
                                unselectedTextColor = Color(0xFF9BEBC0)
                            )
                        )
                        HorizontalDivider(color = Color(0xFF203746), modifier = Modifier.padding(vertical = 12.dp))
                        Text("HISTORY", color = Color(0xFF7895A7),
                            style = MaterialTheme.typography.labelSmall, letterSpacing = 1.4.sp,
                            modifier = Modifier.padding(start = 12.dp, bottom = 8.dp))
                        if (savedChats.isEmpty()) {
                            Text("Your chats will appear here.",
                                color = Color(0xFF8AA0AE), style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                        } else {
                            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                                items(savedChats, key = { it.id }) { chat ->
                                    NavigationDrawerItem(
                                        label = {
                                            Text(chat.title, maxLines = 2,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        },
                                        selected = chat.id == activeChatId,
                                        onClick = { openSavedChat(chat) },
                                        colors = NavigationDrawerItemDefaults.colors(
                                            selectedContainerColor = Color(0xFF17372D),
                                            selectedTextColor = Color(0xFF9DEBC0),
                                            unselectedTextColor = Color(0xFFD6E2E8)
                                        )
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = Color(0xFF203746), modifier = Modifier.padding(vertical = 10.dp))
                        NavigationDrawerItem(
                            label = { Text("Settings") },
                            selected = false,
                            onClick = {
                                showSettings = true
                                drawerScope.launch { drawerState.close() }
                            },
                            colors = NavigationDrawerItemDefaults.colors(
                                unselectedTextColor = Color(0xFFD6E2E8)
                            )
                        )
                    }
                }
            }
        ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        if (!voiceOnlyMode) {
                            IconButton(onClick = { drawerScope.launch { drawerState.open() } }) {
                                Icon(Icons.Default.Menu, contentDescription = "Open history and settings",
                                    tint = accentColor)
                            }
                        }
                    },
                    title = {
                        Column {
                            Text("J.A.R.V.I.S", color = accentColor, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                            Text("PERSONAL AI SYSTEM", color = Color(0xFF6F8FA5), style = MaterialTheme.typography.labelSmall, letterSpacing = 1.5.sp)
                        }
                    },
                    actions = {
                        if (!voiceOnlyMode) {
                            TextButton(onClick = { visualMode = !visualMode }) {
                                Text(if (visualMode) "Chat" else "Visual")
                            }
                            TextButton(onClick = {
                                if (voiceSessionActive) voiceOnlyMode = true else startVoiceSession(null)
                            }) { Text("Voice Chat") }
                        } else {
                            TextButton(onClick = { voiceOnlyMode = false; visualMode = false }) { Text("Chat") }
                        }
                        if (voiceSessionActive) {
                            TextButton(onClick = { stopVoiceSession() }) { Text("End session") }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBackground)
                )
            },
            containerColor = screenBackground
        ) { padding ->
            if (voiceOnlyMode) {
                JarvisVoiceChatPanel(
                    messages = messages,
                    modifier = Modifier.padding(padding),
                    speaking = speaking,
                    listening = listening,
                    thinking = thinking,
                    sessionActive = voiceSessionActive,
                    onInterrupt = { interruptAndListen() },
                    onListen = { startSessionListening() },
                    onEnd = { stopVoiceSession() },
                    onBackToChat = { voiceOnlyMode = false; visualMode = false }
                )
            } else if (visualMode) {
                JarvisVisualModePanel(
                    modifier = Modifier.padding(padding),
                    messages = messages,
                    input = input,
                    onInputChange = { input = it },
                    selectedImage = selectedImage,
                    onRemoveImage = { selectedImage = null },
                    onImagePick = { imagePicker.launch("image/*") },
                    onFilePick = { filePicker.launch(arrayOf("text/*", "application/pdf", "application/json", "application/xml", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")) },
                    onLiveVision = { appContext.startActivity(Intent(appContext, LiveVisionActivity::class.java)) },
                    onSend = { phrase, image ->
                        messages.add(ChatMessage(phrase, true))
                        val responseIndex = messages.size
                        messages.add(ChatMessage("Thinking…", false))
                        selectedImage = null
                        onSend(phrase, image, false) { reply -> messages[responseIndex] = assistantMessage(reply) }
                    },
                    pendingAction = pendingAction,
                    onConfirm = onConfirm,
                    onCancel = onCancel
                )
            } else {
            Column(Modifier.fillMaxSize().background(
                androidx.compose.ui.graphics.Brush.verticalGradient(listOf(screenBackground.copy(alpha = 0.96f), screenBackground, screenBackground.copy(alpha = 0.98f)))
            ).padding(padding).padding(12.dp)) {
                Surface(
                    color = Color(0xFF0B1A27),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, Color(0xFF1B536C).copy(alpha = 0.72f)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            color = Color(0xFF102C3D),
                            shape = RoundedCornerShape(15.dp),
                            modifier = Modifier.size(52.dp).clickable { startVoiceInput() }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                ReactorCore(modifier = Modifier.size(49.dp).clickable { startVoiceInput() })
                            }
                        }
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text("J.A.R.V.I.S", color = Color(0xFFE8F8FF), fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                            Text("PERSONAL AI ASSISTANT", color = Color(0xFF7F9FB3), style = MaterialTheme.typography.labelSmall, letterSpacing = 1.15.sp)
                            Text(
                                if (voiceSessionActive) "VOICE SESSION ACTIVE" else "READY FOR YOUR REQUEST",
                                color = if (voiceSessionActive) Color(0xFF8DEFC2) else Color(0xFF58DFFF),
                                style = MaterialTheme.typography.labelSmall,
                                letterSpacing = 0.65.sp,
                                modifier = Modifier.padding(top = 5.dp)
                            )
                        }
                        Surface(
                            color = Color(0xFF103629),
                            shape = RoundedCornerShape(50.dp),
                            border = BorderStroke(1.dp, Color(0xFF397B65))
                        ) {
                            Text("READY", color = Color(0xFF9CEBCB), style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                        }
                    }
                }

                LazyColumn(
                    state = messageListState,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(messages) { message ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start
                        ) {
                            Surface(
                                color = if (message.fromUser) Color(0xFF102C40) else Color(0xFF0D1B29),
                                shape = RoundedCornerShape(
                                    topStart = 16.dp, topEnd = 16.dp,
                                    bottomEnd = if (message.fromUser) 5.dp else 16.dp,
                                    bottomStart = if (message.fromUser) 16.dp else 5.dp
                                ),
                                border = BorderStroke(1.dp, if (message.fromUser) Color(0xFF26799A).copy(alpha = 0.75f) else Color(0xFF1A526B).copy(alpha = 0.75f)),
                                tonalElevation = 3.dp,
                                modifier = Modifier.widthIn(max = 310.dp)
                            ) {
                                Column(Modifier.padding(horizontal = 15.dp, vertical = 11.dp)) {
                                    Text(if (message.fromUser) "YOU" else "J.A.R.V.I.S", color = if (message.fromUser) Color(0xFF75B8D3) else Color(0xFF5DDFFF), style = MaterialTheme.typography.labelSmall, letterSpacing = 1.5.sp)
                                    Text(message.text, Modifier.padding(top = 5.dp), color = Color(0xFFEAF4FF))
                                    message.generatedImage?.let { bitmap ->
                                        Image(
                                            bitmap = bitmap.asImageBitmap(),
                                            contentDescription = "Image generated by JARVIS",
                                            modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).padding(top = 8.dp),
                                            contentScale = ContentScale.Fit
                                        )
                                    }
                                    message.visualPayload?.let { JarvisVisualResultsPanel(it) }
                                }
                            }
                            if (!message.fromUser && message.text != "Thinking…") {
                                IconButton(onClick = { onSpeak(message.text) }) {
                                    Icon(Icons.Default.VolumeUp, contentDescription = "Read reply aloud", tint = Color(0xFF63D9FF))
                                }
                            }
                        }
                    }
                }

                pendingAction?.let { action ->
                    Surface(color = Color(0xFF202B39), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Action requires approval", color = Color(0xFF54D6FF))
                            Text("${action.type}: ${action.value}", color = Color.White, modifier = Modifier.padding(vertical = 6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = onConfirm) { Text("Confirm") }
                                OutlinedButton(onClick = onCancel) { Text("Cancel") }
                            }
                        }
                    }
                }

                selectedImage?.let {
                    Text("Image attached. It will be sent with your next message.", color = Color(0xFF8DEFC2), modifier = Modifier.padding(bottom = 6.dp))
                }
                Column(
                    Modifier.fillMaxWidth()
                        .background(Color(0xFF0A1520), RoundedCornerShape(20.dp))
                        .border(1.dp, Color(0xFF1B394C), RoundedCornerShape(20.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AssistChip(
                            onClick = { appContext.startActivity(Intent(appContext, LiveVisionActivity::class.java)) },
                            label = { Text("Live Vision") },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = Color(0xFF112A3A),
                                labelColor = Color(0xFF9DEBFF)
                            )
                        )
                        AssistChip(
                            onClick = { input = "Generate an image of " },
                            label = { Text("Generate image") },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = Color(0xFF112A3A),
                                labelColor = accentColor
                            )
                        )
                        AssistChip(
                            onClick = { input = "show me your features" },
                            label = { Text("Skill library") },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = Color(0xFF112A3A),
                                labelColor = Color(0xFF9DEBFF)
                            )
                        )
                        AssistChip(
                            onClick = { imagePicker.launch("image/*") },
                            label = { Text("Add image") },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = Color(0xFF112A3A),
                                labelColor = Color(0xFF9DEBFF)
                            )
                        )
                        AssistChip(
                            onClick = { filePicker.launch(arrayOf("text/*", "application/pdf", "application/json", "application/xml", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")) },
                            label = { Text("Add file") },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = Color(0xFF112A3A),
                                labelColor = Color(0xFF9DEBFF)
                            )
                        )
                        if (selectedImage != null) {
                            AssistChip(
                                onClick = { selectedImage = null },
                                label = { Text("Remove image") },
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = Color(0xFF3A2026),
                                    labelColor = Color(0xFFFFB7B7)
                                )
                            )
                        }
                    }
                    if (listening) {
                        Text("LISTENING • SPEAK NOW", color = Color(0xFF8DEFC2),
                            style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 5.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Message JARVIS…") },
                            maxLines = 4,
                            shape = RoundedCornerShape(16.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color(0xFF49BDE0),
                                unfocusedBorderColor = Color(0xFF29465A),
                                focusedContainerColor = Color(0xFF0D1D2B),
                                unfocusedContainerColor = Color(0xFF0D1D2B)
                            )
                        )
                        IconButton(
                            onClick = { startVoiceInput() },
                            modifier = Modifier.size(46.dp).background(Color(0xFF123448), RoundedCornerShape(15.dp))
                        ) {
                            Icon(Icons.Default.Mic, contentDescription = "Speak", tint = Color(0xFF9DEBFF))
                        }
                        IconButton(
                            onClick = {
                                val phrase = input.trim().ifBlank { if (selectedImage != null) "Describe this image." else "" }
                                if (phrase.isNotEmpty()) {
                                    messages.add(ChatMessage(phrase, true))
                                    input = ""
                                    val responseIndex = messages.size
                                    messages.add(ChatMessage("Thinking…", false))
                                    val image = selectedImage
                                    selectedImage = null
                                    onSend(phrase, image, false) { messages[responseIndex] = assistantMessage(it) }
                                }
                            },
                            modifier = Modifier.size(46.dp).background(Color(0xFF087A9B), RoundedCornerShape(15.dp))
                        ) {
                            Icon(Icons.Default.Send, contentDescription = "Send", tint = Color.White)
                        }
                    }
                }
            }
            }
        }

        }
        if (showSettings) {
            androidx.compose.ui.window.Dialog(onDismissRequest = { showSettings = false }) {
                Surface(
                    modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f),
                    color = Color(0xFF0B1520),
                    shape = RoundedCornerShape(26.dp),
                    border = BorderStroke(1.dp, Color(0xFF24516A))
                ) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 17.dp, vertical = 14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("J.A.R.V.I.S", color = Color(0xFF9DEBFF),
                                    style = MaterialTheme.typography.labelMedium, letterSpacing = 2.sp)
                                Text("Settings", color = Color.White,
                                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                Text("Personalize your assistant", color = Color(0xFF91A9B9),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { showSettings = false }) {
                                Icon(Icons.Default.Close, contentDescription = "Close settings", tint = Color(0xFFB8D0DD))
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = Color(0xFF244155))
                        Spacer(Modifier.height(12.dp))
                        Row(
                             Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                             horizontalArrangement = Arrangement.spacedBy(5.dp)
                         ) {
                             listOf("General", "Appearance", "Voice", "Connections", "Automation", "Android", "Privacy").forEach { section ->
                                 TextButton(onClick = { settingsSection = section }) {
                                     Text(section, color = if (settingsSection == section) accentColor else Color(0xFF8FA9B9),
                                         fontWeight = if (settingsSection == section) FontWeight.Bold else FontWeight.Normal)
                                 }
                             }
                         }
                         Column(
                            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(13.dp)
                        ) {
                        if (settingsSection == "General") {
                         Text("AGE SETTINGS", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        Text("Choose the age group JARVIS should use for age-appropriate replies. This is self-declared and is not age verification.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        Box {
                            OutlinedButton(onClick = { ageMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                                Text(if (ageGroup == "adult") "18 or older" else "Under 18")
                            }
                            DropdownMenu(expanded = ageMenuExpanded, onDismissRequest = { ageMenuExpanded = false }) {
                                DropdownMenuItem(text = { Text("Under 18") }, onClick = {
                                    ageGroup = "under18"
                                    agePrefs.edit().putString("age_group", ageGroup).apply()
                                    ageMenuExpanded = false
                                })
                                DropdownMenuItem(text = { Text("18 or older") }, onClick = {
                                    ageGroup = "adult"
                                    agePrefs.edit().putString("age_group", ageGroup).apply()
                                    ageMenuExpanded = false
                                })
                            }
                        }
                        Text("The adult setting supports mature, non-explicit discussions. It does not disable safety protections or verify anyone's age.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)

                        
                         }
                         if (settingsSection == "Appearance") {
                             Text("ACCENT COLOR", color = accentColor, style = MaterialTheme.typography.labelLarge)
                             Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                 listOf(
                                     "Cyan" to Color(0xFF54D6FF),
                                     "Emerald" to Color(0xFF83E8BB),
                                     "Violet" to Color(0xFFB69CFF),
                                     "Amber" to Color(0xFFFFC36B)
                                 ).forEach { (label, color) ->
                                     Surface(
                                         modifier = Modifier.weight(1f).clickable {
                                             accentColorName = label
                                             agePrefs.edit().putString("accent_color", label).apply()
                                         },
                                         color = if (accentColorName == label) color.copy(alpha = 0.18f) else Color(0xFF111B27),
                                         shape = RoundedCornerShape(11.dp),
                                         border = BorderStroke(if (accentColorName == label) 1.5.dp else 0.5.dp,
                                             if (accentColorName == label) color else Color(0xFF294052))
                                     ) {
                                         Column(Modifier.padding(vertical = 10.dp, horizontal = 5.dp),
                                             horizontalAlignment = Alignment.CenterHorizontally,
                                             verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                             Box(Modifier.size(15.dp).background(color, RoundedCornerShape(50.dp)))
                                             Text(label, color = Color.White, fontSize = 10.sp)
                                         }
                                     }
                                 }
                             }
                             Text("BACKGROUND", color = accentColor, style = MaterialTheme.typography.labelLarge)
                             Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                 listOf("Midnight", "Ocean", "Forest").forEach { label ->
                                     OutlinedButton(
                                         onClick = {
                                             backgroundThemeName = label
                                             agePrefs.edit().putString("background_theme", label).apply()
                                         },
                                         modifier = Modifier.weight(1f),
                                         border = BorderStroke(
                                             if (backgroundThemeName == label) 1.5.dp else 0.5.dp,
                                             if (backgroundThemeName == label) accentColor else Color(0xFF294052)
                                         )
                                     ) { Text(label, fontSize = 10.sp) }
                                 }
                             }
                             Text("Your accent and background choices are saved on this phone and apply to the main JARVIS screen. The interface stays in dark mode.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                         }
                         if (settingsSection == "Voice") {
                         Text("VOICE PERSONALITY", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        Text("Speech speed: " + String.format(Locale.ROOT, "%.1f", speechRate) + "x", color = Color.White)
                        Slider(value = speechRate, onValueChange = { speechRate = it; agePrefs.edit().putFloat("speech_rate", it).apply() }, valueRange = 0.7f..1.5f)
                        Text("Voice pitch: " + String.format(Locale.ROOT, "%.1f", speechPitch) + "x", color = Color.White)
                        Slider(value = speechPitch, onValueChange = { speechPitch = it; agePrefs.edit().putFloat("speech_pitch", it).apply() }, valueRange = 0.7f..1.4f)
                        Text("Speech speed controls JARVIS's online xKiro voice. Pitch applies to the Android backup voice.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)

                        
                         }
                         if (settingsSection == "Connections") {
                         Text("AI CONNECTIONS", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        Surface(color = Color(0xFF102638), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("xKiro", color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                                    Text("CHAT + VISION", color = Color(0xFF8DEFC2), style = MaterialTheme.typography.labelSmall)
                                }
                                Text("Qwen 3.8 Omni Flash + Qwen 3.8 Max (Free)", color = Color(0xFF54D6FF), style = MaterialTheme.typography.bodySmall)
                                Text("Omni Flash handles normal chat, voice replies and vision. Qwen Max is reserved for complex coding, research and deeper reasoning. Whisper handles speech input. xKiro Voice reads replies aloud, with Android text-to-speech as backup. No paid model fallback is enabled.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Surface(color = Color(0xFF18212D), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("ChatGPT", color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                                    Text("NOT CONNECTED", color = Color(0xFFFFC36B), style = MaterialTheme.typography.labelSmall)
                                }
                                Text("A ChatGPT app login or subscription cannot be linked directly to JARVIS. OpenAI API access is separate from a ChatGPT subscription.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        
                         }
                         if (settingsSection == "Connections") {
                         Text("APP CONNECTIONS", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        Surface(color = Color(0xFF102638), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("JARVIS DEVELOPER STUDIO", color = Color.White, fontWeight = FontWeight.Bold)
                                Text("Connect GitHub and Cloudflare, inspect repositories, generate source files with JARVIS AI, review them, and commit approved changes to a separate branch.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                OutlinedButton(
                                    onClick = { appContext.startActivity(Intent(appContext, JarvisDeveloperActivity::class.java)) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Open Developer Studio") }
                            }
                        }
                        Surface(color = Color(0xFF18212D), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("YouTube", color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                                Text("The JARVIS AI can choose app launch, YouTube search, web search, and supported screen-control tools when needed. Screen control requires Accessibility permission.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Surface(color = Color(0xFF18212D), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Gmail • Calendar • Spotify", color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                                Text("Account linking is not implemented yet. These services will show as unavailable until their official sign-in and permission flows are built.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        
                         }
                         if (settingsSection == "Automation") {
                         Text("AUTOMATION COMMANDS", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        Text("Create routine morning: open YouTube; search YouTube for news. Run routine morning. List routines. You can also say: open YouTube then search YouTube for music. Routines only allow safe app-opening and search steps.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        Text("Clipboard reading happens only when you explicitly ask. Daily briefing includes time, date, and notifications. Ask 'weather in [city]' for a live weather report. 'Search for [topic]' uses live Wikipedia search with linked source pages. File analysis supports PDF, text, Markdown, CSV, JSON, HTML, XML, and DOCX. Scanned PDFs without a text layer may not extract.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        
                         }
                         if (settingsSection == "Connections") {
                         Text("CONNECTED SERVICES", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        Text("Home Assistant URL", color = Color.White)
                        OutlinedTextField(value = haUrl, onValueChange = { haUrl = it; agePrefs.edit().putString("ha_url_draft", it).apply() }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("http://homeassistant.local:8123") })
                        OutlinedTextField(value = haToken, onValueChange = { haToken = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Long-lived access token") }, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                        OutlinedButton(onClick = {
                            runCatching { JarvisConnections(appContext).saveHomeAssistant(haUrl, haToken); haToken = ""; Toast.makeText(appContext, "Home Assistant connection saved", Toast.LENGTH_SHORT).show() }
                                .onFailure { Toast.makeText(appContext, "Check the URL and token", Toast.LENGTH_SHORT).show() }
                        }, modifier = Modifier.fillMaxWidth()) { Text("Save Home Assistant connection") }
                        Text("Try: turn on light.kitchen, turn off switch.office_plug. Use the exact entity ID from your Home Assistant dashboard.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        Text("PC companion address", color = Color.White)
                        OutlinedTextField(value = pcUrl, onValueChange = { pcUrl = it; agePrefs.edit().putString("pc_url_draft", it).apply() }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("http://192.168.1.20:8765") })
                        OutlinedTextField(value = pcToken, onValueChange = { pcToken = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Shared secret token") }, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                        OutlinedButton(onClick = {
                            runCatching { JarvisConnections(appContext).savePcCompanion(pcUrl, pcToken); pcToken = ""; Toast.makeText(appContext, "PC companion connection saved", Toast.LENGTH_SHORT).show() }
                                .onFailure { Toast.makeText(appContext, "Check the address and token", Toast.LENGTH_SHORT).show() }
                        }, modifier = Modifier.fillMaxWidth()) { Text("Save PC companion connection") }
                        Text("Try: lock my PC, turn up my PC volume, mute my PC, or check PC status.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        Text("Tokens are encrypted with Android Keystore. The PC shared secret must be at least 20 characters. Home Assistant must be reachable on your network. PC control needs the companion program running on your computer. Home Assistant HTTP sends its token unencrypted over your LAN, so use HTTPS when possible and only connect on trusted networks. The sample PC companion uses plain HTTP, so keep it on trusted private Wi-Fi.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        
                         }
                         if (settingsSection == "General") {
                         Text("TRUSTED EMERGENCY CONTACT", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        OutlinedTextField(value = emergencyNumber, onValueChange = { emergencyNumber = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Phone number") })
                        OutlinedButton(onClick = {
                            runCatching { JarvisConnections(appContext).saveEmergencyNumber(emergencyNumber); Toast.makeText(appContext, "Emergency contact saved", Toast.LENGTH_SHORT).show() }
                                .onFailure { Toast.makeText(appContext, "Enter a valid phone number", Toast.LENGTH_SHORT).show() }
                        }, modifier = Modifier.fillMaxWidth()) { Text("Save emergency contact") }
                        Text("The emergency shortcut only opens the phone dialer. JARVIS never places the call automatically. Use 911 for immediate danger in the United States.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        
                         }
                         if (settingsSection == "Voice") {
                         Text("VOICE PROFILES", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { speechRate = 1.0f; speechPitch = 1.0f; agePrefs.edit().putFloat("speech_rate", 1.0f).putFloat("speech_pitch", 1.0f).apply() }, modifier = Modifier.weight(1f)) { Text("Standard") }
                            OutlinedButton(onClick = { speechRate = 0.92f; speechPitch = 0.95f; agePrefs.edit().putFloat("speech_rate", 0.92f).putFloat("speech_pitch", 0.95f).apply() }, modifier = Modifier.weight(1f)) { Text("Calm") }
                            OutlinedButton(onClick = { speechRate = 1.2f; speechPitch = 1.1f; agePrefs.edit().putFloat("speech_rate", 1.2f).putFloat("speech_pitch", 1.1f).apply() }, modifier = Modifier.weight(1f)) { Text("Energetic") }
                        }
                        Text("JARVIS has manual voice presets through speech speed and pitch. Automatic speaker identification is not supported by Android's standard speech recognition service, so it will not guess who is speaking.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        Text("Change speech language by typing: set speech language to Farsi, Spanish, Arabic, Urdu, or a tag such as fa-IR. The selected language is used for voice input and spoken replies when Android supports it.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        
                         }
                         if (settingsSection == "Android") {
                         Text("ANDROID ASSISTANT", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        OutlinedButton(onClick = onNotifications, modifier = Modifier.fillMaxWidth()) { Text("Notification access") }
                        OutlinedButton(onClick = onCalendarAccess, modifier = Modifier.fillMaxWidth()) { Text("Allow calendar access") }
                        OutlinedButton(onClick = onRequestNotifications, modifier = Modifier.fillMaxWidth()) { Text("Allow reminders") }
                        OutlinedButton(onClick = onAccessibility, modifier = Modifier.fillMaxWidth()) { Text("Enable screen control (Accessibility)") }
                        Text("When enabled, JARVIS reads visible text and keeps a recent screenshot of the app you were using in memory. Ask “what am I looking at?” to send that screenshot and screen text to vision AI. Password and editable fields are excluded from text reading. Some secure apps block screenshots.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = onAssistantRole, modifier = Modifier.fillMaxWidth()) { Text("Set as default assistant") }
                        OutlinedButton(onClick = onWakeStart, modifier = Modifier.fillMaxWidth()) { Text("Start Hey JARVIS listening") }
                        OutlinedButton(onClick = onWakeStop, modifier = Modifier.fillMaxWidth()) { Text("Stop Hey JARVIS listening") }
                        Text("Wake listener status: $wakeStatus", color = if (wakeStatus.startsWith("Error", true)) Color(0xFFFF9B9B) else Color(0xFF83E8BB), style = MaterialTheme.typography.bodySmall)
                        Text("Hey JARVIS uses an on-device English keyword model to detect the exact phrase “Hey JARVIS”. Only after detection does JARVIS record the following command and send it for multilingual transcription. It pauses during an active JARVIS request. Keep the ongoing microphone notification visible. The microphone privacy indicator appears while Android is actively providing microphone input. Continuous listening uses battery.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { showWakeInfo = true; showSettings = false }, modifier = Modifier.fillMaxWidth()) { Text("Hey JARVIS information") }

                        
                         }
                         if (settingsSection == "Privacy") {
                         Text("PRIVACY", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        Text("JARVIS does not connect directly to your ChatGPT account. You can import your ChatGPT data-export ZIP or conversations.json below. The archive is encrypted with Android Keystore and stays on this phone; only relevant excerpts are sent to the AI when you ask about past chats. Visible app-screen text is read only when you ask JARVIS to inspect it. JARVIS does not silently monitor ChatGPT in the background.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                         OutlinedButton(onClick = { chatGptHistoryPicker.launch(arrayOf("application/zip", "application/json", "text/json", "application/octet-stream", "*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Import ChatGPT history") }
                         Text(chatGptArchiveStatus, color = Color(0xFF83E8BB), style = MaterialTheme.typography.bodySmall)
                         Text("After importing, ask JARVIS things like: \"What did I discuss about my Minecraft server in ChatGPT?\" Import a newer export whenever you want to update the archive.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                          TextButton(onClick = { showClearChatGPTArchive = true }) { Text("Clear imported ChatGPT history") }
                          if (showClearChatGPTArchive) {
                              AlertDialog(
                                  onDismissRequest = { showClearChatGPTArchive = false },
                                  title = { Text("Clear imported ChatGPT history?") },
                                  text = { Text("This deletes only the encrypted archive stored inside JARVIS on this phone. It does not delete anything from your ChatGPT account.") },
                                  confirmButton = {
                                      TextButton(onClick = {
                                          chatGptArchiveStatus = if (ChatGPTArchiveStore.clear(appContext)) "Imported ChatGPT history cleared from this phone." else "JARVIS could not clear the local archive."
                                          showClearChatGPTArchive = false
                                      }) { Text("Clear archive") }
                                  },
                                  dismissButton = { TextButton(onClick = { showClearChatGPTArchive = false }) { Text("Cancel") } }
                              )
                          }
                         }
                         
                        }
                    }
                }
            }
        }
        if (showWakeInfo) {
            AlertDialog(
                onDismissRequest = { showWakeInfo = false },
                title = { Text("Hey JARVIS") },
                text = { Text("Start hands-free listening in Settings. JARVIS uses an on-device English keyword model to detect “Hey JARVIS”. After detection, it records your command and sends it for multilingual transcription. The ongoing notification and Settings status show the listener state. You can stop listening from Settings or the notification.") },
                confirmButton = { TextButton(onClick = { showWakeInfo = false }) { Text("OK") } }
            )
        }
        }
    }
}



@Composable
private fun JarvisVisualModePanel(
    messages: List<ChatMessage>,
    input: String,
    onInputChange: (String) -> Unit,
    selectedImage: Uri?,
    onRemoveImage: () -> Unit,
    onImagePick: () -> Unit,
    onFilePick: () -> Unit,
    onLiveVision: () -> Unit,
    onSend: (String, Uri?) -> Unit,
    pendingAction: JarvisAction?,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val appContext = LocalContext.current
    val photoResultCount = messages.count { !it.fromUser && it.visualPayload?.images?.isNotEmpty() == true }
    var showPhotos by remember { mutableStateOf(false) }
    LaunchedEffect(photoResultCount) {
        if (photoResultCount > 0) showPhotos = true
    }
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }
    val isThinking = messages.lastOrNull()?.let {
        !it.fromUser && (it.text == "Thinking…" || it.text.startsWith("Reading file"))
    } == true
    val compactCore = showPhotos && photoResultCount > 0
    val status = when {
        isThinking -> "PROCESSING REQUEST"
        compactCore -> "VISUAL RESULTS READY"
        else -> "SYSTEM ONLINE"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                listOf(Color(0xFF090D17), Color(0xFF05070D), Color(0xFF0B1520))
            ))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .animateContentSize(tween(420))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("J.A.R.V.I.S", color = Color(0xFFE6F8FF), fontWeight = FontWeight.Black,
                    letterSpacing = 2.5.sp, style = MaterialTheme.typography.titleLarge)
                Text("VISUAL INTERFACE  •  TEXT CONTROL", color = Color(0xFF69889C),
                    style = MaterialTheme.typography.labelSmall, letterSpacing = 1.1.sp)
            }
            Surface(
                color = Color(0xFF09251D), shape = RoundedCornerShape(40.dp),
                border = BorderStroke(1.dp, Color(0xFF227B59))
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).background(Color(0xFF63F0AE), RoundedCornerShape(50)))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isThinking) "WORKING" else "ONLINE", color = Color(0xFF8CF5C0),
                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                }
            }
        }

        androidx.compose.animation.AnimatedContent(
            targetState = compactCore,
            transitionSpec = {
                androidx.compose.animation.fadeIn(tween(420)) togetherWith
                    androidx.compose.animation.fadeOut(tween(260))
            },
            label = "jarvis_visual_core_layout"
        ) { compact ->
            if (compact) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 5.dp)
                        .background(Color(0xFF0A1720), RoundedCornerShape(18.dp))
                        .border(1.dp, Color(0xFF245C48), RoundedCornerShape(18.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    JarvisLivingCore(Modifier.size(92.dp), active = isThinking, compact = true)
                    Column(Modifier.weight(1f).padding(start = 9.dp)) {
                        Text("VISUAL RESULTS", color = Color(0xFF91F5C0), fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
                        Text("Images are ready below.", color = Color(0xFF9AAEB9), style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { showPhotos = false }) { Text("Hide", color = Color(0xFF88DDB5)) }
                }
            } else {
                Column(
                    Modifier.fillMaxWidth().padding(top = 0.dp, bottom = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Keep the living core above the conversation without consuming
                    // most of the available height on smaller phone displays.
                    JarvisLivingCore(Modifier.size(138.dp), active = isThinking, compact = false)
                    Text(status, color = if (isThinking) Color(0xFF9AF5C5) else Color(0xFF74D7A7),
                        style = MaterialTheme.typography.labelMedium, letterSpacing = 1.7.sp,
                        modifier = Modifier.padding(top = 1.dp))
                    Text(if (isThinking) "Processing…" else "Ready.",
                        color = Color(0xFF7C96A5), style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(top = 1.dp))
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 3.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            items(messages.size) { index ->
                val message = messages[index]
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = if (message.fromUser) Alignment.End else Alignment.Start
                ) {
                    Surface(
                        color = if (message.fromUser) Color(0xFF10271F) else Color(0xFF0C1720),
                        shape = RoundedCornerShape(15.dp),
                        border = BorderStroke(1.dp, if (message.fromUser) Color(0xFF326D52) else Color(0xFF1C3946)),
                        modifier = Modifier.widthIn(max = 330.dp)
                    ) {
                        Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
                            Text(if (message.fromUser) "YOU" else "J.A.R.V.I.S",
                                color = if (message.fromUser) Color(0xFF9BD9B7) else Color(0xFF7CE5AE),
                                style = MaterialTheme.typography.labelSmall, letterSpacing = 1.2.sp)
                            Text(
                                message.text,
                                color = Color(0xFFE9F2ED),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            message.generatedImage?.let { bitmap ->
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "Image generated by JARVIS",
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).padding(top = 8.dp),
                                    contentScale = ContentScale.Fit
                                )
                            }
                            message.visualPayload?.let { payload ->
                                if (payload.images.isNotEmpty() || payload.articles.isNotEmpty()) {
                                    if (showPhotos) {
                                        JarvisVisualModeGallery(payload = payload, onHide = { showPhotos = false })
                                    } else {
                                        TextButton(onClick = { showPhotos = true }) {
                                            Text("Show photos and sources", color = Color(0xFF8CE7B1))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        pendingAction?.let { action ->
            Surface(
                color = Color(0xFF17241F), shape = RoundedCornerShape(13.dp),
                border = BorderStroke(1.dp, Color(0xFF4C8F6D)),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp)
            ) {
                Column(Modifier.padding(11.dp)) {
                    Text("ACTION NEEDS APPROVAL", color = Color(0xFF9BF2BD), style = MaterialTheme.typography.labelMedium)
                    Text("${action.type}: ${action.value}", color = Color.White, modifier = Modifier.padding(vertical = 5.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onConfirm) { Text("Confirm") }
                        OutlinedButton(onClick = onCancel) { Text("Cancel") }
                    }
                }
            }
        }

        if (selectedImage != null) {
            Row(Modifier.fillMaxWidth().padding(bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("IMAGE ATTACHED", color = Color(0xFF93E9B3), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onRemoveImage) { Text("Remove", color = Color(0xFFFFA5A5)) }
            }
        }

        Column(
            Modifier.fillMaxWidth()
                .background(Color(0xFF101A1D), RoundedCornerShape(18.dp))
                .border(1.dp, Color(0xFF315748), RoundedCornerShape(18.dp))
                .padding(horizontal = 9.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AssistChip(onClick = { onInputChange("What am I looking at?") }, label = { Text("Phone screen") },
                    colors = AssistChipDefaults.assistChipColors(containerColor = Color(0xFF162B22), labelColor = Color(0xFFA0E9BC)))
                AssistChip(onClick = onLiveVision, label = { Text("Live camera") },
                    colors = AssistChipDefaults.assistChipColors(containerColor = Color(0xFF162B22), labelColor = Color(0xFFA0E9BC)))
                AssistChip(onClick = onImagePick, label = { Text("Add photo") },
                    colors = AssistChipDefaults.assistChipColors(containerColor = Color(0xFF162B22), labelColor = Color(0xFFA0E9BC)))
                AssistChip(onClick = onFilePick, label = { Text("Add file") },
                    colors = AssistChipDefaults.assistChipColors(containerColor = Color(0xFF162B22), labelColor = Color(0xFFA0E9BC)))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                OutlinedTextField(
                    value = input, onValueChange = onInputChange, modifier = Modifier.weight(1f),
                    placeholder = { Text("Ask JARVIS anything…") }, maxLines = 3, shape = RoundedCornerShape(15.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFF58C68A), unfocusedBorderColor = Color(0xFF315748),
                        focusedContainerColor = Color(0xFF0C1515), unfocusedContainerColor = Color(0xFF0C1515)
                    )
                )
                IconButton(
                    onClick = {
                        val phrase = input.trim().ifBlank { if (selectedImage != null) "What is in this picture?" else "" }
                        if (phrase.isNotEmpty()) {
                            onSend(phrase, selectedImage)
                            onInputChange("")
                        }
                    },
                    enabled = input.isNotBlank() || selectedImage != null,
                    modifier = Modifier.size(48.dp).background(Color(0xFF176D4B), RoundedCornerShape(15.dp))
                ) { Icon(Icons.Default.Send, contentDescription = "Send to JARVIS", tint = Color.White) }
            }
        }
        Text("Text control • screen context needs Accessibility • camera opens only when selected",
            color = Color(0xFF617B70), style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(start = 5.dp, top = 5.dp, bottom = 2.dp))
    }
}

@Composable
private fun JarvisVisualModeGallery(payload: JarvisVisualPayload, onHide: () -> Unit) {
    val appContext = LocalContext.current
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp)
            .background(Color(0xFF0B2118), RoundedCornerShape(13.dp))
            .border(1.dp, Color(0xFF2B6449), RoundedCornerShape(13.dp))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("PHOTO RESULTS", color = Color(0xFF99F2BB), style = MaterialTheme.typography.labelMedium, letterSpacing = 1.sp)
                Text("${payload.images.size} images • ${payload.articles.size} references",
                    color = Color(0xFF789F89), style = MaterialTheme.typography.labelSmall)
            }
            TextButton(onClick = onHide) { Text("Close", color = Color(0xFF8AD9A9)) }
        }
        if (payload.images.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(payload.images, key = { it.pageUrl }) { item -> JarvisVisualResultCard(item) }
            }
        }
        if (payload.articles.isNotEmpty()) {
            Text("REFERENCE PAGES", color = Color(0xFF89CBA2), style = MaterialTheme.typography.labelSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(payload.articles, key = { it.pageUrl }) { item -> JarvisVisualResultCard(item) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = {
                runCatching {
                    payload.query.takeIf { it.isNotBlank() }?.let {
                        appContext.startActivity(Intent(appContext, JarvisGoogleSearchActivity::class.java)
                            .putExtra(JarvisGoogleSearchActivity.EXTRA_QUERY, it)
                            .putExtra(JarvisGoogleSearchActivity.EXTRA_IMAGE_SEARCH, false))
                    }
                }
            }) { Text("Search web", color = Color(0xFF83DFA7), style = MaterialTheme.typography.labelSmall) }
            TextButton(onClick = {
                runCatching {
                    payload.query.takeIf { it.isNotBlank() }?.let {
                        appContext.startActivity(Intent(appContext, JarvisGoogleSearchActivity::class.java)
                            .putExtra(JarvisGoogleSearchActivity.EXTRA_QUERY, it)
                            .putExtra(JarvisGoogleSearchActivity.EXTRA_IMAGE_SEARCH, true))
                    }
                }
            }) { Text("More photos", color = Color(0xFF83DFA7), style = MaterialTheme.typography.labelSmall) }
        }
    }
}

@Composable
private fun JarvisLivingCore(
    modifier: Modifier = Modifier,
    active: Boolean = false,
    compact: Boolean = false
) {
    JarvisParticleGlobe(
        modifier = modifier,
        state = if (active) JarvisGlobeState.THINKING else JarvisGlobeState.IDLE,
        compact = compact
    )
}

class JarvisNotificationListener : android.service.notification.NotificationListenerService() {
    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {
        if (sbn == null) return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && body.isBlank()) return
        JarvisNotificationStore.add("${sbn.packageName}: ${(title + " " + body).trim()}".take(240))
    }
}

object JarvisNotificationStore {
    private val values = ArrayDeque<String>()
    @Synchronized fun add(value: String) {
        values.addFirst(value)
        while (values.size > 50) values.removeLast()
    }
    @Synchronized fun latest(limit: Int): List<String> = values.take(limit)
}


@Composable
private fun JarvisVisualResultsPanel(payload: JarvisVisualPayload) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .width(278.dp)
            .padding(top = 10.dp)
            .animateContentSize(animationSpec = tween(180)),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(
            "VISUAL SEARCH • " + payload.query.uppercase(Locale.ROOT),
            color = Color(0xFF72E7FF),
            style = MaterialTheme.typography.labelMedium,
            letterSpacing = 1.sp
        )
        if (payload.images.isNotEmpty()) {
            Text(
                "IMAGE RESULTS • ${payload.images.size}",
                color = Color(0xFF8BAFC2),
                style = MaterialTheme.typography.labelSmall
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                items(payload.images, key = { it.pageUrl }) { item ->
                    JarvisVisualResultCard(item)
                }
            }
        }
        if (payload.articles.isNotEmpty()) {
            Text(
                "REFERENCE RESULTS • ${payload.articles.size}",
                color = Color(0xFF8BAFC2),
                style = MaterialTheme.typography.labelSmall
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                items(payload.articles, key = { it.pageUrl }) { item ->
                    JarvisVisualResultCard(item)
                }
            }
        }
        if (payload.images.isEmpty() && payload.articles.isEmpty()) {
            Text(payload.summary, color = Color(0xFFCBD8E2), style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(context, JarvisGoogleSearchActivity::class.java)
                                .putExtra(JarvisGoogleSearchActivity.EXTRA_QUERY, payload.query)
                                .putExtra(JarvisGoogleSearchActivity.EXTRA_IMAGE_SEARCH, false)
                        )
                    }
                }
            ) { Text("Google Search", color = Color(0xFF70DFFF), style = MaterialTheme.typography.labelSmall) }
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(context, JarvisGoogleSearchActivity::class.java)
                                .putExtra(JarvisGoogleSearchActivity.EXTRA_QUERY, payload.query)
                                .putExtra(JarvisGoogleSearchActivity.EXTRA_IMAGE_SEARCH, true)
                        )
                    }
                }
            ) { Text("Google Images", color = Color(0xFF70DFFF), style = MaterialTheme.typography.labelSmall) }
        }
        Text(
            "Cards use Wikimedia Commons images and Wikipedia reference pages. Google buttons open current Google results.",
            color = Color(0xFF718A9A),
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
private fun JarvisVisualResultCard(item: JarvisVisualEntry) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier
            .width(202.dp)
            .clickable {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.pageUrl))) }
            }
            .animateContentSize(animationSpec = tween(160)),
        color = Color(0xFF0B1D2A),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFF1D6179).copy(alpha = 0.8f))
    ) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (item.imageUrl.isNotBlank()) {
                JarvisRemoteThumbnail(item.imageUrl)
            } else {
                Box(
                    Modifier.fillMaxWidth().height(92.dp).background(Color(0xFF102B3A), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text("REFERENCE", color = Color(0xFF5CCCEB), style = MaterialTheme.typography.labelSmall)
                }
            }
            Text(item.title, color = Color(0xFFE6F5FF), style = MaterialTheme.typography.titleSmall, maxLines = 2)
            Text(
                item.description,
                color = Color(0xFFB4C8D6),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 4
            )
            Text(
                item.source + if (item.license.isBlank()) "" else " • " + item.license,
                color = Color(0xFF65CFEA),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 2
            )
            Text("OPEN SOURCE ↗", color = Color(0xFF73DDF5), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun JarvisRemoteThumbnail(imageUrl: String) {
    val bitmap = produceState<Bitmap?>(initialValue = null, key1 = imageUrl) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val connection = URL(imageUrl).openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 6000
                    connection.readTimeout = 7000
                    connection.setRequestProperty("User-Agent", "JARVIS-Android/0.19.0")
                    val bytes = connection.inputStream.use { stream ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= 1_500_000) { "Image download exceeded the thumbnail limit." }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        null
                    } else {
                        var sampleSize = 1
                        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > 480) {
                            sampleSize *= 2
                        }
                        val options = BitmapFactory.Options().apply {
                            inSampleSize = sampleSize
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    }
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
        }
    }.value
    DisposableEffect(bitmap) {
        onDispose {
            if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
        }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "Search result image",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().height(116.dp)
        )
    } else {
        Box(
            Modifier.fillMaxWidth().height(116.dp).background(Color(0xFF102B3A), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text("LOADING VISUAL", color = Color(0xFF5CCCEB), style = MaterialTheme.typography.labelSmall)
        }
    }
}


@Composable
private fun JarvisVoiceChatPanel(
    messages: List<ChatMessage>,
    speaking: Boolean,
    listening: Boolean,
    thinking: Boolean,
    sessionActive: Boolean,
    onInterrupt: () -> Unit,
    onListen: () -> Unit,
    onEnd: () -> Unit,
    onBackToChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appContext = LocalContext.current
    val status = when {
        speaking -> "J.A.R.V.I.S IS SPEAKING"
        listening -> "LISTENING • SPEAK NATURALLY"
        thinking -> "THINKING • PREPARING A RESPONSE"
        sessionActive -> "VOICE CHANNEL READY"
        else -> "VOICE CHAT ENDED"
    }
    val accent = Color(0xFF75E8B2)
    val panel = Color(0xFF0C1B1A)
    val detail = when {
        speaking && sessionActive -> "Interrupt at any time to speak over JARVIS."
        speaking -> "JARVIS is finishing the voice session."
        listening -> "Speak normally. JARVIS will respond when you finish."
        thinking -> "Your request is being processed."
        sessionActive -> "The voice channel is ready for your next request."
        else -> "Your voice conversation has ended."
    }

    Column(
        modifier = modifier.fillMaxSize()
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                listOf(Color(0xFF071512), Color(0xFF050A0B), Color(0xFF0A1718))
            ))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            Modifier.fillMaxWidth().background(panel, RoundedCornerShape(18.dp))
                .border(1.dp, Color(0xFF28634D), RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("J.A.R.V.I.S", color = Color(0xFFE6FFF2), fontWeight = FontWeight.Black,
                    letterSpacing = 2.4.sp, style = MaterialTheme.typography.titleLarge)
                Text("VISUAL VOICE INTERFACE", color = Color(0xFF78A995),
                    style = MaterialTheme.typography.labelSmall, letterSpacing = 1.2.sp)
            }
            Surface(color = Color(0xFF0D3024), shape = RoundedCornerShape(30.dp),
                border = BorderStroke(1.dp, Color(0xFF2C805B))) {
                Text(if (sessionActive) "●  LIVE" else "○  ENDED",
                    color = accent, modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
        }

        JarvisParticleGlobe(
            modifier = Modifier.fillMaxWidth().height(210.dp).padding(top = 3.dp),
            state = when {
                listening -> JarvisGlobeState.LISTENING
                thinking -> JarvisGlobeState.THINKING
                speaking -> JarvisGlobeState.SPEAKING
                else -> JarvisGlobeState.IDLE
            },
            compact = false
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = panel,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, Color(0xFF24513F))
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(status, color = accent, style = MaterialTheme.typography.titleSmall,
                    letterSpacing = 1.1.sp, fontWeight = FontWeight.Bold)
                Text(detail, color = Color(0xFFAAC4B7), style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 5.dp))
                Row(Modifier.fillMaxWidth().padding(top = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly) {
                    Text("VOICE", color = Color(0xFF78A995), style = MaterialTheme.typography.labelSmall)
                    Text(if (listening) "MIC ACTIVE" else "MIC STANDBY",
                        color = if (listening) accent else Color(0xFF819B90),
                        style = MaterialTheme.typography.labelSmall)
                    Text(if (thinking) "AI PROCESSING" else if (speaking) "AUDIO OUTPUT" else "READY",
                        color = if (thinking || speaking) accent else Color(0xFF819B90),
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        Text("RECENT CONVERSATION", color = accent, style = MaterialTheme.typography.labelSmall,
            letterSpacing = 1.4.sp, modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 12.dp, bottom = 5.dp))
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(7.dp),
            contentPadding = PaddingValues(bottom = 8.dp)
        ) {
            items(messages.takeLast(5).size) { index ->
                val message = messages.takeLast(5)[index]
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (message.fromUser) Color(0xFF10271F) else Color(0xFF0C1D19),
                    shape = RoundedCornerShape(13.dp),
                    border = BorderStroke(1.dp, if (message.fromUser) Color(0xFF326D52) else Color(0xFF24513F))
                ) {
                    Column(Modifier.padding(horizontal = 11.dp, vertical = 8.dp)) {
                        Text(if (message.fromUser) "YOU" else "J.A.R.V.I.S",
                            color = if (message.fromUser) Color(0xFF9BD9B7) else accent,
                            style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                        Text(message.text, color = Color(0xFFE9F2ED),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 3.dp))
                        TextButton(
                            onClick = {
                                val clipboard = appContext.getSystemService(android.content.ClipboardManager::class.java)
                                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("JARVIS message", message.text))
                                Toast.makeText(appContext, "Text copied", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.align(Alignment.End)
                        ) { Text("Copy", color = accent, style = MaterialTheme.typography.labelSmall) }
                        message.generatedImage?.let { bitmap ->
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = "Image generated by JARVIS",
                                modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).padding(top = 8.dp),
                                contentScale = ContentScale.Fit
                            )
                        }
                    }
                }
            }
        }

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (speaking && sessionActive) {
                Button(onClick = onInterrupt, modifier = Modifier.fillMaxWidth().height(50.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF176B4A))) {
                    Icon(Icons.Default.Mic, contentDescription = null)
                    Text("  INTERRUPT & SPEAK", letterSpacing = 1.sp)
                }
            } else if (sessionActive && !listening && !thinking) {
                Button(onClick = onListen, modifier = Modifier.fillMaxWidth().height(50.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF176B4A))) {
                    Icon(Icons.Default.Mic, contentDescription = null)
                    Text("  START LISTENING", letterSpacing = 1.sp)
                }
            } else if (listening || thinking) {
                Surface(modifier = Modifier.fillMaxWidth().height(48.dp),
                    color = Color(0xFF103329), shape = RoundedCornerShape(13.dp),
                    border = BorderStroke(1.dp, Color(0xFF347C5C))) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(if (listening) "●  LISTENING" else "PROCESSING REQUEST…",
                            color = accent, letterSpacing = 1.sp)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sessionActive) {
                    OutlinedButton(onClick = onEnd, modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, Color(0xFF416653))) {
                        Text("End voice chat", color = Color(0xFFC5D8E3))
                    }
                }
                OutlinedButton(onClick = onBackToChat, modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, Color(0xFF416653))) {
                    Text("Text interface", color = accent)
                }
            }
        }
    }
}


@Composable
private fun JarvisAssistantOverlay(
    image: Bitmap?,
    speaking: Boolean,
    listening: Boolean,
    thinking: Boolean,
    sessionActive: Boolean,
    onInterrupt: () -> Unit,
    onListen: () -> Unit,
    onEnd: () -> Unit
) {
    var retainedImage by remember { mutableStateOf(image) }
    LaunchedEffect(image) {
        if (image != null) retainedImage = image
    }
    val globeState = when {
        listening -> JarvisGlobeState.LISTENING
        thinking -> JarvisGlobeState.THINKING
        speaking -> JarvisGlobeState.SPEAKING
        else -> JarvisGlobeState.IDLE
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compactScale by animateFloatAsState(
            targetValue = if (image != null) 0.34f else 1f,
            animationSpec = tween(560),
            label = "jarvis-core-scale"
        )
        val coreOffsetX by animateDpAsState(
            targetValue = if (image != null) maxWidth / 2f - 48.dp else 0.dp,
            animationSpec = tween(560),
            label = "jarvis-core-x"
        )
        val coreOffsetY by animateDpAsState(
            targetValue = if (image != null) -maxHeight / 2f + 68.dp else 0.dp,
            animationSpec = tween(560),
            label = "jarvis-core-y"
        )

        JarvisParticleGlobe(
            modifier = Modifier
                .align(Alignment.Center)
                .size(230.dp)
                .offset(x = coreOffsetX, y = coreOffsetY)
                .graphicsLayer {
                    scaleX = compactScale
                    scaleY = compactScale
                },
            state = globeState,
            compact = false
        )

        AnimatedVisibility(
            visible = image != null,
            modifier = Modifier.align(Alignment.Center).fillMaxWidth(0.92f),
            enter = fadeIn(animationSpec = tween(360)) + scaleIn(initialScale = 0.90f, animationSpec = tween(420)),
            exit = fadeOut(animationSpec = tween(280)) + scaleOut(targetScale = 0.96f, animationSpec = tween(280))
        ) {
            retainedImage?.let { bitmap ->
                Surface(
                    color = Color(0x1207111D),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, Color(0x8854D6FF)),
                    shadowElevation = 18.dp
                ) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Image displayed by JARVIS",
                        modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight * 0.64f),
                        contentScale = ContentScale.Fit
                    )
                }
            }
        }
    }
}
