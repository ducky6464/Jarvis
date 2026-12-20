package com.jarvis.assistant

import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val InterpreterCyan = Color(0xFF75E8B2)
private val InterpreterDark = Color(0xFF071512)
private val InterpreterPanel = Color(0xFF0D211B)

private data class InterpreterLanguage(
    val name: String,
    val tag: String,
    val whisperCode: String
)

private data class AutoTranslation(
    val source: InterpreterLanguage,
    val target: InterpreterLanguage,
    val text: String
)

private data class InterpreterTurn(
    val sourceLanguage: String,
    val sourceText: String,
    val targetLanguage: String,
    val targetText: String
)

private typealias InterpreterTurnCallback = (String, String, String, String) -> Unit
private typealias InterpreterStatusCallback = (String) -> Unit
private typealias InterpreterErrorCallback = (String) -> Unit

private val englishLanguage = InterpreterLanguage("English", "en-US", "en")
private val defaultPartnerLanguage = InterpreterLanguage("Afghan Dari", "fa-AF", "fa")

private fun normalizeInterpreterLanguageCode(value: String): String {
    val raw = value.trim().lowercase(Locale.ROOT)
        .replace('_', '-')
        .substringBefore('-')
    return when (raw) {
        "eng" -> "en"
        "fas", "per", "prs", "pes" -> "fa"
        "spa" -> "es"
        "ara" -> "ar"
        "urd" -> "ur"
        "hin" -> "hi"
        "pus" -> "ps"
        "fra" -> "fr"
        "deu", "ger" -> "de"
        "rus" -> "ru"
        "zho", "chi" -> "zh"
        "jpn" -> "ja"
        "por" -> "pt"
        else -> raw
    }
}

private fun interpreterLanguageForName(value: String): InterpreterLanguage {
    return when (value.trim().lowercase(Locale.ROOT)) {
        "afghan dari", "dari" -> defaultPartnerLanguage
        "farsi", "persian", "iranian farsi" -> InterpreterLanguage("Farsi", "fa-IR", "fa")
        "arabic" -> InterpreterLanguage("Arabic", "ar-SA", "ar")
        "spanish" -> InterpreterLanguage("Spanish", "es-ES", "es")
        "french" -> InterpreterLanguage("French", "fr-FR", "fr")
        "urdu" -> InterpreterLanguage("Urdu", "ur-PK", "ur")
        "hindi" -> InterpreterLanguage("Hindi", "hi-IN", "hi")
        "pashto" -> InterpreterLanguage("Pashto", "ps-AF", "ps")
        "german" -> InterpreterLanguage("German", "de-DE", "de")
        "chinese" -> InterpreterLanguage("Chinese", "zh-CN", "zh")
        "japanese" -> InterpreterLanguage("Japanese", "ja-JP", "ja")
        "russian" -> InterpreterLanguage("Russian", "ru-RU", "ru")
        "turkish" -> InterpreterLanguage("Turkish", "tr-TR", "tr")
        "portuguese" -> InterpreterLanguage("Portuguese", "pt-PT", "pt")
        else -> {
            val code = normalizeInterpreterLanguageCode(value)
            require(Regex("^[a-z]{2,3}$").matches(code) && Locale.getISOLanguages().contains(code)) {
                "Choose a supported language name, such as Afghan Dari, Farsi, Arabic, Spanish, or French."
            }
            interpreterLanguageForCode(code)
        }
    }
}
private fun interpreterLanguageForCode(codeValue: String, detectedName: String = ""): InterpreterLanguage {
    val code = normalizeInterpreterLanguageCode(codeValue)
    if (code == "en") return englishLanguage
    if (code == "fa") return defaultPartnerLanguage
    val localeName = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
    val name = detectedName.trim().takeIf { it.isNotBlank() && it.length <= 50 }
        ?: localeName.takeIf { it.isNotBlank() && !it.equals(code, ignoreCase = true) }
        ?: code.uppercase(Locale.ROOT)
    return InterpreterLanguage(name, code, code)
}

private fun parseInterpreterJson(raw: String): JSONObject {
    val start = raw.indexOf('{')
    val end = raw.lastIndexOf('}')
    if (start < 0 || end <= start) {
        throw IllegalStateException("JARVIS could not read the language detection result. Please say a full sentence again.")
    }
    return JSONObject(raw.substring(start, end + 1))
}

private fun containsPersianScript(text: String): Boolean =
    text.any { it.code in 0x0600..0x06FF }

