package com.jarvis.assistant

import android.content.Context
import android.app.assist.AssistStructure
import android.view.View
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

/**
 * Android's active default-assistant service. The wake-word listener can ask this
 * service to show the platform-managed assistant session without opening MainActivity.
 */
class JarvisVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        activeService = this
        android.util.Log.i(TAG, "JARVIS is ready as the Android voice interaction service.")
    }

    override fun onShutdown() {
        if (activeService === this) activeService = null
        super.onShutdown()
    }

    companion object {
        private const val TAG = "JARVIS_ASSISTANT"
        @Volatile private var activeService: JarvisVoiceInteractionService? = null

        /**
         * Returns false when Android has not bound JARVIS as the default assistant.
         * The caller can then use the existing notification fallback.
         */
        fun requestAssistantSession(extras: Bundle): Boolean {
            val service = activeService ?: return false
            val request = Bundle(extras)
            fun show(): Boolean {
                if (activeService !== service) return false
                return runCatching {
                    service.showSession(
                        request,
                        VoiceInteractionSession.SHOW_WITH_ASSIST or
                            VoiceInteractionSession.SHOW_WITH_SCREENSHOT
                    )
                    true
                }.getOrElse { failure ->
                    android.util.Log.e(TAG, "Android rejected the assistant session request.", failure)
                    JarvisErrorReporter.report(
                        service.applicationContext,
                        "Assistant session",
                        failure,
                        "Confirm that JARVIS is the Android default assistant and that Android allows assistant sessions.",
                        stage = "show_session"
                    )
                    false
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) return show()
            Handler(Looper.getMainLooper()).post { show() }
            return true
        }

        fun hideAssistantSession() {
            JarvisVoiceSession.hideActive()
        }

        fun hasActiveAssistantSession(): Boolean = JarvisVoiceSession.isActive()

        suspend fun refreshVisibleScreenContext(): String {
            if (!hasActiveAssistantSession()) return JarvisScreenContext.snapshot()
            val pending = JarvisScreenContext.prepareAssistRefresh()
            JarvisVoiceSession.requestAssistRefresh()
            kotlinx.coroutines.withTimeoutOrNull(1_500L) { pending.await() }
            return JarvisScreenContext.snapshot().ifBlank {
                "Android did not expose readable text from the current app screen."
            }
        }
    }
}

class JarvisVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = JarvisVoiceSession(this)
}

/**
 * The session itself stays visually hidden. Android launches the translucent
 * assistant-layer activity through startAssistantActivity(), leaving the app
 * underneath visible instead of bringing the normal JARVIS chat screen forward.
 */
class JarvisVoiceSession(context: Context) : VoiceInteractionSession(context) {
    init { activeSession = this }

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        // This must happen before onShow so Android does not create a second
        // session window behind the assistant-layer Activity.
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        if (args?.getBoolean(EXTRA_ASSIST_REFRESH, false) == true) return

        val launch = Intent(context, JarvisAssistantOverlayActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_ASSISTANT_OVERLAY, true)

        if (args != null) launch.putExtras(args)
        launch.putExtra(MainActivity.EXTRA_ASSISTANT_OVERLAY, true)

        val hasWakePayload = args?.containsKey(JarvisWakeWordService.EXTRA_WAKE_COMMAND) == true ||
            args?.containsKey(JarvisWakeWordService.EXTRA_WAKE_AUDIO_PATH) == true ||
            args?.containsKey(JarvisWakeWordService.EXTRA_START_VOICE_SESSION) == true
        if (!hasWakePayload) {
            launch.putExtra(JarvisWakeWordService.EXTRA_START_VOICE_SESSION, true)
        }
        runCatching { startAssistantActivity(launch) }
            .onFailure { failure ->
                android.util.Log.e("JARVIS_ASSISTANT", "Could not open the assistant overlay activity.", failure)
                JarvisErrorReporter.report(
                    context.applicationContext,
                    "Assistant overlay",
                    failure,
                    "Check the Android default-assistant role and whether the system allows the assistant activity to appear.",
                    stage = "overlay_launch"
                )
            }
    }

    override fun onHide() {
        super.onHide()
        if (activeSession === this) activeSession = null
        // Restore hands-free standby even if Android dismisses the voice UI
        // without the app's normal End voice chat callback running.
        Handler(Looper.getMainLooper()).postDelayed({
            JarvisWakeWordService.restoreAfterVoiceSession(context, "assistant session hidden")
        }, 350L)
    }

    override fun onHandleAssist(state: VoiceInteractionSession.AssistState) {
        super.onHandleAssist(state)
        if (!state.isFocused) return
        val structure = state.assistStructure
        if (structure == null) {
            JarvisScreenContext.updateAssist("unknown", "Android did not provide assist structure for this app screen.")
            return
        }
        val component = structure.activityComponent
        val packageName = component?.packageName?.take(180) ?: "unknown"
        if (packageName == context.packageName) return

        val visibleText = mutableListOf<String>()
        var visited = 0
        fun collect(node: AssistStructure.ViewNode, depth: Int) {
            if (depth > 24 || visited >= 180 || node.visibility != View.VISIBLE || node.isAssistBlocked) return
            visited++
            val className = node.className.orEmpty().lowercase()
            val inputType = node.inputType
            val textInput = inputType != android.text.InputType.TYPE_NULL ||
                className.contains("edittext") || className.contains("textinput")
            // Exclude whole input subtrees. This avoids collecting passwords and
            // other private values even when an app exposes an input node to Assist.
            if (!textInput) {
                node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let(visibleText::add)
                node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let(visibleText::add)
                for (index in 0 until node.childCount) {
                    if (visited >= 180) break
                    node.getChildAt(index)?.let { collect(it, depth + 1) }
                }
            }
        }

        runCatching {
            for (index in 0 until structure.windowNodeCount) {
                val root = structure.getWindowNodeAt(index).rootViewNode ?: continue
                collect(root, 0)
            }
        }.onFailure {
            android.util.Log.w("JARVIS_ASSISTANT", "Could not read Android assist structure.", it)
        }
        JarvisScreenContext.updateAssist(packageName, visibleText.distinct().joinToString(" | ").take(5_000))
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        super.onHandleScreenshot(screenshot)
        if (screenshot == null) return
        runCatching {
            screenshot.copy(Bitmap.Config.ARGB_8888, false)?.let(JarvisScreenContext::updateScreenshot)
        }.onFailure {
            android.util.Log.w("JARVIS_ASSISTANT", "Could not retain the assist screenshot.", it)
        }
    }

    companion object {
        const val EXTRA_SCREENSHOT_PATH = "jarvis_assistant_screenshot_path"

        @Volatile private var activeSession: JarvisVoiceSession? = null

        fun isActive(): Boolean = activeSession != null

        fun hideActive() {
            val session = activeSession ?: return
            Handler(Looper.getMainLooper()).post {
                if (activeSession === session) {
                    runCatching { session.hide() }
                        .onFailure { android.util.Log.w("JARVIS_ASSISTANT", "Could not hide the assistant session cleanly.", it) }
                }
            }
        }

        fun requestAssistRefresh() {
            val session = activeSession ?: return
            Handler(Looper.getMainLooper()).post {
                if (activeSession === session) {
                    runCatching {
                        session.show(Bundle().apply { putBoolean(EXTRA_ASSIST_REFRESH, true) },
                            VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
                    }.onFailure {
                        android.util.Log.w("JARVIS_ASSISTANT", "Could not refresh app screen context.", it)
                    }
                }
            }
        }

        private const val EXTRA_ASSIST_REFRESH = "jarvis_assist_refresh_only"
    }
}
