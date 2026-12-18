package com.jarvis.assistant

import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

private val InterpreterCyan = Color(0xFF75E8B2)
private val InterpreterDark = Color(0xFF071512)
private val InterpreterPanel = Color(0xFF0D211B)

private data class InterpreterLanguage(
    val name: String,
    val tag: String,
    val whisperCode: String,
    val dialectHint: String = ""
)

private val interpreterLanguages = listOf(
    InterpreterLanguage("English", "en-US", "en"),
    InterpreterLanguage("Persian (General)", "fa", "fa"),
    InterpreterLanguage("Iranian Farsi", "fa-IR", "fa", "iranian_persian"),
    InterpreterLanguage("Afghan Dari", "fa-AF", "fa", "afghan_dari"),
    InterpreterLanguage("Spanish", "es-ES", "es"),
    InterpreterLanguage("Arabic", "ar-SA", "ar"),
    InterpreterLanguage("Urdu", "ur-PK", "ur"),
    InterpreterLanguage("Hindi", "hi-IN", "hi"),
    InterpreterLanguage("Pashto", "ps-AF", "ps"),
    InterpreterLanguage("French", "fr-FR", "fr"),
    InterpreterLanguage("German", "de-DE", "de"),
    InterpreterLanguage("Russian", "ru-RU", "ru"),
    InterpreterLanguage("Chinese", "zh-CN", "zh"),
    InterpreterLanguage("Japanese", "ja-JP", "ja"),
    InterpreterLanguage("Turkish", "tr-TR", "tr"),
    InterpreterLanguage("Italian", "it-IT", "it"),
    InterpreterLanguage("Portuguese", "pt-PT", "pt"),
    InterpreterLanguage("Afrikaans", "af-ZA", "af"),
    InterpreterLanguage("Amharic", "am-ET", "am"),
    InterpreterLanguage("Assamese", "as-IN", "as"),
    InterpreterLanguage("Azerbaijani", "az-AZ", "az"),
    InterpreterLanguage("Bashkir", "ba", "ba"),
    InterpreterLanguage("Belarusian", "be-BY", "be"),
    InterpreterLanguage("Bulgarian", "bg-BG", "bg"),
    InterpreterLanguage("Tibetan", "bo-CN", "bo"),
    InterpreterLanguage("Breton", "br", "br"),
    InterpreterLanguage("Bosnian", "bs-BA", "bs"),
    InterpreterLanguage("Catalan", "ca-ES", "ca"),
    InterpreterLanguage("Welsh", "cy-GB", "cy"),
    InterpreterLanguage("Danish", "da-DK", "da"),
    InterpreterLanguage("Estonian", "et-EE", "et"),
    InterpreterLanguage("Basque", "eu-ES", "eu"),
    InterpreterLanguage("Finnish", "fi-FI", "fi"),
    InterpreterLanguage("Faroese", "fo-FO", "fo"),
    InterpreterLanguage("Galician", "gl-ES", "gl"),
    InterpreterLanguage("Gujarati", "gu-IN", "gu"),
    InterpreterLanguage("Hausa", "ha-NG", "ha"),
    InterpreterLanguage("Hawaiian", "haw", "haw"),
    InterpreterLanguage("Hebrew", "he-IL", "he"),
    InterpreterLanguage("Croatian", "hr-HR", "hr"),
    InterpreterLanguage("Haitian Creole", "ht-HT", "ht"),
    InterpreterLanguage("Armenian", "hy-AM", "hy"),
    InterpreterLanguage("Icelandic", "is-IS", "is"),
    InterpreterLanguage("Javanese", "jw-ID", "jw"),
    InterpreterLanguage("Georgian", "ka-GE", "ka"),
    InterpreterLanguage("Kazakh", "kk-KZ", "kk"),
    InterpreterLanguage("Khmer", "km-KH", "km"),
    InterpreterLanguage("Kannada", "kn-IN", "kn"),
    InterpreterLanguage("Latin", "la", "la"),
    InterpreterLanguage("Luxembourgish", "lb-LU", "lb"),
    InterpreterLanguage("Lingala", "ln", "ln"),
    InterpreterLanguage("Lao", "lo-LA", "lo"),
    InterpreterLanguage("Lithuanian", "lt-LT", "lt"),
    InterpreterLanguage("Latvian", "lv-LV", "lv"),
    InterpreterLanguage("Malagasy", "mg-MG", "mg"),
    InterpreterLanguage("Maori", "mi-NZ", "mi"),
    InterpreterLanguage("Macedonian", "mk-MK", "mk"),
    InterpreterLanguage("Malayalam", "ml-IN", "ml"),
    InterpreterLanguage("Mongolian", "mn-MN", "mn"),
    InterpreterLanguage("Marathi", "mr-IN", "mr"),
    InterpreterLanguage("Maltese", "mt-MT", "mt"),
    InterpreterLanguage("Burmese", "my-MM", "my"),
    InterpreterLanguage("Nepali", "ne-NP", "ne"),
    InterpreterLanguage("Norwegian Nynorsk", "nn-NO", "nn"),
    InterpreterLanguage("Norwegian", "no-NO", "no"),
    InterpreterLanguage("Occitan", "oc", "oc"),
    InterpreterLanguage("Punjabi", "pa-IN", "pa"),
    InterpreterLanguage("Romanian", "ro-RO", "ro"),
    InterpreterLanguage("Sanskrit", "sa-IN", "sa"),
    InterpreterLanguage("Sindhi", "sd", "sd"),
    InterpreterLanguage("Sinhala", "si-LK", "si"),
    InterpreterLanguage("Slovak", "sk-SK", "sk"),
    InterpreterLanguage("Slovenian", "sl-SI", "sl"),
    InterpreterLanguage("Shona", "sn-ZW", "sn"),
    InterpreterLanguage("Somali", "so-SO", "so"),
    InterpreterLanguage("Albanian", "sq-AL", "sq"),
    InterpreterLanguage("Serbian", "sr-RS", "sr"),
    InterpreterLanguage("Sundanese", "su-ID", "su"),
    InterpreterLanguage("Swedish", "sv-SE", "sv"),
    InterpreterLanguage("Swahili", "sw-KE", "sw"),
    InterpreterLanguage("Tamil", "ta-IN", "ta"),
    InterpreterLanguage("Telugu", "te-IN", "te"),
    InterpreterLanguage("Tajik", "tg-TJ", "tg"),
    InterpreterLanguage("Thai", "th-TH", "th"),
    InterpreterLanguage("Turkmen", "tk-TM", "tk"),
    InterpreterLanguage("Tagalog", "tl-PH", "tl"),
    InterpreterLanguage("Tatar", "tt-RU", "tt"),
    InterpreterLanguage("Ukrainian", "uk-UA", "uk"),
    InterpreterLanguage("Uzbek", "uz-UZ", "uz"),
    InterpreterLanguage("Yiddish", "yi", "yi"),
    InterpreterLanguage("Yoruba", "yo-NG", "yo")
)

