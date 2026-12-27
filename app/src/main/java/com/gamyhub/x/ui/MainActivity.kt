package com.gamyhub.x.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.gamyhub.x.GamyHubApp
import com.gamyhub.x.R
import com.gamyhub.x.data.BackendMode
import com.gamyhub.x.data.KeyProfile
import com.gamyhub.x.service.FloatingOverlayService
import com.gamyhub.x.service.GamyHubAccessibilityService
import com.gamyhub.x.service.GameDetector
import com.gamyhub.x.util.AppLogger

class MainActivity : AppCompatActivity() {

    private lateinit var app: GamyHubApp
    private lateinit var rootContainer: LinearLayout

    private val exportAllLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(app.profileRepository.exportAllToJson().toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, "Export OK", Toast.LENGTH_SHORT).show()
        }.onFailure {
            AppLogger.e("Export", "Profile export failed", it)
            Toast.makeText(this, "Export failed: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private val exportLogsLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(AppLogger.readAll().toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, "Logs exportés", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Export failed: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private val importJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            val content = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readText()
                ?: return@registerForActivityResult
            val count = app.profileRepository.importFromJson(content)
            Toast.makeText(this, "Imported $count profile(s)", Toast.LENGTH_SHORT).show()
            renderDashboard()
        }.onFailure {
            AppLogger.e("Import", "Profile import failed", it)
            Toast.makeText(this, "Import failed: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as GamyHubApp

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0E1014"))
        }
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 64)
        }
        scroll.addView(rootContainer)
        setContentView(scroll)

        if (!app.settings.setupCompleted) {
            renderSetupWizard()
        } else {
            renderDashboard()
        }
    }

    override fun onResume() {
        super.onResume()
        if (app.settings.setupCompleted && ::rootContainer.isInitialized) {
            renderDashboard()
        }
    }

    private fun renderSetupWizard() {
        rootContainer.removeAllViews()

        rootContainer.addView(titleText(getString(R.string.app_name), 28f, "#00D4AA"))
        rootContainer.addView(subtitleText(getString(R.string.setup_title), 20f))
        rootContainer.addView(bodyText(getString(R.string.setup_subtitle)))

        rootContainer.addView(sectionHeader(getString(R.string.language_label)))
        val langGroup = RadioGroup(this)
        val langOptions = listOf(
            "auto" to getString(R.string.lang_auto),
            "fr" to getString(R.string.lang_fr),
            "en" to getString(R.string.lang_en)
        )
        langOptions.forEach { (code, label) ->
            val rb = RadioButton(this).apply {
                text = label
                setTextColor(Color.parseColor("#F2F4F8"))
                isChecked = app.settings.languageCode == code
                setOnClickListener {
                    app.settings.languageCode = code
                    LocaleHelper.applyLanguage(code)
                    renderSetupWizard()
                }
            }
            langGroup.addView(rb)
        }
        rootContainer.addView(card(langGroup))

        rootContainer.addView(sectionHeader(getString(R.string.backend_label)))
        val backendGroup = RadioGroup(this)
        val backendOptions = listOf(
            BackendMode.HYBRID_AUTO to getString(R.string.backend_hybrid),
            BackendMode.ROOT_UINPUT to getString(R.string.backend_root),
            BackendMode.SHIZUKU_ADB to getString(R.string.backend_shizuku),
            BackendMode.ACCESSIBILITY to getString(R.string.backend_accessibility)
        )
        backendOptions.forEach { (mode, label) ->
            val rb = RadioButton(this).apply {
                text = label
                setTextColor(Color.parseColor("#F2F4F8"))
                isChecked = app.settings.backendMode == mode
                setOnClickListener { app.settings.backendMode = mode }
            }
            backendGroup.addView(rb)
        }
        rootContainer.addView(card(backendGroup))

        val testResult = bodyText("")
        rootContainer.addView(actionButton(getString(R.string.btn_test_backend), "#222631", "#00D4AA") {
            val (w, h) = app.backendManager.getScreenMetrics()
            val (ok, msg) = app.backendManager.testBackend(app.settings.backendMode, w, h)
            testResult.text = "${if (ok) "✓" else "✕"} $msg"
            testResult.setTextColor(Color.parseColor(if (ok) "#00D4AA" else "#FF5A65"))
        })
        rootContainer.addView(testResult)

        rootContainer.addView(actionButton(getString(R.string.btn_save_continue), "#00D4AA", "#0E1014") {
            app.settings.setupCompleted = true
            renderDashboard()
        })
    }

    private fun renderDashboard() {
        rootContainer.removeAllViews()

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(titleText(getString(R.string.app_name), 26f, "#00D4AA").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(Button(this).apply {
            text = "Logs"
            setTextColor(Color.parseColor("#F5B041"))
            setBackgroundColor(Color.parseColor("#222631"))
            setOnClickListener { showLogsDialog() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = 8 }
        })
        headerRow.addView(Button(this).apply {
            text = getString(R.string.btn_settings)
            setTextColor(Color.parseColor("#F2F4F8"))
            setBackgroundColor(Color.parseColor("#222631"))
            setOnClickListener { renderSetupWizard() }
        })
        rootContainer.addView(headerRow)

        val selectedBackend = app.backendManager.selectBackend()
        rootContainer.addView(bodyText("Backend: ${selectedBackend.name} (${app.settings.backendMode.name})"))

        val overlayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        overlayRow.addView(actionButton(getString(R.string.btn_open_overlay), "#00D4AA", "#0E1014") {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                return@actionButton
            }
            val i = Intent(this, FloatingOverlayService::class.java).apply {
                action = FloatingOverlayService.ACTION_START
            }
            startForegroundService(i)
            Toast.makeText(this, "Overlay started", Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = 8 }
        })
        overlayRow.addView(actionButton(getString(R.string.btn_stop_overlay), "#222631", "#FF5A65") {
            stopService(Intent(this, FloatingOverlayService::class.java))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = 8 }
        })
        rootContainer.addView(overlayRow)

        rootContainer.addView(sectionHeader(getString(R.string.btn_permissions)))
        val permCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        permCard.addView(permissionRow(
            getString(R.string.perm_overlay),
            Settings.canDrawOverlays(this)
        ) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        permCard.addView(permissionRow(
            getString(R.string.perm_accessibility),
            GamyHubAccessibilityService.instance != null
        ) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        permCard.addView(permissionRow(
            getString(R.string.perm_usage),
            GameDetector.hasUsageStatsPermission(this)
        ) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        })
        rootContainer.addView(card(permCard))

        val opLabel = bodyText("Bubble opacity: ${(app.settings.bubbleOpacity * 100).toInt()}%")
        val opSlider = SeekBar(this).apply {
            max = 85
            progress = ((app.settings.bubbleOpacity - 0.15f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                    val v = (p + 15) / 100f
                    app.settings.bubbleOpacity = v
                    opLabel.text = "Bubble opacity: ${(v * 100).toInt()}%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        rootContainer.addView(card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(opLabel)
            addView(opSlider)
        }))

        val jsonRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        jsonRow.addView(actionButton(getString(R.string.btn_export_json), "#222631", "#F2F4F8") {
            exportAllLauncher.launch("gamyhub_x_profiles.json")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = 8 }
        })
        jsonRow.addView(actionButton(getString(R.string.btn_import_json), "#222631", "#F2F4F8") {
            importJsonLauncher.launch(arrayOf("application/json", "*/*"))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = 8 }
        })
        rootContainer.addView(jsonRow)

        rootContainer.addView(sectionHeader(getString(R.string.profiles_title)))
        rootContainer.addView(actionButton("+ ${getString(R.string.btn_create_profile)}", "#222631", "#00D4AA") {
            showAppPickerDialog()
        })

        val profiles = app.profileRepository.getAll()
        if (profiles.isEmpty()) {
            rootContainer.addView(bodyText("No profiles yet. Tap \"Add Profile\" to pick a game."))
        } else {
            for (profile in profiles) {
                rootContainer.addView(profileCard(profile))
            }
        }
    }

    private fun showLogsDialog() {
        val logText = AppLogger.readAll()
        val scroll = ScrollView(this)
        val tv = TextView(this).apply {
            text = logText
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E0E6F0"))
            setBackgroundColor(Color.parseColor("#0E1014"))
            setPadding(24, 24, 24, 24)
            setTextIsSelectable(true)
        }
        scroll.addView(tv)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Journal de diagnostic (Logs)")
            .setView(scroll)
            .setPositiveButton("Copier") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("GamyHub X Logs", logText))
                Toast.makeText(this, "Logs copiés", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Exporter .txt") { _, _ ->
                exportLogsLauncher.launch("gamyhub_x_logs.txt")
            }
            .setNegativeButton("Effacer") { _, _ ->
                AppLogger.clear()
                Toast.makeText(this, "Logs effacés", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun profileCard(profile: KeyProfile): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        box.addView(subtitleText(profile.name, 16f))
        box.addView(
            bodyText(
                "${profile.packageName} • ${profile.widgets.size} widgets\n" +
                    "Aim: ${shortKey(profile.toggleAimKeyCode)} | Pause: ${shortKey(profile.togglePauseKeyCode)} | Overlay: ${shortKey(profile.toggleOverlayKeyCode)}"
            )
        )

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(actionButton(getString(R.string.btn_launch_game), "#00D4AA", "#0E1014") {
            app.settings.activeProfileId = profile.id
            if (Settings.canDrawOverlays(this)) {
                val svc = Intent(this, FloatingOverlayService::class.java).apply {
                    action = FloatingOverlayService.ACTION_LOAD_PROFILE
                    putExtra(FloatingOverlayService.EXTRA_PROFILE_ID, profile.id)
                }
                startForegroundService(svc)
            }
            val launch = packageManager.getLaunchIntentForPackage(profile.packageName)
            if (launch != null) {
                startActivity(launch)
            } else {
                Toast.makeText(this, "App not installed: ${profile.packageName}", Toast.LENGTH_SHORT).show()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = 8 }
        })
        actions.addView(actionButton("Delete", "#222631", "#FF5A65") {
            app.profileRepository.delete(profile.id)
            renderDashboard()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        box.addView(actions)
        return card(box)
    }

    private fun shortKey(code: Int): String =
        if (code == KeyEvent.KEYCODE_UNKNOWN) "?" else KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")

    private fun showAppPickerDialog() {
        val pm = packageManager
        val apps = pm.getInstalledApplications(0)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null && it.packageName != packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }

        val labels = apps.map { "${it.loadLabel(pm)} (${it.packageName})" }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.installed_apps_title))
            .setItems(labels) { _, which ->
                val chosen: ApplicationInfo = apps[which]
                val name = chosen.loadLabel(pm).toString()
                val profile = KeyProfile.createDefaultFps(name, chosen.packageName)
                app.profileRepository.upsert(profile)
                app.settings.activeProfileId = profile.id
                renderDashboard()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun permissionRow(label: String, granted: Boolean, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 10, 0, 10)
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#F2F4F8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = if (granted) "✓ ON" else "ENABLE"
            setTextColor(Color.parseColor(if (granted) "#00D4AA" else "#F5B041"))
            typeface = Typeface.DEFAULT_BOLD
        })
        return row
    }

    private fun card(child: View): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.parseColor("#181B22"))
        setPadding(28, 22, 28, 22)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 16 }
        addView(child)
    }

    private fun sectionHeader(text: String) = TextView(this).apply {
        this.text = text.uppercase()
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#9BA3B4"))
        setPadding(0, 22, 0, 10)
    }

    private fun titleText(text: String, sizeSp: Float, colorHex: String) = TextView(this).apply {
        this.text = text
        textSize = sizeSp
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor(colorHex))
    }

    private fun subtitleText(text: String, sizeSp: Float) = TextView(this).apply {
        this.text = text
        textSize = sizeSp
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#F2F4F8"))
        setPadding(0, 6, 0, 4)
    }

    private fun bodyText(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.parseColor("#9BA3B4"))
        setPadding(0, 4, 0, 8)
    }

    private fun actionButton(label: String, bgHex: String, fgHex: String, onClick: () -> Unit) =
        Button(this).apply {
            text = label
            setTextColor(Color.parseColor(fgHex))
            setBackgroundColor(Color.parseColor(bgHex))
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 8
                bottomMargin = 8
            }
            setOnClickListener { onClick() }
        }
}
