package com.gamyhub.x.service

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.gamyhub.x.GamyHubApp
import com.gamyhub.x.R
import com.gamyhub.x.data.AimMode
import com.gamyhub.x.data.KeyProfile
import com.gamyhub.x.data.MappingWidget
import com.gamyhub.x.data.SecondaryFireMode
import com.gamyhub.x.data.SwipeDirection
import com.gamyhub.x.data.WidgetType
import com.gamyhub.x.engine.EvdevCallback
import com.gamyhub.x.engine.NativeUinputBridge
import com.gamyhub.x.engine.RootUinputBackend
import com.gamyhub.x.input.InputRouter
import com.gamyhub.x.input.LinuxKeyCodeMap
import com.gamyhub.x.util.AppLogger
import kotlin.math.abs

class FloatingOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.gamyhub.x.action.START"
        const val ACTION_STOP = "com.gamyhub.x.action.STOP"
        const val ACTION_LOAD_PROFILE = "com.gamyhub.x.action.LOAD_PROFILE"
        const val EXTRA_PROFILE_ID = "profile_id"
        private const val CHANNEL_ID = "gamyhub_overlay_channel"
        private const val NOTIF_ID = 1001

    }

    private lateinit var app: GamyHubApp
    private lateinit var windowManager: WindowManager
    private lateinit var inputRouter: InputRouter
    private val handler = Handler(Looper.getMainLooper())

    private var bubbleView: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var editorOverlay: FrameLayout? = null
    private var captureHostView: View? = null
    private var captureHostParams: WindowManager.LayoutParams? = null

    private var editorVisible = false
    private var aimModeActive = false
    private var evdevActive = false

    private val evdevCallback = object : EvdevCallback {
        override fun onNativeKey(linuxCode: Int, value: Int) {
            // Clavier géré exclusivement par captureHostView.dispatchKeyEvent (canal v1.0 exact)
        }

        override fun onNativeRel(dx: Int, dy: Int) {
            handler.post {
                inputRouter.onRawRelativeMove(dx, dy)
            }
        }

        override fun onNativeBtn(linuxBtn: Int, value: Int) {
            val isDown = value == 1
            handler.post {
                inputRouter.onRawMouseButton(linuxBtn, isDown)
            }
        }
    }
    private var currentProfile: KeyProfile? = null

    private val usagePollRunnable = object : Runnable {
        override fun run() {
            if (app.settings.autoDetectGames && GamyHubAccessibilityService.instance == null) {
                val fg = GameDetector.getForegroundPackage(this@FloatingOverlayService)
                if (fg != null && fg != packageName) {
                    val matched = app.profileRepository.getByPackage(fg)
                    if (matched != null && matched.id != currentProfile?.id) {
                        loadProfile(matched)
                    }
                }
            }
            handler.postDelayed(this, 2500L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        app = application as GamyHubApp
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        inputRouter = InputRouter(
            backendProvider = { app.backendManager.activeBackend },
            screenWidthProvider = { resources.displayMetrics.widthPixels },
            screenHeightProvider = { resources.displayMetrics.heightPixels },
            onAimToggleRequested = { toggleAimMode() },
            onOverlayToggleRequested = { toggleEditorOverlay() },
            onPauseToggleRequested = { togglePauseMode() }
        )

        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())

        val (w, h) = app.backendManager.getScreenMetrics()
        val ok = app.backendManager.startActiveBackend(w, h)
        AppLogger.i("Overlay", "Service started, backendReady=$ok (${w}x${h})")
        if (ok && app.backendManager.activeBackend is RootUinputBackend) {
            evdevActive = NativeUinputBridge.nativeStartEvdev(evdevCallback)
            val devCount = if (evdevActive) NativeUinputBridge.nativeEvdevDeviceCount() else 0
            AppLogger.i("Evdev", "evdevActive=$evdevActive devices=$devCount")
            syncEvdevGrabState()
        }

        val initial = app.profileRepository.getById(app.settings.activeProfileId)
            ?: app.profileRepository.getAll().firstOrNull()
        if (initial != null) {
            loadProfile(initial)
        }

        attachCaptureHostView()
        showFloatingBubble()
        handler.postDelayed(usagePollRunnable, 2500L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_LOAD_PROFILE -> {
                val id = intent.getStringExtra(EXTRA_PROFILE_ID)
                val profile = app.profileRepository.getById(id)
                if (profile != null) {
                    loadProfile(profile)
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun loadProfile(profile: KeyProfile) {
        currentProfile = profile
        app.settings.activeProfileId = profile.id
        inputRouter.setProfile(profile)
        updateBubbleText()
        if (editorVisible) {
            rebuildEditorOverlay()
        }
    }

    /**
     * Contrôle EVIOCGRAB au niveau noyau Linux :
     * - Éditeur ouvert OU Pause : rien n'est grab (clavier et souris 100% libres pour texte/menus)
     * - En jeu, Aim OFF        : clavier grab (0 doublon), souris libre
     * - En jeu, Aim ON         : clavier + souris/touchpad grab (caméra infinie + LMB + D-Pad unifiés)
     */
    private fun syncEvdevGrabState() {
        if (!evdevActive) return
        val paused = inputRouter.isPaused()
        val grabKb = false
        val grabPtr = !paused && !editorVisible && aimModeActive
        NativeUinputBridge.nativeSetEvdevGrab(grabKb, grabPtr)
        AppLogger.i("Evdev", "grabKeyboard=$grabKb grabPointer=$grabPtr (paused=$paused editor=$editorVisible aim=$aimModeActive)")
    }

    private fun togglePauseMode() {
        val next = !inputRouter.isPaused()
        inputRouter.setPaused(next)
        if (next && aimModeActive) {
            aimModeActive = false
            inputRouter.setAimModeActive(false)
            updateCaptureHostForAim(false)
        }
        syncEvdevGrabState()
        updateCaptureHostForPause(next)
        updateBubbleText()
        Toast.makeText(
            this,
            if (next) "GamyHub X PAUSE (clavier texte libre)" else "GamyHub X ACTIF",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun updateCaptureHostForPause(paused: Boolean) {
        val view = captureHostView ?: return
        val params = captureHostParams ?: return
        params.width = 1
        params.height = 1
        params.flags = if (paused) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN
        }
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun toggleAimMode() {
        if (inputRouter.isPaused()) {
            inputRouter.setPaused(false)
        }
        aimModeActive = !aimModeActive
        inputRouter.setAimModeActive(aimModeActive)
        if (evdevActive) {
            syncEvdevGrabState()
        } else {
            updateCaptureHostForAim(aimModeActive)
        }
        updateBubbleText()
        AppLogger.i("Overlay", "toggleAimMode -> $aimModeActive")
        Toast.makeText(
            this,
            if (aimModeActive) "AIM ON (Souris/Touchpad verrouillés)" else "AIM OFF (Curseur libre)",
            Toast.LENGTH_SHORT
        ).show()
    }

    /**
     * Redimensionne dynamiquement la fenêtre de capture :
     * - AIM ON  : MATCH_PARENT + focusable + touchable (indispensable pour PointerCapture sur Android / Bliss OS)
     * - AIM OFF : 1x1 + FLAG_NOT_TOUCHABLE (laisse tous les clics passer au jeu)
     */
    /**
     * Masque la barre de navigation (Accueil / Retour / Récents) et la barre de statut
     * pour que l'overlay focusable ne sorte jamais le jeu du plein écran (API 30 à 37+).
     */
    private fun applyImmersiveMode(view: View) {
        view.post {
            runCatching {
                val controller = view.windowInsetsController
                controller?.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller?.hide(WindowInsets.Type.systemBars())
            }
            @Suppress("DEPRECATION")
            view.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
        }
    }

    private fun updateCaptureHostForAim(active: Boolean) {
        val view = captureHostView ?: return
        val params = captureHostParams ?: return
        if (active) {
            params.width = WindowManager.LayoutParams.MATCH_PARENT
            params.height = WindowManager.LayoutParams.MATCH_PARENT
            params.flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            applyImmersiveMode(view)
            view.isFocusable = true
            view.isFocusableInTouchMode = true
            runCatching { windowManager.updateViewLayout(view, params) }
                .onFailure { AppLogger.e("Overlay", "Failed to expand captureHost", it) }

            handler.post {
                if (aimModeActive) {
                    val focused = view.requestFocus()
                    if (view.hasWindowFocus()) {
                        view.requestPointerCapture()
                    }
                    AppLogger.i("Aim", "captureHost focused=$focused hasWindowFocus=${view.hasWindowFocus()}")
                }
            }
        } else {
            runCatching { view.releasePointerCapture() }
            params.width = 1
            params.height = 1
            params.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            applyImmersiveMode(view)
            runCatching { windowManager.updateViewLayout(view, params) }
                .onFailure { AppLogger.e("Overlay", "Failed to shrink captureHost", it) }
        }
    }

    private fun toggleEditorOverlay() {
        if (editorVisible) {
            hideEditorOverlay()
        } else {
            if (aimModeActive) toggleAimMode()
            showEditorOverlay()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingBubble() {
        if (bubbleView != null) return

        val bubble = TextView(this).apply {
            text = "GH"
            setTextColor(Color.parseColor("#0E1014"))
            textSize = 11f
            gravity = Gravity.CENTER
            alpha = app.settings.bubbleOpacity
        }

        val size = (46 * resources.displayMetrics.density).toInt()
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 200
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        bubble.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (abs(dx) > 6 || abs(dy) > 6) moved = true
                    params.x = (startX + dx).toInt()
                    params.y = (startY + dy).toInt()
                    runCatching { windowManager.updateViewLayout(bubble, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleEditorOverlay()
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        bubbleParams = params
        runCatching { windowManager.addView(bubble, params) }
        updateBubbleText()
    }

    private fun updateBubbleText() {
        val paused = inputRouter.isPaused()
        bubbleView?.apply {
            text = when {
                paused -> "PAUSE"
                aimModeActive -> "AIM"
                else -> "GH"
            }
            alpha = app.settings.bubbleOpacity
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    when {
                        paused -> Color.parseColor("#F5B041")
                        aimModeActive -> Color.parseColor("#00D4AA")
                        else -> Color.parseColor("#00A88A")
                    }
                )
                setStroke(2, Color.parseColor("#FFFFFF"))
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachCaptureHostView() {
        if (captureHostView != null) return
        val host = object : View(this) {
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                AppLogger.i("Aim", "captureHost onWindowFocusChanged=$hasWindowFocus aim=$aimModeActive")
                if (hasWindowFocus) {
                    applyImmersiveMode(this)
                    if (aimModeActive) {
                        requestPointerCapture()
                    }
                }
            }

            override fun onPointerCaptureChange(hasCapture: Boolean) {
                super.onPointerCaptureChange(hasCapture)
                AppLogger.i("Aim", "onPointerCaptureChange hasCapture=$hasCapture")
            }

            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                return if (inputRouter.onKeyEvent(event)) true else super.dispatchKeyEvent(event)
            }

            override fun onGenericMotionEvent(event: MotionEvent): Boolean {
                if (aimModeActive && inputRouter.onCapturedPointerEvent(event, isCapturedEvent = false)) {
                    return true
                }
                return if (inputRouter.onGenericMotionEvent(event)) true else super.onGenericMotionEvent(event)
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (aimModeActive && inputRouter.onCapturedPointerEvent(event, isCapturedEvent = false)) {
                    return true
                }
                return super.onTouchEvent(event)
            }
        }
        host.setBackgroundColor(Color.TRANSPARENT)
        host.setOnCapturedPointerListener { _, event ->
            inputRouter.onCapturedPointerEvent(event, isCapturedEvent = true)
        }

        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        captureHostView = host
        captureHostParams = params
        runCatching {
            windowManager.addView(host, params)
            applyImmersiveMode(host)
        }
            .onFailure { AppLogger.e("Overlay", "Failed to add captureHost", it) }
    }

    private fun showEditorOverlay() {
        if (editorOverlay != null) return
        editorVisible = true
        syncEvdevGrabState()
        rebuildEditorOverlay()
    }

    private fun hideEditorOverlay() {
        editorVisible = false
        editorOverlay?.let {
            runCatching { windowManager.removeView(it) }
        }
        editorOverlay = null
        currentProfile?.let { app.profileRepository.upsert(it) }
        syncEvdevGrabState()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun rebuildEditorOverlay() {
        editorOverlay?.let { runCatching { windowManager.removeView(it) } }
        val profile = currentProfile ?: run {
            Toast.makeText(this, "Create a profile first in GamyHub X", Toast.LENGTH_SHORT).show()
            editorVisible = false
            return
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#660E1014"))
        }

        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()

        // Barre d'outils horizontale scrollable en haut
        val toolbarScroll = android.widget.HorizontalScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#E6181B22"))
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16, 12, 16, 12)
        }
        toolbarScroll.addView(toolbar)

        fun makeBarBtn(label: String, bg: String = "#222631", onClick: () -> Unit): Button {
            return Button(this).apply {
                text = label
                textSize = 11f
                setTextColor(Color.parseColor("#F2F4F8"))
                setBackgroundColor(Color.parseColor(bg))
                setPadding(16, 6, 16, 6)
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = 8 }
            }
        }

        toolbar.addView(makeBarBtn("+ Tap") {
            profile.widgets.add(MappingWidget(type = WidgetType.TAP, label = "Tap", keyCode = KeyEvent.KEYCODE_UNKNOWN))
            rebuildEditorOverlay()
        })
        toolbar.addView(makeBarBtn("+ D-Pad") {
            profile.widgets.add(MappingWidget(type = WidgetType.DPAD, label = "D-Pad", x = 0.2f, y = 0.7f))
            rebuildEditorOverlay()
        })
        toolbar.addView(makeBarBtn("+ Aim") {
            profile.widgets.add(MappingWidget(type = WidgetType.AIM_PAD, label = "Aim", x = 0.65f, y = 0.5f, aimMode = AimMode.RELATIVE))
            rebuildEditorOverlay()
        })
        toolbar.addView(makeBarBtn("+ Swipe") {
            profile.widgets.add(
                MappingWidget(
                    type = WidgetType.SWIPE,
                    label = "Swipe",
                    keyCode = KeyEvent.KEYCODE_UNKNOWN,
                    swipeDirection = SwipeDirection.RIGHT,
                    swipeDistance = 0.22f
                )
            )
            rebuildEditorOverlay()
        })
        toolbar.addView(makeBarBtn("+ Turbo") {
            profile.widgets.add(MappingWidget(type = WidgetType.MACRO_TURBO, label = "Turbo", keyCode = KeyEvent.KEYCODE_UNKNOWN))
            rebuildEditorOverlay()
        })
        toolbar.addView(makeBarBtn("Raccourcis", "#353B4E") {
            showProfileShortcutsDialog(profile)
        })
        toolbar.addView(makeBarBtn(if (inputRouter.isPaused()) "REPRENDRE" else "PAUSE", "#8A5A12") {
            hideEditorOverlay()
            togglePauseMode()
        })
        val hasAimShortcut = profile.toggleAimKeyCode != KeyEvent.KEYCODE_UNKNOWN
        val aimBtnLabel = when {
            !hasAimShortcut -> "AIM (assigner raccourci)"
            aimModeActive -> "AIM: ON (${keyName(profile.toggleAimKeyCode)})"
            else -> "AIM: OFF (${keyName(profile.toggleAimKeyCode)})"
        }
        val aimBtn = makeBarBtn(aimBtnLabel, if (hasAimShortcut) "#007A63" else "#3A3F4B") {
            if (!hasAimShortcut) {
                Toast.makeText(this, "Assignez d'abord une touche Toggle Aim dans Raccourcis", Toast.LENGTH_SHORT).show()
            } else {
                hideEditorOverlay()
                toggleAimMode()
            }
        }.apply {
            isEnabled = hasAimShortcut
            alpha = if (hasAimShortcut) 1.0f else 0.45f
        }
        toolbar.addView(aimBtn)
        toolbar.addView(makeBarBtn("Save & Close", "#00D4AA") {
            app.profileRepository.upsert(profile)
            hideEditorOverlay()
        })

        val toolbarParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        )
        root.addView(toolbarScroll, toolbarParams)

        // Affichage et déplacement tactile des widgets avec support du scale individuel
        for (widget in profile.widgets) {
            val baseDp = when (widget.type) {
                WidgetType.DPAD -> 110f
                WidgetType.AIM_PAD -> 96f
                else -> 64f
            }
            val sizePx = (baseDp * widget.scale.coerceIn(0.5f, 2.2f) * dm.density).toInt()

            val badge = TextView(this).apply {
                text = when (widget.type) {
                    WidgetType.DPAD -> "DPAD\n${keyName(widget.keyUp)}${keyName(widget.keyLeft)}${keyName(widget.keyDown)}${keyName(widget.keyRight)}"
                    WidgetType.AIM_PAD -> "AIM\n${if (widget.aimMode == AimMode.RELATIVE) "REL" else "ABS"}"
                    WidgetType.SWIPE -> {
                        val arrow = when (widget.swipeDirection) {
                            SwipeDirection.UP -> "↑"
                            SwipeDirection.DOWN -> "↓"
                            SwipeDirection.LEFT -> "←"
                            SwipeDirection.RIGHT -> "→"
                        }
                        "SWIPE $arrow\n${keyName(widget.keyCode)}"
                    }
                    WidgetType.MACRO_TURBO -> "TURBO\n${keyName(widget.keyCode)}"
                    WidgetType.PRIMARY_FIRE -> "FIRE\nLMB"
                    WidgetType.TAP -> "${widget.label.ifBlank { "TAP" }}\n${keyName(widget.keyCode)}"
                }
                textSize = (10f * widget.scale.coerceIn(0.8f, 1.35f))
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#F2F4F8"))
                background = GradientDrawable().apply {
                    shape = if (widget.type == WidgetType.AIM_PAD) GradientDrawable.RECTANGLE else GradientDrawable.OVAL
                    setColor(
                        when (widget.type) {
                            WidgetType.AIM_PAD -> Color.parseColor("#6600D4AA")
                            WidgetType.DPAD -> Color.parseColor("#88222631")
                            WidgetType.PRIMARY_FIRE -> Color.parseColor("#99FF5A65")
                            WidgetType.SWIPE -> Color.parseColor("#883A5FCD")
                            else -> Color.parseColor("#AA181B22")
                        }
                    )
                    setStroke(2, Color.parseColor("#00D4AA"))
                }
            }

            val lp = FrameLayout.LayoutParams(sizePx, sizePx).apply {
                leftMargin = (widget.x * w - sizePx / 2f).toInt()
                topMargin = (widget.y * h - sizePx / 2f).toInt()
            }

            var startRawX = 0f
            var startRawY = 0f
            var startLeft = 0
            var startTop = 0
            var dragged = false

            badge.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startRawX = ev.rawX
                        startRawY = ev.rawY
                        startLeft = lp.leftMargin
                        startTop = lp.topMargin
                        dragged = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - startRawX
                        val dy = ev.rawY - startRawY
                        if (abs(dx) > 8 || abs(dy) > 8) dragged = true
                        lp.leftMargin = (startLeft + dx).toInt()
                        lp.topMargin = (startTop + dy).toInt()
                        badge.layoutParams = lp
                        widget.x = ((lp.leftMargin + sizePx / 2f) / w).coerceIn(0.02f, 0.98f)
                        widget.y = ((lp.topMargin + sizePx / 2f) / h).coerceIn(0.02f, 0.98f)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragged) {
                            showWidgetConfigDialog(profile, widget)
                        }
                        true
                    }
                    else -> false
                }
            }

            root.addView(badge, lp)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        editorOverlay = root
        runCatching {
            windowManager.addView(root, params)
            applyImmersiveMode(root)
        }
    }

    private fun showProfileShortcutsDialog(profile: KeyProfile) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 24)
            setBackgroundColor(Color.parseColor("#181B22"))
        }

        fun addShortcutRow(label: String, current: Int, onBound: (Int) -> Unit) {
            container.addView(TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#9BA3B4"))
                setPadding(0, 12, 0, 4)
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val btn = Button(this).apply {
                text = "Touche : ${keyName(current)} (Changer)"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#222631"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    promptKeyCapture(label) { code ->
                        onBound(code)
                        text = "Touche : ${keyName(code)}"
                    }
                }
            }
            val clearBtn = Button(this).apply {
                text = "Effacer"
                setTextColor(Color.parseColor("#FF5A65"))
                setBackgroundColor(Color.parseColor("#222631"))
                setOnClickListener {
                    onBound(KeyEvent.KEYCODE_UNKNOWN)
                    btn.text = "Touche : ?"
                }
            }
            row.addView(btn)
            row.addView(clearBtn)
            container.addView(row)
        }

        addShortcutRow("Toggle Aim (Caméra libre)", profile.toggleAimKeyCode) {
            profile.toggleAimKeyCode = it
        }
        addShortcutRow("Pause / Reprendre (Clavier texte)", profile.togglePauseKeyCode) {
            profile.togglePauseKeyCode = it
        }
        addShortcutRow("Ouvrir / Fermer l'éditeur Overlay", profile.toggleOverlayKeyCode) {
            profile.toggleOverlayKeyCode = it
        }

        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Raccourcis du profil")
            .setView(container)
            .setPositiveButton("Enregistrer") { _, _ ->
                app.profileRepository.upsert(profile)
                Toast.makeText(this, "Raccourcis enregistrés", Toast.LENGTH_SHORT).show()
                if (editorVisible) rebuildEditorOverlay()
            }
            .create()
        dlg.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dlg.show()
    }

    private fun showWidgetConfigDialog(profile: KeyProfile, widget: MappingWidget) {
        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 24)
            setBackgroundColor(Color.parseColor("#181B22"))
        }
        scroll.addView(container)

        fun addLabel(text: String) {
            container.addView(TextView(this).apply {
                this.text = text
                setTextColor(Color.parseColor("#F2F4F8"))
                setPadding(0, 14, 0, 6)
            })
        }

        fun addSlider(parent: LinearLayout, label: String, initial: Int, max: Int, onChange: (Int) -> Unit) {
            val tv = TextView(this).apply {
                text = "$label: $initial"
                setTextColor(Color.parseColor("#9BA3B4"))
            }
            val sb = SeekBar(this).apply {
                this.max = max
                progress = initial.coerceIn(0, max)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                        tv.text = "$label: $p"
                        onChange(p)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            parent.addView(tv)
            parent.addView(sb)
        }

        // Taille du bouton réglable pour TOUS les widgets
        addLabel("Taille du bouton")
        addSlider(container, "Échelle (%)", (widget.scale * 100).toInt(), 220) {
            widget.scale = (it / 100f).coerceIn(0.5f, 2.2f)
        }

        when (widget.type) {
            WidgetType.AIM_PAD -> {
                addLabel(getString(R.string.aim_mode_label))
                val rg = RadioGroup(this)
                val rbRel = RadioButton(this).apply {
                    text = getString(R.string.aim_relative)
                    setTextColor(Color.WHITE)
                    isChecked = widget.aimMode == AimMode.RELATIVE
                }
                val rbAbs = RadioButton(this).apply {
                    text = getString(R.string.aim_absolute)
                    setTextColor(Color.WHITE)
                    isChecked = widget.aimMode == AimMode.ABSOLUTE
                }
                rg.addView(rbRel)
                rg.addView(rbAbs)
                rg.setOnCheckedChangeListener { _, checkedId ->
                    widget.aimMode = if (checkedId == rbRel.id) AimMode.RELATIVE else AimMode.ABSOLUTE
                }
                container.addView(rg)

                addLabel("Tir secondaire (Touchpad)")
                val secGroup = RadioGroup(this)
                listOf(
                    SecondaryFireMode.DOUBLE_TAP to "Double-Tap",
                    SecondaryFireMode.LONG_HOLD to "Clic maintenu",
                    SecondaryFireMode.KEY to "Touche clavier",
                    SecondaryFireMode.NONE to "Aucun"
                ).forEach { (mode, label) ->
                    val rb = RadioButton(this).apply {
                        text = label
                        setTextColor(Color.WHITE)
                        isChecked = widget.secondaryFireMode == mode
                        setOnClickListener { widget.secondaryFireMode = mode }
                    }
                    secGroup.addView(rb)
                }
                container.addView(secGroup)

                val advContainer = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                }
                val toggleAdv = Button(this).apply {
                    text = "▸ ${getString(R.string.advanced_settings)}"
                    setTextColor(Color.parseColor("#00D4AA"))
                    setBackgroundColor(Color.parseColor("#222631"))
                    setOnClickListener {
                        val show = advContainer.visibility != View.VISIBLE
                        advContainer.visibility = if (show) View.VISIBLE else View.GONE
                        text = "${if (show) "▾" else "▸"} ${getString(R.string.advanced_settings)}"
                    }
                }
                container.addView(toggleAdv)
                container.addView(advContainer)

                addSlider(advContainer, "Sens X (x0.1)", (widget.aimConfig.sensitivityX * 10).toInt(), 50) {
                    widget.aimConfig.sensitivityX = it / 10f
                }
                addSlider(advContainer, "Sens Y (x0.1)", (widget.aimConfig.sensitivityY * 10).toInt(), 50) {
                    widget.aimConfig.sensitivityY = it / 10f
                }
                addSlider(advContainer, "Deadzone (x0.1)", (widget.aimConfig.deadzone * 10).toInt(), 30) {
                    widget.aimConfig.deadzone = it / 10f
                }
                addSlider(advContainer, "Smoothing (%)", (widget.aimConfig.smoothing * 100).toInt(), 90) {
                    widget.aimConfig.smoothing = it / 100f
                }
            }
            WidgetType.DPAD -> {
                addLabel("Touches D-Pad (Cliquez puis pressez une touche)")
                fun addKeyBinder(label: String, current: Int, onBound: (Int) -> Unit) {
                    val btn = Button(this).apply {
                        text = "$label: ${keyName(current)}"
                        setTextColor(Color.WHITE)
                        setBackgroundColor(Color.parseColor("#222631"))
                        setOnClickListener {
                            promptKeyCapture(label) { code ->
                                onBound(code)
                                text = "$label: ${keyName(code)}"
                            }
                        }
                    }
                    container.addView(btn)
                }
                addKeyBinder("HAUT", widget.keyUp) { widget.keyUp = it }
                addKeyBinder("BAS", widget.keyDown) { widget.keyDown = it }
                addKeyBinder("GAUCHE", widget.keyLeft) { widget.keyLeft = it }
                addKeyBinder("DROITE", widget.keyRight) { widget.keyRight = it }
                addKeyBinder("MARCHE LENTE", widget.keyWalk) { widget.keyWalk = it }
            }
            WidgetType.SWIPE -> {
                addLabel("Touche du Swipe")
                val keyBtn = Button(this).apply {
                    text = "Touche: ${keyName(widget.keyCode)} (Cliquer pour changer)"
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.parseColor("#222631"))
                    setOnClickListener {
                        promptKeyCapture("SWIPE") { code ->
                            widget.keyCode = code
                            text = "Touche: ${keyName(code)}"
                        }
                    }
                }
                container.addView(keyBtn)

                addLabel("Direction du doigt sur l'écran")
                val dirGroup = RadioGroup(this)
                listOf(
                    SwipeDirection.RIGHT to "Droite → (glisse vers la droite)",
                    SwipeDirection.LEFT to "Gauche ← (glisse vers la gauche)",
                    SwipeDirection.UP to "Haut ↑ (glisse vers le haut)",
                    SwipeDirection.DOWN to "Bas ↓ (glisse vers le bas)"
                ).forEach { (dir, label) ->
                    val rb = RadioButton(this).apply {
                        text = label
                        setTextColor(Color.WHITE)
                        isChecked = widget.swipeDirection == dir
                        setOnClickListener { widget.swipeDirection = dir }
                    }
                    dirGroup.addView(rb)
                }
                container.addView(dirGroup)

                addSlider(container, "Distance (% écran)", (widget.swipeDistance * 100).toInt(), 65) {
                    widget.swipeDistance = (it / 100f).coerceIn(0.05f, 0.75f)
                }
                addSlider(container, "Durée (ms)", widget.durationMs.toInt(), 500) {
                    widget.durationMs = it.toLong().coerceAtLeast(40L)
                }
            }
            WidgetType.MACRO_TURBO -> {
                addLabel("Touche Turbo")
                val btn = Button(this).apply {
                    text = "Touche: ${keyName(widget.keyCode)} (Cliquer pour changer)"
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.parseColor("#222631"))
                    setOnClickListener {
                        promptKeyCapture("TURBO") { code ->
                            widget.keyCode = code
                            text = "Touche: ${keyName(code)}"
                        }
                    }
                }
                container.addView(btn)
                addSlider(container, "Délai entre tirs (ms)", widget.repeatDelayMs.toInt(), 300) {
                    widget.repeatDelayMs = it.toLong().coerceAtLeast(25L)
                }
            }
            else -> {
                addLabel("Touche assignée")
                val btn = Button(this).apply {
                    text = "Touche: ${keyName(widget.keyCode)} (Cliquer pour changer)"
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.parseColor("#222631"))
                    setOnClickListener {
                        promptKeyCapture(widget.label.ifBlank { widget.type.name }) { code ->
                            widget.keyCode = code
                            text = "Touche: ${keyName(code)}"
                        }
                    }
                }
                container.addView(btn)
            }
        }

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("${widget.type.name} Config")
            .setView(scroll)
            .setPositiveButton("OK") { _, _ ->
                app.profileRepository.upsert(profile)
                rebuildEditorOverlay()
            }
            .setNegativeButton("Supprimer") { _, _ ->
                profile.widgets.removeAll { it.id == widget.id }
                app.profileRepository.upsert(profile)
                rebuildEditorOverlay()
            }
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun promptKeyCapture(target: String, onCaptured: (Int) -> Unit) {
        val tv = TextView(this).apply {
            text = "Pressez n'importe quelle touche clavier/manette pour $target..."
            setPadding(40, 40, 40, 40)
            setTextColor(Color.WHITE)
        }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setView(tv)
            .setNegativeButton("Annuler", null)
            .create()
        dlg.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                onCaptured(keyCode)
                dlg.dismiss()
                true
            } else {
                false
            }
        }
        dlg.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dlg.show()
    }

    private fun keyName(code: Int): String {
        if (code == KeyEvent.KEYCODE_UNKNOWN) return "?"
        return KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_gamyhub)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_running))
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacks(usagePollRunnable)
        if (evdevActive) {
            NativeUinputBridge.nativeStopEvdev()
            evdevActive = false
        }
        inputRouter.releaseAll()
        app.backendManager.stop()
        hideEditorOverlay()
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        captureHostView?.let { runCatching { windowManager.removeView(it) } }
        AppLogger.i("Overlay", "Service stopped")
        super.onDestroy()
    }
}
