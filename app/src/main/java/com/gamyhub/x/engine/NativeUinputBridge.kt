package com.gamyhub.x.engine

object NativeUinputBridge {
    private var libraryLoaded = false

    init {
        libraryLoaded = runCatching {
            System.loadLibrary("gamyhub_uinput")
            true
        }.getOrDefault(false)
    }

    fun isLibraryLoaded(): Boolean = libraryLoaded

    external fun nativeOpen(width: Int, height: Int): Boolean
    external fun nativeClose()
    external fun nativeIsOpen(): Boolean
    external fun nativeTouchDown(slot: Int, x: Int, y: Int): Boolean
    external fun nativeTouchMove(slot: Int, x: Int, y: Int): Boolean
    external fun nativeTouchUp(slot: Int): Boolean
    external fun nativeReleaseAll()
}
