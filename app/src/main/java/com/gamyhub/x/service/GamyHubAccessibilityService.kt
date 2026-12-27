package com.gamyhub.x.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.gamyhub.x.GamyHubApp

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

        // Démarre/actualise automatiquement l'overlay avec le profil du jeu détecté
        val intent = Intent(this, FloatingOverlayService::class.java).apply {
            action = FloatingOverlayService.ACTION_LOAD_PROFILE
            putExtra(FloatingOverlayService.EXTRA_PROFILE_ID, profile.id)
        }
        startForegroundService(intent)
    }

    override fun onInterrupt() {
        // Rien à libérer immédiatement
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }
}
