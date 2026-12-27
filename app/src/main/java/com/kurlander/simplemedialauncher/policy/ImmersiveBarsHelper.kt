package com.kurlander.simplemedialauncher.policy

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController

/**
 * Standard Android system-bar hiding strictly for opt-in Basic / Unmanaged fallback mode.
 * Never fires on Device Owner devices (avoids Android 12 full-screen confirmation dialogs).
 * Clearly NOT a secure substitute for Device Owner Lock Task mode (bars reveal on swipe).
 */
object ImmersiveBarsHelper {
    fun applyIfNeeded(activity: Activity, isBasicUnmanagedMode: Boolean, basicImmersiveEnabled: Boolean) {
        if (!isBasicUnmanagedMode || !basicImmersiveEnabled) return
        if (Build.VERSION.SDK_INT >= 30) {
            activity.window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            activity.window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }
}
