package com.jarvis.assistant

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking

/**
 * Owns LiteRT-LM on one dedicated thread. Engine, Conversation, generation,
 * reset, and close are serialized on that same thread.
 */
internal object LiteRtLlm {
    private val executor = Executors.newSingleThreadExecutor()
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var loadedPath: String? = null

    private const val SYSTEM_PROMPT =
        "You are JARVIS, a helpful and honest Android assistant running fully on this phone. " +
        "Answer clearly and naturally. Use the conversation history for follow-up questions. " +
        "Be concise unless detail is requested. If you do not know, say so. " +
        "Do not claim to browse the internet or perform phone actions."

    private fun <T> onEngineThread(block: () -> T): T {
        return try {
            executor.submit<T> { block() }.get()
        } catch (error: ExecutionException) {
            throw (error.cause as? Exception ?: error)
        }
    }

    private fun newConversation(activeEngine: Engine): Conversation =
        activeEngine.createConversation(
            ConversationConfig(systemInstruction = Contents.of(SYSTEM_PROMPT))
        )

    fun load(modelFile: File, cacheDir: File) {
        require(modelFile.isFile && modelFile.length() > 300_000_000L) {
            "The LiteRT-LM model is missing or incomplete. Download it again in JARVIS settings."
        }
        onEngineThread {
            if (loadedPath == modelFile.absolutePath && engine != null && conversation != null) {
                return@onEngineThread
            }
            releaseOnEngineThread()
            val candidate = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = Backend.CPU(),
                    cacheDir = cacheDir.absolutePath
                )
            )
            // Do not retain or close the candidate if initialize() throws.
            candidate.initialize()
            engine = candidate
            try {
                conversation = newConversation(candidate)
                loadedPath = modelFile.absolutePath
            } catch (error: Exception) {
                engine = null
                candidate.close()
                throw error
            }
        }
    }

    fun generate(modelFile: File, cacheDir: File, prompt: String, maxOutputTokens: Int): String {
        load(modelFile, cacheDir)
        return onEngineThread {
            val activeConversation = checkNotNull(conversation) {
                "LiteRT-LM conversation is not ready."
            }
            val output = StringBuilder()
            runBlocking {
                activeConversation.sendMessageAsync(prompt, maxOutputToken = maxOutputTokens).collect { chunk ->
                    output.append(chunk.toString())
                }
            }
            output.toString().trim().ifBlank {
                "The on-device model returned an empty response. Try a shorter message."
            }
        }
    }

    fun resetConversation() {
        onEngineThread {
            val activeEngine = engine ?: return@onEngineThread
            val oldConversation = conversation
            conversation = null
            oldConversation?.close()
            conversation = newConversation(activeEngine)
        }
    }

    private fun releaseOnEngineThread() {
        val oldConversation = conversation
        conversation = null
        oldConversation?.close()

        val oldEngine = engine
        engine = null
        loadedPath = null
        oldEngine?.close()
    }

    fun unload() {
        onEngineThread { releaseOnEngineThread() }
    }

    fun shutdown() {
        try {
            executor.execute { runCatching { releaseOnEngineThread() } }
        } finally {
            executor.shutdown()
        }
    }
}
