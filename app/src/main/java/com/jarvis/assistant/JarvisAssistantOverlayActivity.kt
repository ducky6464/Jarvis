package com.jarvis.assistant

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.WindowManager

/**
 * A translucent activity launched by Android's active VoiceInteractionSession.
 * It reuses JARVIS's existing AI/tool executor while keeping the ordinary chat
 * activity underneath the assistant surface.
 */
class JarvisAssistantOverlayActivity : MainActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setDimAmount(0f)
    }
}
