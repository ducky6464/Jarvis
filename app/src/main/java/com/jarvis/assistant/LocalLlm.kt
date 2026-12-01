package com.jarvis.assistant

import java.io.File

internal object LocalLlm {
    private var loadedPath: String? = null

    init { System.loadLibrary("jarvis_llama") }

    @Synchronized
    fun load(modelFile: File) {
        require(modelFile.isFile && modelFile.length() > 200_000_000L) {
            "The offline GGUF model file is missing or incomplete. Download it again in JARVIS settings."
        }
        if (loadedPath != modelFile.absolutePath) {
            val error = nativeLoadModel(modelFile.absolutePath)
            if (!error.isNullOrBlank()) throw IllegalStateException(error)
            loadedPath = modelFile.absolutePath
        }
    }

    @Synchronized
    fun generate(modelFile: File, prompt: String, maxTokens: Int = 96): String {
        load(modelFile)
        val result = nativeGenerate(prompt, maxTokens.coerceIn(32, 128))
        if (result.startsWith("__JARVIS_ERROR__:")) {
            throw IllegalStateException(result.removePrefix("__JARVIS_ERROR__:"))
        }
        return result.replace(Regex("(?s)<think>.*?</think>"), "")
            .replace("<|im_end|>", "").trim()
            .ifBlank { "I couldn't generate a response. Please try a shorter message." }
    }

    @Synchronized
    fun unload() {
        if (loadedPath != null) nativeUnload()
        loadedPath = null
    }

    private external fun nativeLoadModel(modelPath: String): String?
    private external fun nativeGenerate(prompt: String, maxTokens: Int): String
    private external fun nativeUnload()
}
