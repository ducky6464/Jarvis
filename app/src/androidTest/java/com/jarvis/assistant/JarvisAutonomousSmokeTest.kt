package com.jarvis.assistant

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Color
import android.view.WindowManager
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class JarvisAutonomousSmokeTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val targetContext
        get() = instrumentation.targetContext

    /** Wait for first layout rather than global idleness; JARVIS deliberately animates continuously. */
    private fun <A : android.app.Activity> awaitContentLayout(scenario: ActivityScenario<A>) {
        val laidOut = CountDownLatch(1)
        scenario.onActivity { activity ->
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            if (content.isLaidOut && content.width > 0 && content.height > 0) {
                laidOut.countDown()
            } else {
                val listener = object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(
                        view: View,
                        left: Int,
                        top: Int,
                        right: Int,
                        bottom: Int,
                        oldLeft: Int,
                        oldTop: Int,
                        oldRight: Int,
                        oldBottom: Int
                    ) {
                        if (view.width > 0 && view.height > 0) {
                            view.removeOnLayoutChangeListener(this)
                            laidOut.countDown()
                        }
                    }
                }
                content.addOnLayoutChangeListener(listener)
            }
        }
        assertTrue("JARVIS content did not complete its first layout", laidOut.await(10, TimeUnit.SECONDS))
    }

    @Test
    fun launcherActivityActuallyStartsAndRendersAView() {
        ActivityScenario.launch(JarvisLabActivity::class.java).use { scenario ->
            awaitContentLayout(scenario)
            scenario.onActivity { activity ->
                assertFalse("JARVIS launcher unexpectedly finished", activity.isFinishing)
                val content = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
                assertNotNull("Launcher content root is missing", content)
                assertTrue("Launcher did not attach its Compose view", content.childCount > 0)
                assertTrue("Launcher has no measured width", content.width > 0)
                assertTrue("Launcher has no measured height", content.height > 0)
            }
        }
    }

    @Test
    fun assistantChatActivityActuallyStartsAndRendersAView() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitContentLayout(scenario)
            scenario.onActivity { activity ->
                assertFalse("JARVIS assistant activity unexpectedly finished", activity.isFinishing)
                val content = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
                assertNotNull("Assistant content root is missing", content)
                assertTrue("Assistant Compose view was not attached", content.childCount > 0)
                assertTrue("Assistant view has no measured width", content.width > 0)
                assertTrue("Assistant view has no measured height", content.height > 0)
            }
        }
    }

    @Test
    fun assistantOverlayIsTransparentAndDoesNotBlockTheUnderlyingApp() {
        ActivityScenario.launch(JarvisAssistantOverlayActivity::class.java).use { scenario ->
            awaitContentLayout(scenario)
            scenario.onActivity { activity ->
                val flags = activity.window.attributes.flags
                assertTrue("Overlay must allow touches to pass through",
                    flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
                assertTrue("Overlay must not steal input focus",
                    flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
                val background = activity.window.decorView.background
                assertNotNull("Overlay window background is missing", background)
                val pixel = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(pixel)
                background!!.setBounds(0, 0, 1, 1)
                background.draw(canvas)
                assertEquals("Overlay window background must remain transparent", Color.TRANSPARENT, pixel.getPixel(0, 0))
                pixel.recycle()
            }
        }
    }

    @Test
    fun androidAssistantAndWakeServicesAreRegisteredWithRequiredPermissions() {
        @Suppress("DEPRECATION")
        val packageInfo = targetContext.packageManager.getPackageInfo(
            targetContext.packageName,
            PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS
        )
        val services = packageInfo.services.orEmpty().associateBy { it.name }
        assertNotNull("VoiceInteractionService is missing",
            services[JarvisVoiceInteractionService::class.java.name])
        assertNotNull("VoiceInteractionSessionService is missing",
            services[JarvisVoiceSessionService::class.java.name])
        assertNotNull("Background wake-word service is missing",
            services[JarvisWakeWordService::class.java.name])
        assertNotNull("Accessibility service is missing",
            services[JarvisAccessibilityService::class.java.name])
        val permissions = packageInfo.requestedPermissions.orEmpty().toSet()
        assertTrue("Microphone permission is not declared", Manifest.permission.RECORD_AUDIO in permissions)
        assertTrue("Foreground microphone permission is not declared",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE" in permissions)
        assertTrue("Internet permission is not declared", Manifest.permission.INTERNET in permissions)
        val assistant = services[JarvisVoiceInteractionService::class.java.name]
        assertEquals("Voice interaction service must be protected by BIND_VOICE_INTERACTION",
            "android.permission.BIND_VOICE_INTERACTION", assistant?.permission)
    }

    @Test
    fun heyJarvisKeywordModelAssetsArePackagedAndReadable() {
        val folder = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
        val required = listOf(
            "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
            "decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
            "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
            "tokens.txt",
            "jarvis-keywords.txt"
        )
        required.forEach { file ->
            targetContext.assets.open("$folder/$file").use { stream ->
                assertTrue("Wake-word asset is empty: $file", stream.read() >= 0)
            }
        }
    }
}
