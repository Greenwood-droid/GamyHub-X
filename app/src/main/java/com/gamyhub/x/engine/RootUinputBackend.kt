package com.gamyhub.x.engine

import kotlin.math.roundToInt

/**
 * Mode Root (su / /dev/uinput via C++ NDK uinput).
 * Assure une latence quasi nulle et un multi-touch matériel Protocol B (10 slots).
 */
class RootUinputBackend : TouchBackend {

    override val name: String = "Root (uinput C++ NDK)"

    override fun isAvailable(): Boolean {
        if (!NativeUinputBridge.isLibraryLoaded()) return false
        return runCatching {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
            val exit = process.waitFor()
            exit == 0
        }.getOrDefault(false)
    }

    override fun start(screenWidth: Int, screenHeight: Int): Boolean {
        if (!NativeUinputBridge.isLibraryLoaded()) return false
        // Autorise l'écriture sur /dev/uinput via su afin que la lib C++ NDK puisse ouvrir le périphérique
        runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "chmod 666 /dev/uinput"))
            p.waitFor()
        }
        return NativeUinputBridge.nativeOpen(screenWidth, screenHeight)
    }

    override fun stop() {
        if (NativeUinputBridge.isLibraryLoaded()) {
            NativeUinputBridge.nativeClose()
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
