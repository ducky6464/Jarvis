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
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.AlarmClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class ChatMessage(val text: String, val fromUser: Boolean)
private data class JarvisAction(val type: String, val value: String, val needsConfirmation: Boolean)
private data class JarvisResponse(val reply: String, val action: JarvisAction?)

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private var speechCallback: ((String) -> Unit)? = null
    private var pendingAction by mutableStateOf<JarvisAction?>(null)
    private var pendingReply: ((String) -> Unit)? = null
    private var notificationLines by mutableStateOf(emptyList<String>())
    private var localModelStatus by mutableStateOf("LiteRT-LM model not downloaded")
    private var modelDownloadProgress by mutableIntStateOf(0)
    private var modelDownloadActive by mutableStateOf(false)
    // Short-lived context only: recent turns stay in memory and are discarded when the process ends.
    private val recentConversation = mutableListOf<Pair<String, String>>()

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startSpeechRecognition() else {
            speechCallback?.invoke("Microphone permission was denied.")
            speechCallback = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        brain = JarvisBrain(applicationContext)
        if (SpeechRecognizer.isRecognitionAvailable(this)) recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        refreshNotifications()
        localModelStatus = if (LocalModelManager.modelFile(this).isFile && LocalModelManager.modelFile(this).length() > 300_000_000L) "LiteRT-LM model installed. Preparing on-device AI..." else "LiteRT-LM model not downloaded"
        setContent {
            JarvisScreen(
                notifications = notificationLines,
                pendingAction = pendingAction,
                localModelStatus = localModelStatus,
                modelDownloadProgress = modelDownloadProgress,
                modelDownloadActive = modelDownloadActive,
                onDownloadModel = { downloadLocalModel() },
                onDeleteModel = { deleteLocalModel() },
                onSend = { text, callback -> handleMessage(text, callback) },
                onSpeak = { text -> speak(text) },
                onMic = { callback ->
                    speechCallback = callback
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        startSpeechRecognition()
                    } else microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                },
                onConfirm = { runPendingAction() },
                onCancel = { pendingAction = null; pendingReply = null },
                onNotifications = { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                onRequestNotifications = {
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                },
                onAssistantRole = { requestAssistantRole() }
            )
        }
        preloadLocalModel()
    }

    private fun preloadLocalModel() {
        val modelFile = LocalModelManager.modelFile(this)
        if (!modelFile.isFile || modelFile.length() <= 300_000_000L) return
        localModelStatus = "LiteRT-LM model installed. Preparing on-device AI..."
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { LiteRtLlm.load(modelFile, cacheDir) } }
            localModelStatus = if (result.isSuccess) "LiteRT-LM AI ready (CPU)." else
                "LiteRT-LM load failed: " + (result.exceptionOrNull()?.message ?: "unknown error")
        }
    }

    override fun onResume() {
        super.onResume()
        refreshNotifications()
    }

    private fun refreshNotifications() {
        notificationLines = JarvisNotificationStore.latest(8)
    }

    override fun onInit(status: Int) {}

    private fun startSpeechRecognition() {
        val speech = recognizer
        if (speech == null) {
            speechCallback?.invoke("Speech recognition is unavailable on this device.")
            speechCallback = null
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
        }
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                speechCallback?.invoke("I couldn't hear that. Please try again.")
                speechCallback = null
            }
            override fun onResults(results: Bundle?) {
                val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                speechCallback?.invoke(phrase)
                speechCallback = null
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speech.startListening(intent)
    }

    // Offline-first chat. When the local model is installed, prompts stay on this device.
    private lateinit var brain: JarvisBrain

    private fun handleMessage(text: String, callback: (String) -> Unit) {
        if (text.trim().lowercase(Locale.ROOT) in setOf("clear conversation context", "forget this conversation context", "clear chat context")) {
            synchronized(recentConversation) { recentConversation.clear() }
            scope.launch(Dispatchers.IO) { runCatching { LiteRtLlm.resetConversation() } }
            val reply = "Cleared JARVIS's short-term conversation context. Saved facts and skill notes were not changed."
            callback(reply)
            return
        }
        val memoryResult = brain.process(text)
        if (memoryResult.handled) {
            addConversationTurn(text, memoryResult.reply)
            callback(memoryResult.reply)
            return
        }
        val commandText = brain.resolveLearnedPhrase(text) ?: text
        scope.launch {
            val commandResponse = localResponse(commandText)
            val normalizedCommand = commandText.trim().lowercase(Locale.ROOT)
            val deterministicCommand = commandResponse.action != null ||
                normalizedCommand in setOf("time", "date", "help") ||
                normalizedCommand.contains("what time") ||
                normalizedCommand.contains("what date") ||
                normalizedCommand.contains("today's date")

            val modelFile = LocalModelManager.modelFile(this@MainActivity)
            val response = if (deterministicCommand) {
                commandResponse
            } else if (modelFile.isFile && modelFile.length() > 300_000_000L) {
                val generated = withContext(Dispatchers.IO) {
                    runCatching { LiteRtLlm.generate(modelFile, cacheDir, commandText, responseTokenLimit(text)) }
                }
                if (generated.isSuccess) JarvisResponse(generated.getOrThrow(), null) else {
                    val reason = generated.exceptionOrNull()?.message ?: "Unknown LiteRT-LM error."
                    localModelStatus = "LiteRT-LM error: $reason"
                    JarvisResponse("The on-device AI couldn't generate a reply: $reason", null)
                }
            } else {
                JarvisResponse(commandResponse.reply + "\n\nDownload the LiteRT-LM model in Settings to enable offline AI chat.", commandResponse.action)
            }
            addConversationTurn(text, response.reply)
            val action = response.action
            val prefix = response.reply
            if (action == null) {
                callback(prefix)
            } else if (action.needsConfirmation) {
                pendingAction = action
                pendingReply = callback
                callback(prefix + "\n\nReview the action below before it runs.")
            } else {
                callback(prefix + "\n" + executeAction(action))
            }
        }
    }

    private fun responseTokenLimit(message: String): Int {
        val normalized = message.lowercase(Locale.ROOT)
        val needsLongerAnswer = listOf(
            "summarize", "summary", "explain", "compare", "difference between",
            "pros and cons", "in detail", "step by step", "write an essay"
        ).any { normalized.contains(it) }
        return if (needsLongerAnswer) 160 else 64
    }

    private fun buildLocalPrompt(message: String, history: List<Pair<String, String>>): String {
        val system = "You are JARVIS, a helpful and honest offline assistant running on an Android phone. Have natural conversations and answer follow-up questions using the supplied recent chat. Be concise and clear. If you do not know something, say so. Do not claim to browse the internet, verify live facts, or perform phone actions. You are a small local model, so do not pretend to be as capable as a large cloud AI."
        val prompt = StringBuilder()
        prompt.append("<|im_start|>system\n").append(system).append("<|im_end|>\n")
        history.takeLast(1).forEach { (userText, assistantText) ->
            prompt.append("<|im_start|>user\n").append(userText.take(320)).append("<|im_end|>\n")
            prompt.append("<|im_start|>assistant\n").append(assistantText.take(400)).append("<|im_end|>\n")
        }
        prompt.append("<|im_start|>user\n").append(message.take(900)).append("<|im_end|>\n<|im_start|>assistant\n/no_think\n")
        return prompt.toString()
    }

    private fun downloadLocalModel() {
        if (modelDownloadActive) return
        scope.launch {
            modelDownloadActive = true
            modelDownloadProgress = 0
            localModelStatus = "Downloading LiteRT-LM model (${LocalModelManager.MODEL_SIZE_LABEL})..."
            try {
                withContext(Dispatchers.IO) {
                    LocalModelManager.download(this@MainActivity) { progress ->
                        scope.launch(Dispatchers.Main) { modelDownloadProgress = progress }
                    }
                }
                localModelStatus = "LiteRT-LM model downloaded. Loading on-device AI..."
                withContext(Dispatchers.IO) {
                    LiteRtLlm.load(LocalModelManager.modelFile(this@MainActivity), cacheDir)
                }
                localModelStatus = "LiteRT-LM AI ready (CPU)."
            } catch (error: Exception) {
                localModelStatus = "Download failed: ${error.message ?: "unknown error"}"
            } finally {
                modelDownloadActive = false
            }
        }
    }

    private fun deleteLocalModel() {
        scope.launch {
            withContext(Dispatchers.IO) { LiteRtLlm.unload() }
            val deleted = LocalModelManager.delete(this@MainActivity)
            localModelStatus = if (deleted) "LiteRT-LM model removed" else "Couldn't remove LiteRT-LM model"
        }
    }

    private fun addConversationTurn(user: String, assistant: String) {
        synchronized(recentConversation) {
            recentConversation.add(user.take(1200) to assistant.take(1600))
            while (recentConversation.size > 8) recentConversation.removeAt(0)
        }
    }

    private fun conversationSnapshot(): List<Pair<String, String>> =
        synchronized(recentConversation) { recentConversation.toList() }

    private fun localResponse(text: String): JarvisResponse {
        val normalized = text.lowercase(Locale.ROOT)
        return when {
            normalized.matches(Regex("""^(what'?s|what is|tell me)\s+(your|ur)\s+name\??$""")) ||
                normalized in setOf("who are you", "introduce yourself", "what is your name") ->
                JarvisResponse("I'm JARVIS, your Android assistant.", null)
            normalized.contains("what time") || normalized == "time" ->
                JarvisResponse("It's ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())}.", null)
            normalized.matches(Regex("""(please\s+)?(open|launch|go to)\s+(the\s+)?settings?""")) || normalized == "settings" ->
                JarvisResponse("Opening Android Settings.", JarvisAction("open_settings", "", false))
            Regex("""^(?:please\s+)?(?:open|launch|go to)\s+(?:the\s+)?youtube\s+(?:and\s+)?(?:search(?:\s+for)?|find)\s+(.+)$""", RegexOption.IGNORE_CASE).matches(text.trim()) -> {
                val query = Regex("""^(?:please\s+)?(?:open|launch|go to)\s+(?:the\s+)?youtube\s+(?:and\s+)?(?:search(?:\s+for)?|find)\s+(.+)$""", RegexOption.IGNORE_CASE)
                    .find(text.trim())?.groupValues?.get(1)?.trim().orEmpty()
                JarvisResponse("Searching YouTube for $query.", JarvisAction("youtube_search", query, false))
            }
            normalized.startsWith("youtube search for ") || normalized.startsWith("search youtube for ") || normalized.startsWith("play ") -> {
                val query = when {
                    normalized.startsWith("youtube search for ") -> text.substringAfter("youtube search for ").trim()
                    normalized.startsWith("search youtube for ") -> text.substringAfter("search youtube for ").trim()
                    else -> text.substringAfter("play ").trim()
                }
                if (query.isBlank()) JarvisResponse("Tell me what to find on YouTube.", null)
                else JarvisResponse("Searching YouTube for $query.", JarvisAction("youtube_search", query, false))
            }
            normalized.contains("open youtube") ->
                JarvisResponse("Opening YouTube.", JarvisAction("open_youtube", "", false))
            normalized.startsWith("open ") || normalized.startsWith("launch ") || normalized.startsWith("start ") -> {
                val appName = text.substringAfter(" ").trim()
                if (appName.isBlank()) JarvisResponse("Tell me which app to open.", null)
                else JarvisResponse("Looking for $appName.", JarvisAction("open_app", appName, false))
            }
            normalized.startsWith("remind me in ") -> {
                val match = Regex("""remind me in (\d{1,4})\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)\s+to\s+(.+)""", RegexOption.IGNORE_CASE).find(text)
                if (match == null) JarvisResponse("Try: remind me in 10 minutes to check my homework.", null)
                else {
                    val amount = match.groupValues[1].toLongOrNull() ?: 0L
                    val unit = match.groupValues[2].lowercase(Locale.ROOT)
                    val seconds = amount * when {
                        unit.startsWith("hour") || unit.startsWith("hr") -> 3600L
                        unit.startsWith("min") -> 60L
                        else -> 1L
                    }
                    if (seconds !in 1..31536000) JarvisResponse("Reminder must be within the next year.", null)
                    else {
                        val whenMillis = System.currentTimeMillis() + seconds * 1000L
                        JarvisResponse("I can set that reminder. Please confirm below.", JarvisAction("set_reminder", whenMillis.toString() + "|" + match.groupValues[3].take(180), true))
                    }
                }
            }
            normalized.contains("what date") || normalized == "date" || normalized.contains("today's date") ->
                JarvisResponse("Today is ${SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(Date())}.", null)
            normalized in setOf("hi", "hello", "hey", "hey jarvis", "good morning", "good afternoon", "good evening") ->
                JarvisResponse("Hello. I'm JARVIS, running in offline mode. I can help with supported phone commands. Say help to see what I can do.", null)
            normalized == "help" || normalized.contains("what can you do") ->
                JarvisResponse("I can tell the time and date, open installed apps, open Settings or YouTube, search the web or YouTube, set alarms and timers, create reminders, adjust media volume, change brightness with permission, and open your files. Complex questions need an AI model and are not available offline.", null)
            normalized.startsWith("search for ") -> {
                val query = text.substringAfter("search for ").trim()
                JarvisResponse("Searching the web for $query.", JarvisAction("web_search", query, false))
            }
            normalized.contains("set alarm") -> {
                val match = Regex("""(?:at|for)\s+(\d{1,2}):(\d{2})\s*(am|pm)?""").find(normalized)
                if (match == null) {
                    JarvisResponse("Tell me the exact alarm time, including AM or PM, for example: set an alarm for 7:30 AM.", null)
                } else {
                    var hour = match.groupValues[1].toIntOrNull() ?: -1
                    val minute = match.groupValues[2].toIntOrNull() ?: -1
                    val period = match.groupValues[3]
                    if (minute !in 0..59 || (period.isEmpty() && hour in 1..12) ||
                        (period.isNotEmpty() && hour !in 1..12) || (period.isEmpty() && hour !in 0..23)) {
                        JarvisResponse("That time is ambiguous or invalid. Include AM or PM, or use 24-hour time.", null)
                    } else {
                        if (period == "pm" && hour != 12) hour += 12
                        if (period == "am" && hour == 12) hour = 0
                        val value = String.format(Locale.ROOT, "%02d:%02d|JARVIS alarm", hour, minute)
                        JarvisResponse("I can prepare that alarm. Review and confirm below.", JarvisAction("set_alarm", value, true))
                    }
                }
            }
            normalized.startsWith("open files") || normalized.startsWith("show my files") ->
                JarvisResponse("Opening the Android file picker.", JarvisAction("open_files", "", false))
            normalized.startsWith("set volume ") -> {
                val percent = Regex("""(\d{1,3})""").find(normalized)?.groupValues?.get(1)?.toIntOrNull()
                if (percent == null || percent !in 0..100) JarvisResponse("Tell me a volume percentage from 0 to 100.", null)
                else JarvisResponse("Setting media volume to $percent percent.", JarvisAction("set_volume", percent.toString(), false))
            }
            normalized.contains("set timer") || normalized.contains("start timer") -> {
                val match = Regex("""([0-9]{1,4})\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)""").find(normalized)
                if (match == null) JarvisResponse("Tell me a timer duration, such as 5 minutes.", null)
                else {
                    val amount = match.groupValues[1].toIntOrNull() ?: 0
                    val unit = match.groupValues[2]
                    val seconds = amount * when {
                        unit.startsWith("hour") || unit.startsWith("hr") -> 3600
                        unit.startsWith("min") -> 60
                        else -> 1
                    }
                    if (seconds !in 1..86400) JarvisResponse("Timer must be between 1 second and 24 hours.", null)
                    else JarvisResponse("I can prepare a $amount $unit timer. Confirm below.", JarvisAction("set_timer", seconds.toString(), true))
                }
            }
            normalized.startsWith("set brightness ") -> {
                val percent = Regex("""(\d{1,3})""").find(normalized)?.groupValues?.get(1)?.toIntOrNull()
                if (percent == null || percent !in 1..100) JarvisResponse("Tell me a brightness percentage from 1 to 100.", null)
                else JarvisResponse("I can change brightness after you approve the action.", JarvisAction("set_brightness", percent.toString(), true))
            }
            normalized.startsWith("send a message") || normalized.startsWith("send a text") ->
                JarvisResponse("Message sending is available through the AI backend. JARVIS will open your messaging app for review and will never send automatically.", null)
            else -> JarvisResponse("I can run supported phone commands locally. Download the LiteRT-LM model in Settings for natural AI chat.", null)
        }
    }

    private fun executeAction(action: JarvisAction): String {
        return try {
            when (action.type) {
                "open_settings" -> startActivity(Intent(Settings.ACTION_SETTINGS))
                "open_youtube" -> {
                    val launch = packageManager.getLaunchIntentForPackage("com.google.android.youtube")
                    if (launch != null) startActivity(launch)
                    else startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com")))
                }
                "web_search" -> {
                    if (action.value.isBlank()) return "No search query was provided."
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(action.value))))
                }
                "youtube_search" -> {
                    if (action.value.isBlank()) return "No YouTube search was provided."
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(action.value))))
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

    private fun runPendingAction() {
        val action = pendingAction ?: return
        pendingAction = null
        pendingReply?.invoke(executeAction(action))
        pendingReply = null
    }

    private fun requestAssistantRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val manager = getSystemService(RoleManager::class.java)
            if (manager.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                startActivity(manager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
            }
        }
    }

    private fun speak(text: String) {
        tts?.speak(text.take(3000), TextToSpeech.QUEUE_FLUSH, null, "jarvis-reply")
    }

    override fun onDestroy() {
        val unloadJob = scope.launch(Dispatchers.IO) { runCatching { LiteRtLlm.unload() } }
        unloadJob.invokeOnCompletion { scope.cancel() }
        recognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JarvisScreen(
    notifications: List<String>,
    pendingAction: JarvisAction?,
    localModelStatus: String,
    modelDownloadProgress: Int,
    modelDownloadActive: Boolean,
    onDownloadModel: () -> Unit,
    onDeleteModel: () -> Unit,
    onSend: (String, (String) -> Unit) -> Unit,
    onSpeak: (String) -> Unit,
    onMic: ((String) -> Unit) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onNotifications: () -> Unit,
    onRequestNotifications: () -> Unit,
    onAssistantRole: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    var listening by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showWakeInfo by remember { mutableStateOf(false) }
    val messages = remember { mutableStateListOf(ChatMessage("JARVIS v0.9.9. Download the LiteRT-LM model in Settings for offline AI chat.", false)) }

    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF54D6FF), background = Color(0xFF080D14), surface = Color(0xFF111B27))) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("JARVIS", color = Color(0xFF54D6FF)) },
                    actions = { TextButton(onClick = { showSettings = true }) { Text("Settings") } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF080D14))
                )
            },
            containerColor = Color(0xFF080D14)
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(12.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onNotifications) { Text("Notification access") }
                    OutlinedButton(onClick = onRequestNotifications) { Text("Allow reminders") }
                    OutlinedButton(onClick = { showWakeInfo = true }) { Text("Hey JARVIS") }
                    OutlinedButton(onClick = onAssistantRole) { Text("Default assistant") }
                }
                Text("Recent notifications (on-device only)", color = Color(0xFF54D6FF), modifier = Modifier.padding(top = 8.dp))
                if (notifications.isEmpty()) Text("No notifications captured. Enable access in Android Settings.", color = Color.Gray)
                else notifications.forEach { Text(it, color = Color.LightGray, style = MaterialTheme.typography.bodySmall) }

                LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(messages) { message ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start
                        ) {
                            Surface(
                                color = if (message.fromUser) Color(0xFF123B50) else Color(0xFF202A3A),
                                shape = RoundedCornerShape(
                                    topStart = 18.dp, topEnd = 18.dp,
                                    bottomEnd = if (message.fromUser) 5.dp else 18.dp,
                                    bottomStart = if (message.fromUser) 18.dp else 5.dp
                                ),
                                tonalElevation = 2.dp,
                                modifier = Modifier.widthIn(max = 300.dp)
                            ) {
                                Text(message.text, Modifier.padding(horizontal = 15.dp, vertical = 12.dp), color = Color(0xFFEAF4FF))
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

                if (listening) Text("Listening…", color = Color(0xFF54D6FF))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f),
                        placeholder = { Text("Talk to JARVIS") }, maxLines = 4)
                    IconButton(onClick = {
                        listening = true
                        onMic { phrase ->
                            listening = false
                            if (phrase.isNotBlank()) {
                                messages.add(ChatMessage(phrase, true))
                                val responseIndex = messages.size
                                messages.add(ChatMessage("Thinking…", false))
                                onSend(phrase) { messages[responseIndex] = ChatMessage(it, false) }
                            }
                        }
                    }) { Icon(Icons.Default.Mic, contentDescription = "Speak", tint = Color(0xFF54D6FF)) }
                    IconButton(onClick = {
                        val phrase = input.trim()
                        if (phrase.isNotEmpty()) {
                            messages.add(ChatMessage(phrase, true))
                            input = ""
                            val responseIndex = messages.size
                            messages.add(ChatMessage("Thinking…", false))
                            onSend(phrase) { messages[responseIndex] = ChatMessage(it, false) }
                        }
                    }) { Icon(Icons.Default.Send, contentDescription = "Send", tint = Color(0xFF54D6FF)) }
                }
            }
        }

        if (showSettings) {
            AlertDialog(
                onDismissRequest = { showSettings = false },
                title = { Text("AI settings") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("GOOGLE LITERT-LM ON-DEVICE AI", color = Color(0xFF54D6FF), style = MaterialTheme.typography.labelLarge)
                        Text("Qwen3 0.6B, quantized LiteRT-LM model. Download size: about ${LocalModelManager.MODEL_SIZE_LABEL}. Runs locally on this phone using the CPU. The model is downloaded separately and is not included in the APK.")
                        Text(localModelStatus, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        if (modelDownloadActive) {
                            LinearProgressIndicator(progress = { modelDownloadProgress / 100f }, modifier = Modifier.fillMaxWidth())
                            Text("$modelDownloadProgress% downloaded", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onDownloadModel, enabled = !modelDownloadActive && !localModelStatus.startsWith("LiteRT-LM model installed") && !localModelStatus.startsWith("LiteRT-LM AI ready")) {
                                Text(if (modelDownloadActive) "Downloading..." else "Download on-device AI")
                            }
                            TextButton(onClick = onDeleteModel, enabled = !modelDownloadActive && (localModelStatus.startsWith("LiteRT-LM model installed") || localModelStatus.startsWith("LiteRT-LM AI ready") || localModelStatus.startsWith("LiteRT-LM error") || localModelStatus.startsWith("LiteRT-LM load failed"))) {
                                Text("Remove")
                            }
                        }
                        Text("No API key or cloud AI provider is used. Your chat messages stay on this device. Internet is only needed to download the model.")
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showSettings = false }) { Text("Close") }
                }
            )
        }
        if (showWakeInfo) {
            AlertDialog(
                onDismissRequest = { showWakeInfo = false },
                title = { Text("Hey JARVIS") },
                text = { Text("A real offline Hey JARVIS wake-word engine is not included yet. Android requires a dedicated wake-word model and a foreground microphone service. The regular speech recognizer is not a reliable always-on wake-word detector. Push-to-talk works now; the default assistant can open JARVIS chat.") },
                confirmButton = { TextButton(onClick = { showWakeInfo = false }) { Text("OK") } }
            )
        }
    }
}

class JarvisNotificationListener : android.service.notification.NotificationListenerService() {
    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {
        if (sbn == null) return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && body.isBlank()) return
        JarvisNotificationStore.add("${sbn.packageName.substringAfterLast('.')}: ${(title + " " + body).trim()}".take(240))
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
