package com.gamyhub.x.engine

import com.gamyhub.x.util.AppLogger
import kotlin.math.roundToInt

/**
 * Mode Root (su / /dev/uinput + /dev/input/event* via C++ NDK).
 * Injection matérielle multi-touch Protocol B (10 slots simultanés sur UN SEUL périphérique).
 */
class RootUinputBackend : TouchBackend {

    override val name: String = "Root (uinput + evdev C++ NDK)"

    override fun isAvailable(): Boolean {
        if (!NativeUinputBridge.isLibraryLoaded()) {
            AppLogger.e("Root", "Native library libgamyhub_uinput.so failed to load")
            return false
        }
        return runCatching {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
            val exit = process.waitFor()
            AppLogger.i("Root", "su -c id exit=$exit")
            exit == 0
        }.getOrElse {
            AppLogger.e("Root", "su check failed", it)
            false
        }
    }

    override fun start(screenWidth: Int, screenHeight: Int): Boolean {
        if (!NativeUinputBridge.isLibraryLoaded()) return false
        runCatching {
            val p = Runtime.getRuntime().exec(
                arrayOf("su", "-c", "chmod 666 /dev/uinput /dev/input/event*")
            )
            val exit = p.waitFor()
            if (exit != 0) {
                val err = p.errorStream.bufferedReader().readText().trim()
                AppLogger.w("Root", "chmod uinput/event* exit=$exit err=$err")
            }
        }.onFailure {
            AppLogger.e("Root", "chmod uinput/event* threw", it)
        }
        val ok = NativeUinputBridge.nativeOpen(screenWidth, screenHeight)
        if (!ok) {
            AppLogger.e("Root", "nativeOpen(/dev/uinput, ${screenWidth}x${screenHeight}) returned false")
        } else {
            AppLogger.i("Root", "uinput virtual touch opened (${screenWidth}x${screenHeight})")
        }
        return ok
    }

    override fun stop() {
        if (NativeUinputBridge.isLibraryLoaded()) {
            NativeUinputBridge.nativeStopEvdev()
            NativeUinputBridge.nativeClose()
            AppLogger.i("Root", "uinput + evdev closed")
        }
    }

    override fun touchDown(slot: Int, x: Float, y: Float): Boolean {
        return NativeUinputBridge.nativeTouchDown(slot, x.roundToInt(), y.roundToInt())
    }

    override fun touchMove(slot: Int, x: Float, y: Float): Boolean {
        return NativeUinputBridge.nativeTouchMove(slot, x.roundToInt(), y.roundToInt())
    }

    override fun touchUp(slot: Int): Boolean {
        return NativeUinputBridge.nativeTouchUp(slot)
    }

    override fun releaseAll() {
        if (NativeUinputBridge.isLibraryLoaded()) {
            NativeUinputBridge.nativeReleaseAll()
        }
    }
}
