package com.gamyhub.x.engine

interface EvdevCallback {
    fun onNativeKey(linuxCode: Int, value: Int)
    fun onNativeRel(dx: Int, dy: Int)
    fun onNativeBtn(linuxBtn: Int, value: Int)
}

object NativeUinputBridge {
    private var libraryLoaded = false

    init {
        libraryLoaded = runCatching {
            System.loadLibrary("gamyhub_uinput")
            true
        }.getOrDefault(false)
    }

    fun isLibraryLoaded(): Boolean = libraryLoaded

    // --- uinput multi-touch ---
    external fun nativeOpen(width: Int, height: Int): Boolean
    external fun nativeClose()
    external fun nativeIsOpen(): Boolean
    external fun nativeTouchDown(slot: Int, x: Int, y: Int): Boolean
    external fun nativeTouchMove(slot: Int, x: Int, y: Int): Boolean
    external fun nativeTouchUp(slot: Int): Boolean
    external fun nativeReleaseAll()

    // --- evdev monitor (EVIOCGRAB) ---
    external fun nativeStartEvdev(callback: EvdevCallback): Boolean
    external fun nativeSetEvdevGrab(grabKeyboard: Boolean, grabPointer: Boolean)
    external fun nativeEvdevDeviceCount(): Int
    external fun nativeStopEvdev()
}
