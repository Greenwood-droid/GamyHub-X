package com.gamyhub.x.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.gamyhub.x.GamyHubApp
import com.gamyhub.x.util.AppLogger

/**
 * Service d'Accessibilité dédié au fallback tactile (dispatchGesture)
 * et à la détection automatique des jeux lancés manuellement.
 *
 * Note v1.6 : l'écoute clavier est centralisée dans un seul canal unique
 * (captureHostView.dispatchKeyEvent, comme en v1.0) pour éviter tout doublon
 * ou conflit sur le D-Pad.
 */
class GamyHubAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: GamyHubAccessibilityService? = null
            private set
    }

    private var lastDetectedPackage: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AppLogger.i("A11y", "AccessibilityService connected (single keyboard channel mode)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName || pkg == lastDetectedPackage) return
        lastDetectedPackage = pkg

        val app = application as? GamyHubApp ?: return
        if (!app.settings.autoDetectGames) return

        val profile = app.profileRepository.getByPackage(pkg) ?: return
        app.settings.activeProfileId = profile.id
        AppLogger.i("A11y", "Auto-detected game: $pkg -> profile '${profile.name}'")

        val intent = Intent(this, FloatingOverlayService::class.java).apply {
            action = FloatingOverlayService.ACTION_LOAD_PROFILE
            putExtra(FloatingOverlayService.EXTRA_PROFILE_ID, profile.id)
        }
        startForegroundService(intent)
    }

    override fun onInterrupt() {
        AppLogger.w("A11y", "AccessibilityService interrupted")
    }

    override fun onDestroy() {
        instance = null
        AppLogger.i("A11y", "AccessibilityService destroyed")
        super.onDestroy()
    }
}
