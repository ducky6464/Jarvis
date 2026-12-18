package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Build
import android.graphics.Bitmap
import android.view.Display
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Optional bridge for user-requested actions and temporary screen context. */
class JarvisAccessibilityService : AccessibilityService() {
    private var lastScreenshotAt = 0L
    private var lastTextContextAt = 0L
    override fun onServiceConnected() { super.onServiceConnected(); instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val root = rootInActiveWindow ?: return
        val packageName = event?.packageName?.toString() ?: root.packageName?.toString().orEmpty()
        if (packageName == "com.jarvis.assistant") return
        val now = System.currentTimeMillis()
        // Accessibility can fire dozens of events per second. Refresh text less
        // often and screenshots even less often to avoid wasting CPU and battery.
        if (now - lastTextContextAt >= 350L) {
            lastTextContextAt = now
            val parts = mutableListOf<String>()
            collectVisibleText(root, parts, 0)
            val appLabel = runCatching {
                val info = packageManager.getApplicationInfo(packageName, 0)
                packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(packageName)
            JarvisScreenContext.update("$appLabel ($packageName)", parts.distinct().joinToString(" | ").take(3500))
        }
        // Keep the most recent non-JARVIS app screenshot so opening JARVIS does not replace it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && now - lastScreenshotAt >= 3000L &&
            event?.eventType in setOf(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)) {
            lastScreenshotAt = now
            captureExternalAppScreenshot()
        }
    }

