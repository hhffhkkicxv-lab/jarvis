package com.jarvis.ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        var instance: JarvisAccessibilityService? = null
        var autoClearCacheStep: Int = 0 // 0=idle, 1=find Storage, 2=find Clear cache
        private val mainHandler = Handler(Looper.getMainLooper())

        fun isEnabled(): Boolean = instance != null

        fun saveCredentials(context: Context, user: String, pass: String) {
            context.getSharedPreferences("jarvis_vault", Context.MODE_PRIVATE)
                .edit()
                .putString("vault_user", user.trim())
                .putString("vault_pass", pass.trim())
                .apply()
        }

        fun getSavedUser(context: Context): String =
            context.getSharedPreferences("jarvis_vault", Context.MODE_PRIVATE)
                .getString("vault_user", "") ?: ""

        fun getSavedPass(context: Context): String =
            context.getSharedPreferences("jarvis_vault", Context.MODE_PRIVATE)
                .getString("vault_pass", "") ?: ""
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (autoClearCacheStep > 0) {
            processAutoClearCache()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    // 1. Voice Typing into active chat/search box
    fun typeTextIntoFocusedField(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        var target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (target == null) {
            target = findFirstEditableNode(root)
        }
        if (target != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (ok) return true
        }
        return false
    }

    private fun findFirstEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    // 2. Read visible chat/screen text for instant translation
    fun readScreenMessages(): String {
        val root = rootInActiveWindow ?: return ""
        val lines = mutableListOf<String>()
        collectTextNodes(root, lines)
        // Return last 3 meaningful messages on screen
        return lines.filter { it.length > 2 }.takeLast(3).joinToString(". ")
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo?, out: MutableList<String>) {
        if (node == null) return
        val txt = node.text?.toString()?.trim()
        if (!txt.isNullOrEmpty() && !node.isEditable) {
            out.add(txt)
        }
        for (i in 0 until node.childCount) {
            collectTextNodes(node.getChild(i), out)
        }
    }

    // 3. Auto-fill saved login credentials
    fun performAutoLogin(context: Context): Boolean {
        val user = getSavedUser(context)
        val pass = getSavedPass(context)
        if (user.isEmpty() && pass.isEmpty()) return false

        val root = rootInActiveWindow ?: return false
        val editables = mutableListOf<AccessibilityNodeInfo>()
        collectEditableNodes(root, editables)
        if (editables.isEmpty()) return false

        var filled = false
        for (field in editables) {
            val hint = (field.hintText?.toString() ?: field.text?.toString() ?: "").lowercase()
            if (field.isPassword || "pass" in hint) {
                if (pass.isNotEmpty()) {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, pass)
                    }
                    field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    filled = true
                }
            } else if (user.isNotEmpty()) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, user)
                }
                field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                filled = true
            }
        }
        return filled
    }

    private fun collectEditableNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        if (node.isEditable) out.add(node)
        for (i in 0 until node.childCount) {
            collectEditableNodes(node.getChild(i), out)
        }
    }

    // 4. Auto-tap Storage -> Clear cache in App Info screen
    fun triggerAutoClearCacheSequence() {
        autoClearCacheStep = 1
        mainHandler.postDelayed({ processAutoClearCache() }, 700)
    }

    private fun processAutoClearCache() {
        val root = rootInActiveWindow ?: return
        if (autoClearCacheStep == 1) {
            if (clickNodeByText(root, listOf("Storage & cache", "Storage", "Internal storage"))) {
                autoClearCacheStep = 2
                mainHandler.postDelayed({ processAutoClearCache() }, 700)
            }
        } else if (autoClearCacheStep == 2) {
            if (clickNodeByText(root, listOf("Clear cache"))) {
                autoClearCacheStep = 0
            }
        }
    }

    private fun clickNodeByText(root: AccessibilityNodeInfo, labels: List<String>): Boolean {
        for (label in labels) {
            val matches = root.findAccessibilityNodeInfosByText(label)
            for (node in matches) {
                var target: AccessibilityNodeInfo? = node
                while (target != null) {
                    if (target.isClickable) {
                        return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    target = target.parent
                }
            }
        }
        return false
    }

    // 5. Global Screen Navigation & Scroll
    fun performHome() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun performBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun performRecents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun performNotifications() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun performScreenshot(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else false
    }

    fun performScroll(down: Boolean) {
        val display = resources.displayMetrics
        val x = display.widthPixels / 2f
        val startY = if (down) display.heightPixels * 0.72f else display.heightPixels * 0.28f
        val endY = if (down) display.heightPixels * 0.28f else display.heightPixels * 0.72f

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 260))
            .build()
        dispatchGesture(gesture, null, null)
    }
}
