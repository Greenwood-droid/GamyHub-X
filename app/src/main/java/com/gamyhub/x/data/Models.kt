package com.gamyhub.x.data

import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class BackendMode {
    HYBRID_AUTO,
    ROOT_UINPUT,
    SHIZUKU_ADB,
    ACCESSIBILITY
}

enum class AimMode {
    RELATIVE,
    ABSOLUTE
}

enum class SecondaryFireMode {
    NONE,
    DOUBLE_TAP,
    LONG_HOLD,
    KEY
}

enum class SwipeDirection {
    UP,
    DOWN,
    LEFT,
    RIGHT
}

enum class WidgetType {
    TAP,
    DPAD,
    AIM_PAD,
    SWIPE,
    MACRO_TURBO,
    PRIMARY_FIRE
}

data class AdvancedAimConfig(
    var sensitivityX: Float = 1.6f,
    var sensitivityY: Float = 1.2f,
    var deadzone: Float = 0.4f,
    var smoothing: Float = 0.25f,
    var resetMarginPx: Float = 80f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sensitivityX", sensitivityX.toDouble())
        put("sensitivityY", sensitivityY.toDouble())
        put("deadzone", deadzone.toDouble())
        put("smoothing", smoothing.toDouble())
        put("resetMarginPx", resetMarginPx.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject?): AdvancedAimConfig {
            if (obj == null) return AdvancedAimConfig()
            return AdvancedAimConfig(
                sensitivityX = obj.optDouble("sensitivityX", 1.6).toFloat(),
                sensitivityY = obj.optDouble("sensitivityY", 1.2).toFloat(),
                deadzone = obj.optDouble("deadzone", 0.4).toFloat(),
                smoothing = obj.optDouble("smoothing", 0.25).toFloat(),
                resetMarginPx = obj.optDouble("resetMarginPx", 80.0).toFloat()
            )
        }
    }
}