class InterpreterActivity : ComponentActivity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var captureJob: Job? = null
    private val cloudSpeechPlayer by lazy(LazyThreadSafetyMode.NONE) { JarvisCloudSpeechPlayer(this) }
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var interpreterGeneration = 0
    private var partnerLanguage = defaultPartnerLanguage
    private var pendingConversationStart: (() -> Unit)? = null
    private val sessionHistory = mutableListOf<Pair<String, String>>()
    private var onStatus: InterpreterStatusCallback? = null
    private var onError: InterpreterErrorCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.language = Locale.US
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = InterpreterCyan,
                background = InterpreterDark,
                surface = InterpreterPanel
            )) {
                InterpreterScreen(
                    onStart = { partnerLanguageName, onTurn, status, error ->
                        startAutomaticConversation(partnerLanguageName, onTurn, status, error)
                    },
                    onTranslateText = { text, targetLanguage, onSuccess, onFailure ->
                        activityScope.launch {
                            try {
                                onSuccess(CloudAiClient.translateText(text, targetLanguage))
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                onFailure(failure.message ?: "JARVIS could not translate that text.")
                            }
                        }
                    },
                    onStop = { stopAudio() }
                )
            }
        }
    }

    private fun startAutomaticConversation(
        partnerLanguageName: String,
        onTurn: InterpreterTurnCallback,
        status: InterpreterStatusCallback,
        error: InterpreterErrorCallback
    ) {
        onStatus = status
        onError = error

        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingConversationStart = {
                startAutomaticConversation(partnerLanguageName, onTurn, status, error)
            }
            status("Allow microphone access to start the live translator.")
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 7301)
            return
        }

        stopAudio(notify = false)
        onStatus = status
        onError = error
        pendingConversationStart = null
        sessionHistory.clear()
        partnerLanguage = interpreterLanguageForName(partnerLanguageName)
        val generation = interpreterGeneration

        captureJob = activityScope.launch {
            try {
                while (isActive && generation == interpreterGeneration) {
                    try {
                        status("Listening • speak naturally in either language")
                        val wav = JarvisAudioCapture.captureTurn(this@InterpreterActivity) ?: continue

                        status("Recognizing speech and detecting its language…")
                        val phrase = CloudAiClient.transcribeWav(wav, languageCode = null)
                        if (phrase.isBlank()) continue

                        status("Identifying language and translating…")
                        val result = detectAndTranslate(phrase)
                        onTurn(result.source.name, phrase, result.target.name, result.text)

                        status("Speaking " + result.target.name + "…")
                        try {
                            speakAndWait(result.text, result.target)
                            delay(300)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (voiceFailure: Exception) {
                            error("The translation is shown, but this phone could not speak " +
                                result.target.name + ": " + (voiceFailure.message ?: "no compatible voice is installed") + ".")
                            delay(500)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        error(failure.message ?: "JARVIS could not translate that turn. Please try speaking again.")
                        status("Listening again • no button needed")
                        delay(700)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                if (generation == interpreterGeneration) {
                    captureJob = null
                    status("Stopped")
                }
            }
        }
    }

    private suspend fun detectAndTranslate(phrase: String): AutoTranslation {
        val currentPartner = partnerLanguage
        val history = sessionHistory.takeLast(5).joinToString("\n") { turn ->
            "Earlier source: ${turn.first}\nEarlier translation: ${turn.second}"
        }
        val detectionPrompt = """
            You are JARVIS's language-identification engine.
            Detect the actual language spoken in the transcript below. Do not infer it from the user, accent, location, or conversation partner.
            Return the ISO 639-1 two-letter language code and its English language name.
            Current translation partner language: ${currentPartner.name} (${currentPartner.whisperCode}).
            Use the following direction after detection:
            - English (en) should translate into the current partner language.
            - Any other detected language should translate into English.
            If the language is genuinely unclear, return {"error":"uncertain_language"}.
            Recent transcript context:
            ${history.ifBlank { "No earlier turns." }}
            Exact transcript:
            ${phrase}
            
            Return exactly one JSON object, with no Markdown:
            {"source_language_code":"fr","source_language_name":"French"}
        """.trimIndent()
        val detection = CloudAiClient.replyWithTools(
            message = detectionPrompt,
            history = emptyList(),
            ageGroup = "under18",
            toolMessages = org.json.JSONArray(),
            allowTools = false
        )
        val data = parseInterpreterJson(detection.reply)
        if (data.optString("error").isNotBlank()) {
            throw IllegalStateException("JARVIS could not identify that language clearly. Please say a longer sentence.")
        }

        val sourceCode = normalizeInterpreterLanguageCode(data.optString("source_language_code"))
        if (!Regex("^[a-z]{2,3}$").matches(sourceCode) ||
            !Locale.getISOLanguages().contains(sourceCode)
        ) {
            throw IllegalStateException("JARVIS could not identify a supported language. Please try again.")
        }

        val sourceName = data.optString("source_language_name").trim()
        val source = if (sourceCode == "fa") {
            InterpreterLanguage("Persian / Dari", "fa-AF", "fa")
        } else {
            interpreterLanguageForCode(sourceCode, sourceName)
        }
        val target = if (sourceCode == "en") currentPartner else englishLanguage
        val translation = CloudAiClient.translateText(
            text = phrase,
            targetLanguage = target.name,
            sourceLanguage = source.name,
            ageGroup = "under18"
        ).trim()

        if (translation.isBlank() || translation.length > 2_500) {
            throw IllegalStateException("The translation was empty or too long. Please try again.")
        }
        if (target.whisperCode == "fa" && !containsPersianScript(translation)) {
            throw IllegalStateException("JARVIS received the translation but not in Persian script. Please retry.")
        }

        if (sourceCode != "en") partnerLanguage = source
        sessionHistory.add(
            ("[" + source.name + "] " + phrase) to
                ("[" + target.name + "] " + translation)
        )
        while (sessionHistory.size > 12) sessionHistory.removeAt(0)
        return AutoTranslation(source, target, translation)
    }

    private suspend fun speakAndWait(text: String, language: InterpreterLanguage) {
        try {
            val audio = CloudAiClient.synthesizeSpeech(text)
            if (cloudSpeechPlayer.play(audio, speed = 1.15f)) return
            android.util.Log.w("JARVIS_TRANSLATOR", "Cloud voice playback failed; trying Android TTS.")
        } catch (cloudFailure: Exception) {
            if (cloudFailure is CancellationException) throw cloudFailure
            android.util.Log.w("JARVIS_TRANSLATOR", "Cloud voice generation failed; trying Android TTS.", cloudFailure)
        }
        speakWithAndroidVoiceAndWait(text, language)
    }

    private suspend fun speakWithAndroidVoiceAndWait(text: String, language: InterpreterLanguage) {
        val engine = tts ?: throw IllegalStateException("The Android speech service is not ready.")
        var waitMs = 0
        while (!ttsReady && waitMs < 3_000) {
            delay(100)
            waitMs += 100
        }
        if (!ttsReady) throw IllegalStateException("The Android speech service is still loading.")

        val locale = Locale.forLanguageTag(language.tag)
        if (engine.isLanguageAvailable(locale) < TextToSpeech.LANG_AVAILABLE ||
            engine.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
            throw IllegalStateException("No installed " + language.name + " voice is available on this phone.")
        }

        val utteranceId = "jarvis-interpreter-" + System.nanoTime()
        suspendCancellableCoroutine<Unit> { continuation ->
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit

                override fun onDone(id: String?) {
                    if (id == utteranceId && continuation.isActive) continuation.resume(Unit)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId && continuation.isActive) {
                        continuation.resumeWithException(IllegalStateException("Android could not play the " + language.name + " voice."))
                    }
                }

                override fun onError(id: String?, errorCode: Int) {
                    if (id == utteranceId && continuation.isActive) {
                        continuation.resumeWithException(IllegalStateException("Android could not play the " + language.name + " voice (error " + errorCode + ")."))
                    }
                }

                override fun onStop(id: String?, interrupted: Boolean) {
                    if (id == utteranceId && continuation.isActive) {
                        continuation.resumeWithException(CancellationException("Speech was stopped."))
                    }
                }
            })
            continuation.invokeOnCancellation { engine.stop() }
            val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (result != TextToSpeech.SUCCESS && continuation.isActive) {
                continuation.resumeWithException(IllegalStateException("Android rejected the " + language.name + " speech request."))
            }
        }
    }

    private fun stopAudio(notify: Boolean = true) {
        interpreterGeneration++
        pendingConversationStart = null
        captureJob?.cancel()
        captureJob = null
        cloudSpeechPlayer.stop()
        tts?.stop()
        if (notify) onStatus?.invoke("Stopped")
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 7301) return
        val pending = pendingConversationStart
        pendingConversationStart = null
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            pending?.invoke()
        } else {
            onError?.invoke("Microphone permission is required for live translation.")
            onStatus?.invoke("Ready")
        }
    }

    override fun onDestroy() {
        stopAudio()
        cloudSpeechPlayer.stop()
        tts?.shutdown()
        tts = null
        activityScope.cancel()
        super.onDestroy()
    }
}

