package com.gamyhub.x.engine

import android.content.Context
import com.gamyhub.x.data.AppSettings
import com.gamyhub.x.data.BackendMode

class BackendManager(
    private val context: Context,
    private val settings: AppSettings
) {
    private val rootBackend = RootUinputBackend()
    private val shizukuBackend = ShizukuBackend()
    private val accessibilityBackend = AccessibilityBackend()

    var activeBackend: TouchBackend? = null
        private set

    fun selectBackend(mode: BackendMode = settings.backendMode): TouchBackend {
        return when (mode) {
            BackendMode.ROOT_UINPUT -> rootBackend
            BackendMode.SHIZUKU_ADB -> shizukuBackend
            BackendMode.ACCESSIBILITY -> accessibilityBackend
            BackendMode.HYBRID_AUTO -> when {
                rootBackend.isAvailable() -> rootBackend
                shizukuBackend.isAvailable() -> shizukuBackend
                else -> accessibilityBackend
            }
        }
    }

    fun startActiveBackend(width: Int, height: Int): Boolean {
        stop()
        val target = selectBackend()
        val started = target.start(width, height)
        if (started) {
            activeBackend = target
            return true
        }
        // En mode hybride, tente automatiquement les fallbacks inférieurs
        if (settings.backendMode == BackendMode.HYBRID_AUTO) {
            for (fallback in listOf(shizukuBackend, accessibilityBackend)) {
                if (fallback !== target && fallback.start(width, height)) {
                    activeBackend = fallback
                    return true
                }
            }
        }
        activeBackend = null
        return false
    }

    fun stop() {
        activeBackend?.releaseAll()
        activeBackend?.stop()
        activeBackend = null
    }

    fun testBackend(mode: BackendMode, width: Int, height: Int): Pair<Boolean, String> {
        val candidate = selectBackend(mode)
        if (!candidate.isAvailable()) {
            return false to "${candidate.name}: unavailable"
        }
        val started = candidate.start(width, height)
        if (!started) {
            return false to "${candidate.name}: init failed"
        }
        val cx = width * 0.5f
        val cy = height * 0.5f
        val ok = candidate.touchDown(9, cx, cy) && candidate.touchUp(9)
        candidate.stop()
        return ok to "${candidate.name}: ${if (ok) "OK" else "touch failed"}"
    }

    fun getScreenMetrics(): Pair<Int, Int> {
        val dm = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }
}
