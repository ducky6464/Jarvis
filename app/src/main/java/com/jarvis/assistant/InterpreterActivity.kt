package com.jarvis.assistant

import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
    val sourceText: String,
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

private val englishLanguage = InterpreterLanguage("English", "en-GB", "en")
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
    private var dictationJob: Job? = null
    private var pendingDictation: (() -> Unit)? = null
    private var pendingDictationFailure: ((String) -> Unit)? = null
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
                SelectionContainer {
                    InterpreterScreen(
                    onStart = { partnerLanguageName, speakTranslations, onTurn, status, error ->
                        startAutomaticConversation(partnerLanguageName, speakTranslations, onTurn, status, error)
                    },
                    onDictate = { success, failure -> beginQuickDictation(success, failure) },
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
    }

    private fun startAutomaticConversation(
        partnerLanguageName: String,
        speakTranslations: Boolean,
        onTurn: InterpreterTurnCallback,
        status: InterpreterStatusCallback,
        error: InterpreterErrorCallback
    ) {
        onStatus = status
        onError = error

        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingConversationStart = {
                startAutomaticConversation(partnerLanguageName, speakTranslations, onTurn, status, error)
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
        // If the selected partner language has no installed TTS voice, keep translating
        // as text and automatically stop retrying speech on every turn.
        var canSpeakTranslations = speakTranslations

        captureJob = activityScope.launch {
            try {
                while (isActive && generation == interpreterGeneration) {
                    try {
                        status("Listening • speak naturally in either language")
                        val wav = JarvisAudioCapture.captureTurn(this@InterpreterActivity) ?: continue

                        status("Translating speech…")
                        val result = detectAndTranslate(wav)
                        if (result.sourceText.isBlank()) continue
                        onTurn(result.source.name, result.sourceText, result.target.name, result.text)

                        if (canSpeakTranslations) {
                            status("Translation ready • speaking " + result.target.name)
                            try {
                                speakWithAndroidVoiceAndWait(result.text, result.target)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (voiceFailure: Exception) {
                                canSpeakTranslations = false
                                android.util.Log.w("JARVIS_TRANSLATOR", "Local speech is unavailable for " + result.target.name + "; continuing with text only", voiceFailure)
                                status("Translation ready • text only (no installed " + result.target.name + " voice)")
                            }
                        } else {
                            status("Translation ready • read the text below")
                        }
                        delay(300)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        JarvisErrorReporter.report(
                            this@InterpreterActivity,
                            "Live translator",
                            failure,
                            "Check the live-translation Worker, Whisper, xKiro model access, and network connection.",
                            stage = "translation_turn"
                        )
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

    private suspend fun detectAndTranslate(audioWav: ByteArray): AutoTranslation {
        val currentPartner = partnerLanguage
        val translated = CloudAiClient.translateVoiceTurn(audioWav, currentPartner.name)
        val sourceCode = normalizeInterpreterLanguageCode(translated.sourceLanguageCode)
        if (!Regex("^[a-z]{2,3}$").matches(sourceCode) ||
            !Locale.getISOLanguages().contains(sourceCode)
        ) {
            throw IllegalStateException("JARVIS could not identify the spoken language. Please try a longer sentence.")
        }

        val source = if (sourceCode == "fa") {
            currentPartner.takeIf { it.whisperCode == "fa" }
                ?: InterpreterLanguage("Persian / Dari", "fa-AF", "fa")
        } else {
            interpreterLanguageForCode(sourceCode, translated.sourceLanguageName)
        }
        val target = if (sourceCode == "en") currentPartner else englishLanguage
        val translation = translated.translation.trim()
        if (translation.isBlank() || translation.length > 2_500) {
            throw IllegalStateException("The translation was empty or too long. Please try again.")
        }
        if (target.whisperCode == "fa" && !containsPersianScript(translation)) {
            throw IllegalStateException("The translation was not returned in Persian script. Please retry.")
        }

        sessionHistory.add(
            ("[" + source.name + "] " + translated.sourceText) to
                ("[" + target.name + "] " + translation)
        )
        while (sessionHistory.size > 12) sessionHistory.removeAt(0)
        return AutoTranslation(source, target, translated.sourceText, translation)
    }

    private suspend fun speakWithAndroidVoiceAndWait(text: String, language: InterpreterLanguage) {
        val engine = tts ?: throw IllegalStateException("The Android speech service is not ready.")
        var waitMs = 0
        while (!ttsReady && waitMs < 3_000) {
            delay(100)
            waitMs += 100
        }
        if (!ttsReady) throw IllegalStateException("The Android speech service is still loading.")

        val locale = listOf(
            Locale.forLanguageTag(language.tag),
            Locale.forLanguageTag(language.whisperCode)
        ).distinct().firstOrNull { candidate ->
            candidate.language.isNotBlank() &&
                engine.isLanguageAvailable(candidate) >= TextToSpeech.LANG_AVAILABLE
        } ?: throw IllegalStateException("No installed " + language.name + " voice is available on this phone.")
        if (engine.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
            throw IllegalStateException("The installed " + language.name + " voice could not be selected.")
        }
        engine.setSpeechRate(0.95f)
        engine.setPitch(1.0f)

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

    private fun beginQuickDictation(onSuccess: (String) -> Unit, onFailure: (String) -> Unit) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingDictationFailure = onFailure
            pendingDictation = { beginQuickDictation(onSuccess, onFailure) }
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 7301)
            return
        }

        dictationJob?.cancel()
        dictationJob = activityScope.launch {
            try {
                val wav = JarvisAudioCapture.captureTurn(this@InterpreterActivity)
                    ?: throw IllegalStateException("I didn't hear speech. Tap Speak to type and try again.")
                // No language is forced here. Whisper detects spoken English, Farsi/Dari,
                // and other supported languages automatically, including varied accents.
                val transcript = CloudAiClient.transcribeWav(wav, languageCode = null).trim()
                if (transcript.isBlank()) throw IllegalStateException("No words were recognized. Please speak a full sentence.")
                onSuccess(transcript)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onFailure(failure.message ?: "Voice typing failed. Please try again.")
            } finally {
                dictationJob = null
            }
        }
    }

    private fun stopAudio(notify: Boolean = true) {
        interpreterGeneration++
        pendingConversationStart = null
        captureJob?.cancel()
        captureJob = null
        dictationJob?.cancel()
        dictationJob = null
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
        val pendingDictationAction = pendingDictation
        val pendingDictationError = pendingDictationFailure
        pendingDictation = null
        pendingDictationFailure = null
        val pending = pendingConversationStart
        pendingConversationStart = null
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            when {
                pendingDictationAction != null -> pendingDictationAction.invoke()
                else -> pending?.invoke()
            }
        } else {
            pendingDictationError?.invoke("Microphone permission is required for voice typing.")
            if (pendingDictationAction == null) {
                onError?.invoke("Microphone permission is required for live translation.")
                onStatus?.invoke("Ready")
            }
        }
    }

    override fun onDestroy() {
        stopAudio()
        dictationJob?.cancel()
        pendingDictation = null
        pendingDictationFailure = null
        tts?.shutdown()
        tts = null
        activityScope.cancel()
        super.onDestroy()
    }
}

@Composable
private fun JarvisTranslatorCore(active: Boolean, processing: Boolean, status: String) {
    val transition = rememberInfiniteTransition(label = "jarvis-translator-core")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(8_000, easing = LinearEasing)),
        label = "rotation"
    )
    val counterRotation by transition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(13_000, easing = LinearEasing)),
        label = "counter-rotation"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.80f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            tween(if (processing) 520 else 1_450, easing = LinearEasing),
            RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val glow = if (active) InterpreterCyan else Color(0xFF3A6861)
    Column(
        Modifier.fillMaxWidth()
            .background(
                androidx.compose.ui.graphics.Brush.radialGradient(
                    colors = listOf(Color(0xFF15352D), Color(0xFF091C18), Color(0xFF071512))
                ),
                RoundedCornerShape(26.dp)
            )
            .border(1.dp, Color(0x553DD9A4), RoundedCornerShape(26.dp))
            .padding(vertical = 17.dp, horizontal = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Canvas(Modifier.size(184.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val base = size.minDimension * 0.29f
            drawCircle(glow.copy(alpha = if (active) 0.10f else 0.035f), radius = base * 1.82f * pulse, center = center)
            drawCircle(glow.copy(alpha = 0.12f), radius = base * 1.58f, center = center)
            drawCircle(glow.copy(alpha = 0.38f), radius = base * 1.44f, center = center, style = Stroke(width = 1.2.dp.toPx()))
            drawCircle(glow.copy(alpha = 0.23f), radius = base * 1.16f, center = center, style = Stroke(width = 1.dp.toPx()))

            for (index in 0 until 36) {
                val angle = Math.toRadians((index * 10.0 + rotation).toDouble())
                val inner = base * if (index % 3 == 0) 1.28f else 1.35f
                val outer = base * if (index % 3 == 0) 1.54f else 1.45f
                val start = Offset(
                    center.x + kotlin.math.cos(angle).toFloat() * inner,
                    center.y + kotlin.math.sin(angle).toFloat() * inner
                )
                val finish = Offset(
                    center.x + kotlin.math.cos(angle).toFloat() * outer,
                    center.y + kotlin.math.sin(angle).toFloat() * outer
                )
                drawLine(glow.copy(alpha = if (index % 3 == 0) 0.46f else 0.16f), start, finish, strokeWidth = 1.dp.toPx())
                val radius = base * if (index % 4 == 0) 1.62f else 1.52f
                val dot = Offset(
                    center.x + kotlin.math.cos(angle).toFloat() * radius,
                    center.y + kotlin.math.sin(angle).toFloat() * radius
                )
                drawCircle(glow.copy(alpha = if (index % 4 == 0) 0.95f else 0.34f), (if (index % 4 == 0) 2.1f else 1.1f).dp.toPx(), dot)
            }

            for (index in 0 until 3) {
                val radius = base * (0.88f + index * 0.22f)
                drawArc(
                    color = glow.copy(alpha = 0.72f - index * 0.12f),
                    startAngle = rotation * (if (index % 2 == 0) 1f else -0.72f) + index * 73f,
                    sweepAngle = 92f + index * 18f,
                    useCenter = false,
                    topLeft = Offset(center.x - radius, center.y - radius),
                    size = androidx.compose.ui.geometry.Size(radius * 2f, radius * 2f),
                    style = Stroke(width = (2.2f - index * 0.45f).dp.toPx())
                )
            }

            for (index in 0 until 12) {
                val angle = Math.toRadians((index * 30.0 + counterRotation).toDouble())
                val radius = base * 0.73f
                val point = Offset(
                    center.x + kotlin.math.cos(angle).toFloat() * radius,
                    center.y + kotlin.math.sin(angle).toFloat() * radius
                )
                drawCircle(glow.copy(alpha = 0.52f), 1.3.dp.toPx(), point)
            }
            drawCircle(glow.copy(alpha = 0.16f), radius = base * pulse, center = center)
            drawCircle(glow.copy(alpha = 0.82f), radius = base * 0.68f, center = center, style = Stroke(width = 2.dp.toPx()))
            drawCircle(glow.copy(alpha = 0.24f), radius = base * 0.48f, center = center)
            drawCircle(glow, radius = base * 0.15f * pulse, center = center)
            drawCircle(Color.White.copy(alpha = if (active) 0.78f else 0.24f), radius = base * 0.045f, center = center)
        }
        Text(
            if (!active) "TRANSLATION CORE STANDBY" else if (processing) "PROCESSING VOICE SIGNAL" else "LIVE TRANSLATION CHANNEL",
            color = glow,
            fontSize = 10.sp,
            letterSpacing = 1.7.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            status,
            color = Color(0xFFB4C9C3),
            fontSize = 12.sp
        )
    }
}

@Composable
private fun InterpreterScreen(
    onStart: (String, Boolean, InterpreterTurnCallback, InterpreterStatusCallback, InterpreterErrorCallback) -> Unit,
    onDictate: ((String) -> Unit, (String) -> Unit) -> Unit,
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
    var speakTranslations by remember { mutableStateOf(false) }
    var quickDictating by remember { mutableStateOf(false) }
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
        Text("J A R V I S  /  L I V E SYSTEM", color = InterpreterCyan, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        Text("UNIVERSAL TRANSLATOR", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "REAL-TIME • TWO-WAY • AUTOMATIC LANGUAGE DETECTION",
            color = Color(0xFF8FAFA8),
            fontSize = 10.sp,
            letterSpacing = 1.sp
        )
        JarvisTranslatorCore(
            active = running,
            processing = status.contains("translat", ignoreCase = true) ||
                status.contains("recogniz", ignoreCase = true) ||
                status.contains("identif", ignoreCase = true) ||
                status.contains("speaking", ignoreCase = true),
            status = status
        )

        Card(colors = CardDefaults.cardColors(containerColor = InterpreterPanel), shape = RoundedCornerShape(22.dp)) {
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Speak translations aloud", color = Color.White, fontSize = 13.sp)
                        Text("Off by default. Read every translation on screen.", color = Color(0xFF9CB3C3), fontSize = 10.sp)
                    }
                    Switch(checked = speakTranslations, onCheckedChange = { speakTranslations = it })
                }
                Button(
                    onClick = {
                        error = ""
                        running = true
                        onStart(
                            selectedPartnerLanguage,
                            speakTranslations,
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
                Text("SYSTEM STATUS  /  " + status.uppercase(), color = InterpreterCyan, fontSize = 11.sp, letterSpacing = 0.7.sp)
                if (error.isNotBlank()) Text(
                    error,
                    color = Color(0xFFFFC2A8),
                    fontSize = 11.sp
                )
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = InterpreterPanel), shape = RoundedCornerShape(18.dp)) {
            Column(
                Modifier.fillMaxWidth().padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("QUICK TEXT TRANSLATION", color = InterpreterCyan, fontSize = 11.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
                Text("Type or speak the words you want translated. Voice typing detects the spoken language automatically.", color = Color(0xFFB3C4D0), fontSize = 12.sp)
                OutlinedTextField(
                    value = quickSourceText,
                    onValueChange = { quickSourceText = it.take(2500) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Text to translate") },
                    minLines = 3,
                    maxLines = 6
                )
                OutlinedButton(
                    onClick = {
                        quickDictating = true
                        quickTranslationError = ""
                        onDictate(
                            { words ->
                                quickSourceText = if (quickSourceText.isBlank()) words else quickSourceText.trimEnd() + " " + words
                                quickDictating = false
                            },
                            { message ->
                                quickTranslationError = message
                                quickDictating = false
                            }
                        )
                    },
                    enabled = !quickDictating,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (quickDictating) "LISTENING • SPEAK NOW" else "SPEAK TO TYPE")
                }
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
                Text(targetText.ifBlank { "The translation will appear here as readable text." }, color = Color.White, fontSize = 17.sp)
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
