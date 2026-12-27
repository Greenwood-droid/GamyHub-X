package com.gamyhub.x.engine

interface TouchBackend {
    val name: String
    fun isAvailable(): Boolean
    fun start(screenWidth: Int, screenHeight: Int): Boolean
    fun stop()
    fun touchDown(slot: Int, x: Float, y: Float): Boolean
    fun touchMove(slot: Int, x: Float, y: Float): Boolean
    fun touchUp(slot: Int): Boolean
    fun releaseAll()
}