private fun resolveInterpreterLanguage(value: String): InterpreterLanguage? {
    val normalized = value.trim().lowercase(Locale.ROOT)
        .replace(Regex("[^a-z]"), "")
    val alias = when (normalized) {
        "persian", "farsi", "فارسی" -> "persian (general)"
        "dari", "afghandari", "afghanfarsi", "afghanpersian", "دری" -> "afghan dari"
        "iranianfarsi", "iranianpersian" -> "iranian farsi"
        "mandarin" -> "chinese"
        else -> normalized
    }
    return interpreterLanguages.firstOrNull {
        it.name.lowercase(Locale.ROOT) == alias ||
            it.tag.lowercase(Locale.ROOT).replace("-", "") == normalized
    }
}

class InterpreterActivity : ComponentActivity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var captureJob: kotlinx.coroutines.Job? = null
    private var speechJob: kotlinx.coroutines.Job? = null
    private var englishVoice: JarvisSpeechEngine? = null
    private var farsiVoice: JarvisPersianSpeechEngine? = null
    private var activeOfflineLanguage: String? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val sessionHistory = mutableListOf<Pair<String, String>>()
    private var currentTargetLanguage = interpreterLanguages[1]
    private var onStatus: ((String) -> Unit)? = null
    private var onHeard: ((String) -> Unit)? = null
    private var onTranslated: ((String) -> Unit)? = null
    private var onError: ((String) -> Unit)? = null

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
                    onListen = { source, target, heard, translated, status, error ->
                        startListening(source, target, heard, translated, status, error)
                    },
                    onStop = { stopAudio() },
                    onSpeak = { text, language -> speak(text, language) }
                )
            }
        }
    }

    private fun startListening(
        source: InterpreterLanguage,
        target: InterpreterLanguage,
        heard: (String) -> Unit,
        translated: (String) -> Unit,
        status: (String) -> Unit,
        error: (String) -> Unit
    ) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            error("Allow microphone permission for JARVIS, then tap the language button again.")
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 7301)
            return
        }
        stopAudio()
        currentTargetLanguage = target
        onHeard = heard
        onTranslated = translated
        onStatus = status
        onError = error
        captureJob = activityScope.launch {
            try {
                status("Listening in ${source.name}…")
                val wav = JarvisAudioCapture.captureTurn(this@InterpreterActivity)
                    ?: throw IllegalStateException("I didn't hear speech. Please try again.")
                status("Recognizing ${source.name} speech…")
                val phrase = CloudAiClient.transcribeWav(wav, source.whisperCode, source.dialectHint)
                if (phrase.isBlank()) throw IllegalStateException("No clear speech was recognized.")
                heard(phrase)
                translate(phrase, source, target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error(failure.message ?: "Speech recognition failed. Please try again.")
                status("Ready")
            } finally {
                captureJob = null
            }
        }
    }

    private suspend fun translate(
        phrase: String,
        source: InterpreterLanguage,
        target: InterpreterLanguage
    ) {
        onStatus?.invoke("Translating ${source.name} to ${target.name}…")
        try {
            val instruction = """
                Translate the following spoken message from ${source.name} into ${target.name}.
                The source may contain regional vocabulary, informal speech, and accent-specific wording.
                If the source is Afghan Dari, understand Afghan Dari usage rather than replacing it with Iranian Persian assumptions.
                If the source is Iranian Farsi, preserve Iranian Persian usage.
                If the target is Afghan Dari, use natural Afghan Dari vocabulary and avoid Iran-specific wording.
                If the target is Iranian Farsi, use natural Iranian Persian vocabulary.
                Return only the translation in the normal writing system used for ${target.name}.
                Preserve meaning, names, numbers, politeness, tone, and regional intent.
                Do not answer, summarize, or add an explanation. Do not invent unclear words.
                Recent bilingual context may help resolve references:
                ${sessionHistory.takeLast(6).joinToString("\n") { (a, b) -> "Earlier: $a\nTranslation: $b" }}
                Spoken message: $phrase
            """.trimIndent()
            var result = CloudAiClient.reply(
                instruction,
                emptyList(),
                "under18",
                responseMode = "translation"
            )
            if (target.whisperCode == "fa" && !Regex("[\\\\u0600-\\\\u06FF]").containsMatchIn(result)) {
                result = CloudAiClient.reply(
                    instruction + "\\n\\nIMPORTANT: Your previous output was not written in Persian script. Return the actual translation in Persian/Arabic script only.",
                    emptyList(),
                    "under18",
                    responseMode = "translation"
                )
            }
            if (target.whisperCode == "fa" && !Regex("[\\\\u0600-\\\\u06FF]").containsMatchIn(result)) {
                throw IllegalStateException("The translation service did not return Farsi text. Please retry.")
            }
            sessionHistory.add("[\${source.name}] $phrase" to "[\${target.name}] $result")
            while (sessionHistory.size > 12) sessionHistory.removeAt(0)
            onTranslated?.invoke(result)
            onStatus?.invoke("Translation ready • speaking aloud")
            speak(result, target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            onError?.invoke("Translation failed: ${failure.message ?: "unknown error"}")
            onStatus?.invoke("Ready")
        }
    }

    private fun speak(text: String, language: InterpreterLanguage) {
        speechJob?.cancel()
        speechJob = activityScope.launch {
            try {
                when (language.whisperCode) {
                    "en" -> {
                        releaseOfflineVoiceExcept("en")
                        try {
                            val engine = englishVoice ?: withContext(Dispatchers.IO) {
                                JarvisSpeechEngine(applicationContext).also { it.initialize() }
                            }.also { englishVoice = it }
                            engine.speak(text)
                        } catch (offlineFailure: Exception) {
                            if (offlineFailure is CancellationException) throw offlineFailure
                            android.util.Log.w("JARVIS_TRANSLATOR", "Offline English playback failed; trying Android TTS.", offlineFailure)
                            speakWithAndroidVoice(text, language)
                        }
                    }
                    "fa" -> {
                        releaseOfflineVoiceExcept("fa")
                        try {
                            val engine = farsiVoice ?: withContext(Dispatchers.IO) {
                                JarvisPersianSpeechEngine(applicationContext).also { it.initialize() }
                            }.also { farsiVoice = it }
                            engine.speak(text)
                        } catch (offlineFailure: Exception) {
                            if (offlineFailure is CancellationException) throw offlineFailure
                            android.util.Log.w("JARVIS_TRANSLATOR", "Offline Farsi playback failed; trying Android TTS.", offlineFailure)
                            speakWithAndroidVoice(text, language)
                        }
                    }
                    else -> speakWithAndroidVoice(text, language)
                }
                onStatus?.invoke("Translation playback started • ready")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onError?.invoke("Could not play the \${language.name} voice: \${failure.message ?: "voice playback failed"}")
                onStatus?.invoke("Translation ready • voice unavailable")
            }
        }
    }

    private fun releaseOfflineVoiceExcept(language: String) {
        if (activeOfflineLanguage == language) return
        if (language != "en") {
            englishVoice?.close()
            englishVoice = null
        }
        if (language != "fa") {
            farsiVoice?.close()
            farsiVoice = null
        }
        activeOfflineLanguage = language
    }

    private fun speakWithAndroidVoice(text: String, language: InterpreterLanguage) {
        val engine = tts
        if (!ttsReady || engine == null) {
            onError?.invoke("The Android speech service is not ready. English and Farsi voices are built into JARVIS.")
            return
        }
        val locale = Locale.forLanguageTag(language.tag)
        val result = engine.setLanguage(locale)
        if (result < TextToSpeech.LANG_AVAILABLE) {
            throw IllegalStateException("This phone has no installed \${language.name} voice, and the offline voice could not play it.")
        }
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis-interpreter") != TextToSpeech.SUCCESS) {
            throw IllegalStateException("Android rejected the \${language.name} speech request.")
        }
    }

    private fun stopAudio() {
        captureJob?.cancel()
        captureJob = null
        speechJob?.cancel()
        speechJob = null
        englishVoice?.stop()
        farsiVoice?.stop()
        tts?.stop()
        onStatus?.invoke("Stopped")
    }

    override fun onDestroy() {
        stopAudio()
        englishVoice?.close()
        farsiVoice?.close()
        englishVoice = null
        farsiVoice = null
        tts?.shutdown()
        tts = null
        activityScope.cancel()
        super.onDestroy()
    }
}

