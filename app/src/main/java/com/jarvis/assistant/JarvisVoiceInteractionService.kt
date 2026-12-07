package com.jarvis.assistant

import android.content.Intent
import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.view.View
import android.widget.TextView

class JarvisVoiceInteractionService : VoiceInteractionService()

class JarvisVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = JarvisVoiceSession(this)
}

class JarvisVoiceSession(context: android.content.Context) : VoiceInteractionSession(context) {
    override fun onHandleScreenshot(screenshot: Bitmap?) {
        super.onHandleScreenshot(screenshot)
        if (screenshot == null) return
        runCatching {
            val file = File(context.cacheDir, "assistant_screen.jpg")
            FileOutputStream(file).use { output -> screenshot.compress(Bitmap.CompressFormat.JPEG, 78, output) }
            startAssistantActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_SCREENSHOT_PATH, file.absolutePath)
            )
        }
    }

    companion object {
        const val EXTRA_SCREENSHOT_PATH = "jarvis_assistant_screenshot_path"
    }

    override fun onCreateContentView(): View {
        return TextView(context).apply {
            text = "JARVIS is ready. Opening assistant chat…"
            textSize = 18f
            setPadding(32, 48, 32, 48)
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        startAssistantActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_START_MIC, true)
        )
    }
}