data class MappingWidget(
    val id: String = UUID.randomUUID().toString(),
    var type: WidgetType,
    var label: String = "",
    // Coordonnées normalisées [0..1] pour portabilité entre Bliss OS / mobiles / résolutions
    var x: Float = 0.5f,
    var y: Float = 0.5f,
    // Facteur de taille visuelle du bouton (0.5 .. 2.2)
    var scale: Float = 1.0f,
    // Pour SWIPE : direction relative à la position du bouton + distance normalisée + durée
    var swipeDirection: SwipeDirection = SwipeDirection.RIGHT,
    var swipeDistance: Float = 0.22f,
    var endX: Float = 0.72f,
    var endY: Float = 0.5f,
    var durationMs: Long = 160L,
    // Pour DPAD (rayon normalisé relatif à min(w,h))
    var radius: Float = 0.14f,
    // Touche principale (TAP, SWIPE, MACRO_TURBO, PRIMARY_FIRE, etc.)
    var keyCode: Int = KeyEvent.KEYCODE_UNKNOWN,
    // Touches D-Pad 100% personnalisables (ex: ZQSD, WASD, Flèches...)
    var keyUp: Int = KeyEvent.KEYCODE_W,
    var keyDown: Int = KeyEvent.KEYCODE_S,
    var keyLeft: Int = KeyEvent.KEYCODE_A,
    var keyRight: Int = KeyEvent.KEYCODE_D,
    var keyWalk: Int = KeyEvent.KEYCODE_SHIFT_LEFT,
    var walkFactor: Float = 0.45f,
    // Pour MACRO_TURBO
    var repeatDelayMs: Long = 65L,
    // Pour AIM_PAD
    var aimMode: AimMode = AimMode.RELATIVE,
    var aimConfig: AdvancedAimConfig = AdvancedAimConfig(),
    var secondaryFireMode: SecondaryFireMode = SecondaryFireMode.DOUBLE_TAP,
    var secondaryFireKey: Int = KeyEvent.KEYCODE_E,
    var secondaryFireHoldMs: Long = 220L,
    var secondaryFireX: Float = 0.9f,
    var secondaryFireY: Float = 0.6f
) {
    /**
     * Calcule la trajectoire finale du swipe par rapport à la position (x, y) du bouton
     * pour qu'un glissement Droite aille toujours vers la droite, Gauche vers la gauche, etc.
     */
    fun computeSwipeEnd(): Pair<Float, Float> {
        val d = swipeDistance.coerceIn(0.05f, 0.75f)
        val (tx, ty) = when (swipeDirection) {
            SwipeDirection.RIGHT -> (x + d) to y
            SwipeDirection.LEFT -> (x - d) to y
            SwipeDirection.UP -> x to (y - d)
            SwipeDirection.DOWN -> x to (y + d)
        }
        return tx.coerceIn(0.02f, 0.98f) to ty.coerceIn(0.02f, 0.98f)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type.name)
        put("label", label)
        put("x", x.toDouble())
        put("y", y.toDouble())
        put("scale", scale.toDouble())
        put("swipeDirection", swipeDirection.name)
        put("swipeDistance", swipeDistance.toDouble())
        put("endX", endX.toDouble())
        put("endY", endY.toDouble())
        put("durationMs", durationMs)
        put("radius", radius.toDouble())
        put("keyCode", keyCode)
        put("keyUp", keyUp)
        put("keyDown", keyDown)
        put("keyLeft", keyLeft)
        put("keyRight", keyRight)
        put("keyWalk", keyWalk)
        put("walkFactor", walkFactor.toDouble())
        put("repeatDelayMs", repeatDelayMs)
        put("aimMode", aimMode.name)
        put("aimConfig", aimConfig.toJson())
        put("secondaryFireMode", secondaryFireMode.name)
        put("secondaryFireKey", secondaryFireKey)
        put("secondaryFireHoldMs", secondaryFireHoldMs)
        put("secondaryFireX", secondaryFireX.toDouble())
        put("secondaryFireY", secondaryFireY.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject): MappingWidget {
            val typeStr = obj.optString("type", WidgetType.TAP.name)
            val aimStr = obj.optString("aimMode", AimMode.RELATIVE.name)
            val secStr = obj.optString("secondaryFireMode", SecondaryFireMode.DOUBLE_TAP.name)
            val dirStr = obj.optString("swipeDirection", SwipeDirection.RIGHT.name)
            return MappingWidget(
                id = obj.optString("id", UUID.randomUUID().toString()),
                type = runCatching { WidgetType.valueOf(typeStr) }.getOrDefault(WidgetType.TAP),
                label = obj.optString("label", ""),
                x = obj.optDouble("x", 0.5).toFloat(),
                y = obj.optDouble("y", 0.5).toFloat(),
                scale = obj.optDouble("scale", 1.0).toFloat().coerceIn(0.5f, 2.2f),
                swipeDirection = runCatching { SwipeDirection.valueOf(dirStr) }.getOrDefault(SwipeDirection.RIGHT),
                swipeDistance = obj.optDouble("swipeDistance", 0.22).toFloat().coerceIn(0.05f, 0.75f),
                endX = obj.optDouble("endX", 0.72).toFloat(),
                endY = obj.optDouble("endY", 0.5).toFloat(),
                durationMs = obj.optLong("durationMs", 160L),
                radius = obj.optDouble("radius", 0.14).toFloat(),
                keyCode = obj.optInt("keyCode", KeyEvent.KEYCODE_UNKNOWN),
                keyUp = obj.optInt("keyUp", KeyEvent.KEYCODE_W),
                keyDown = obj.optInt("keyDown", KeyEvent.KEYCODE_S),
                keyLeft = obj.optInt("keyLeft", KeyEvent.KEYCODE_A),
                keyRight = obj.optInt("keyRight", KeyEvent.KEYCODE_D),
                keyWalk = obj.optInt("keyWalk", KeyEvent.KEYCODE_SHIFT_LEFT),
                walkFactor = obj.optDouble("walkFactor", 0.45).toFloat(),
                repeatDelayMs = obj.optLong("repeatDelayMs", 65L),
                aimMode = runCatching { AimMode.valueOf(aimStr) }.getOrDefault(AimMode.RELATIVE),
                aimConfig = AdvancedAimConfig.fromJson(obj.optJSONObject("aimConfig")),
                secondaryFireMode = runCatching { SecondaryFireMode.valueOf(secStr) }
                    .getOrDefault(SecondaryFireMode.DOUBLE_TAP),
                secondaryFireKey = obj.optInt("secondaryFireKey", KeyEvent.KEYCODE_E),
                secondaryFireHoldMs = obj.optLong("secondaryFireHoldMs", 220L),
                secondaryFireX = obj.optDouble("secondaryFireX", 0.9).toFloat(),
                secondaryFireY = obj.optDouble("secondaryFireY", 0.6).toFloat()
            )
        }
    }
}

