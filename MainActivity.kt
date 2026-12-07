package com.thambling.pococam

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.GestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    enum class Mode(val label: String) {
        PRO("Pro"), VIDEO("Video"), PHOTO("Photo"), PORTRAIT("Portrait"), NIGHT("Night"), DOC("Document")
    }

    private val YELLOW = 0xFFFFD400.toInt()
    private val main = Handler(Looper.getMainLooper())
    private val camExec = Executors.newSingleThreadExecutor()
    private val workExec = Executors.newSingleThreadExecutor()
    private val anaExec = Executors.newSingleThreadExecutor()
    private lateinit var prefs: SharedPreferences

    // camera
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var front = false
    private var mode = Mode.PHOTO
    private var flashIdx = 0
    private val flashModes = listOf(ImageCapture.FLASH_MODE_OFF, ImageCapture.FLASH_MODE_AUTO, ImageCapture.FLASH_MODE_ON)
    private var hdrOn = true
    private var aiOn = true
    private var ratioIdx = 1
    private var timerSec = 0
    private var gridOn = false
    private var movieFrame = false
    private var busy = false
    private var lastUri: Uri? = null
    private var videoQuality = Quality.FHD
    private var recSeconds = 0

    // ui
    private lateinit var root: FrameLayout
    private lateinit var previewHolder: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var gridView: View
    private lateinit var movieTop: View
    private lateinit var movieBottom: View
    private lateinit var focusRing: View
    private lateinit var hintText: TextView
    private lateinit var countdownText: TextView
    private lateinit var flashBtn: TextView
    private lateinit var hdrBtn: TextView
    private lateinit var aiBtn: TextView
    private lateinit var menuPanel: LinearLayout
    private lateinit var zoomRow: LinearLayout
    private lateinit var blurRow: LinearLayout
    private lateinit var blurLabel: TextView
    private lateinit var blurSeek: SeekBar
    private lateinit var proPanel: LinearLayout
    private lateinit var proSeek: SeekBar
    private lateinit var proChips: LinearLayout
    private lateinit var modeRow: LinearLayout
    private lateinit var modeScroll: HorizontalScrollView
    private lateinit var shutterInner: View
    private lateinit var thumb: ImageView
    private lateinit var videoQBtn: TextView
    private lateinit var recTimer: TextView

    // portrait / pro state
    private var blurProgress = 80
    private val proKeys = listOf("WB", "F", "S", "ISO", "EV")
    private val proVal = mutableMapOf("WB" to 0, "F" to 0, "S" to 0, "ISO" to 0, "EV" to 50)
    private var proSel = "ISO"
    private val proLabels = mutableMapOf<String, TextView>()

    private val faceDetector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST).build()
        )
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val permLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { res ->
        if (res[Manifest.permission.CAMERA] == true) startCamera()
        else Toast.makeText(this, "Camera permission needed", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("poco", Context.MODE_PRIVATE)
        setContentView(buildUi())
        applyRatio()
        loadLastThumb()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    // ---------------------------------------------------------------- UI

    private fun circleBg(color: Int, stroke: Int = 0, strokeColor: Int = Color.WHITE) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(color); if (stroke > 0) setStroke(stroke, strokeColor)
    }

    private fun roundBg(color: Int, radius: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE; cornerRadius = radius.toFloat(); setColor(color)
    }

    private fun label(text: String, size: Float = 14f, color: Int = Color.WHITE) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color); gravity = Gravity.CENTER
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi(): View {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); fitsSystemWindows = true }

        // preview
        previewHolder = FrameLayout(this)
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        previewHolder.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        gridView = object : View(this) {
            val p = Paint().apply { color = 0x88FFFFFF.toInt(); strokeWidth = 2f }
            override fun onDraw(c: Canvas) {
                for (i in 1..2) {
                    c.drawLine(width * i / 3f, 0f, width * i / 3f, height.toFloat(), p)
                    c.drawLine(0f, height * i / 3f, width.toFloat(), height * i / 3f, p)
                }
            }
        }.apply { visibility = View.GONE }
        previewHolder.addView(gridView, FrameLayout.LayoutParams(-1, -1))
        movieTop = View(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE }
        movieBottom = View(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE }
        previewHolder.addView(movieTop, FrameLayout.LayoutParams(-1, 0, Gravity.TOP))
        previewHolder.addView(movieBottom, FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM))
        focusRing = View(this).apply {
            background = GradientDrawable().apply { setStroke(dp(2), YELLOW); cornerRadius = dp(6).toFloat() }
            visibility = View.GONE
        }
        previewHolder.addView(focusRing, FrameLayout.LayoutParams(dp(64), dp(64)))
        hintText = label("", 13f).apply {
            background = roundBg(0x66000000, dp(14)); setPadding(dp(12), dp(4), dp(12), dp(4)); visibility = View.GONE
        }
        previewHolder.addView(hintText, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(12) })
        countdownText = label("", 90f).apply { visibility = View.GONE }
        previewHolder.addView(countdownText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        recTimer = label("00:00", 16f, Color.WHITE).apply {
            background = roundBg(0xCCE53935.toInt(), dp(12)); setPadding(dp(10), dp(2), dp(10), dp(2)); visibility = View.GONE
        }
        previewHolder.addView(recTimer, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(12) })

        // overlay at bottom of preview: blur slider, pro panel, zoom chips
        val overlay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        blurRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), 0, dp(24), dp(6)); visibility = View.GONE
        }
        blurLabel = label("f/2.0", 14f, YELLOW)
        blurSeek = SeekBar(this).apply {
            max = 100; progress = blurProgress; tint(this)
            setOnSeekBarChangeListener(simpleSeek { p -> blurProgress = p; updateBlurLabel() })
        }
        blurRow.addView(blurLabel, LinearLayout.LayoutParams(dp(64), -2))
        blurRow.addView(blurSeek, LinearLayout.LayoutParams(0, -2, 1f))
        overlay.addView(blurRow, LinearLayout.LayoutParams(-1, -2))

        proPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(6)); visibility = View.GONE
        }
        proSeek = SeekBar(this).apply {
            max = 100; tint(this)
            setOnSeekBarChangeListener(simpleSeek { p -> proVal[proSel] = p; applyPro(); updateProLabels() })
        }
        proPanel.addView(proSeek, LinearLayout.LayoutParams(-1, -2))
        proChips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; weightSum = 5f }
        for (k in proKeys) {
            val t = label("", 12f).apply {
                setPadding(0, dp(6), 0, dp(6))
                setOnClickListener { proSel = k; syncProSeek(); updateProLabels() }
            }
            proLabels[k] = t
            proChips.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        proPanel.addView(proChips, LinearLayout.LayoutParams(-1, -2))
        overlay.addView(proPanel, LinearLayout.LayoutParams(-1, -2))

        zoomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        overlay.addView(zoomRow, LinearLayout.LayoutParams(-2, dp(44)))
        previewHolder.addView(overlay, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(6) })

        root.addView(previewHolder, FrameLayout.LayoutParams(-1, -1))

        // gestures
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val z = camera?.cameraInfo?.zoomState?.value ?: return true
                camera?.cameraControl?.setZoomRatio((z.zoomRatio * d.scaleFactor).coerceIn(z.minZoomRatio, z.maxZoomRatio))
                return true
            }
        })
        val gest = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean { menuPanel.visibility = View.GONE; tapFocus(e.x, e.y); return true }
            override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean {
                if (a == null || recording != null) return false
                val dx = b.x - a.x
                if (abs(dx) > dp(90) && abs(dx) > abs(b.y - a.y) * 1.5f) {
                    val idx = (mode.ordinal + if (dx < 0) 1 else -1).coerceIn(0, Mode.values().size - 1)
                    setMode(Mode.values()[idx]); return true
                }
                return false
            }
        })
        previewView.setOnTouchListener { _, ev ->
            scale.onTouchEvent(ev)
            if (!scale.isInProgress) gest.onTouchEvent(ev)
            true
        }

        // top bar
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; weightSum = 5f }
        flashBtn = label("⚡✕", 20f).apply { setOnClickListener { cycleFlash() } }
        hdrBtn = label("HDR", 15f).apply { setOnClickListener { hdrOn = !hdrOn; updateTop() } }
        aiBtn = label("AI", 17f).apply { setTypeface(typeface, Typeface.BOLD); setOnClickListener { aiOn = !aiOn; updateTop() } }
        videoQBtn = label("1080P", 13f).apply { setOnClickListener { cycleVideoQuality() } }
        val menuBtn = label("≡", 26f).apply { setOnClickListener { menuPanel.visibility = if (menuPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE } }
        for (v in listOf(flashBtn, hdrBtn, aiBtn, videoQBtn, menuBtn)) top.addView(v, LinearLayout.LayoutParams(0, -1, 1f))
        root.addView(top, FrameLayout.LayoutParams(-1, dp(56), Gravity.TOP))

        menuPanel = buildMenuPanel()
        root.addView(menuPanel, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(60); marginStart = dp(12); marginEnd = dp(12) })

        // bottom: mode strip + shutter row
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        modeScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val half = resources.displayMetrics.widthPixels / 2
        modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(half - dp(30), 0, half - dp(30), 0) }
        for (m in Mode.values()) {
            val t = label(m.label, 15f).apply {
                setPadding(dp(14), dp(10), dp(14), dp(10)); tag = m
                setOnClickListener { if (recording == null) setMode(m) }
            }
            modeRow.addView(t, LinearLayout.LayoutParams(-2, -2))
        }
        modeScroll.addView(modeRow)
        bottom.addView(modeScroll, LinearLayout.LayoutParams(-1, dp(44)))

        val shutterRow = FrameLayout(this)
        val shutterOuter = FrameLayout(this).apply { background = circleBg(Color.TRANSPARENT, dp(4)) }
        shutterInner = View(this).apply { background = circleBg(Color.WHITE) }
        shutterOuter.addView(shutterInner, FrameLayout.LayoutParams(dp(58), dp(58), Gravity.CENTER))
        shutterOuter.setOnClickListener { onShutter() }
        shutterRow.addView(shutterOuter, FrameLayout.LayoutParams(dp(78), dp(78), Gravity.CENTER))
        thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; background = circleBg(0xFF333333.toInt())
            clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            setOnClickListener {
                lastUri?.let { u ->
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, contentResolver.getType(u)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }
        }
        shutterRow.addView(thumb, FrameLayout.LayoutParams(dp(50), dp(50), Gravity.CENTER_VERTICAL or Gravity.START).apply { marginStart = dp(40) })
        val flip = label("⟳", 26f).apply { background = circleBg(0xFF2A2A2A.toInt()); setOnClickListener { if (recording == null) { front = !front; bindUseCases() } } }
        shutterRow.addView(flip, FrameLayout.LayoutParams(dp(50), dp(50), Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = dp(40) })
        bottom.addView(shutterRow, LinearLayout.LayoutParams(-1, dp(104)))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        updateTop(); updateBlurLabel(); updateProLabels(); syncProSeek(); highlightMode()
        return root
    }

    private fun tint(s: SeekBar) {
        s.progressTintList = ColorStateList.valueOf(YELLOW)
        s.thumbTintList = ColorStateList.valueOf(YELLOW)
    }

    private fun simpleSeek(f: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) f(p) }
        override fun onStartTrackingTouch(s: SeekBar) {}
        override fun onStopTrackingTouch(s: SeekBar) {}
    }

    private fun pillRow(opts: List<String>, sel: Int, onSel: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; background = roundBg(0xFF262626.toInt(), dp(26)); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        fun paint(s: Int) {
            for (i in 0 until row.childCount) {
                val t = row.getChildAt(i) as TextView
                t.background = if (i == s) roundBg(YELLOW, dp(22)) else null
                t.setTextColor(if (i == s) Color.BLACK else Color.WHITE)
            }
        }
        opts.forEachIndexed { i, o ->
            row.addView(label(o, 15f).apply { setPadding(0, dp(10), 0, dp(10)); setOnClickListener { onSel(i); paint(i) } }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        paint(sel)
        return row
    }

    private fun iconBtn(glyph: String, name: String, on: () -> Unit): View {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)) }
        c.addView(label(glyph, 20f).apply { background = circleBg(0xFF333333.toInt()) }, LinearLayout.LayoutParams(dp(48), dp(48)))
        c.addView(label(name, 11f, 0xFFCCCCCC.toInt()), LinearLayout.LayoutParams(-2, -2))
        c.setOnClickListener { on() }
        return c
    }

    private fun buildMenuPanel(): LinearLayout {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = roundBg(0xF0141414.toInt(), dp(22))
            setPadding(dp(14), dp(14), dp(14), dp(10)); visibility = View.GONE
        }
        p.addView(pillRow(listOf("1:1", "3:4", "9:16", "Full"), ratioIdx) { ratioIdx = it; applyRatio() }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        p.addView(pillRow(listOf("⏱", "3S", "5S", "10S"), 0) { timerSec = intArrayOf(0, 3, 5, 10)[it] }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        val icons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; weightSum = 4f }
        icons.addView(iconBtn("⚙", "Settings") { menuPanel.visibility = View.GONE; showSettings() }, LinearLayout.LayoutParams(0, -2, 1f))
        icons.addView(iconBtn("▭", "Movie frame") { movieFrame = !movieFrame; applyRatio() }, LinearLayout.LayoutParams(0, -2, 1f))
        icons.addView(iconBtn("#", "Gridlines") { gridOn = !gridOn; gridView.visibility = if (gridOn) View.VISIBLE else View.GONE }, LinearLayout.LayoutParams(0, -2, 1f))
        icons.addView(iconBtn("⟲", "Reset zoom") { camera?.cameraControl?.setZoomRatio(1f) }, LinearLayout.LayoutParams(0, -2, 1f))
        p.addView(icons)
        return p
    }

    private fun showSettings() {
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(20)) }
        col.addView(label("Camera settings", 22f).apply { gravity = Gravity.START; setPadding(0, dp(16), 0, dp(16)) })
        fun sw(title: String, key: String, def: Boolean) {
            val s = SwitchCompat(this).apply {
                text = title; textSize = 16f; setTextColor(Color.WHITE); isChecked = prefs.getBoolean(key, def)
                setPadding(0, dp(14), 0, dp(14))
                setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean(key, c).apply() }
            }
            col.addView(s, LinearLayout.LayoutParams(-1, -2))
        }
        sw("Watermark", "wm", false)
        col.addView(EditText(this).apply {
            setText(prefs.getString("wmText", "Shot on POCO")); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); hint = "Watermark text"
            doAfterTextChanged { prefs.edit().putString("wmText", it.toString()).apply() }
        }, LinearLayout.LayoutParams(-1, -2))
        sw("Mirror front-camera selfies", "mirror", true)
        sw("Volume buttons take photo", "vol", true)
        sw("High picture quality", "hq", true)
        col.addView(label("Close", 16f, YELLOW).apply { setPadding(0, dp(24), 0, dp(24)); setOnClickListener { d.dismiss() } })
        d.setContentView(ScrollView(this).apply { setBackgroundColor(Color.BLACK); addView(col) })
        d.show()
    }

    // ---------------------------------------------------------------- state helpers

    private fun applyRatio() {
        val w = resources.displayMetrics.widthPixels
        val lp = previewHolder.layoutParams as FrameLayout.LayoutParams
        lp.width = -1
        lp.gravity = Gravity.TOP
        when (ratioIdx) {
            0 -> { lp.height = w; lp.topMargin = dp(56) }
            1 -> { lp.height = w * 4 / 3; lp.topMargin = dp(56) }
            2 -> { lp.height = w * 16 / 9; lp.topMargin = dp(56) }
            else -> { lp.height = -1; lp.topMargin = 0 }
        }
        previewHolder.layoutParams = lp
        previewHolder.post {
            val on = movieFrame
            val bar = if (on) ((previewHolder.height - previewHolder.width * 9f / 21f) / 2f).toInt().coerceAtLeast(0) else 0
            movieTop.layoutParams = (movieTop.layoutParams as FrameLayout.LayoutParams).apply { height = bar }
            movieBottom.layoutParams = (movieBottom.layoutParams as FrameLayout.LayoutParams).apply { height = bar }
            movieTop.visibility = if (on) View.VISIBLE else View.GONE
            movieBottom.visibility = if (on) View.VISIBLE else View.GONE
        }
    }

    private fun currentAspect(): Float {
        if (movieFrame) return 21f / 9f
        return when (ratioIdx) {
            0 -> 1f; 1 -> 0.75f; 2 -> 9f / 16f
            else -> previewHolder.width.toFloat() / previewHolder.height.coerceAtLeast(1)
        }
    }

    private fun updateTop() {
        flashBtn.text = listOf("⚡✕", "⚡A", "⚡")[flashIdx]
        hdrBtn.setTextColor(if (hdrOn) YELLOW else Color.WHITE)
        aiBtn.setTextColor(if (aiOn) YELLOW else Color.WHITE)
        val isVideo = mode == Mode.VIDEO
        hdrBtn.visibility = if (isVideo) View.GONE else View.VISIBLE
        aiBtn.visibility = if (isVideo) View.GONE else View.VISIBLE
        videoQBtn.visibility = if (isVideo) View.VISIBLE else View.INVISIBLE
        videoQBtn.text = when (videoQuality) { Quality.UHD -> "4K"; Quality.FHD -> "1080P"; else -> "720P" }
    }

    private fun cycleFlash() {
        flashIdx = (flashIdx + 1) % 3
        if (mode == Mode.VIDEO) camera?.cameraControl?.enableTorch(flashIdx == 2)
        else imageCapture?.flashMode = flashModes[flashIdx]
        updateTop()
    }

    private fun cycleVideoQuality() {
        val cam = camera ?: return
        val supported = QualitySelector.getSupportedQualities(cam.cameraInfo)
        val order = listOf(Quality.HD, Quality.FHD, Quality.UHD).filter { supported.contains(it) }
        if (order.isEmpty()) return
        videoQuality = order[(order.indexOf(videoQuality) + 1) % order.size]
        bindUseCases()
    }

    private fun updateBlurLabel() {
        val f = 16f - blurProgress * (16f - 1.4f) / 100f
        blurLabel.text = "f/" + String.format(Locale.US, "%.1f", f)
    }

    private fun highlightMode() {
        for (i in 0 until modeRow.childCount) {
            val t = modeRow.getChildAt(i) as TextView
            val sel = t.tag == mode
            t.setTextColor(if (sel) YELLOW else Color.WHITE)
            t.setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
            if (sel) modeScroll.post { modeScroll.smoothScrollTo(t.left - (modeScroll.width - t.width) / 2 - modeRow.paddingLeft + modeRow.paddingLeft, 0) }
        }
        shutterInner.background = circleBg(if (mode == Mode.VIDEO) 0xFFE53935.toInt() else Color.WHITE)
    }

    private fun setMode(m: Mode) {
        if (m == mode) return
        mode = m
        highlightMode()
        blurRow.visibility = if (m == Mode.PORTRAIT) View.VISIBLE else View.GONE
        proPanel.visibility = if (m == Mode.PRO) View.VISIBLE else View.GONE
        hintText.visibility = View.GONE
        updateTop()
        bindUseCases()
    }

    // ---------------------------------------------------------------- camera

    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ provider = f.get(); bindUseCases() }, ContextCompat.getMainExecutor(this))
    }

    private fun bindUseCases() {
        val p = provider ?: return
        p.unbindAll()
        val sel = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val preview = Preview.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3).build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }
        try {
            if (mode == Mode.VIDEO) {
                val rec = Recorder.Builder().setQualitySelector(
                    QualitySelector.from(videoQuality, FallbackStrategy.lowerQualityOrHigherThan(videoQuality))
                ).build()
                videoCapture = VideoCapture.withOutput(rec)
                imageCapture = null
                camera = p.bindToLifecycle(this, sel, preview, videoCapture)
            } else {
                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                    .setFlashMode(flashModes[flashIdx])
                    .build()
                videoCapture = null
                camera = if (mode == Mode.PORTRAIT) {
                    val ana = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    ana.setAnalyzer(anaExec) { proxy -> analyze(proxy) }
                    p.bindToLifecycle(this, sel, preview, imageCapture, ana)
                } else p.bindToLifecycle(this, sel, preview, imageCapture)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Camera error: ${e.message}", Toast.LENGTH_LONG).show(); return
        }
        camera?.cameraInfo?.zoomState?.observe(this) { buildZoomChips(it.zoomRatio, it.minZoomRatio, it.maxZoomRatio) }
        if (mode == Mode.PRO) applyPro() else Camera2CameraControl.from(camera!!.cameraControl).clearCaptureRequestOptions()
        syncProSeek()
    }

    private var lastChipKey = ""
    private fun buildZoomChips(cur: Float, min: Float, max: Float) {
        val opts = mutableListOf<Float>()
        if (min <= 0.7f) opts.add(0.6f)
        opts.add(1f)
        if (max >= 2f) opts.add(2f)
        if (max >= 3f) opts.add(3f)
        val nearest = opts.minByOrNull { abs(it - cur) } ?: 1f
        val key = opts.joinToString() + nearest
        if (key == lastChipKey) return
        lastChipKey = key
        zoomRow.removeAllViews()
        for (o in opts) {
            val sel = o == nearest
            val t = label(if (o == 0.6f) ".6" else if (sel) "${o.toInt()}x" else "${o.toInt()}", if (sel) 15f else 13f, if (sel) YELLOW else Color.WHITE).apply {
                background = circleBg(if (sel) 0x99000000.toInt() else 0x55000000)
                setOnClickListener { camera?.cameraControl?.setZoomRatio(o) }
            }
            zoomRow.addView(t, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(5); marginEnd = dp(5) })
        }
    }

    private fun tapFocus(x: Float, y: Float) {
        val cam = camera ?: return
        val pt = previewView.meteringPointFactory.createPoint(x, y)
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt).build())
        focusRing.x = x - dp(32); focusRing.y = y - dp(32)
        focusRing.visibility = View.VISIBLE
        focusRing.alpha = 1f; focusRing.scaleX = 1.4f; focusRing.scaleY = 1.4f
        focusRing.animate().scaleX(1f).scaleY(1f).setDuration(200).withEndAction {
            focusRing.animate().alpha(0f).setStartDelay(900).setDuration(300).withEndAction { focusRing.visibility = View.GONE }.start()
        }.start()
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        val img = proxy.image
        if (img == null) { proxy.close(); return }
        val rot = proxy.imageInfo.rotationDegrees
        val upW = if (rot == 90 || rot == 270) proxy.height else proxy.width
        faceDetector.process(InputImage.fromMediaImage(img, rot))
            .addOnSuccessListener { faces ->
                val msg: String? = when {
                    faces.isEmpty() -> "Looking for a person…"
                    else -> {
                        val ratio = faces.maxOf { it.boundingBox.width() } / upW.toFloat()
                        when {
                            ratio < 0.08f -> "Move closer"
                            ratio > 0.55f -> "Move back a little"
                            else -> "Portrait ready  •  ${faces.size} ${if (faces.size > 1) "people" else "person"}"
                        }
                    }
                }
                main.post { if (mode == Mode.PORTRAIT) { hintText.text = msg; hintText.visibility = View.VISIBLE } }
            }
            .addOnCompleteListener { proxy.close() }
    }

    // ---------------------------------------------------------------- pro mode

    private fun fmtShutter(ns: Long): String =
        if (ns >= 500_000_000L) String.format(Locale.US, "%.1fs", ns / 1e9) else "1/${(1e9 / ns).roundToInt()}"

    private fun updateProLabels() {
        val cam = camera
        for (k in proKeys) {
            val p = proVal[k] ?: 0
            val v = when (k) {
                "EV" -> { val s = (p - 50) / 10f; if (p == 50) "0" else String.format(Locale.US, "%+.1f", s) }
                "S" -> if (p == 0) "AUTO" else fmtShutter(shutterFor(p))
                "ISO" -> if (p == 0) "AUTO" else isoFor(p).toString()
                "F" -> if (p == 0) "AUTO" else "MF $p"
                else -> if (p == 0) "AUTO" else listOf("Incand.", "Fluor.", "Day", "Cloudy", "Shade")[((p - 1) / 20).coerceIn(0, 4)]
            }
            proLabels[k]?.apply {
                text = "$k\n$v"
                setTextColor(if (k == proSel) YELLOW else Color.WHITE)
            }
        }
        @Suppress("UNUSED_VARIABLE") val unused = cam
    }

    private fun syncProSeek() { proSeek.progress = proVal[proSel] ?: 0 }

    private fun isoRange(): Pair<Int, Int> {
        val cam = camera ?: return 100 to 3200
        val r = Camera2CameraInfo.from(cam.cameraInfo).getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        return if (r == null) 100 to 3200 else r.lower to minOf(r.upper, 3200)
    }

    private fun isoFor(p: Int): Int {
        val (lo, hi) = isoRange()
        return (lo * (hi.toDouble() / lo).pow(p / 100.0)).roundToInt()
    }

    private fun shutterFor(p: Int): Long {
        val cam = camera
        val r = cam?.let { Camera2CameraInfo.from(it.cameraInfo).getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) }
        val lo = maxOf(r?.lower ?: 100_000L, 125_000L)
        val hi = minOf(r?.upper ?: 1_000_000_000L, 1_000_000_000L)
        return (lo * (hi.toDouble() / lo).pow(p / 100.0)).toLong()
    }

    private fun applyPro() {
        val cam = camera ?: return
        val c2 = Camera2CameraControl.from(cam.cameraControl)
        val b = CaptureRequestOptions.Builder()
        val iso = proVal["ISO"] ?: 0
        val sh = proVal["S"] ?: 0
        if (iso > 0 || sh > 0) {
            val (lo, hi) = isoRange()
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, if (iso > 0) isoFor(iso) else 400.coerceIn(lo, hi))
            b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, if (sh > 0) shutterFor(sh) else 16_666_666L)
        }
        val minFocus = Camera2CameraInfo.from(cam.cameraInfo).getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val f = proVal["F"] ?: 0
        if (f > 0 && minFocus > 0f) {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, minFocus * f / 100f)
        }
        val wb = proVal["WB"] ?: 0
        if (wb > 0) {
            val m = listOf(
                CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT, CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT,
                CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT, CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
                CaptureRequest.CONTROL_AWB_MODE_SHADE
            )[((wb - 1) / 20).coerceIn(0, 4)]
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, m)
        }
        c2.setCaptureRequestOptions(b.build())
        val range = cam.cameraInfo.exposureState.exposureCompensationRange
        val ev = proVal["EV"] ?: 50
        val idx = if (ev >= 50) range.upper * (ev - 50) / 50 else range.lower * (50 - ev) / 50
        cam.cameraControl.setExposureCompensationIndex(idx)
    }

    // ---------------------------------------------------------------- shutter

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) && prefs.getBoolean("vol", true)) {
            if (event?.repeatCount == 0) onShutter(); return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun onShutter() {
        menuPanel.visibility = View.GONE
        if (mode == Mode.VIDEO) { toggleRecording(); return }
        if (busy) return
        if (timerSec > 0) countdown(timerSec) else capture()
    }

    private fun countdown(n: Int) {
        busy = true
        countdownText.visibility = View.VISIBLE
        var left = n
        val r = object : Runnable {
            override fun run() {
                if (left == 0) { countdownText.visibility = View.GONE; busy = false; capture(); return }
                countdownText.text = left.toString(); left--; main.postDelayed(this, 1000)
            }
        }
        r.run()
    }

    private fun decode(image: ImageProxy, maxPixels: Int): Bitmap {
        try {
            val buf = image.planes[0].buffer
            val bytes = ByteArray(buf.remaining()); buf.get(bytes)
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            var s = 1
            while (o.outWidth.toLong() * o.outHeight / (s * s) > maxPixels) s *= 2
            val o2 = BitmapFactory.Options().apply { inSampleSize = s; inMutable = true }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o2)
            val m = Matrix().apply {
                postRotate(image.imageInfo.rotationDegrees.toFloat())
                if (front && prefs.getBoolean("mirror", true)) postScale(-1f, 1f)
            }
            return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        } finally { image.close() }
    }

    private fun cropAspect(b: Bitmap, aspect: Float): Bitmap {
        val cur = b.width.toFloat() / b.height
        if (abs(cur - aspect) < 0.01f) return b
        return if (cur > aspect) {
            val nw = (b.height * aspect).toInt(); Bitmap.createBitmap(b, (b.width - nw) / 2, 0, nw, b.height)
        } else {
            val nh = (b.width / aspect).toInt(); Bitmap.createBitmap(b, 0, (b.height - nh) / 2, b.width, nh)
        }
    }

    private fun capture() {
        val ic = imageCapture ?: return
        if (busy) return
        busy = true
        shutterFlash()
        val m = mode
        if (m == Mode.NIGHT) { captureNight(ic); return }
        ic.takePicture(camExec, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bmp = decode(image, 13_000_000)
                workExec.execute { finish(bmp, m) }
            }
            override fun onError(e: ImageCaptureException) { fail(e.message) }
        })
    }

    private fun captureNight(ic: ImageCapture) {
        workExec.execute {
            try {
                val frames = 4
                var acc: IntArray? = null
                var w = 0; var h = 0
                for (k in 1..frames) {
                    main.post { hintText.text = "Hold steady…  $k/$frames"; hintText.visibility = View.VISIBLE }
                    var bmp: Bitmap? = null
                    val latch = CountDownLatch(1)
                    ic.takePicture(camExec, object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) { bmp = decode(image, 9_000_000); latch.countDown() }
                        override fun onError(e: ImageCaptureException) { latch.countDown() }
                    })
                    latch.await()
                    val b = bmp ?: throw RuntimeException("capture failed")
                    if (acc == null) { w = b.width; h = b.height; acc = IntArray(w * h); b.getPixels(acc, 0, w, 0, 0, w, h) }
                    else {
                        val cur = IntArray(w * h); b.getPixels(cur, 0, w, 0, 0, w, h)
                        for (i in cur.indices) {
                            val a = acc[i]; val c = cur[i]
                            val r = ((((a shr 16) and 255) * (k - 1)) + ((c shr 16) and 255)) / k
                            val g = ((((a shr 8) and 255) * (k - 1)) + ((c shr 8) and 255)) / k
                            val bl = (((a and 255) * (k - 1)) + (c and 255)) / k
                            acc[i] = (255 shl 24) or (r shl 16) or (g shl 8) or bl
                        }
                    }
                    b.recycle()
                }
                main.post { hintText.visibility = View.GONE }
                val merged = Bitmap.createBitmap(acc!!, w, h, Bitmap.Config.ARGB_8888)
                finish(Enhancer.nightCurve(merged), Mode.NIGHT)
            } catch (e: Exception) { fail(e.message) }
        }
    }

    private fun finish(input: Bitmap, m: Mode) {
        try {
            var b = cropAspect(input, currentAspect())
            when (m) {
                Mode.PORTRAIT -> {
                    val strength = blurProgress / 100f
                    val r = Portrait.apply(b, strength)
                    if (r == null) main.post { Toast.makeText(this, "No person found — saved as normal photo", Toast.LENGTH_SHORT).show() }
                    b = Enhancer.enhance(r ?: b, hdrOn, detail = 0.45f, clarity = 0.2f)
                }
                Mode.DOC -> b = Enhancer.document(b)
                Mode.NIGHT -> b = Enhancer.enhance(b, false, detail = 0.4f, clarity = 0.15f)
                else -> if (aiOn || hdrOn) b = Enhancer.enhance(b, hdrOn, if (aiOn) 0.55f else 0.2f, if (aiOn) 0.28f else 0.1f, if (aiOn) 1.1f else 1.0f)
            }
            if (prefs.getBoolean("wm", false)) b = Enhancer.watermark(b, prefs.getString("wmText", "Shot on POCO") ?: "")
            val uri = saveJpeg(b)
            val th = Bitmap.createScaledBitmap(b, 160, (160f * b.height / b.width).toInt().coerceAtLeast(1), true)
            main.post { lastUri = uri; thumb.setImageBitmap(th); busy = false }
        } catch (e: Throwable) { fail(e.message) }
    }

    private fun fail(msg: String?) = main.post {
        busy = false; hintText.visibility = View.GONE
        Toast.makeText(this, "Capture failed: $msg", Toast.LENGTH_LONG).show()
    }

    private fun shutterFlash() = main.post {
        val v = View(this).apply { setBackgroundColor(Color.BLACK) }
        previewHolder.addView(v, FrameLayout.LayoutParams(-1, -1))
        v.alpha = 0.8f
        v.animate().alpha(0f).setDuration(180).withEndAction { previewHolder.removeView(v) }.start()
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun saveJpeg(b: Bitmap): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "POCO_${stamp()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/PocoCam")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return null
        contentResolver.openOutputStream(uri)?.use { b.compress(Bitmap.CompressFormat.JPEG, if (prefs.getBoolean("hq", true)) 96 else 85, it) }
        v.clear(); v.put(MediaStore.Images.Media.IS_PENDING, 0)
        contentResolver.update(uri, v, null, null)
        return uri
    }

    private fun loadLastThumb() {
        try {
            contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID),
                "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?", arrayOf("DCIM/PocoCam%"),
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { c ->
                if (c.moveToFirst()) {
                    val u = android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
                    lastUri = u
                    thumb.setImageBitmap(contentResolver.loadThumbnail(u, Size(200, 200), null))
                }
            }
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- video

    @SuppressLint("MissingPermission")
    private fun toggleRecording() {
        val vc = videoCapture ?: return
        val cur = recording
        if (cur != null) { cur.stop(); return }
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "POCO_${stamp()}.mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/PocoCam")
        }
        val out = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build()
        var pending = vc.output.prepareRecording(this, out)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) pending = pending.withAudioEnabled()
        recording = pending.start(ContextCompat.getMainExecutor(this)) { ev ->
            if (ev is VideoRecordEvent.Start) {
                recSeconds = 0; recTimer.visibility = View.VISIBLE
                shutterInner.background = roundBg(0xFFE53935.toInt(), dp(8))
                shutterInner.layoutParams = (shutterInner.layoutParams as FrameLayout.LayoutParams).apply { width = dp(30); height = dp(30) }
                main.post(object : Runnable {
                    override fun run() {
                        if (recording == null) return
                        recTimer.text = String.format(Locale.US, "%02d:%02d", recSeconds / 60, recSeconds % 60)
                        recSeconds++; main.postDelayed(this, 1000)
                    }
                })
            }
            if (ev is VideoRecordEvent.Finalize) {
                recording = null; recTimer.visibility = View.GONE
                shutterInner.layoutParams = (shutterInner.layoutParams as FrameLayout.LayoutParams).apply { width = dp(58); height = dp(58) }
                highlightMode()
                if (!ev.hasError()) { lastUri = ev.outputResults.outputUri; Toast.makeText(this, "Video saved", Toast.LENGTH_SHORT).show() }
                else Toast.makeText(this, "Recording error", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
