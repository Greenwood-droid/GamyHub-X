package com.gamyhub.x.engine

import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.SparseArray
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import rikka.shizuku.Shizuku
import java.lang.reflect.Method

/**
 * Mode Shizuku / ADB sans fil.
 * Injecte des événements MotionEvent multi-touch via InputManager.injectInputEvent
 * sans privilèges Root (compatible Bliss OS, Android-x86, Waydroid et mobiles avec Shizuku).
 */
class ShizukuBackend : TouchBackend {

    override val name: String = "Shizuku / ADB"

    private data class PointerState(var x: Float, var y: Float, var downTime: Long)

    private val activePointers = SparseArray<PointerState>()
    private var inputManagerInstance: Any? = null
    private var injectMethod: Method? = null
    private var active = false

    override fun isAvailable(): Boolean {
        return runCatching {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    override fun start(screenWidth: Int, screenHeight: Int): Boolean {
        if (!isAvailable()) return false
        return runCatching {
            val imClass = Class.forName("android.hardware.input.InputManager")
            val getInstance = imClass.getDeclaredMethod("getInstance")
            inputManagerInstance = getInstance.invoke(null)
            injectMethod = imClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            active = inputManagerInstance != null && injectMethod != null
            active
        }.getOrDefault(false)
    }

    override fun stop() {
        releaseAll()
        active = false
    }

    @Synchronized
    override fun touchDown(slot: Int, x: Float, y: Float): Boolean {
        if (!active) return false
        val now = SystemClock.uptimeMillis()
        val isFirst = activePointers.size() == 0
        activePointers.put(slot, PointerState(x, y, now))
        val action = if (isFirst) {
            MotionEvent.ACTION_DOWN
        } else {
            val pointerIndex = activePointers.indexOfKey(slot)
            MotionEvent.ACTION_POINTER_DOWN or (pointerIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        }
        return dispatchCurrentFrame(action, now)
    }

    @Synchronized
    override fun touchMove(slot: Int, x: Float, y: Float): Boolean {
        if (!active) return false
        val state = activePointers.get(slot) ?: return false
        state.x = x
        state.y = y
        return dispatchCurrentFrame(MotionEvent.ACTION_MOVE, SystemClock.uptimeMillis())
    }

    @Synchronized
    override fun touchUp(slot: Int): Boolean {
        if (!active) return false
        val pointerIndex = activePointers.indexOfKey(slot)
        if (pointerIndex < 0) return false
        val now = SystemClock.uptimeMillis()
        val action = if (activePointers.size() == 1) {
            MotionEvent.ACTION_UP
        } else {
            MotionEvent.ACTION_POINTER_UP or (pointerIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        }
        val ok = dispatchCurrentFrame(action, now)
        activePointers.remove(slot)
        return ok
    }

    @Synchronized
    override fun releaseAll() {
        if (activePointers.size() == 0) return
        val keys = IntArray(activePointers.size()) { activePointers.keyAt(it) }
        keys.forEach { touchUp(it) }
    }

    private fun dispatchCurrentFrame(action: Int, eventTime: Long): Boolean {
        val count = activePointers.size()
        if (count == 0) return false

        val props = Array(count) { i ->
            MotionEvent.PointerProperties().apply {
                id = activePointers.keyAt(i)
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(count) { i ->
            val st = activePointers.valueAt(i)
            MotionEvent.PointerCoords().apply {
                x = st.x
                y = st.y
                pressure = 1.0f
                size = 1.0f
            }
        }
        val downTime = activePointers.valueAt(0).downTime

        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            count,
            props,
            coords,
            0,
            0,
            1.0f,
            1.0f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )

        return try {
            // INJECT_INPUT_EVENT_MODE_ASYNC = 0
            val res = injectMethod?.invoke(inputManagerInstance, event, 0) as? Boolean ?: false
            res
        } catch (_: Throwable) {
            false
        } finally {
            event.recycle()
        }
    }
}
