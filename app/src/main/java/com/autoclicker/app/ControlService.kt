package com.autoclicker.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Foreground service that owns:
 *  - the floating control panel (overlay window)
 *  - screen capture (MediaProjection) + OCR (ML Kit)
 *  - target selection overlay
 *  - the auto-click loop (uses ClickAccessibilityService to tap)
 */
class ControlService : Service() {

    companion object {
        const val CHANNEL_ID = "autoclicker_channel"
        const val NOTIF_ID = 1
        const val EXTRA_CODE = "projection_code"
        const val EXTRA_DATA = "projection_data"
        const val ACTION_STOP = "com.autoclicker.app.STOP"

        @Volatile
        var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private lateinit var wm: WindowManager
    private lateinit var db: TargetDb
    private lateinit var cfg: SharedPreferences

    private var screenW = 0
    private var screenH = 0
    private var dpi = 0

    // Screen capture
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var lastFrame: Bitmap? = null

    // Panel and overlay
    private var panel: LinearLayout? = null
    private var panelStatus: TextView? = null
    private var overlay: FrameLayout? = null
    private var selView: SelectionView? = null
    private var infoView: TextView? = null
    private var nameInput: EditText? = null
    private var panelWm: WindowManager? = null
    private var cmdInput: EditText? = null
    private var overlayWmRef: WindowManager? = null

    // Scan + selection state
    private var lastItems: List<OcrItem> = emptyList()
    private var pickedItem: OcrItem? = null
    private var pickedRect: Rect? = null

    // Auto click state
    private var autoOn = false
    private var paused = false
    private var cycle = 0
    private var targets: List<Target> = emptyList()

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        db = TargetDb(this)
        cfg = getSharedPreferences(Keys.FILE, MODE_PRIVATE)

        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = dm.widthPixels
        screenH = dm.heightPixels
        dpi = dm.densityDpi
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        createChannel()
        val notif = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Auto Clicker")
            .setContentText("Floating control panel is active")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
        // Must be called before MediaProjection is obtained on Android 14+.
        startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data != null) {
            teardownProjection()
            startProjection(code, data)
        }
        if (panel == null) showPanel()
        running = true
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        autoOn = false
        running = false
        removeOverlay()
        panel?.let { p -> try { (panelWm ?: wm).removeView(p) } catch (e: Exception) { } }
        panel = null
        teardownProjection()
        lastFrame = null
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Auto Clicker", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    // ---------------------------------------------------------------- screen capture

