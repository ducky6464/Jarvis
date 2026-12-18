package com.jarvis.assistant

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private val InterpreterCyan = Color(0xFF58DFFF)
private val InterpreterDark = Color(0xFF07111B)

class InterpreterActivity : ComponentActivity() {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val sessionHistory = mutableListOf<Pair<String, String>>()
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var readyForSpeech = false
    private var currentTargetLanguage = "es-ES"
    private var currentSourceLanguage = "en-US"
    private var onStatus: ((String) -> Unit)? = null
    private var onHeard: ((String) -> Unit)? = null
    private var onTranslated: ((String) -> Unit)? = null
    private var onError: ((String) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 7301)
        }
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) tts?.language = Locale.US
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = InterpreterCyan, background = InterpreterDark, surface = Color(0xFF132331))) {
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
        source: String, target: String,
        heard: (String) -> Unit, translated: (String) -> Unit,
        status: (String) -> Unit, error: (String) -> Unit
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            error("Speech recognition is unavailable on this device.")
            return
        }
        stopAudio()
        currentSourceLanguage = source
        currentTargetLanguage = target
        onHeard = heard
        onTranslated = translated
        onStatus = status
        onError = error
        try {
            recognizer?.destroy()
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { speech ->
                speech.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { readyForSpeech = true; onStatus?.invoke("Listening…") }
                    override fun onBeginningOfSpeech() { onStatus?.invoke("Hearing speech…") }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { onStatus?.invoke("Translating…") }
                    override fun onError(errorCode: Int) {
                        val message = when (errorCode) {
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No clear speech detected. Tap the language button and try again."
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy. Try again."
                            else -> "Speech recognition error ($errorCode). Check microphone permission and speech services."
                        }
                        onError?.invoke(message)
                        onStatus?.invoke("Ready")
                    }
                    override fun onResults(results: Bundle?) {
                        val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        if (phrase.isNotBlank()) {
                            onHeard?.invoke(phrase)
                            translate(phrase, currentSourceLanguage, currentTargetLanguage)
                        } else onStatus?.invoke("Ready")
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        if (partial.isNotBlank()) {
                            // A new speaker taking the floor interrupts any translation currently being spoken.
                            tts?.stop()
                            onStatus?.invoke("Listening…")
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, source)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, source)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                }
                speech.startListening(intent)
            }
        } catch (e: Exception) {
            error(e.message ?: "Could not start speech recognition.")
        }
    }

    private fun translate(phrase: String, source: String, target: String) {
        onStatus?.invoke("Translating…")
        activityScope.launch {
            try {
                val instruction = "Translate the following spoken message from language code $source into language code $target. Return only the translation, preserving meaning, names, numbers, and tone. Use the recent conversation for context. Do not answer the message. Text: $phrase"
                // Keep a short, in-memory bilingual context so pronouns and follow-up phrases
                // are interpreted in the conversation rather than as unrelated sentences.
                val contextTurns = sessionHistory.takeLast(8)
                val result = CloudAiClient.reply(instruction, contextTurns, "under18")
                sessionHistory.add("[$source] $phrase" to "[$target] $result")
                while (sessionHistory.size > 12) sessionHistory.removeAt(0)
                onTranslated?.invoke(result)
                onStatus?.invoke("Translation ready")
                speak(result, target)
            } catch (e: Exception) {
                onError?.invoke("Translation failed: ${e.message ?: "unknown error"}")
                onStatus?.invoke("Ready")
            }
        }
    }

    private fun speak(text: String, language: String) {
        val locale = Locale.forLanguageTag(language)
        val result = tts?.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            onError?.invoke("Text-to-speech does not support ${locale.displayLanguage} on this phone. Install its voice data in Android settings.")
            return
        }
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis-interpreter")
    }

    private fun stopAudio() {
        recognizer?.cancel()
        tts?.stop()
        readyForSpeech = false
    }

    override fun onDestroy() {
        stopAudio()
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        tts = null
        activityScope.cancel()
        super.onDestroy()
    }
}

