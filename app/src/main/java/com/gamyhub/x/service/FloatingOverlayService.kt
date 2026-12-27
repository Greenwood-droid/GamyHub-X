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
import com.gamyhub.x.data.WidgetType
import com.gamyhub.x.input.InputRouter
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

    private var editorVisible = false
    private var aimModeActive = false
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
            onOverlayToggleRequested = { toggleEditorOverlay() }
        )

        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())

        val (w, h) = app.backendManager.getScreenMetrics()
        app.backendManager.startActiveBackend(w, h)

        val initial = app.profileRepository.getById(app.settings.activeProfileId)
            ?: app.profileRepository.getAll().firstOrNull()
        if (initial != null) {
            loadProfile(initial)
        }

        showFloatingBubble()
        attachCaptureHostView()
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

    private fun toggleAimMode() {
        aimModeActive = !aimModeActive
        inputRouter.setAimModeActive(aimModeActive)
        captureHostView?.let { view ->
            if (aimModeActive) {
                view.isFocusable = true
                view.isFocusableInTouchMode = true
                view.requestFocus()
                view.requestPointerCapture()
            } else {
                view.releasePointerCapture()
            }
        }
        updateBubbleText()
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
            textSize = 12f
            gravity = Gravity.CENTER
            alpha = app.settings.bubbleOpacity
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#00D4AA"))
                setStroke(2, Color.parseColor("#FFFFFF"))
            }
        }

        val size = (44 * resources.displayMetrics.density).toInt()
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
        bubbleView?.text = if (aimModeActive) "AIM" else "GH"
        bubbleView?.alpha = app.settings.bubbleOpacity
    }

    private fun attachCaptureHostView() {
        if (captureHostView != null) return
        val host = object : View(this) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                return if (inputRouter.onKeyEvent(event)) true else super.dispatchKeyEvent(event)
            }

            override fun onGenericMotionEvent(event: MotionEvent): Boolean {
                return if (inputRouter.onGenericMotionEvent(event)) true else super.onGenericMotionEvent(event)
            }
        }
        host.setOnCapturedPointerListener { _, event ->
            inputRouter.onCapturedPointerEvent(event)
        }

        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        captureHostView = host
        runCatching { windowManager.addView(host, params) }
    }

    private fun showEditorOverlay() {
        if (editorOverlay != null) return
        editorVisible = true
        rebuildEditorOverlay()
    }

    private fun hideEditorOverlay() {
        editorVisible = false
        editorOverlay?.let {
            runCatching { windowManager.removeView(it) }
        }
        editorOverlay = null
        currentProfile?.let { app.profileRepository.upsert(it) }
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

        // Barre d'outils compacte en haut
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#E6181B22"))
            setPadding(16, 12, 16, 12)
        }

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
            profile.widgets.add(MappingWidget(type = WidgetType.TAP, label = "Tap", keyCode = KeyEvent.KEYCODE_E))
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
            profile.widgets.add(MappingWidget(type = WidgetType.SWIPE, label = "Swipe", keyCode = KeyEvent.KEYCODE_Q))
            rebuildEditorOverlay()
        })
        toolbar.addView(makeBarBtn("+ Turbo") {
            profile.widgets.add(MappingWidget(type = WidgetType.MACRO_TURBO, label = "Turbo", keyCode = KeyEvent.KEYCODE_F))
            rebuildEditorOverlay()
        })
        toolbar.addView(makeBarBtn(if (aimModeActive) "AIM: ON" else "AIM: OFF", "#007A63") {
            hideEditorOverlay()
            toggleAimMode()
        })
        toolbar.addView(makeBarBtn("Save & Close", "#00D4AA") {
            app.profileRepository.upsert(profile)
            hideEditorOverlay()
        })

        val toolbarParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        )
        root.addView(toolbar, toolbarParams)

        // Affichage et déplacement tactile des widgets
        for (widget in profile.widgets) {
            val sizePx = when (widget.type) {
                WidgetType.DPAD -> (110 * dm.density).toInt()
                WidgetType.AIM_PAD -> (96 * dm.density).toInt()
                else -> (64 * dm.density).toInt()
            }

            val badge = TextView(this).apply {
                text = when (widget.type) {
                    WidgetType.DPAD -> "DPAD\n${keyName(widget.keyUp)}${keyName(widget.keyLeft)}${keyName(widget.keyDown)}${keyName(widget.keyRight)}"
                    WidgetType.AIM_PAD -> "AIM\n${if (widget.aimMode == AimMode.RELATIVE) "REL" else "ABS"}"
                    WidgetType.SWIPE -> "SWIPE\n${keyName(widget.keyCode)}"
                    WidgetType.MACRO_TURBO -> "TURBO\n${keyName(widget.keyCode)}"
                    WidgetType.PRIMARY_FIRE -> "FIRE\nLMB"
                    WidgetType.TAP -> "${widget.label.ifBlank { "TAP" }}\n${keyName(widget.keyCode)}"
                }
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#F2F4F8"))
                background = GradientDrawable().apply {
                    shape = if (widget.type == WidgetType.AIM_PAD) GradientDrawable.RECTANGLE else GradientDrawable.OVAL
                    setColor(
                        when (widget.type) {
                            WidgetType.AIM_PAD -> Color.parseColor("#6600D4AA")
                            WidgetType.DPAD -> Color.parseColor("#88222631")
                            WidgetType.PRIMARY_FIRE -> Color.parseColor("#99FF5A65")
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
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        editorOverlay = root
        runCatching { windowManager.addView(root, params) }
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

                addLabel("Secondary Fire (Touchpad)")
                val secGroup = RadioGroup(this)
                val modes = listOf(
                    SecondaryFireMode.DOUBLE_TAP to "Double-Tap",
                    SecondaryFireMode.LONG_HOLD to "Long Hold",
                    SecondaryFireMode.KEY to "Keyboard Key",
                    SecondaryFireMode.NONE to "None"
                )
                modes.forEach { (mode, label) ->
                    val rb = RadioButton(this).apply {
                        text = label
                        setTextColor(Color.WHITE)
                        isChecked = widget.secondaryFireMode == mode
                        setOnClickListener { widget.secondaryFireMode = mode }
                    }
                    secGroup.addView(rb)
                }
                container.addView(secGroup)

                // Menu Avancé masqué par défaut pour garder l'interface simple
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

                fun addSlider(label: String, initial: Int, max: Int, onChange: (Int) -> Unit) {
                    val tv = TextView(this).apply {
                        text = "$label: $initial"
                        setTextColor(Color.parseColor("#9BA3B4"))
                    }
                    val sb = SeekBar(this).apply {
                        this.max = max
                        progress = initial
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                                tv.text = "$label: $p"
                                onChange(p)
                            }
                            override fun onStartTrackingTouch(s: SeekBar?) {}
                            override fun onStopTrackingTouch(s: SeekBar?) {}
                        })
                    }
                    advContainer.addView(tv)
                    advContainer.addView(sb)
                }

                addSlider("Sens X (x0.1)", (widget.aimConfig.sensitivityX * 10).toInt(), 50) {
                    widget.aimConfig.sensitivityX = it / 10f
                }
                addSlider("Sens Y (x0.1)", (widget.aimConfig.sensitivityY * 10).toInt(), 50) {
                    widget.aimConfig.sensitivityY = it / 10f
                }
                addSlider("Deadzone (x0.1)", (widget.aimConfig.deadzone * 10).toInt(), 30) {
                    widget.aimConfig.deadzone = it / 10f
                }
                addSlider("Smoothing (%)", (widget.aimConfig.smoothing * 100).toInt(), 90) {
                    widget.aimConfig.smoothing = it / 100f
                }
            }
            WidgetType.DPAD -> {
                addLabel("D-Pad Keys (Click & press any key)")
                fun addKeyBinder(label: String, current: Int, onBound: (Int) -> Unit) {
                    val btn = Button(this).apply {
                        text = "$label: ${keyName(current)}"
                        setTextColor(Color.WHITE)
                        setBackgroundColor(Color.parseColor("#222631"))
                        setOnClickListener { promptKeyCapture(label) { code ->
                            onBound(code)
                            text = "$label: ${keyName(code)}"
                        } }
                    }
                    container.addView(btn)
                }
                addKeyBinder("UP", widget.keyUp) { widget.keyUp = it }
                addKeyBinder("DOWN", widget.keyDown) { widget.keyDown = it }
                addKeyBinder("LEFT", widget.keyLeft) { widget.keyLeft = it }
                addKeyBinder("RIGHT", widget.keyRight) { widget.keyRight = it }
                addKeyBinder("WALK/SLOW", widget.keyWalk) { widget.keyWalk = it }
            }
            else -> {
                addLabel("Key Binding")
                val btn = Button(this).apply {
                    text = "Key: ${keyName(widget.keyCode)} (Press to change)"
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.parseColor("#222631"))
                    setOnClickListener {
                        promptKeyCapture(widget.label.ifBlank { widget.type.name }) { code ->
                            widget.keyCode = code
                            text = "Key: ${keyName(code)}"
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
            .setNegativeButton("Delete") { _, _ ->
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
            text = "Press any keyboard or gamepad key for $target..."
            setPadding(40, 40, 40, 40)
            setTextColor(Color.WHITE)
        }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setView(tv)
            .setNegativeButton("Cancel", null)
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
        inputRouter.releaseAll()
        app.backendManager.stop()
        hideEditorOverlay()
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        captureHostView?.let { runCatching { windowManager.removeView(it) } }
        super.onDestroy()
    }
}
