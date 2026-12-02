package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Optional bridge for explicit user-requested screen actions only. */
class JarvisAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() { super.onServiceConnected(); instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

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
        "scroll_up" -> scroll(false)
        "scroll_down" -> scroll(true)
        else -> "That screen-control command is not supported."
    }

    private fun global(action: Int, success: String) =
        if (performGlobalAction(action)) success else "Android did not allow that system action."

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
    }
}