    private fun captureExternalAppScreenshot() {
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                ContextCompat.getMainExecutor(this),
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val captured = runCatching {
                            Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                        }.getOrNull()
                        runCatching { screenshot.hardwareBuffer.close() }
                        if (captured != null) {
                            val maxSide = 960
                            val scale = minOf(1f, maxSide.toFloat() / maxOf(captured.width, captured.height))
                            val saved = if (scale < 1f) Bitmap.createScaledBitmap(
                                captured, (captured.width * scale).toInt().coerceAtLeast(1),
                                (captured.height * scale).toInt().coerceAtLeast(1), true
                            ) else captured
                            if (saved !== captured) captured.recycle()
                            JarvisScreenContext.updateScreenshot(saved)
                        }
                    }
                    override fun onFailure(errorCode: Int) = Unit
                }
            )
        }
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo, output: MutableList<String>, depth: Int) {
        if (depth > 20 || output.size >= 100) return
        if (node.isVisibleToUser && !node.isPassword && !node.isEditable) {
            node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let(output::add)
            node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let(output::add)
        }
        for (index in 0 until node.childCount) {
            if (output.size >= 100) break
            node.getChild(index)?.let { child ->
                collectVisibleText(child, output, depth + 1)
                child.recycle()
            }
        }
    }
    override fun onInterrupt() = Unit
    override fun onDestroy() { if (instance === this) { instance = null; JarvisScreenContext.clear() }; super.onDestroy() }

    fun runCommand(command: String, value: String = ""): String = when (command) {
        "back" -> global(GLOBAL_ACTION_BACK, "Went back.")
        "home" -> global(GLOBAL_ACTION_HOME, "Went to the home screen.")
        "recents" -> global(GLOBAL_ACTION_RECENTS, "Opened recent apps.")
        "notifications" -> global(GLOBAL_ACTION_NOTIFICATIONS, "Opened notifications.")
        "quick_settings" -> global(GLOBAL_ACTION_QUICK_SETTINGS, "Opened quick settings.")
        "lock" -> global(GLOBAL_ACTION_LOCK_SCREEN, "Locked the phone.")
        "power_menu" -> global(GLOBAL_ACTION_POWER_DIALOG, "Opened the Android power menu. Choose an option on screen.")
        "tap" -> tapText(value)
        "type" -> enterText(value)
        "snapchat_story_search" -> searchSnapchatStories(value)
        "snapchat_account_search" -> searchSnapchatAccounts(value)
        "scroll_up" -> scroll(false)
        "scroll_down" -> scroll(true)
        else -> "That screen-control command is not supported."
    }

    private fun global(action: Int, success: String) =
        if (performGlobalAction(action)) success else "Android did not allow that system action."

    private fun searchSnapchatAccounts(query: String): String {
        val search = query.trim()
        if (search.isBlank()) return "Tell me the Snapchat username or friend's name to search for."
        if (search.length > 80) return "That Snapchat search is too long."
        val launch = packageManager.getLaunchIntentForPackage("com.snapchat.android")
            ?: return "Snapchat isn't installed."
        launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        Handler(Looper.getMainLooper()).postDelayed({
            val openedSearch = tapAnyText(listOf("Search", "Search friends", "Find friends", "Add friends"))
            Handler(Looper.getMainLooper()).postDelayed({
                if (!openedSearch) tapAnyText(listOf("Search"))
                Handler(Looper.getMainLooper()).postDelayed({
                    val result = enterText(search)
                    if (result.startsWith("I couldn't find a text field")) {
                        tapAnyText(listOf("Search", "Search friends", "Find friends"))
                        Handler(Looper.getMainLooper()).postDelayed({ enterText(search) }, 700)
                    }
                }, 650)
            }, 700)
        }, 1300)
        return "Opened Snapchat and I'm trying to search for '$search'. Check the results and choose the right friend or account."
    }

    private fun searchSnapchatStories(query: String): String {
        val search = query.trim()
        if (search.isBlank()) return "Tell me what to search for in Snapchat Stories."
        if (search.length > 120) return "That search is too long."
        val launch = packageManager.getLaunchIntentForPackage("com.snapchat.android")
            ?: return "Snapchat isn't installed."
        launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        Handler(Looper.getMainLooper()).postDelayed({
            tapAnyText(listOf("Stories", "Discover"))
            Handler(Looper.getMainLooper()).postDelayed({
                tapAnyText(listOf("Search", "Search stories", "Search for anything"))
                Handler(Looper.getMainLooper()).postDelayed({
                    val result = enterText(search)
                    if (result.startsWith("I couldn't find a text field")) {
                        tapAnyText(listOf("Search"))
                        Handler(Looper.getMainLooper()).postDelayed({ enterText(search) }, 700)
                    }
                }, 700)
            }, 900)
        }, 1400)
        return "Opened Snapchat. I'm navigating to Stories and trying to search for '$search'. If Snapchat's layout has changed, you may need to finish the search."
    }

    private fun tapAnyText(labels: List<String>): Boolean {
        val root = rootInActiveWindow ?: return false
        for (label in labels) {
            val node = root.findAccessibilityNodeInfosByText(label)
                .firstOrNull { it.isVisibleToUser && it.isEnabled } ?: continue
            var clickable: AccessibilityNodeInfo? = node
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            if ((clickable ?: node).performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        return false
    }

    private fun tapText(query: String): String {
        val target = query.trim()
        if (target.isBlank()) return "Tell me which visible button or text to tap."
        val root = rootInActiveWindow ?: return "No app screen is available. Open the app first."
        val node = root.findAccessibilityNodeInfosByText(target).firstOrNull { it.isVisibleToUser && it.isEnabled }
            ?: return "I couldn't find '$target' on the current screen."
        var clickable: AccessibilityNodeInfo? = node
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        return if ((clickable ?: node).performAction(AccessibilityNodeInfo.ACTION_CLICK)) "Tapped '$target'."
        else "Android couldn't tap '$target'."
    }

    private fun enterText(value: String): String {
        if (value.isBlank()) return "Tell me what text to enter."
        if (value.length > 500) return "JARVIS can enter up to 500 characters at a time."
        val root = rootInActiveWindow ?: return "No app screen is available. Open the app first."
        val fields = mutableListOf<AccessibilityNodeInfo>()
        collectEditable(root, fields)
        val field = fields.firstOrNull { it.isFocused } ?: fields.firstOrNull()
            ?: return "I couldn't find a text field on the current screen."
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        return if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "Entered the text."
        else "Android wouldn't allow text entry in that field."
    }

    private fun collectEditable(node: AccessibilityNodeInfo, output: MutableList<AccessibilityNodeInfo>) {
        if (node.isEditable && node.isVisibleToUser && node.isEnabled) output.add(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { collectEditable(it, output) }
    }

    private fun scroll(forward: Boolean): String {
        val root = rootInActiveWindow ?: return "No app screen is available. Open the app first."
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectScrollable(root, nodes)
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val success = nodes.firstOrNull { it.isVisibleToUser }?.performAction(action) ?: false
        return if (success) if (forward) "Scrolled down." else "Scrolled up." else "I couldn't scroll the current screen."
    }

    private fun collectScrollable(node: AccessibilityNodeInfo, output: MutableList<AccessibilityNodeInfo>) {
        if (node.isScrollable) output.add(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { collectScrollable(it, output) }
    }

    companion object {
        @Volatile private var instance: JarvisAccessibilityService? = null
        fun isEnabled() = instance != null
        fun execute(command: String, value: String = ""): String =
            instance?.runCommand(command, value) ?: "Screen control is not enabled. Turn on JARVIS in Android Accessibility settings first."

        /** Returns the last captured non-JARVIS app screen, never a screenshot of the chat itself. */
        suspend fun captureScreenshot(): Bitmap? =
            if (instance == null) null else JarvisScreenContext.screenshotCopy()
    }
}


/** In-memory screen context from accessibility events. It is sent to AI only when the user asks about the screen. */
object JarvisScreenContext {
    @Volatile private var latest = ""
    @Volatile private var latestScreenshot: Bitmap? = null

    fun update(packageName: String, visibleText: String) {
        if (packageName.isBlank() && visibleText.isBlank()) return
        latest = "App package: $packageName\nVisible screen text: $visibleText".take(5500)
    }

    @Synchronized fun updateScreenshot(bitmap: Bitmap) {
        latestScreenshot?.recycle()
        latestScreenshot = bitmap
    }

    @Synchronized fun screenshotCopy(): Bitmap? =
        latestScreenshot?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }

    fun snapshot(): String = latest

    @Synchronized fun clear() {
        latest = ""
        latestScreenshot?.recycle()
        latestScreenshot = null
    }
}
