package com.bunnyai.runner

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.lang.ref.WeakReference

class BunnyAccessibilityService : AccessibilityService() {
    private var lastAdActionMs = 0L

    override fun onServiceConnected() {
        instance = WeakReference(this)
        Log.i(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Ads are handled only when their visible accessibility labels explicitly
        // identify a close/dismiss control. Never click Install, Open, or ad content.
        if (autoAdDismissEnabled) tryDismissAd()
    }

    override fun onInterrupt() = Unit

    private fun tryDismissAd() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAdActionMs < AD_ACTION_COOLDOWN_MS) return
        val root = rootInActiveWindow ?: return
        val candidate = findCloseNode(root) ?: return
        lastAdActionMs = now
        try {
            if (!candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                val bounds = android.graphics.Rect()
                candidate.getBoundsInScreen(bounds)
                if (!bounds.isEmpty) tap(bounds.exactCenterX(), bounds.exactCenterY())
            }
        } catch (e: Exception) {
            Log.w(TAG, "Ad close action failed", e)
        }
    }

    private fun findCloseNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val text = (node.text?.toString() ?: "").trim().lowercase()
        val desc = (node.contentDescription?.toString() ?: "").trim().lowercase()
        val label = listOf(text, desc).filter { it.isNotBlank() }.joinToString(" ")
        val explicitlyClose = label == "close" || label == "close ad" ||
            label == "dismiss" || label == "dismiss ad" ||
            label == "skip ad" || label == "×" || label == "x"
        val isButtonLike = node.isClickable || node.className?.toString()?.contains("Button", true) == true
        if (explicitlyClose && isButtonLike && node.isVisibleToUser && node.isEnabled) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findCloseNode(child)
            if (found != null) return found
        }
        return null
    }

    fun tap(x: Float, y: Float, durationMs: Long = 60L, onComplete: ((Boolean) -> Unit)? = null) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(30L, 500L)))
            .build()
        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { onComplete?.invoke(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { onComplete?.invoke(false) }
        }, null)
    }

    override fun onDestroy() {
        if (instance?.get() === this) instance = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "BunnyAccessibility"
        private const val AD_ACTION_COOLDOWN_MS = 1800L
        @Volatile private var instance: WeakReference<BunnyAccessibilityService>? = null
        @Volatile var autoAdDismissEnabled: Boolean = true
        fun current(): BunnyAccessibilityService? = instance?.get()
    }
}