@Composable
private fun InterpreterScreen(
    onListen: (InterpreterLanguage, InterpreterLanguage, (String) -> Unit, (String) -> Unit, (String) -> Unit, (String) -> Unit) -> Unit,
    onStop: () -> Unit,
    onSpeak: (String, InterpreterLanguage) -> Unit
) {
    var firstLanguage by remember { mutableStateOf("English") }
    var secondLanguage by remember { mutableStateOf("Afghan Dari") }
    var heard by remember { mutableStateOf("") }
    var translated by remember { mutableStateOf("") }
    var translatedLanguage by remember { mutableStateOf(interpreterLanguages[1]) }
    var spokenLanguageName by remember { mutableStateOf("English") }
    var status by remember { mutableStateOf("Ready") }
    var error by remember { mutableStateOf("") }
    var saveTranscript by remember { mutableStateOf(false) }
    var transcript by remember { mutableStateOf(mutableListOf<Pair<String, String>>()) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("jarvis_interpreter", android.content.Context.MODE_PRIVATE) }

    LaunchedEffect(Unit) {
        val saved = prefs.getString("saved_transcript", null)
        if (!saved.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(saved)
                val loaded = mutableListOf<Pair<String, String>>()
                for (i in 0 until arr.length()) {
                    val row = arr.getJSONObject(i)
                    loaded.add(row.optString("heard") to row.optString("translated"))
                }
                transcript = loaded
            }
        }
    }

    fun begin(sourceText: String, targetText: String) {
        val source = resolveInterpreterLanguage(sourceText)
        val target = resolveInterpreterLanguage(targetText)
        if (source == null || target == null) {
            error = "Enter supported language names, such as English, Farsi, Spanish, or Arabic."
            status = "Check language names"
            return
        }
        if (source.whisperCode == target.whisperCode) {
            error = "Choose two different languages."
            status = "Check language selection"
            return
        }
        error = ""
        translatedLanguage = target
        spokenLanguageName = source.name
        onListen(source, target,
            { heard = it },
            { result ->
                translated = result
                if (saveTranscript) {
                    transcript = (transcript + (heard to result)).toMutableList()
                    val arr = JSONArray()
                    transcript.forEach { (a, b) -> arr.put(JSONObject().put("heard", a).put("translated", b)) }
                    prefs.edit().putString("saved_transcript", arr.toString()).apply()
                }
            },
            { status = it },
            { error = it })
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
        Text("Live speech recognition, on-screen translation, and automatic voice playback.", color = Color(0xFFB3C4D0), fontSize = 13.sp)
        Card(colors = CardDefaults.cardColors(containerColor = InterpreterPanel), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("LANGUAGES", color = InterpreterCyan, fontSize = 11.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = firstLanguage,
                    onValueChange = { firstLanguage = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Spoken language") },
                    placeholder = { Text("English") }
                )
                OutlinedTextField(
                    value = secondLanguage,
                    onValueChange = { secondLanguage = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Translate to") },
                    placeholder = { Text("Farsi") }
                )
                Text("Type language names, not language codes. Farsi and Persian are both accepted.", color = Color(0xFF9CB3C3), fontSize = 11.sp)
                Button(
                    onClick = { begin(firstLanguage, secondLanguage) },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(13.dp)
                ) { Text("${firstLanguage.trim()}  →  ${secondLanguage.trim()}", fontWeight = FontWeight.Bold) }
                OutlinedButton(
                    onClick = { begin(secondLanguage, firstLanguage) },
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(13.dp)
                ) { Text("${secondLanguage.trim()}  →  ${firstLanguage.trim()}") }
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text("STOP LISTENING / SPEECH") }
                Text("Status: $status", color = InterpreterCyan, fontSize = 12.sp)
                if (error.isNotBlank()) Text(error, color = Color(0xFFFFB4AB), fontSize = 12.sp)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = InterpreterPanel), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("CONVERSATION", color = InterpreterCyan, fontSize = 11.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
                Text("YOU SAID • $spokenLanguageName", color = Color(0xFF9CB3C3), fontSize = 10.sp)
                Text(heard.ifBlank { "Waiting for speech…" }, color = Color.White, fontSize = 15.sp)
                HorizontalDivider(color = Color(0xFF2B4355))
                Text(if (translatedLanguage.whisperCode == "en") "ENGLISH TRANSLATION" else "TRANSLATION", color = InterpreterCyan, fontSize = 10.sp)
                Text(translated.ifBlank { "Your translated text will appear here." }, color = Color.White, fontSize = 17.sp)
                if (translated.isNotBlank()) {
                    OutlinedButton(onClick = { onSpeak(translated, translatedLanguage) }, modifier = Modifier.fillMaxWidth()) {
                        Text("▶  PLAY TRANSLATION", fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    }
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = InterpreterPanel), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = saveTranscript, onCheckedChange = { saveTranscript = it })
                    Text("Save transcript on this phone", color = Color.White, fontSize = 12.sp)
                }
                Text("Only new turns are saved after you enable this. Ask everyone before saving a conversation.", color = Color(0xFF9CB3C3), fontSize = 10.sp)
                OutlinedButton(onClick = {
                    transcript = mutableListOf()
                    prefs.edit().remove("saved_transcript").apply()
                    heard = ""
                    translated = ""
                }) { Text("Clear saved transcript") }
                if (transcript.isNotEmpty()) {
                    Text("SAVED SESSION", color = InterpreterCyan, modifier = Modifier.padding(top = 8.dp))
                    transcript.forEachIndexed { index, pair ->
                        Text("${index + 1}. ${pair.first}", color = Color.White, modifier = Modifier.padding(top = 6.dp))
                        Text(pair.second, color = Color(0xFFB8DCE8))
                    }
                }
            }
        }
    }
}
