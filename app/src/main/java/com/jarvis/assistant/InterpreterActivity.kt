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

private fun detectCommonTranslationSourceCode(text: String): String? {
    val hasArabicScript = text.any { it.code in 0x0600..0x06FF }
    val hasLatinScript = text.any {
        it.code in 0x0041..0x005A || it.code in 0x0061..0x007A
    }
    val hasPersianSpecificLetter = text.any {
        it.code in setOf(0x067E, 0x0686, 0x0698, 0x06AF, 0x06A9, 0x06CC)
    }
    return when {
        hasPersianSpecificLetter -> "fa"
        hasArabicScript -> null
        hasLatinScript -> "en"
        else -> null
    }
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
                    onStart = { onTurn, status, error ->
                        startAutomaticConversation(onTurn, status, error)
                    },
                    onStop = { stopAudio() }
                )
            }
        }
    }

    private fun startAutomaticConversation(
        onTurn: InterpreterTurnCallback,
        status: InterpreterStatusCallback,
        error: InterpreterErrorCallback
    ) {
        onStatus = status
        onError = error

        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingConversationStart = {
                startAutomaticConversation(onTurn, status, error)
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
        partnerLanguage = defaultPartnerLanguage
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

                        status("Translating automatically…")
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
        val fastSourceCode = detectCommonTranslationSourceCode(phrase)
        if (fastSourceCode != null) {
            val source = if (fastSourceCode == "fa") defaultPartnerLanguage else englishLanguage
            val target = if (fastSourceCode == "fa") englishLanguage else currentPartner
            val targetStyle = if (target.whisperCode == "fa") {
                "Use natural Afghan Dari wording and Persian script, not Latin transliteration."
            } else {
                "Use natural, everyday English."
            }
            val instruction = """
                You are JARVIS's fast, accurate translation engine.
                Translate the transcript from ${source.name} into ${target.name}.
                Preserve the exact meaning, names, numbers, questions, politeness, and tone.
                Do not answer the speaker or add explanations, labels, or quotation marks.
                $targetStyle
                Return only the translated text.
                Transcript:
                $phrase
            """.trimIndent()
            val translation = CloudAiClient.reply(
                instruction, emptyList(), "under18", responseMode = "translation"
            ).trim()
            if (translation.isBlank() || translation.length > 2_500) {
                throw IllegalStateException("The translation was empty or too long. Please try again.")
            }
            if (target.whisperCode == "fa" && !containsPersianScript(translation)) {
                throw IllegalStateException("JARVIS received the translation but not in Persian script. Please retry.")
            }
            if (fastSourceCode != "en") {
                partnerLanguage = interpreterLanguageForCode(fastSourceCode, source.name)
            }
            sessionHistory.add(("[" + source.name + "] " + phrase) to ("[" + target.name + "] " + translation))
            while (sessionHistory.size > 12) sessionHistory.removeAt(0)
            return AutoTranslation(source, target, translation)
        }
        val history = sessionHistory.takeLast(5).joinToString("\n") { pair ->
            "Earlier source: " + pair.first + "\nEarlier translation: " + pair.second
        }
        val instructionTemplate = """
            You are the language detector and two-way interpreter inside JARVIS.
            The input is a speech transcript. Detect the language from the transcript itself, not from the user's identity or assumptions.
            Identify the main language actually spoken. Use its ISO 639-1 two-letter code when possible.
            Current conversation partner language: __PARTNER_NAME__ (__PARTNER_CODE__).
            Translation direction:
            - If the source language is English (en), translate into the current conversation partner language.
            - If the source language is not English, translate into English. Treat that detected non-English language as the partner language for the next English turn.
            - For Persian or Dari (fa), use natural Afghan Dari wording when fa is the target. Preserve the speaker's regional wording when fa is the source.
            Preserve meaning, names, numbers, questions, politeness, and tone. Do not answer the speaker, summarize, or add commentary.
            If the transcript is too short or ambiguous to identify reliably, return {"error":"uncertain_language"}.
            Recent conversation context:
            __HISTORY__
            Transcript:
            __PHRASE__

            Return exactly one JSON object and nothing else:
            {"source_language_code":"fa","source_language_name":"Persian or Dari","target_language_code":"en","translation":"translated sentence"}
            Use the actual detected language and correct target code. Do not wrap the JSON in Markdown.
        """.trimIndent()
        val instruction = instructionTemplate
            .replace("__PARTNER_NAME__", currentPartner.name)
            .replace("__PARTNER_CODE__", currentPartner.whisperCode)
            .replace("__HISTORY__", history.ifBlank { "No earlier turns." })
            .replace("__PHRASE__", phrase)

        val raw = CloudAiClient.reply(instruction, emptyList(), "under18")
        val data = parseInterpreterJson(raw)
        if (data.optString("error").isNotBlank()) {
            throw IllegalStateException("JARVIS could not identify that language clearly. Please say a longer sentence.")
        }

        val sourceCode = normalizeInterpreterLanguageCode(data.optString("source_language_code"))
        if (!Regex("^[a-z]{2,3}$").matches(sourceCode)) {
            throw IllegalStateException("JARVIS could not identify the spoken language. Please try a longer sentence.")
        }

        val sourceName = data.optString("source_language_name").trim()
        val source = if (sourceCode == "fa") {
            InterpreterLanguage("Persian / Dari", "fa-AF", "fa")
        } else {
            interpreterLanguageForCode(sourceCode, sourceName)
        }
        val target = if (sourceCode == "en") currentPartner else englishLanguage
        val returnedTargetCode = normalizeInterpreterLanguageCode(data.optString("target_language_code"))
        if (returnedTargetCode != target.whisperCode) {
            throw IllegalStateException("JARVIS detected the language but could not confirm the translation direction. Please try again.")
        }

        val translation = data.optString("translation").trim()
        if (translation.isBlank() || translation.length > 2_500) {
            throw IllegalStateException("The translation was empty or too long. Please try again.")
        }

        if (sourceCode != "en") {
            partnerLanguage = interpreterLanguageForCode(sourceCode, sourceName)
        }
        sessionHistory.add(("[" + source.name + "] " + phrase) to ("[" + target.name + "] " + translation))
        while (sessionHistory.size > 12) sessionHistory.removeAt(0)
        return AutoTranslation(source, target, translation)
    }

    private suspend fun speakAndWait(text: String, language: InterpreterLanguage) {
        try {
            val audio = CloudAiClient.synthesizeSpeech(text, speed = 1.15f)
            if (cloudSpeechPlayer.play(audio)) return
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
    onStart: (InterpreterTurnCallback, InterpreterStatusCallback, InterpreterErrorCallback) -> Unit,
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
                    "Starts with English ↔ Afghan Dari. If another non-English language is detected, JARVIS switches the conversation pair automatically.",
                    color = Color(0xFFB3C4D0),
                    fontSize = 12.sp
                )
                Button(
                    onClick = {
                        error = ""
                        running = true
                        onStart(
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
