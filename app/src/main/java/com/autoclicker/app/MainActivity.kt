package com.autoclicker.app

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        private const val REQ_PROJECTION = 101
    }

    private lateinit var db: TargetDb
    private lateinit var prefs: SharedPreferences
    private lateinit var statusView: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var etClicks: EditText
    private lateinit var etInterval: EditText
    private lateinit var etRepeat: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = TargetDb(this)
        prefs = getSharedPreferences(Keys.FILE, MODE_PRIVATE)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply { addView(col) })

        col.addView(tv("Auto Clicker", 22f, bold = true))
        statusView = tv("", 13f)
        col.addView(statusView)

        col.addView(section("1. Setup"))
        col.addView(button("Grant overlay permission") {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        })
        col.addView(button("Enable accessibility service") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        col.addView(button("Start floating panel") { startPanel() })
        col.addView(button("Stop floating panel") {
            stopService(Intent(this, ControlService::class.java))
            refreshStatus()
        })

        col.addView(section("2. Auto click settings"))
        etClicks = addField(col, "Clicks per target per cycle", prefs.getInt(Keys.CLICKS, 1))
        etInterval = addField(col, "Interval between clicks (ms)", prefs.getInt(Keys.INTERVAL, 500))
        etRepeat = addField(col, "Repeat cycles (0 = forever)", prefs.getInt(Keys.REPEAT, 1))
        col.addView(button("Save settings") { saveSettings() })

        col.addView(section("3. Saved targets"))
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(listBox)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshList()
    }

    // ------------------------------------------------------------ actions

    private fun startPanel() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Grant overlay permission first")
            return
        }
        if (!accessibilityEnabledInSettings()) {
            toast("Enable the accessibility service first")
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PROJECTION && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, ControlService::class.java)
                .putExtra(ControlService.EXTRA_CODE, resultCode)
                .putExtra(ControlService.EXTRA_DATA, data)
            startForegroundService(i)
            moveTaskToBack(true)
        }
        refreshStatus()
    }

    private fun saveSettings() {
        prefs.edit()
            .putInt(Keys.CLICKS, etClicks.text.toString().toIntOrNull()?.coerceIn(1, 100) ?: 1)
            .putInt(Keys.INTERVAL, etInterval.text.toString().toIntOrNull()?.coerceIn(50, 600000) ?: 500)
            .putInt(Keys.REPEAT, etRepeat.text.toString().toIntOrNull()?.coerceIn(0, 100000) ?: 1)
            .apply()
        toast("Settings saved")
    }

    // ------------------------------------------------------------ state

    private fun refreshStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        val a11yOk = accessibilityEnabledInSettings()
        statusView.text = "Overlay permission: ${yn(overlayOk)}\n" +
            "Accessibility service: ${yn(a11yOk)}\n" +
            "Floating panel: ${if (ControlService.running) "running" else "stopped"}"
    }

    private fun refreshList() {
        listBox.removeAllViews()
        val items = db.all()
        if (items.isEmpty()) {
            listBox.addView(tv("No targets yet.\nStart the panel → Scan → tap a button → Save.", 13f))
            return
        }
        for (t in items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(0xFFF1F1F1.toInt())
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            card.addView(tv(t.name, 15f, bold = true, color = Color.BLACK))
            val where = if (t.label.isNotEmpty()) {
                "Text: ${t.label}"
            } else {
                "Area: ${t.rect.left},${t.rect.top} → ${t.rect.right},${t.rect.bottom}"
            }
            card.addView(tv(where, 12f, color = Color.DKGRAY))

            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val cb = CheckBox(this).apply {
                text = "Enabled"
                isChecked = t.enabled
                setOnCheckedChangeListener { _, on -> db.setEnabled(t.id, on) }
            }
            val del = Button(this).apply {
                text = "Delete"
                setOnClickListener {
                    db.delete(t.id)
                    refreshList()
                }
            }
            actions.addView(cb)
            actions.addView(del)
            card.addView(actions)

            listBox.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(8)) })
        }
    }

    private fun accessibilityEnabledInSettings(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val wanted = "$packageName/${ClickAccessibilityService::class.java.name}"
        return enabled.split(':').any { it.equals(wanted, ignoreCase = true) }
    }

    // ------------------------------------------------------------ UI helpers

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun yn(ok: Boolean) = if (ok) "OK ✓" else "Needed ✗"

    private fun tv(
        text: String,
        size: Float,
        bold: Boolean = false,
        color: Int = Color.BLACK
    ): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun section(title: String): TextView = tv(title, 16f, bold = true).apply {
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun button(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        setOnClickListener { onClick() }
    }

    private fun addField(parent: LinearLayout, label: String, value: Int): EditText {
        parent.addView(tv(label, 13f))
        val et = EditText(this).apply {
            setText(value.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        parent.addView(et)
        return et
    }
}