@Composable
private fun InterpreterScreen(
    onListen: (String, String, (String) -> Unit, (String) -> Unit, (String) -> Unit, (String) -> Unit) -> Unit,
    onStop: () -> Unit,
    onSpeak: (String, String) -> Unit
) {
    var firstLanguage by remember { mutableStateOf("en-US") }
    var secondLanguage by remember { mutableStateOf("es-ES") }
    var heard by remember { mutableStateOf("") }
    var translated by remember { mutableStateOf("") }
    var translatedLanguage by remember { mutableStateOf("es-ES") }
    var status by remember { mutableStateOf("Ready") }
    var error by remember { mutableStateOf("") }
    var saveTranscript by remember { mutableStateOf(false) }
    var transcript by remember { mutableStateOf(mutableListOf<Pair<String, String>>()) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("jarvis_interpreter", android.content.Context.MODE_PRIVATE) }

    LaunchedEffect(Unit) {
        val saved = prefs.getString("saved_transcript", null)
        if (!saved.isNullOrBlank()) {
            try {
                val arr = JSONArray(saved)
                val loaded = mutableListOf<Pair<String, String>>()
                for (i in 0 until arr.length()) {
                    val row = arr.getJSONObject(i)
                    loaded.add(row.optString("heard") to row.optString("translated"))
                }
                transcript = loaded
            } catch (_: Exception) { }
        }
    }

    fun begin(source: String, target: String) {
        translatedLanguage = target
        error = ""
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
        Modifier.fillMaxSize().background(InterpreterDark).verticalScroll(rememberScrollState()).padding(20.dp)
    ) {
        Text("JARVIS INTERPRETER", color = InterpreterCyan, fontSize = 22.sp)
        Text("TWO-WAY VOICE TRANSLATION", color = Color.LightGray, fontSize = 10.sp, letterSpacing = 2.sp)
        Spacer(Modifier.height(18.dp))
        Text("Language A (spoken)", color = Color.LightGray)
        OutlinedTextField(firstLanguage, { firstLanguage = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Language code, e.g. en-US") })
        Text("Language B (translation)", color = Color.LightGray, modifier = Modifier.padding(top = 10.dp))
        OutlinedTextField(secondLanguage, { secondLanguage = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Language code, e.g. es-ES") })
        Spacer(Modifier.height(12.dp))
        Text("Tap the matching button when each person speaks. JARVIS translates and reads the result aloud.", color = Color(0xFFB3C4D0), fontSize = 13.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { begin(firstLanguage, secondLanguage) }, modifier = Modifier.weight(1f)) { Text("A → B") }
            Button(onClick = { begin(secondLanguage, firstLanguage) }, modifier = Modifier.weight(1f)) { Text("B → A") }
        }
        OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text("STOP LISTENING / SPEECH") }
        Text("Status: $status", color = InterpreterCyan, modifier = Modifier.padding(top = 8.dp))
        if (error.isNotBlank()) Text(error, color = Color(0xFFFFB4AB), modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(16.dp))
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF132331)), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("HEARD", color = Color.LightGray, fontSize = 11.sp)
                Text(heard.ifBlank { "Waiting for speech…" }, color = Color.White)
                Spacer(Modifier.height(10.dp))
                Text("TRANSLATION", color = InterpreterCyan, fontSize = 11.sp)
                Text(translated.ifBlank { "Translation appears here." }, color = Color.White)
                if (translated.isNotBlank()) TextButton(onClick = { onSpeak(translated, translatedLanguage) }) { Text("Repeat translation") }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(checked = saveTranscript, onCheckedChange = { saveTranscript = it })
            Text("Save transcript on this phone", color = Color.White, fontSize = 13.sp)
        }
        Text("Only new turns are saved after you enable this. Ask everyone before saving a conversation. Transcripts stay on this device until cleared.", color = Color(0xFF9FB2C2), fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                transcript = mutableListOf()
                prefs.edit().remove("saved_transcript").apply()
                heard = ""; translated = ""
            }) { Text("Clear saved transcript") }
        }
        if (transcript.isNotEmpty()) {
            Text("SAVED SESSION", color = InterpreterCyan, modifier = Modifier.padding(top = 12.dp))
            transcript.forEachIndexed { index, pair ->
                Text("${index + 1}. ${pair.first}", color = Color.White, modifier = Modifier.padding(top = 6.dp))
                Text(pair.second, color = Color(0xFFB8DCE8))
            }
        }
    }
}
