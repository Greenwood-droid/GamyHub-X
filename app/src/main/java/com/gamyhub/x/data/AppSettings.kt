package com.gamyhub.x.data

import android.content.Context
import android.view.KeyEvent

class AppSettings(context: Context) {

    private val prefs = context.getSharedPreferences("gamyhub_prefs", Context.MODE_PRIVATE)

    var setupCompleted: Boolean
        get() = prefs.getBoolean("setup_completed", false)
        set(value) = prefs.edit().putBoolean("setup_completed", value).apply()

    // "auto", "fr", "en"
    var languageCode: String
        get() = prefs.getString("language_code", "auto") ?: "auto"
        set(value) = prefs.edit().putString("language_code", value).apply()

    var backendMode: BackendMode
        get() {
            val raw = prefs.getString("backend_mode", BackendMode.HYBRID_AUTO.name)
            return runCatching { BackendMode.valueOf(raw ?: "") }
                .getOrDefault(BackendMode.HYBRID_AUTO)
        }
        set(value) = prefs.edit().putString("backend_mode", value.name).apply()

    var bubbleOpacity: Float
        get() = prefs.getFloat("bubble_opacity", 0.75f).coerceIn(0.15f, 1.0f)
        set(value) = prefs.edit().putFloat("bubble_opacity", value.coerceIn(0.15f, 1.0f)).apply()

    var autoDetectGames: Boolean
        get() = prefs.getBoolean("auto_detect_games", true)
        set(value) = prefs.edit().putBoolean("auto_detect_games", value).apply()

    var globalOverlayToggleKey: Int
        get() = prefs.getInt("overlay_toggle_key", KeyEvent.KEYCODE_F2)
        set(value) = prefs.edit().putInt("overlay_toggle_key", value).apply()

    var activeProfileId: String?
        get() = prefs.getString("active_profile_id", null)
        set(value) = prefs.edit().putString("active_profile_id", value).apply()
}
