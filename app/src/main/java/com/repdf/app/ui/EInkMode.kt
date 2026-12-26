package com.repdf.app.ui

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf

/** True while the app is in the low-distraction, monochrome e-ink presentation. */
val LocalEInkMode = staticCompositionLocalOf { false }

/** Small persisted UI preference; unrelated to per-document reader/cache settings. */
object EInkPreferences {
    private const val PREFS = "repdf_ui_preferences"
    private const val KEY_ENABLED = "eink_mode"

    fun isEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }
}
