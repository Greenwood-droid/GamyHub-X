package com.gamyhub.x.input

import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import com.gamyhub.x.data.AimMode
import com.gamyhub.x.data.MappingWidget
import com.gamyhub.x.data.SecondaryFireMode
import com.gamyhub.x.engine.TouchBackend
import com.gamyhub.x.util.AppLogger
import kotlin.math.abs

/**
 * Contrôleur avancé de PointerCapture pour touchpad de PC portable et souris.
 *
 * - Mode RELATIF (défaut) : utilise AXIS_RELATIVE_X / AXIS_RELATIVE_Y (ou delta entre deux positions
 *   si le touchpad/système n'émet pas AXIS_RELATIVE) avec réinitialisation infinie du doigt virtuel.
 * - Mode DIRECT / ABSOLU : suivi direct des coordonnées X/Y sans réinitialisation.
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

    // Fallback delta quand PointerCapture n'est pas actif sur un touchpad/Bliss OS
    private var hasLastRawPos = false
    private var lastRawX = 0f
    private var lastRawY = 0f

    private var primaryFireDown = false
    private var secondaryFireDown = false

    // Alternatives touchpad pour le tir secondaire / zoom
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

        // Gestion boutons souris / touchpad (clic gauche = tir principal, droit/alternatif = zoom)
        when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS -> {
                if (event.actionButton == MotionEvent.BUTTON_PRIMARY) {
                    handlePrimaryPress(event, aimWidget, primaryFireWidget, backend, w, h)
                    return true
                }
                if (event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                    triggerSecondaryDown(aimWidget, backend, w, h)
                    return true
                }
            }
            MotionEvent.ACTION_BUTTON_RELEASE -> {
                if (event.actionButton == MotionEvent.BUTTON_PRIMARY) {
                    handlePrimaryRelease(backend)
                    return true
                }
                if (event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                    triggerSecondaryUp(backend)
                    return true
                }
            }
            MotionEvent.ACTION_DOWN -> {
                if ((event.buttonState and MotionEvent.BUTTON_PRIMARY) != 0 || !isCapturedEvent) {
                    handlePrimaryPress(event, aimWidget, primaryFireWidget, backend, w, h)
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    hasLastRawPos = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                hasLastRawPos = false
                if (primaryFireDown) {
                    handlePrimaryRelease(backend)
                }
                return true
            }
        }

        val isMove = (event.source and InputDevice.SOURCE_MOUSE_RELATIVE) != 0 ||
            event.actionMasked == MotionEvent.ACTION_MOVE ||
            event.actionMasked == MotionEvent.ACTION_HOVER_MOVE

        if (!isMove) return false

        val cfg = aimWidget.aimConfig
        var rawDx = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
        var rawDy = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)

        if (rawDx == 0f && rawDy == 0f) {
            if (isCapturedEvent && (event.source and InputDevice.SOURCE_MOUSE_RELATIVE) != 0) {
                rawDx = event.x
                rawDy = event.y
            } else {
                // Fallback pour événements hover / drag non capturés : calcule un vrai delta relatif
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

        if (rawDx == 0f && rawDy == 0f) {
            return true
        }

        // Lissage exponentiel ajustable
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
        lastTapUpTimeMs = android.os.SystemClock.uptimeMillis()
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
