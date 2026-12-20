package com.jarvis.assistant

import android.content.Context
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
            Handler(Looper.getMainLooper()).post {
                if (activeService !== service) return@post
                runCatching {
                    service.showSession(
                        request,
                        VoiceInteractionSession.SHOW_WITH_ASSIST or
                            VoiceInteractionSession.SHOW_WITH_SCREENSHOT
                    )
                }.onFailure {
                    android.util.Log.e(TAG, "Android rejected the assistant session request.", it)
                }
            }
            return true
        }

        fun hideAssistantSession() {
            JarvisVoiceSession.hideActive()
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
        startAssistantActivity(launch)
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

        fun hideActive() {
            val session = activeSession ?: return
            Handler(Looper.getMainLooper()).post {
                if (activeSession === session) {
                    runCatching { session.hide() }
                        .onFailure { android.util.Log.w("JARVIS_ASSISTANT", "Could not hide the assistant session cleanly.", it) }
                }
            }
        }
    }
}
