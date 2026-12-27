package com.gamyhub.x.input

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import com.gamyhub.x.data.KeyProfile
import com.gamyhub.x.data.SecondaryFireMode
import com.gamyhub.x.data.WidgetType
import com.gamyhub.x.engine.TouchBackend
import com.gamyhub.x.util.AppLogger
import kotlin.math.hypot
import kotlin.math.min

/**
 * Routeur d'entrées clavier / souris / manette -> actions multi-touch strictes.
 * Supporte aussi un mode PAUSE (pour saisir du texte avec le clavier normalement).
 */
class InputRouter(
    private val backendProvider: () -> TouchBackend?,
    private val screenWidthProvider: () -> Int,
    private val screenHeightProvider: () -> Int,
    private val onAimToggleRequested: () -> Unit,
    private val onOverlayToggleRequested: () -> Unit,
    private val onPauseToggleRequested: () -> Unit
) {
    companion object {
        const val SLOT_DPAD = 2
        private val GENERAL_SLOTS = listOf(3, 4, 5, 6, 7)
    }

    private val handler = Handler(Looper.getMainLooper())
    val pointerController = PointerCaptureController(
        backendProvider = backendProvider,
        screenWidthProvider = screenWidthProvider,
        screenHeightProvider = screenHeightProvider
    )

    private var activeProfile: KeyProfile? = null
    private var paused = false
    private val pressedKeys = mutableSetOf<Int>()
    private val widgetSlots = mutableMapOf<String, Int>()
    private val turboRunnables = mutableMapOf<String, Runnable>()
    private var dpadDown = false

    fun setProfile(profile: KeyProfile?) {
        releaseAll()
        activeProfile = profile
        if (profile != null) {
            AppLogger.i("Router", "Loaded profile '${profile.name}' (${profile.widgets.size} widgets)")
        }
    }

    fun getProfile(): KeyProfile? = activeProfile

    fun isPaused(): Boolean = paused

    fun setPaused(pause: Boolean) {
        if (paused == pause) return
        paused = pause
        if (paused) {
            releaseAll()
        }
        AppLogger.i("Router", "Mapper paused=$paused")
    }

    fun onKeyEvent(event: KeyEvent): Boolean {
        val profile = activeProfile ?: return false
        val code = event.keyCode
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val isUp = event.action == KeyEvent.ACTION_UP

        // Touche de pause toujours active (même quand le mapper est en pause)
        if (isDown && event.repeatCount == 0 && code == profile.togglePauseKeyCode) {
            onPauseToggleRequested()
            return true
        }

        // Quand le mapper est en pause, laisse passer 100% du clavier pour taper du texte
        if (paused) return false

        // Raccourcis globaux (toggle caméra libre & ouverture/fermeture overlay)
        if (isDown && event.repeatCount == 0) {
            if (code == profile.toggleAimKeyCode) {
                onAimToggleRequested()
                return true
            }
            if (code == profile.toggleOverlayKeyCode) {
                onOverlayToggleRequested()
                return true
            }
        }

        if (isDown && event.repeatCount > 0) {
            return isKeyMapped(code, profile)
        }

        if (isDown) pressedKeys.add(code)
        if (isUp) pressedKeys.remove(code)

        var handled = false
        val backend = backendProvider()
        val w = screenWidthProvider().toFloat()
        val h = screenHeightProvider().toFloat()

        for (widget in profile.widgets) {
            when (widget.type) {
                WidgetType.DPAD -> {
                    if (code == widget.keyUp || code == widget.keyDown ||
                        code == widget.keyLeft || code == widget.keyRight ||
                        code == widget.keyWalk
                    ) {
                        if (backend != null) updateDpad(widget, backend, w, h)
                        handled = true
                    }
                }
                WidgetType.TAP -> {
                    if (code == widget.keyCode) {
                        if (backend != null) {
                            if (isDown) {
                                val slot = acquireSlot(widget.id)
                                if (slot != null) backend.touchDown(slot, widget.x * w, widget.y * h)
                            } else if (isUp) {
                                releaseSlot(widget.id, backend)
                            }
                        }
                        handled = true
                    }
                }
                WidgetType.SWIPE -> {
                    if (code == widget.keyCode && isDown && backend != null) {
                        val (endXNorm, endYNorm) = widget.computeSwipeEnd()
                        AppLogger.i(
                            "Swipe",
                            "dir=${widget.swipeDirection} (${widget.x},${widget.y}) -> ($endXNorm,$endYNorm) ${widget.durationMs}ms"
                        )
                        performSwipe(
                            widget.id,
                            widget.x * w,
                            widget.y * h,
                            endXNorm * w,
                            endYNorm * h,
                            widget.durationMs,
                            backend
                        )
                        handled = true
                    } else if (code == widget.keyCode) {
                        handled = true
                    }
                }
                WidgetType.MACRO_TURBO -> {
                    if (code == widget.keyCode) {
                        if (backend != null) {
                            if (isDown) startTurbo(widget.id, widget.x * w, widget.y * h, widget.repeatDelayMs, backend)
                            if (isUp) stopTurbo(widget.id, backend)
                        }
                        handled = true
                    }
                }
                WidgetType.AIM_PAD -> {
                    if (widget.secondaryFireMode == SecondaryFireMode.KEY && code == widget.secondaryFireKey) {
                        if (backend != null) {
                            if (isDown) pointerController.triggerSecondaryDown(widget, backend, w, h)
                            if (isUp) pointerController.triggerSecondaryUp(backend)
                        }
                        handled = true
                    }
                }
                WidgetType.PRIMARY_FIRE -> {
                    if (code == widget.keyCode) {
                        if (backend != null) {
                            if (isDown) backend.touchDown(PointerCaptureController.SLOT_PRIMARY_FIRE, widget.x * w, widget.y * h)
                            if (isUp) backend.touchUp(PointerCaptureController.SLOT_PRIMARY_FIRE)
                        }
                        handled = true
                    }
                }
            }
        }
        return handled
    }


    fun onRawRelativeMove(dx: Int, dy: Int) {
        if (paused) return
        val aimWidget = activeProfile?.widgets?.firstOrNull { it.type == WidgetType.AIM_PAD }
        pointerController.handleRawDelta(dx.toFloat(), dy.toFloat(), aimWidget)
    }

    fun onRawMouseButton(linuxBtn: Int, isDown: Boolean) {
        if (paused) return
        val profile = activeProfile ?: return
        val aimWidget = profile.widgets.firstOrNull { it.type == WidgetType.AIM_PAD }
        val fireWidget = profile.widgets.firstOrNull { it.type == WidgetType.PRIMARY_FIRE }
        when (linuxBtn) {
            LinuxKeyCodeMap.BTN_LEFT -> pointerController.handleRawMouseButton(true, isDown, aimWidget, fireWidget)
            LinuxKeyCodeMap.BTN_RIGHT -> pointerController.handleRawMouseButton(false, isDown, aimWidget, fireWidget)
        }
    }

    fun onCapturedPointerEvent(event: MotionEvent, isCapturedEvent: Boolean = true): Boolean {
        if (paused) return false
        val profile = activeProfile ?: return false
        val aimWidget = profile.widgets.firstOrNull { it.type == WidgetType.AIM_PAD }
        val fireWidget = profile.widgets.firstOrNull { it.type == WidgetType.PRIMARY_FIRE }
        return pointerController.handleCapturedMotion(event, aimWidget, fireWidget, isCapturedEvent)
    }

    // Support évolutif pour les manettes (joysticks / gâchettes)
    fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (paused) return false
        val profile = activeProfile ?: return false
        val backend = backendProvider() ?: return false
        val dpad = profile.widgets.firstOrNull { it.type == WidgetType.DPAD } ?: return false
        val lx = event.getAxisValue(MotionEvent.AXIS_X)
        val ly = event.getAxisValue(MotionEvent.AXIS_Y)
        if (hypot(lx.toDouble(), ly.toDouble()) > 0.15) {
            val w = screenWidthProvider().toFloat()
            val h = screenHeightProvider().toFloat()
            val r = dpad.radius * min(w, h)
            val tx = dpad.x * w + lx * r
            val ty = dpad.y * h + ly * r
            if (!dpadDown) {
                dpadDown = backend.touchDown(SLOT_DPAD, tx, ty)
            } else {
                backend.touchMove(SLOT_DPAD, tx, ty)
            }
            return true
        } else if (dpadDown && pressedKeys.none {
                it == dpad.keyUp || it == dpad.keyDown || it == dpad.keyLeft || it == dpad.keyRight
            }
        ) {
            backend.touchUp(SLOT_DPAD)
            dpadDown = false
        }
        return false
    }

    fun setAimModeActive(active: Boolean) {
        val aimWidget = activeProfile?.widgets?.firstOrNull { it.type == WidgetType.AIM_PAD }
        pointerController.setAimActive(active, aimWidget)
    }

    private fun updateDpad(widget: com.gamyhub.x.data.MappingWidget, backend: TouchBackend, w: Float, h: Float) {
        var dx = 0f
        var dy = 0f
        if (pressedKeys.contains(widget.keyLeft)) dx -= 1f
        if (pressedKeys.contains(widget.keyRight)) dx += 1f
        if (pressedKeys.contains(widget.keyUp)) dy -= 1f
        if (pressedKeys.contains(widget.keyDown)) dy += 1f

        val cx = widget.x * w
        val cy = widget.y * h

        if (dx == 0f && dy == 0f) {
            if (dpadDown) {
                backend.touchMove(SLOT_DPAD, cx, cy)
                backend.touchUp(SLOT_DPAD)
                dpadDown = false
            }
            return
        }

        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val walkScale = if (pressedKeys.contains(widget.keyWalk)) widget.walkFactor else 1f
        val r = widget.radius * min(w, h) * walkScale
        val tx = cx + (dx / len) * r
        val ty = cy + (dy / len) * r

        if (!dpadDown) {
            dpadDown = backend.touchDown(SLOT_DPAD, cx, cy)
            backend.touchMove(SLOT_DPAD, tx, ty)
        } else {
            backend.touchMove(SLOT_DPAD, tx, ty)
        }
    }

    private fun performSwipe(
        widgetId: String,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
        backend: TouchBackend
    ) {
        val slot = acquireSlot(widgetId) ?: return
        val steps = 10
        val stepDelay = (durationMs / steps).coerceAtLeast(10L)
        backend.touchDown(slot, startX, startY)
        for (i in 1..steps) {
            val t = i.toFloat() / steps.toFloat()
            val px = startX + (endX - startX) * t
            val py = startY + (endY - startY) * t
            handler.postDelayed({
                backend.touchMove(slot, px, py)
                if (i == steps) {
                    releaseSlot(widgetId, backend)
                }
            }, i * stepDelay)
        }
    }

    private fun startTurbo(widgetId: String, x: Float, y: Float, delayMs: Long, backend: TouchBackend) {
        stopTurbo(widgetId, backend)
        val safeDelay = delayMs.coerceAtLeast(25L)
        val slot = acquireSlot(widgetId) ?: return
        var isPressed = false
        val runnable = object : Runnable {
            override fun run() {
                if (!isPressed) {
                    backend.touchDown(slot, x, y)
                    isPressed = true
                    handler.postDelayed(this, safeDelay / 2)
                } else {
                    backend.touchUp(slot)
                    isPressed = false
                    handler.postDelayed(this, safeDelay / 2)
                }
            }
        }
        turboRunnables[widgetId] = runnable
        handler.post(runnable)
    }

    private fun stopTurbo(widgetId: String, backend: TouchBackend) {
        turboRunnables.remove(widgetId)?.let { handler.removeCallbacks(it) }
        releaseSlot(widgetId, backend)
    }

    private fun acquireSlot(widgetId: String): Int? {
        widgetSlots[widgetId]?.let { return it }
        val free = GENERAL_SLOTS.firstOrNull { !widgetSlots.values.contains(it) } ?: return null
        widgetSlots[widgetId] = free
        return free
    }

    private fun releaseSlot(widgetId: String, backend: TouchBackend) {
        val slot = widgetSlots.remove(widgetId) ?: return
        backend.touchUp(slot)
    }

    private fun isKeyMapped(code: Int, profile: KeyProfile): Boolean {
        if (code == profile.toggleAimKeyCode ||
            code == profile.toggleOverlayKeyCode ||
            code == profile.togglePauseKeyCode
        ) return true
        return profile.widgets.any { w ->
            w.keyCode == code ||
                (w.type == WidgetType.DPAD && (
                    code == w.keyUp || code == w.keyDown ||
                        code == w.keyLeft || code == w.keyRight ||
                        code == w.keyWalk
                    )) ||
                (w.type == WidgetType.AIM_PAD &&
                    w.secondaryFireMode == SecondaryFireMode.KEY &&
                    code == w.secondaryFireKey)
        }
    }

    fun releaseAll() {
        turboRunnables.values.forEach { handler.removeCallbacks(it) }
        turboRunnables.clear()
        widgetSlots.clear()
        pressedKeys.clear()
        dpadDown = false
        pointerController.releaseAimAndButtons()
        backendProvider()?.releaseAll()
    }
}
