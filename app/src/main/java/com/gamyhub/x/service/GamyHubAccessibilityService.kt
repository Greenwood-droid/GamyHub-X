package com.gamyhub.x.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.gamyhub.x.GamyHubApp
import com.gamyhub.x.util.AppLogger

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
        AppLogger.i("A11y", "AccessibilityService connected (key filtering ENABLED)")
    }

    /**
     * Intercepte globalement toutes les touches physiques (clavier/manette)
     * même lorsque le jeu est au premier plan et possède le focus.
     * Retourner true empêche la touche de fuiter vers le jeu.
     */
    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val router = FloatingOverlayService.activeInputRouter ?: return false
        val handled = router.onKeyEvent(event)
        if (handled) {
            return true
        }
        return super.onKeyEvent(event)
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
