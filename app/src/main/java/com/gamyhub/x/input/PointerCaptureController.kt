package com.gamyhub.x.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import com.gamyhub.x.data.AimMode
import com.gamyhub.x.data.MappingWidget
import com.gamyhub.x.data.SecondaryFireMode
import com.gamyhub.x.engine.TouchBackend
import com.gamyhub.x.util.AppLogger
import kotlin.math.abs

/**
 * Contrôleur PointerCapture unifié (v1.6).
 *
 * Injecte TOUT (Aim caméra = Slot 0, Tir principal LMB = Slot 1, Tir secondaire = Slot 8)
 * sur le MÊME canal TouchBackend que le D-Pad et le clavier (Slot 2..7),
 * garantissant la coordination multi-touch complète dans les jeux.
 */
class PointerCaptureController(
    private val backendProvider: () -> TouchBackend?,
    private val screenWidthProvider: () -> Int,
    private val screenHeightProvider: () -> Int
) {
    companion object {
        const val SLOT_AIM = 0
        const val SLOT_PRIMARY_FIRE = 1
        const val SLOT_SECONDARY_FIRE = 8
    }

    private val handler = Handler(Looper.getMainLooper())
    private var aimActive = false
    private var aimFingerDown = false
    private var virtualX = 0f
    private var virtualY = 0f
    private var smoothedDx = 0f
    private var smoothedDy = 0f

    // Mémoire pour fallback delta si AXIS_RELATIVE n'est pas renseigné
    private var hasLastRawPos = false
    private var lastRawX = 0f
    private var lastRawY = 0f

    private var primaryFireDown = false
    private var secondaryFireDown = false

    private var lastTapUpTimeMs = 0L
    private var longHoldTriggered = false
    private var longHoldRunnable: Runnable? = null

    fun setAimActive(active: Boolean, aimWidget: MappingWidget?) {
        if (aimActive == active) return
        aimActive = active
        hasLastRawPos = false
        if (!active) {
            releaseAimAndButtons()
        } else if (aimWidget != null) {
            val w = screenWidthProvider().toFloat()
            val h = screenHeightProvider().toFloat()
            virtualX = aimWidget.x * w
            virtualY = aimWidget.y * h
            smoothedDx = 0f
            smoothedDy = 0f
            AppLogger.i("Aim", "Aim mode ON (mode=${aimWidget.aimMode}, start=${virtualX.toInt()},${virtualY.toInt()})")
        }
    }

    fun isAimActive(): Boolean = aimActive

    fun handleCapturedMotion(
        event: MotionEvent,
        aimWidget: MappingWidget?,
        primaryFireWidget: MappingWidget?,
        isCapturedEvent: Boolean = true
    ): Boolean {
        if (!aimActive || aimWidget == null) return false
        val backend = backendProvider() ?: return false
        val w = screenWidthProvider().toFloat()
        val h = screenHeightProvider().toFloat()

        // 1. Boutons souris / touchpad (LMB = Tir principal Slot 1, RMB = Tir secondaire Slot 8)
        when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS -> {
                if (event.actionButton == MotionEvent.BUTTON_PRIMARY || event.actionButton == 0) {
                    handlePrimaryPress(event, aimWidget, primaryFireWidget, backend, w, h)
                    return true
                }
                if (event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                    triggerSecondaryDown(aimWidget, backend, w, h)
                    return true
                }
            }
            MotionEvent.ACTION_BUTTON_RELEASE -> {
                if (event.actionButton == MotionEvent.BUTTON_PRIMARY || event.actionButton == 0) {
                    handlePrimaryRelease(backend)
                    return true
                }
                if (event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                    triggerSecondaryUp(backend)
                    return true
                }
            }
            MotionEvent.ACTION_DOWN -> {
                // Capture fiable du clic gauche même si buttonState vaut 0 en mode capturé
                val isSecondary = (event.buttonState and MotionEvent.BUTTON_SECONDARY) != 0
                if (isSecondary) {
                    triggerSecondaryDown(aimWidget, backend, w, h)
                } else {
                    handlePrimaryPress(event, aimWidget, primaryFireWidget, backend, w, h)
                }
                lastRawX = event.rawX
                lastRawY = event.rawY
                hasLastRawPos = true
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                hasLastRawPos = false
                if (primaryFireDown) handlePrimaryRelease(backend)
                if (secondaryFireDown && !longHoldTriggered) triggerSecondaryUp(backend)
                return true
            }
        }

        // 2. Déplacement caméra (Slot 0 sur le même backend que D-Pad / clavier)
        val action = event.actionMasked
        if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_HOVER_MOVE) {
            return false
        }

        val cfg = aimWidget.aimConfig
        var rawDx = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
        var rawDy = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)

        if (rawDx == 0f && rawDy == 0f) {
            if (isCapturedEvent && (event.x != 0f || event.y != 0f)) {
                rawDx = event.x
                rawDy = event.y
            } else {
                val curX = event.rawX
                val curY = event.rawY
                if (!hasLastRawPos) {
                    lastRawX = curX
                    lastRawY = curY
                    hasLastRawPos = true
                    return true
                }
                rawDx = curX - lastRawX
                rawDy = curY - lastRawY
                lastRawX = curX
                lastRawY = curY
            }
        }

        // Zone morte anti-tremblement
        if (abs(rawDx) < cfg.deadzone) rawDx = 0f
        if (abs(rawDy) < cfg.deadzone) rawDy = 0f
        if (rawDx == 0f && rawDy == 0f) return true

        // Lissage exponentiel
        val alpha = (1f - cfg.smoothing.coerceIn(0f, 0.92f))
        smoothedDx += (rawDx - smoothedDx) * alpha
        smoothedDy += (rawDy - smoothedDy) * alpha

        val scaledDx = smoothedDx * cfg.sensitivityX
        val scaledDy = smoothedDy * cfg.sensitivityY

        when (aimWidget.aimMode) {
            AimMode.RELATIVE -> {
                if (!aimFingerDown) {
                    virtualX = aimWidget.x * w
                    virtualY = aimWidget.y * h
                    aimFingerDown = backend.touchDown(SLOT_AIM, virtualX, virtualY)
                }
                val nextX = virtualX + scaledDx
                val nextY = virtualY + scaledDy
                val margin = cfg.resetMarginPx.coerceAtLeast(24f)

                if (nextX <= margin || nextX >= w - margin || nextY <= margin || nextY >= h - margin) {
                    backend.touchUp(SLOT_AIM)
                    virtualX = aimWidget.x * w
                    virtualY = aimWidget.y * h
                    aimFingerDown = backend.touchDown(SLOT_AIM, virtualX, virtualY)
                } else {
                    virtualX = nextX
                    virtualY = nextY
                    backend.touchMove(SLOT_AIM, virtualX, virtualY)
                }
            }
            AimMode.ABSOLUTE -> {
                if (!aimFingerDown) {
                    virtualX = (aimWidget.x * w).coerceIn(0f, w - 1f)
                    virtualY = (aimWidget.y * h).coerceIn(0f, h - 1f)
                    aimFingerDown = backend.touchDown(SLOT_AIM, virtualX, virtualY)
                }
                virtualX = (virtualX + scaledDx).coerceIn(0f, w - 1f)
                virtualY = (virtualY + scaledDy).coerceIn(0f, h - 1f)
                backend.touchMove(SLOT_AIM, virtualX, virtualY)
            }
        }
        return true
    }


    /**
     * Entrée directe depuis le moniteur C++ evdev (zéro PointerCapture overlay, zéro gel).
     */
    fun handleRawDelta(rawDxIn: Float, rawDyIn: Float, aimWidget: MappingWidget?) {
        if (!aimActive || aimWidget == null) return
        val backend = backendProvider() ?: return
        val w = screenWidthProvider().toFloat()
        val h = screenHeightProvider().toFloat()

        val cfg = aimWidget.aimConfig
        var rawDx = rawDxIn
        var rawDy = rawDyIn
        if (abs(rawDx) < cfg.deadzone) rawDx = 0f
        if (abs(rawDy) < cfg.deadzone) rawDy = 0f
        if (rawDx == 0f && rawDy == 0f) return

        val alpha = (1f - cfg.smoothing.coerceIn(0f, 0.92f))
        smoothedDx += (rawDx - smoothedDx) * alpha
        smoothedDy += (rawDy - smoothedDy) * alpha

        val scaledDx = smoothedDx * cfg.sensitivityX
        val scaledDy = smoothedDy * cfg.sensitivityY

        when (aimWidget.aimMode) {
            AimMode.RELATIVE -> {
                if (!aimFingerDown) {
                    virtualX = aimWidget.x * w
                    virtualY = aimWidget.y * h
                    aimFingerDown = backend.touchDown(SLOT_AIM, virtualX, virtualY)
                }
                val nextX = virtualX + scaledDx
                val nextY = virtualY + scaledDy
                val margin = cfg.resetMarginPx.coerceAtLeast(24f)

                if (nextX <= margin || nextX >= w - margin || nextY <= margin || nextY >= h - margin) {
                    backend.touchUp(SLOT_AIM)
                    virtualX = aimWidget.x * w
                    virtualY = aimWidget.y * h
                    aimFingerDown = backend.touchDown(SLOT_AIM, virtualX, virtualY)
                } else {
                    virtualX = nextX
                    virtualY = nextY
                    backend.touchMove(SLOT_AIM, virtualX, virtualY)
                }
            }
            AimMode.ABSOLUTE -> {
                if (!aimFingerDown) {
                    virtualX = (aimWidget.x * w).coerceIn(0f, w - 1f)
                    virtualY = (aimWidget.y * h).coerceIn(0f, h - 1f)
                    aimFingerDown = backend.touchDown(SLOT_AIM, virtualX, virtualY)
                }
                virtualX = (virtualX + scaledDx).coerceIn(0f, w - 1f)
                virtualY = (virtualY + scaledDy).coerceIn(0f, h - 1f)
                backend.touchMove(SLOT_AIM, virtualX, virtualY)
            }
        }
    }

    fun handleRawMouseButton(
        isPrimary: Boolean,
        isDown: Boolean,
        aimWidget: MappingWidget?,
        primaryFireWidget: MappingWidget?
    ) {
        if (!aimActive || aimWidget == null) return
        val backend = backendProvider() ?: return
        val w = screenWidthProvider().toFloat()
        val h = screenHeightProvider().toFloat()

        if (isPrimary) {
            if (isDown) {
                val now = SystemClock.uptimeMillis()
                if (aimWidget.secondaryFireMode == SecondaryFireMode.DOUBLE_TAP &&
                    (now - lastTapUpTimeMs) in 1..260L
                ) {
                    triggerSecondaryDown(aimWidget, backend, w, h)
                    return
                }
                val fx = (primaryFireWidget?.x ?: 0.84f) * w
                val fy = (primaryFireWidget?.y ?: 0.74f) * h
                primaryFireDown = backend.touchDown(SLOT_PRIMARY_FIRE, fx, fy)
                if (aimWidget.secondaryFireMode == SecondaryFireMode.LONG_HOLD) {
                    longHoldTriggered = false
                    cancelLongHold()
                    longHoldRunnable = Runnable {
                        if (primaryFireDown && !longHoldTriggered) {
                            longHoldTriggered = true
                            triggerSecondaryDown(aimWidget, backend, w, h)
                        }
                    }
                    handler.postDelayed(longHoldRunnable!!, aimWidget.secondaryFireHoldMs.coerceAtLeast(120L))
                }
            } else {
                handlePrimaryRelease(backend)
            }
        } else {
            if (isDown) triggerSecondaryDown(aimWidget, backend, w, h)
            else triggerSecondaryUp(backend)
        }
    }

    private fun handlePrimaryPress(
        event: MotionEvent,
        aimWidget: MappingWidget,
        primaryFireWidget: MappingWidget?,
        backend: TouchBackend,
        w: Float,
        h: Float
    ) {
        val now = event.eventTime
        if (aimWidget.secondaryFireMode == SecondaryFireMode.DOUBLE_TAP &&
            (now - lastTapUpTimeMs) in 1..260L
        ) {
            triggerSecondaryDown(aimWidget, backend, w, h)
            return
        }

        val fx = (primaryFireWidget?.x ?: 0.84f) * w
        val fy = (primaryFireWidget?.y ?: 0.74f) * h
        primaryFireDown = backend.touchDown(SLOT_PRIMARY_FIRE, fx, fy)
        AppLogger.i("Aim", "LMB down -> slot=$SLOT_PRIMARY_FIRE (${fx.toInt()},${fy.toInt()}) ok=$primaryFireDown")

        if (aimWidget.secondaryFireMode == SecondaryFireMode.LONG_HOLD) {
            longHoldTriggered = false
            cancelLongHold()
            longHoldRunnable = Runnable {
                if (primaryFireDown && !longHoldTriggered) {
                    longHoldTriggered = true
                    triggerSecondaryDown(aimWidget, backend, w, h)
                }
            }
            handler.postDelayed(longHoldRunnable!!, aimWidget.secondaryFireHoldMs.coerceAtLeast(120L))
        }
    }

    private fun handlePrimaryRelease(backend: TouchBackend) {
        cancelLongHold()
        lastTapUpTimeMs = SystemClock.uptimeMillis()
        if (primaryFireDown) {
            backend.touchUp(SLOT_PRIMARY_FIRE)
            primaryFireDown = false
        }
        if (secondaryFireDown && longHoldTriggered) {
            triggerSecondaryUp(backend)
            longHoldTriggered = false
        }
    }

    fun triggerSecondaryDown(
        aimWidget: MappingWidget,
        backend: TouchBackend,
        w: Float,
        h: Float
    ) {
        if (secondaryFireDown) return
        val sx = aimWidget.secondaryFireX * w
        val sy = aimWidget.secondaryFireY * h
        secondaryFireDown = backend.touchDown(SLOT_SECONDARY_FIRE, sx, sy)
    }

    fun triggerSecondaryUp(backend: TouchBackend) {
        if (!secondaryFireDown) return
        backend.touchUp(SLOT_SECONDARY_FIRE)
        secondaryFireDown = false
    }

    private fun cancelLongHold() {
        longHoldRunnable?.let { handler.removeCallbacks(it) }
        longHoldRunnable = null
    }

    fun releaseAimAndButtons() {
        cancelLongHold()
        val backend = backendProvider()
        if (backend != null) {
            if (aimFingerDown) backend.touchUp(SLOT_AIM)
            if (primaryFireDown) backend.touchUp(SLOT_PRIMARY_FIRE)
            if (secondaryFireDown) backend.touchUp(SLOT_SECONDARY_FIRE)
        }
        aimFingerDown = false
        primaryFireDown = false
        secondaryFireDown = false
        longHoldTriggered = false
        hasLastRawPos = false
        smoothedDx = 0f
        smoothedDy = 0f
    }
}
