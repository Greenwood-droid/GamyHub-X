package com.gamyhub.x.engine

import android.content.Context
import com.gamyhub.x.data.AppSettings
import com.gamyhub.x.data.BackendMode
import com.gamyhub.x.util.AppLogger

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
        AppLogger.i("Backend", "Starting ${target.name} (${width}x${height})")
        val started = target.start(width, height)
        if (started) {
            activeBackend = target
            AppLogger.i("Backend", "Active backend: ${target.name}")
            return true
        }
        if (settings.backendMode == BackendMode.HYBRID_AUTO) {
            for (fallback in listOf(shizukuBackend, accessibilityBackend)) {
                if (fallback !== target) {
                    AppLogger.w("Backend", "Trying fallback: ${fallback.name}")
                    if (fallback.start(width, height)) {
                        activeBackend = fallback
                        AppLogger.i("Backend", "Fallback active: ${fallback.name}")
                        return true
                    }
                }
            }
        }
        AppLogger.e("Backend", "No backend could be started")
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
            AppLogger.w("BackendTest", "${candidate.name}: unavailable")
            return false to "${candidate.name}: unavailable"
        }
        val started = candidate.start(width, height)
        if (!started) {
            AppLogger.e("BackendTest", "${candidate.name}: init failed")
            return false to "${candidate.name}: init failed"
        }
        val cx = width * 0.5f
        val cy = height * 0.5f
        val ok = candidate.touchDown(9, cx, cy) && candidate.touchUp(9)
        candidate.stop()
        val msg = "${candidate.name}: ${if (ok) "OK" else "touch failed"}"
        AppLogger.i("BackendTest", msg)
        return ok to msg
    }

    fun getScreenMetrics(): Pair<Int, Int> {
        val dm = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }
}
