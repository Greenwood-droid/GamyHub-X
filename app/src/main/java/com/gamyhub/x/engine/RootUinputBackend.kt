package com.gamyhub.x.engine

import com.gamyhub.x.util.AppLogger
import kotlin.math.roundToInt

/**
 * Mode Root (su / /dev/uinput via C++ NDK uinput).
 * Assure une latence quasi nulle et un multi-touch matériel Protocol B (10 slots).
 */
class RootUinputBackend : TouchBackend {

    override val name: String = "Root (uinput C++ NDK)"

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
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "chmod 666 /dev/uinput"))
            val exit = p.waitFor()
            if (exit != 0) {
                val err = p.errorStream.bufferedReader().readText().trim()
                AppLogger.w("Root", "chmod 666 /dev/uinput exit=$exit err=$err")
            }
        }.onFailure {
            AppLogger.e("Root", "chmod /dev/uinput threw", it)
        }
        val ok = NativeUinputBridge.nativeOpen(screenWidth, screenHeight)
        if (!ok) {
            AppLogger.e("Root", "nativeOpen(/dev/uinput, ${screenWidth}x${screenHeight}) returned false (check SELinux/root)")
        } else {
            AppLogger.i("Root", "uinput virtual touch opened (${screenWidth}x${screenHeight})")
        }
        return ok
    }

    override fun stop() {
        if (NativeUinputBridge.isLibraryLoaded()) {
            NativeUinputBridge.nativeClose()
            AppLogger.i("Root", "uinput virtual touch closed")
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