@Composable
private fun InterpreterScreen(
    onStart: (String, InterpreterTurnCallback, InterpreterStatusCallback, InterpreterErrorCallback) -> Unit,
    onTranslateText: (String, String, (String) -> Unit, (String) -> Unit) -> Unit,
    onStop: () -> Unit
) {
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Ready") }
    var error by remember { mutableStateOf("") }
    var sourceLanguage by remember { mutableStateOf("Waiting for speech") }
    var sourceText by remember { mutableStateOf("") }
    var targetLanguage by remember { mutableStateOf("Translation") }
    var targetText by remember { mutableStateOf("") }
    var saveTranscript by remember { mutableStateOf(false) }
    var selectedPartnerLanguage by remember { mutableStateOf("Afghan Dari") }
    var showPartnerLanguageMenu by remember { mutableStateOf(false) }
    var quickSourceText by remember { mutableStateOf("") }
    var quickTargetLanguage by remember { mutableStateOf("Afghan Dari") }
    var quickTranslation by remember { mutableStateOf("") }
    var quickTranslationError by remember { mutableStateOf("") }
    var quickTranslationLoading by remember { mutableStateOf(false) }
    val transcript = remember { mutableStateListOf<Pair<String, String>>() }
    val recentTurns = remember { mutableStateListOf<InterpreterTurn>() }
    val saveTranscriptState = rememberUpdatedState(saveTranscript)
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("jarvis_interpreter", android.content.Context.MODE_PRIVATE) }

    LaunchedEffect(Unit) {
        val saved = prefs.getString("saved_transcript", null)
        if (!saved.isNullOrBlank()) {
            runCatching {
                val array = JSONArray(saved)
                for (index in 0 until array.length()) {
                    val row = array.getJSONObject(index)
                    transcript.add(row.optString("heard") to row.optString("translated"))
                }
            }
        }
    }

    fun persistTranscript() {
        val array = JSONArray()
        transcript.forEach { pair ->
            array.put(JSONObject().put("heard", pair.first).put("translated", pair.second))
        }
        prefs.edit().putString("saved_transcript", array.toString()).apply()
    }

    Column(
        Modifier.fillMaxSize()
            .background(InterpreterDark)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("JARVIS", color = InterpreterCyan, fontSize = 12.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Bold)
        Text("LIVE TRANSLATOR", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Text(
            "Hands-free, two-way translation. Speak normally and JARVIS will detect the language, translate, and speak it aloud.",
            color = Color(0xFFB3C4D0),
            fontSize = 13.sp
        )

        Card(colors = CardDefaults.cardColors(containerColor = InterpreterPanel), shape = RoundedCornerShape(18.dp)) {
            Column(
                Modifier.fillMaxWidth().padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("AUTOMATIC MODE", color = InterpreterCyan, fontSize = 11.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
                Text(
                    "English ↔ $selectedPartnerLanguage. JARVIS detects the spoken language and translates in the other direction automatically.",
                    color = Color(0xFFB3C4D0),
                    fontSize = 12.sp
                )
                Box(Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { showPartnerLanguageMenu = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("PARTNER LANGUAGE: $selectedPartnerLanguage")
                    }
                    DropdownMenu(
                        expanded = showPartnerLanguageMenu,
                        onDismissRequest = { showPartnerLanguageMenu = false }
                    ) {
                        listOf("Afghan Dari", "Farsi", "Arabic", "Spanish", "French", "Urdu", "Hindi", "Pashto", "German", "Chinese", "Japanese", "Russian", "Turkish", "Portuguese").forEach { language ->
                            DropdownMenuItem(
                                text = { Text(language) },
                                onClick = {
                                    selectedPartnerLanguage = language
                                    quickTargetLanguage = language
                                    showPartnerLanguageMenu = false
                                }
                            )
                        }
                    }
                }
                Button(
                    onClick = {
                        error = ""
                        running = true
                        onStart(
                            selectedPartnerLanguage,
                            { fromLanguage, heard, toLanguage, translated ->
                                sourceLanguage = fromLanguage
                                sourceText = heard
                                targetLanguage = toLanguage
                                targetText = translated
                                error = ""
                                if (recentTurns.size >= 8) recentTurns.removeAt(0)
                                recentTurns.add(InterpreterTurn(fromLanguage, heard, toLanguage, translated))
                                if (saveTranscriptState.value) {
                                    transcript.add(heard to translated)
                                    while (transcript.size > 100) transcript.removeAt(0)
                                    persistTranscript()
                                }
                            },
                            { newStatus ->
                                status = newStatus
                                if (newStatus == "Stopped" || newStatus == "Ready") running = false
                            },
                            { newError -> error = newError }
                        )
                    },
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    Text(if (running) "CONVERSATION ACTIVE" else "START CONVERSATION", fontWeight = FontWeight.Bold)
                }
                if (running) {
                    OutlinedButton(
                        onClick = {
                            onStop()
                            running = false
                            status = "Stopped"
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(13.dp)
                    ) {
                        Text("END CONVERSATION")
                    }
                }
                Text("Status: " + status, color = InterpreterCyan, fontSize = 12.sp)
                if (error.isNotBlank()) Text(error, color = Color(0xFFFFB4AB), fontSize = 12.sp)
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = InterpreterPanel), shape = RoundedCornerShape(18.dp)) {
            Column(
                Modifier.fillMaxWidth().padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("QUICK TEXT TRANSLATION", color = InterpreterCyan, fontSize = 11.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
                Text("Translate typed text without starting the microphone.", color = Color(0xFFB3C4D0), fontSize = 12.sp)
                OutlinedTextField(
                    value = quickSourceText,
                    onValueChange = { quickSourceText = it.take(2500) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Text to translate") },
                    minLines = 3,
                    maxLines = 6
                )
                OutlinedTextField(
                    value = quickTargetLanguage,
                    onValueChange = { quickTargetLanguage = it.take(100) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Translate into") },
                    singleLine = true
                )
                Button(
                    onClick = {
                        quickTranslation = ""
                        quickTranslationError = ""
                        quickTranslationLoading = true
                        onTranslateText(
                            quickSourceText,
                            quickTargetLanguage,
                            { result ->
                                quickTranslation = result
                                quickTranslationLoading = false
                            },
                            { message ->
                                quickTranslationError = message
                                quickTranslationLoading = false
                            }
                        )
                    },
                    enabled = quickSourceText.isNotBlank() && quickTargetLanguage.isNotBlank() && !quickTranslationLoading,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (quickTranslationLoading) "TRANSLATING…" else "TRANSLATE TEXT", fontWeight = FontWeight.Bold)
                }
                if (quickTranslation.isNotBlank()) {
                    HorizontalDivider(color = Color(0xFF2B4355))
                    Text("TRANSLATION", color = InterpreterCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(quickTranslation, color = Color.White, fontSize = 16.sp)
                }
                if (quickTranslationError.isNotBlank()) {
                    Text(quickTranslationError, color = Color(0xFFFFB4AB), fontSize = 12.sp)
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = InterpreterPanel), shape = RoundedCornerShape(18.dp)) {
            Column(
                Modifier.fillMaxWidth().padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("LATEST CONVERSATION", color = InterpreterCyan, fontSize = 11.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
                Text("DETECTED: " + sourceLanguage, color = Color(0xFF9CB3C3), fontSize = 10.sp)
                Text(sourceText.ifBlank { "JARVIS will show the recognized speech here." }, color = Color.White, fontSize = 15.sp)
                HorizontalDivider(color = Color(0xFF2B4355))
                Text("TRANSLATION • " + targetLanguage, color = InterpreterCyan, fontSize = 10.sp)
                Text(targetText.ifBlank { "The translation will appear here and play aloud automatically." }, color = Color.White, fontSize = 17.sp)
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = InterpreterPanel), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = saveTranscript, onCheckedChange = { saveTranscript = it })
                    Text("Save transcript on this phone", color = Color.White, fontSize = 12.sp)
                }
                Text(
                    "Saving is off by default. Ask everyone before saving a conversation.",
                    color = Color(0xFF9CB3C3),
                    fontSize = 10.sp
                )
                if (recentTurns.isNotEmpty()) {
                    Text("RECENT TURNS", color = InterpreterCyan, modifier = Modifier.padding(top = 8.dp))
                    recentTurns.forEachIndexed { index, turn ->
                        Text(
                            (index + 1).toString() + ". " + turn.sourceLanguage + ": " + turn.sourceText,
                            color = Color.White,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                        Text(turn.targetLanguage + ": " + turn.targetText, color = Color(0xFFB8DCE8))
                    }
                }
                if (transcript.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            transcript.clear()
                            recentTurns.clear()
                            prefs.edit().remove("saved_transcript").apply()
                            sourceText = ""
                            targetText = ""
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("CLEAR SAVED TRANSCRIPT")
                    }
                }
            }
        }
    }
}
