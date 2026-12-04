package com.bunnyai.runner

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

class BunnyAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = WeakReference(this)
        Log.i(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    /** Sends the single short tap used by Bunny Runner's corner mechanic. */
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
        @Volatile private var instance: WeakReference<BunnyAccessibilityService>? = null
        fun current(): BunnyAccessibilityService? = instance?.get()
    }
}
