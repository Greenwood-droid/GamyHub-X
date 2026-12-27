package com.gamyhub.x.engine

import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.util.SparseArray
import com.gamyhub.x.service.GamyHubAccessibilityService

/**
 * Fallback universel via AccessibilityService.dispatchGesture.
 * Fonctionne sans Root ni PC d'Android 11 à Android 17+.
 */
class AccessibilityBackend : TouchBackend {

    override val name: String = "AccessibilityService (Universal)"

    private data class Point(var x: Float, var y: Float)

    private val activeStrokes = SparseArray<GestureDescription.StrokeDescription>()
    private val lastPoints = SparseArray<Point>()
    private var running = false

    override fun isAvailable(): Boolean = GamyHubAccessibilityService.instance != null

    override fun start(screenWidth: Int, screenHeight: Int): Boolean {
        running = isAvailable()
        return running
    }

    override fun stop() {
        releaseAll()
        running = false
    }

    @Synchronized
    override fun touchDown(slot: Int, x: Float, y: Float): Boolean {
        val service = GamyHubAccessibilityService.instance ?: return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 40L, true)
        activeStrokes.put(slot, stroke)
        lastPoints.put(slot, Point(x, y))
        return dispatch(service, stroke)
    }

    @Synchronized
    override fun touchMove(slot: Int, x: Float, y: Float): Boolean {
        val service = GamyHubAccessibilityService.instance ?: return false
        val prevStroke = activeStrokes.get(slot) ?: return touchDown(slot, x, y)
        val prevPt = lastPoints.get(slot) ?: Point(x, y)
        val path = Path().apply {
            moveTo(prevPt.x, prevPt.y)
            lineTo(x, y)
        }
        return runCatching {
            val nextStroke = prevStroke.continueStroke(path, 0L, 16L, true)
            activeStrokes.put(slot, nextStroke)
            prevPt.x = x
            prevPt.y = y
            dispatch(service, nextStroke)
        }.getOrElse {
            touchDown(slot, x, y)
        }
    }

    @Synchronized
    override fun touchUp(slot: Int): Boolean {
        val service = GamyHubAccessibilityService.instance
        val prevStroke = activeStrokes.get(slot)
        val prevPt = lastPoints.get(slot)
        activeStrokes.remove(slot)
        lastPoints.remove(slot)
        if (service == null || prevStroke == null || prevPt == null) return false

        val path = Path().apply { moveTo(prevPt.x, prevPt.y) }
        return runCatching {
            val endStroke = prevStroke.continueStroke(path, 0L, 10L, false)
            dispatch(service, endStroke)
        }.getOrDefault(true)
    }

    @Synchronized
    override fun releaseAll() {
        val keys = IntArray(activeStrokes.size()) { activeStrokes.keyAt(it) }
        keys.forEach { touchUp(it) }
    }

    private fun dispatch(
        service: GamyHubAccessibilityService,
        stroke: GestureDescription.StrokeDescription
    ): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        return service.dispatchGesture(gesture, null, null)
    }
}