    private fun startProjection(code: Int, data: Intent) {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(code, data)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                teardownProjection()
            }
        }, main)
        projection = mp

        val ir = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        reader = ir
        virtualDisplay = mp.createVirtualDisplay(
            "AutoClickerCapture", screenW, screenH, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            ir.surface, null, null
        )
    }

    private fun teardownProjection() {
        virtualDisplay?.release()
        virtualDisplay = null
        reader?.close()
        reader = null
        val p = projection
        projection = null
        p?.stop()
    }

    /** Grabs one full-screen frame. Calls back on the main thread (null if capture is off). */
    private fun capture(cb: (Bitmap?) -> Unit) {
        val ir = reader
        if (ir == null) {
            cb(null)
            return
        }
        grabFrame(ir, 0, cb)
    }

    private fun grabFrame(ir: ImageReader, tries: Int, cb: (Bitmap?) -> Unit) {
        val img: Image? = try {
            ir.acquireLatestImage()
        } catch (e: Exception) {
            null
        }
        if (img != null) {
            val bmp = imageToBitmap(img)
            img.close()
            lastFrame = bmp
            cb(bmp)
        } else if (tries < 12) {
            // Screen had no new frame yet; wait briefly and retry.
            main.postDelayed({ grabFrame(ir, tries + 1, cb) }, 100)
        } else {
            cb(lastFrame)
        }
    }

    private fun imageToBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val rowPadding = plane.rowStride - plane.pixelStride * img.width
        val padded = Bitmap.createBitmap(
            img.width + rowPadding / plane.pixelStride,
            img.height,
            Bitmap.Config.ARGB_8888
        )
        padded.copyPixelsFromBuffer(plane.buffer)
        val out = Bitmap.createBitmap(padded, 0, 0, img.width, img.height)
        if (out !== padded) padded.recycle()
        return out
    }

    // ---------------------------------------------------------------- OCR

    private val recognizerClient by lazy { recognizer }

    /** Runs OCR and returns each text line with its bounding box (screen pixels). */
    private fun recognize(bmp: Bitmap, cb: (List<OcrItem>) -> Unit) {
        recognizerClient.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { text ->
                val items = ArrayList<OcrItem>()
                for (block in text.textBlocks) {
                    for (line in block.lines) {
                        val r = line.boundingBox ?: continue
                        val s = line.text.trim()
                        if (s.isNotEmpty()) items.add(OcrItem(s, r))
                    }
                }
                cb(items)
            }
            .addOnFailureListener { cb(emptyList()) }
    }

    // ---------------------------------------------------------------- UI helpers

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun tv(text: String, size: Float = 13f, color: Int = Color.WHITE): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
        }

    private fun btn(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 11f
            setOnClickListener { onClick() }
        }

    private fun row(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for (v in views) addView(v)
        }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun setStatus(msg: String) {
        panelStatus?.text = msg
    }

    /**
     * Accessibility overlays sit above other apps' floating windows, so use the
     * accessibility service's WindowManager when it is connected.
     */
    private fun overlayWm(): WindowManager =
        ClickAccessibilityService.instance?.getSystemService(WindowManager::class.java) ?: wm

    private fun overlayType(): Int =
        if (ClickAccessibilityService.instance != null)
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        else
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun setPanelVisible(visible: Boolean) {
        panel?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    // ---------------------------------------------------------------- floating panel

    private fun showPanel() {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xE0222222.toInt())
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        val title = tv("≡ Auto Clicker  (drag)", 12f)
        val status = tv("Ready", 11f, 0xFFBBBBBB.toInt())
        panelStatus = status
        p.addView(title)
        p.addView(status)
        p.addView(row(
            btn("Scan") { doScan() },
            btn("Select") { openSelect(recording = false) },
            btn("Record") { openSelect(recording = true) }
        ))
        p.addView(row(
            btn("▶ Start") { startAuto() },
            btn("⏸ Pause") { togglePause() },
            btn("■ Stop") { stopAuto("Stopped") }
        ))

        val cmd = EditText(this).apply {
            hint = "open Email  /  close"
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF888888.toInt())
            textSize = 13f
            isSingleLine = true
        }
        cmdInput = cmd
        p.addView(cmd)
        p.addView(row(
            btn("Run") { runCommand(cmd.text.toString()) }
        ))

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(10)
            y = dp(120)
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        title.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    touchX = e.rawX
                    touchY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = startX + (e.rawX - touchX).toInt()
                    lp.y = startY + (e.rawY - touchY).toInt()
                    (panelWm ?: wm).updateViewLayout(p, lp)
                }
            }
            true
        }

        cmd.setOnFocusChangeListener { _, hasFocus ->
            lp.flags = if (hasFocus) {
                lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            } else {
                lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            }
            try { (panelWm ?: wm).updateViewLayout(p, lp) } catch (e: Exception) { }
        }

        val w = overlayWm()
        panelWm = w
        w.addView(p, lp)
        panel = p
    }

    // ---------------------------------------------------------------- commands

    private val closeWords = setOf("close", "done", "cancel", "x", "×", "✕", "✖", "close window")

    /** Text command entered in the panel: "open <name>" or "close". */
    private fun runCommand(raw: String) {
        cmdInput?.clearFocus()
        val cmd = raw.trim().lowercase()
        when {
            cmd.isEmpty() -> setStatus("Type a command: open <name> or close")
            cmd.startsWith("open ") -> openByName(cmd.removePrefix("open ").trim(), tries = 4)
            cmd == "close" || cmd == "close window" -> closeWindow()
            else -> setStatus("Unknown command. Use: open <name> or close")
        }
    }

    /** Takes a screenshot with the panel hidden, runs OCR, and passes the first match to [cb]. */
    private fun findOnScreen(match: (String) -> Boolean, cb: (OcrItem?) -> Unit) {
        if (reader == null) {
            setStatus("Start the panel from the app first")
            return
        }
        setPanelVisible(false)
        capture { bmp ->
            setPanelVisible(true)
            if (bmp == null) {
                setStatus("Capture failed")
                return@capture
            }
            recognize(bmp) { items ->
                cb(items.firstOrNull { match(it.text.trim().lowercase()) })
            }
        }
    }

    private fun tapItem(item: OcrItem) {
        val svc = ClickAccessibilityService.instance
        if (svc == null) {
            setStatus("Enable accessibility service in the app")
            return
        }
        svc.tap(item.rect.exactCenterX(), item.rect.exactCenterY())
    }

    private fun openByName(name: String, tries: Int) {
        if (name.isEmpty()) {
            setStatus("Write the name after open, e.g. open Email")
            return
        }
        setStatus("Looking for \"$name\"…")
        findOnScreen({ it.contains(name) }) { item ->
            if (item != null) {
                tapItem(item)
                setStatus("Opened $name")
            } else if (tries > 1) {
                main.postDelayed({ openByName(name, tries - 1) }, 1200)
            } else {
                setStatus("\"$name\" not found on screen")
            }
        }
    }

    /** Taps a visible close/done button. If none is visible, does nothing. */
    private fun closeWindow() {
        setStatus("Looking for a close button…")
        findOnScreen({ it in closeWords }) { item ->
            if (item != null) {
                tapItem(item)
                setStatus("Closed")
            } else {
                setStatus("No visible close button")
            }
        }
    }

    // ---------------------------------------------------------------- scan & select

    private fun doScan() {
        if (reader == null) {
            setStatus("Start the panel from the app first")
            return
        }
        setStatus("Scanning…")
        setPanelVisible(false)
        capture { bmp ->
            setPanelVisible(true)
            if (bmp == null) {
                setStatus("Capture failed")
                return@capture
            }
            recognize(bmp) { items ->
                lastItems = items
                showOverlay()
                setStatus("Found ${items.size} text items")
            }
        }
    }

    private fun openSelect(recording: Boolean) {
        if (lastItems.isEmpty()) {
            doScan()
            return
        }
        showOverlay()
        if (recording) {
            nameInput?.requestFocus()
            if (pickedItem == null && pickedRect == null) {
                infoView?.text = "Tap a button/text or drag an area first, then Save."
            }
        }
    }

    private fun showOverlay() {
        removeOverlay()

        val root = FrameLayout(this)
        val sv = SelectionView(this, lastItems) { item, rect ->
            pickedItem = item
            pickedRect = rect
            infoView?.text = when {
                item != null -> "Selected text: \"${item.text}\""
                rect != null -> "Selected area: ${rect.width()}×${rect.height()}"
                else -> "Nothing selected"
            }
        }
        selView = sv

        val info = tv("Tap a button/text, or drag an area. Then name it and Save.", 12f)
        infoView = info

        val name = EditText(this).apply {
            hint = "Target name (optional)"
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF888888.toInt())
            textSize = 14f
        }
        nameInput = name

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF0101010.toInt())
            setPadding(dp(12), dp(10), dp(12), dp(24))
            addView(info)
            addView(name)
            addView(row(
                btn("Save target") { saveTarget() },
                btn("Clear") {
                    pickedItem = null
                    pickedRect = null
                    sv.clearSelection()
                    info.text = "Selection cleared"
                },
                btn("Close") { removeOverlay() }
            ))
        }

        root.addView(
            sv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            bar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        // Not NOT_FOCUSABLE: the name field needs keyboard input.
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        val w = overlayWm()
        overlayWmRef = w
        w.addView(root, lp)
        overlay = root
    }

    private fun removeOverlay() {
        overlay?.let { v -> try { (overlayWmRef ?: wm).removeView(v) } catch (e: Exception) { } }
        overlay = null
        selView = null
        infoView = null
        nameInput = null
    }

    private fun saveTarget() {
        val rect = pickedItem?.rect ?: pickedRect
        if (rect == null) {
            toast("Select a target first")
            return
        }
        val label = pickedItem?.text ?: ""
        val typed = nameInput?.text?.toString()?.trim().orEmpty()
        val name = typed.ifEmpty {
            if (label.isNotEmpty()) label else "Area ${db.all().size + 1}"
        }
        db.insert(name, label, Rect(rect))
        toast("Saved: $name")

        pickedItem = null
        pickedRect = null
        nameInput?.setText("")
        selView?.clearSelection()
        infoView?.text = "Saved. Select another target or Close."
        setStatus("Saved targets: ${db.all().size}")
    }

    // ---------------------------------------------------------------- auto click

    private fun interval(): Long = cfg.getInt(Keys.INTERVAL, 500).coerceAtLeast(50).toLong()

    private fun startAuto() {
        if (autoOn) {
            setStatus("Already running")
            return
        }
        if (ClickAccessibilityService.instance == null) {
            setStatus("Enable accessibility service in the app")
            return
        }
        if (reader == null) {
            setStatus("Screen capture is not active")
            return
        }
        targets = db.all().filter { it.enabled }
        if (targets.isEmpty()) {
            setStatus("No enabled targets. Scan, then Record one")
            return
        }
        autoOn = true
        paused = false
        cycle = 0
        setStatus("Auto click started")
        nextCycle()
    }

    private fun nextCycle() {
        if (!autoOn) return
        val repeat = cfg.getInt(Keys.REPEAT, 1)
        if (repeat > 0 && cycle >= repeat) {
            stopAuto("Finished $cycle cycle(s)")
            return
        }
        cycle++
        clickFrom(0)
    }

    private fun clickFrom(idx: Int) {
        if (!autoOn) return
        if (paused) {
            main.postDelayed({ clickFrom(idx) }, 300)
            return
        }
        if (idx >= targets.size) {
            main.postDelayed({ nextCycle() }, interval())
            return
        }
        val t = targets[idx]
        setStatus("Cycle $cycle · ${t.name}")
        locate(t) { pt ->
            if (pt == null) {
                setStatus("Not found on screen: ${t.name}")
                main.postDelayed({ clickFrom(idx + 1) }, interval())
            } else {
                repeatTap(pt, idx, 0)
            }
        }
    }

    private fun repeatTap(pt: Point, idx: Int, n: Int) {
        if (!autoOn) return
        if (paused) {
            main.postDelayed({ repeatTap(pt, idx, n) }, 300)
            return
        }
        val per = cfg.getInt(Keys.CLICKS, 1)
        if (n >= per) {
            clickFrom(idx + 1)
            return
        }
        ClickAccessibilityService.instance?.tap(pt.x.toFloat(), pt.y.toFloat())
        main.postDelayed({ repeatTap(pt, idx, n + 1) }, interval())
    }

    /**
     * Finds where to tap for a target.
     * - Text target: re-scan the screen and find the same text now.
     * - Area target: use the saved area's centre.
     */
    private fun locate(t: Target, cb: (Point?) -> Unit) {
        val center = Point(t.rect.centerX(), t.rect.centerY())
        if (t.label.isEmpty()) {
            cb(center)
            return
        }
        setPanelVisible(false)
        capture { bmp ->
            setPanelVisible(true)
            if (bmp == null) {
                cb(null)
                return@capture
            }
            recognize(bmp) { items ->
                val hit = items.firstOrNull { it.text.equals(t.label, ignoreCase = true) }
                    ?: items.firstOrNull { it.text.contains(t.label, ignoreCase = true) }
                cb(hit?.let { Point(it.rect.centerX(), it.rect.centerY()) })
            }
        }
    }

    private fun togglePause() {
        if (!autoOn) {
            setStatus("Not running")
            return
        }
        paused = !paused
        setStatus(if (paused) "Paused" else "Resumed")
    }

    private fun stopAuto(msg: String) {
        autoOn = false
        paused = false
        setStatus(msg)
    }
}