data class KeyProfile(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    var packageName: String,
    var toggleAimKeyCode: Int = KeyEvent.KEYCODE_F1,
    var toggleOverlayKeyCode: Int = KeyEvent.KEYCODE_F2,
    var togglePauseKeyCode: Int = KeyEvent.KEYCODE_F3,
    var widgets: MutableList<MappingWidget> = mutableListOf()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", 2)
        put("id", id)
        put("name", name)
        put("packageName", packageName)
        put("toggleAimKeyCode", toggleAimKeyCode)
        put("toggleOverlayKeyCode", toggleOverlayKeyCode)
        put("togglePauseKeyCode", togglePauseKeyCode)
        put("widgets", JSONArray().apply {
            widgets.forEach { put(it.toJson()) }
        })
    }

    companion object {
        fun fromJson(obj: JSONObject): KeyProfile {
            val widgetsArray = obj.optJSONArray("widgets") ?: JSONArray()
            val list = mutableListOf<MappingWidget>()
            for (i in 0 until widgetsArray.length()) {
                val wObj = widgetsArray.optJSONObject(i) ?: continue
                list.add(MappingWidget.fromJson(wObj))
            }
            return KeyProfile(
                id = obj.optString("id", UUID.randomUUID().toString()),
                name = obj.optString("name", "Profile"),
                packageName = obj.optString("packageName", ""),
                toggleAimKeyCode = obj.optInt("toggleAimKeyCode", KeyEvent.KEYCODE_F1),
                toggleOverlayKeyCode = obj.optInt("toggleOverlayKeyCode", KeyEvent.KEYCODE_F2),
                togglePauseKeyCode = obj.optInt("togglePauseKeyCode", KeyEvent.KEYCODE_F3),
                widgets = list
            )
        }

        fun createDefaultFps(name: String, packageName: String): KeyProfile = KeyProfile(
            name = name,
            packageName = packageName,
            toggleAimKeyCode = KeyEvent.KEYCODE_F1,
            toggleOverlayKeyCode = KeyEvent.KEYCODE_F2,
            togglePauseKeyCode = KeyEvent.KEYCODE_F3,
            widgets = mutableListOf(
                MappingWidget(
                    type = WidgetType.DPAD,
                    label = "ZQSD/WASD",
                    x = 0.16f,
                    y = 0.72f,
                    radius = 0.14f,
                    keyUp = KeyEvent.KEYCODE_W,
                    keyDown = KeyEvent.KEYCODE_S,
                    keyLeft = KeyEvent.KEYCODE_A,
                    keyRight = KeyEvent.KEYCODE_D,
                    keyWalk = KeyEvent.KEYCODE_SHIFT_LEFT
                ),
                MappingWidget(
                    type = WidgetType.AIM_PAD,
                    label = "Aim",
                    x = 0.68f,
                    y = 0.48f,
                    aimMode = AimMode.RELATIVE
                ),
                MappingWidget(
                    type = WidgetType.PRIMARY_FIRE,
                    label = "Fire",
                    x = 0.84f,
                    y = 0.74f
                ),
                MappingWidget(
                    type = WidgetType.TAP,
                    label = "Jump",
                    x = 0.90f,
                    y = 0.56f,
                    keyCode = KeyEvent.KEYCODE_SPACE
                ),
                MappingWidget(
                    type = WidgetType.TAP,
                    label = "Reload",
                    x = 0.76f,
                    y = 0.86f,
                    keyCode = KeyEvent.KEYCODE_R
                )
            )
        )
    }
}
