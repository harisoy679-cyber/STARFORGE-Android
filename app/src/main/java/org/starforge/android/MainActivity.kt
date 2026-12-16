
package org.starforge.android

import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.content.ContentResolver
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.FrameLayout
import android.graphics.BitmapFactory
import java.net.URL
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private enum class FrameType(val title: String) {
        LIGHT("LIGHT"),
        DARK("DARK"),
        FLAT("FLAT"),
        BIAS("BIAS")
    }

    private val frames =
        FrameType.values().associateWith { mutableListOf<Uri>() }

    private val frameLists = mutableMapOf<FrameType, LinearLayout>()
    private val frameListScrolls = mutableMapOf<FrameType, ScrollView>()
    private val frameCounts = mutableMapOf<FrameType, TextView>()
    // Dashboard counters are separate from detailed Library page counters.
    private val dashboardFrameCounts = mutableMapOf<FrameType, TextView>()

    private lateinit var totalCount: TextView
    private lateinit var engineStatus: TextView
    private lateinit var inspectionStatus: TextView
    private lateinit var inspectionResults: LinearLayout
    private lateinit var processButton: Button
    private lateinit var process16Button: Button
    private lateinit var stackingMethodSpinner: Spinner
    private lateinit var outputFolderStatus: TextView
    private val outputPrefs by lazy { getSharedPreferences("starforge_output", MODE_PRIVATE) }
    private val outputFolderUri: Uri? get() = outputPrefs.getString("tree_uri", null)?.let { Uri.parse(it) }
    private val requestOutputFolder = 7402
    private val requestGraXpertModel = 7403
    private val requestGraXpertImage = 7404
    private val requestStarNetModel = 7405
    private val requestEditorLayer = 7406
    private val editorLayers = mutableListOf<String>()
    private lateinit var editorLayerList: LinearLayout
    private lateinit var starNetModelStatus: TextView
    private lateinit var graXpertImageStatus: TextView
    private lateinit var graXpertModelStatus: TextView
    private val sessionPrefs by lazy { getSharedPreferences("starforge_session", MODE_PRIVATE) }
    private var currentPageIndex = 0
    private var restoredInterruptedStack = false

    private var selectedStackingMethod =
        RgbStackingManager.METHOD_KAPPA_SIGMA_CLIPPING

    private val inspectionExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var activeStackThread: Thread? = null
    @Volatile private var cancelStackRequested = false

    private val bg = Color.rgb(11, 16, 24)
    private val panel = Color.rgb(21, 29, 40)
    private val accent = Color.rgb(82, 184, 207)
    private val white = Color.rgb(231, 237, 243)
    private val muted = Color.rgb(154, 168, 183)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val previousCrash = CrashReporter.pendingReport(this)
        if (previousCrash != null) {
            CrashReporter.showReportScreen(this, previousCrash) {
                // Clear diagnostic state only. Never erase the user's saved LIGHT/DARK/FLAT/BIAS URIs.
                CrashReporter.clearReport(this)
                startWorkspace()
            }
            return
        }
        startWorkspace()
    }

    private fun startWorkspace() {
        CrashReporter.markLaunchStarted(this, "onCreate")
        // Keep system bars and the display cutout outside the app content.
        // Android 15+ enforces edge-to-edge for targetSdk 35, so apply safe insets
        // directly to the root workspace instead of drawing beneath the notch/nav area.
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = 0

        CrashReporter.setStage(this, "restoreSession")
        restoreSession()
        restoredInterruptedStack = sessionPrefs.getBoolean("stacking_active", false)
        // A worker thread cannot survive Android killing the app process. Never
        // pretend the old run is still active; restore the workspace and report it.
        if (restoredInterruptedStack) {
            sessionPrefs.edit().putBoolean("stacking_active", false).apply()
        }
        currentPageIndex = sessionPrefs.getInt("selected_page", 0).coerceIn(0, 5)

        CrashReporter.setStage(this, "buildWorkspace")
        buildWorkspace()

        CrashReporter.setStage(this, "loadNativeEngine")
        updateEngineStatus()

        CrashReporter.setStage(this, "restoreFrameLists")
        FrameType.values().forEach { updateFrameList(it) }
        updateTotalCount()
        if (restoredInterruptedStack && ::inspectionStatus.isInitialized) {
            inspectionStatus.text = "Proses stacking sebelumnya terhenti ketika Android menutup aplikasi. Periksa file sementara sebelum memulai ulang."
            process16Button.isEnabled = true
            process16Button.text = "STACK 16-BIT"
        }

        // Only mark startup complete after the first workspace frame is posted.
        window.decorView.post { CrashReporter.markLaunchFinished(this) }
    }

    private fun restoreSession() {
        FrameType.values().forEach { type ->
            val saved = sessionPrefs.getStringSet("frames_" + type.name, emptySet()).orEmpty()
            val target = frames[type] ?: return@forEach
            target.clear()
            saved.forEach { encoded ->
                try {
                    val uri = Uri.parse(encoded)
                    if (uri != Uri.EMPTY) target.add(uri)
                } catch (_: Exception) { }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("starforge_page", currentPageIndex)
        FrameType.values().forEach { type ->
            outState.putStringArrayList(
                "starforge_frames_" + type.name,
                ArrayList(frames[type].orEmpty().map { it.toString() })
            )
        }
        outState.putBoolean("starforge_stacking_active", activeStackThread != null)
        super.onSaveInstanceState(outState)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        currentPageIndex = savedInstanceState.getInt("starforge_page", currentPageIndex).coerceIn(0, 5)
        FrameType.values().forEach { type ->
            val saved = savedInstanceState.getStringArrayList("starforge_frames_" + type.name)
            if (saved != null) {
                frames[type]?.clear()
                saved.forEach { encoded ->
                    try { frames[type]?.add(Uri.parse(encoded)) } catch (_: Exception) { }
                }
            }
        }
        updateWorkspaceAfterRestore()
    }

    private fun updateWorkspaceAfterRestore() {
        if (!::totalCount.isInitialized) return
        FrameType.values().forEach { updateFrameList(it) }
        updateTotalCount()
    }

    private fun buildWorkspace() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setBackgroundColor(Color.rgb(14, 21, 30))
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val logo = ImageView(this).apply { setImageResource(R.drawable.starforge_logo); scaleType = ImageView.ScaleType.FIT_CENTER }
        brand.addView(logo, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(8) })
        brand.addView(label("STARFORGE", 18f, white, true).apply { letterSpacing = 0.08f })
        header.addView(brand)
        header.visibility = android.view.View.GONE
        root.addView(header)

        val pages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
        }
        val pageViews = mutableListOf<ScrollView>()
        var navBar: LinearLayout? = null
        fun navigateTo(index: Int) {
            val safeIndex = index.coerceIn(0, pageViews.lastIndex)
            showPage(safeIndex, pageViews)
            currentPageIndex = safeIndex
            sessionPrefs.edit().putInt("selected_page", safeIndex).apply()
            navBar?.let { bar ->
                for (i in 0 until bar.childCount) {
                    val item = bar.getChildAt(i) as? TextView ?: continue
                    item.setTextColor(if (i == safeIndex) white else muted)
                    item.background = rounded(if (i == safeIndex) Color.rgb(37, 51, 65) else Color.TRANSPARENT, 9)
                }
            }
        }
        fun pageHeading(title: String, subtitle: String): LinearLayout {
            val heading = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(14))
            }
            val back = TextView(this).apply {
                text = "‹"
                textSize = 31f
                gravity = Gravity.CENTER
                setTextColor(white)
                background = rounded(Color.rgb(34, 48, 62), 11)
                contentDescription = "Kembali ke Home"
                isClickable = true
                isFocusable = true
                setOnClickListener { navigateTo(0) }
            }
            heading.addView(back, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) })
            val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            copy.addView(label(title, 20f, white, true))
            copy.addView(label(subtitle, 11f, muted, false), margin(0, 3, 0, 0))
            heading.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            return heading
        }
        fun page(): LinearLayout {
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(14))
            }
            val scroll = ScrollView(this).apply {
                isFillViewport = true
                clipToPadding = false
                addView(body)
            }
            pageViews.add(scroll)
            pages.addView(scroll, LinearLayout.LayoutParams(-1, -1))
            return body
        }

        // 0 — HOME: reference-matched STARFORGE dashboard.
        val home = page()
        fun referenceCard(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply { setColor(Color.rgb(13,25,37)); cornerRadius = dp(15).toFloat(); setStroke(dp(1), Color.rgb(43,65,84)) }
        }
        val hero = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(4,17,32), Color.rgb(10,38,59), bg)).apply { cornerRadius = dp(14).toFloat() }
            clipToOutline = true
        }
        val milkyWayPhoto = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        hero.addView(milkyWayPhoto, FrameLayout.LayoutParams(-1, -1))
        hero.addView(android.view.View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xAA020914.toInt(), 0x33020A14, 0x99020914.toInt()))
        }, FrameLayout.LayoutParams(-1, -1))
        val heroContent = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(24), dp(8), dp(24))
        }
        heroContent.addView(ImageView(this).apply { setImageResource(R.drawable.starforge_logo); scaleType = ImageView.ScaleType.FIT_CENTER },
            LinearLayout.LayoutParams(dp(82), dp(76)))
        val heroText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heroText.addView(label("STARFORGE", 25f, white, true))
        heroText.addView(label("Astrophotography Stacking", 12f, Color.rgb(205,218,235), false), margin(0,3,0,0))
        heroContent.addView(heroText, LinearLayout.LayoutParams(0,-2,1f))
        heroContent.addView(label("⚙",22f,white,true).apply { setOnClickListener { navigateTo(4) } })
        hero.addView(heroContent, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        // The background ImageView uses MATCH_PARENT. Give its wrapping FrameLayout
        // a fixed banner height so it cannot expand to the full ScrollView viewport.
        home.addView(hero, margin(0,0,0,12).apply { height = dp(132) })
        val libraryCard = referenceCard()
        val libraryHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        libraryHead.addView(label("▱",25f,Color.rgb(40,190,238),true))
        libraryHead.addView(label("Frame Library",17f,white,true), LinearLayout.LayoutParams(0,-2,1f).apply { marginStart = dp(9) })
        totalCount = label("${frames.values.sumOf { it.size }} frames  ⌄",12f,white,true).apply { setOnClickListener { navigateTo(1) } }
        libraryHead.addView(totalCount)
        libraryCard.addView(libraryHead)
        libraryCard.addView(android.view.View(this).apply { setBackgroundColor(Color.rgb(48,66,83)) }, LinearLayout.LayoutParams(-1,dp(1)).apply { topMargin=dp(9); bottomMargin=dp(9) })
        val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val statColors = listOf(Color.rgb(36,183,240),Color.rgb(155,91,238),Color.rgb(38,211,171),Color.rgb(241,181,79))
        FrameType.values().forEachIndexed { i,type ->
            val col = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER }
            col.addView(label("● ${type.title}",10f,statColors[i],true))
            val count = label(frames[type].orEmpty().size.toString(),21f,white,true); col.addView(count,margin(0,6,0,0)); dashboardFrameCounts[type]=count
            stats.addView(col,LinearLayout.LayoutParams(0,-2,1f))
            if(i<3) stats.addView(android.view.View(this).apply { setBackgroundColor(Color.rgb(54,72,91)) },LinearLayout.LayoutParams(dp(1),dp(55)))
        }
        libraryCard.addView(stats); home.addView(libraryCard,margin(0,0,0,12))
        val stack = actionButton("▱   STACK IMAGES                         ▶",Color.rgb(18,132,226)).apply { textSize=18f; setTextColor(Color.WHITE); minHeight=dp(58); background=GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,intArrayOf(Color.rgb(12,157,235),Color.rgb(27,91,219))).apply { cornerRadius=dp(15).toFloat() }; setOnClickListener { start16BitStacking() } }
        home.addView(stack,margin(0,0,0,12))
        val settings = referenceCard()
        val sh = LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
        sh.addView(label("☷",23f,accent,true)); sh.addView(label("Stacking Settings",15f,white,true),LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(9) }); sh.addView(label("›",24f,white,false).apply { setOnClickListener { navigateTo(2) } }); settings.addView(sh)
        settings.addView(android.view.View(this).apply { setBackgroundColor(Color.rgb(48,66,83)) },LinearLayout.LayoutParams(-1,dp(1)).apply { topMargin=dp(8); bottomMargin=dp(8) })
        val settingRow=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        listOf("◎\nAlignment\nAuto","Σ\nMethod\nSigma Clipping","▧\nOutput\nTIFF").forEachIndexed { i,v -> settingRow.addView(label(v,11f,white,false).apply { gravity=Gravity.CENTER; textAlignment=TextView.TEXT_ALIGNMENT_CENTER; setOnClickListener { navigateTo(2) } },LinearLayout.LayoutParams(0,dp(76),1f)); if(i<2) settingRow.addView(android.view.View(this).apply { setBackgroundColor(Color.rgb(54,72,91)) },LinearLayout.LayoutParams(dp(1),dp(70))) }
        settings.addView(settingRow); home.addView(settings,margin(0,0,0,12))
        val status=referenceCard()
        val statusHead=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
        statusHead.addView(label("◉",22f,accent,true)); statusHead.addView(label("Processing Status",15f,white,true),LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(9) }); statusHead.addView(label("● Ready",13f,Color.rgb(38,214,169),true)); status.addView(statusHead)
        status.addView(android.view.View(this).apply { setBackgroundColor(Color.rgb(48,66,83)) },LinearLayout.LayoutParams(-1,dp(1)).apply { topMargin=dp(8); bottomMargin=dp(10) })
        val sr=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
        sr.addView(label("0%",23f,white,true).apply { gravity=Gravity.CENTER; background=GradientDrawable().apply { shape=GradientDrawable.OVAL; setColor(bg); setStroke(dp(9),Color.rgb(48,66,87)) } },LinearLayout.LayoutParams(dp(108),dp(108)).apply { marginEnd=dp(14) })
        sr.addView(android.view.View(this).apply { setBackgroundColor(Color.rgb(41,169,215)) },LinearLayout.LayoutParams(dp(1),dp(100)))
        val si=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(12),0,0,0) }
        si.addView(label("▧  ${frames[FrameType.LIGHT].orEmpty().size} LIGHT frames",11f,white,false)); si.addView(label("◷  Elapsed : 00:00:00",11f,white,false),margin(0,7,0,0)); si.addView(label("▦  Memory : -- MB",11f,white,false),margin(0,7,0,0)); engineStatus = label("ϟ  Engine : Checking...",11f,white,false); si.addView(engineStatus,margin(0,7,0,0)); sr.addView(si,LinearLayout.LayoutParams(0,-2,1f)); status.addView(sr,margin(0,9,0,0)); home.addView(status,margin(0,0,0,12))
        val logs=referenceCard(); val lh=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
        lh.addView(label("▤",22f,accent,true)); lh.addView(label("Processing Log",14f,white,true),LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(9) }); lh.addView(label("Open Processing  ›",11f,muted,false).apply { setOnClickListener { navigateTo(2) } }); logs.addView(lh)
        logs.addView(android.view.View(this).apply { setBackgroundColor(Color.rgb(48,66,83)) },LinearLayout.LayoutParams(-1,dp(1)).apply { topMargin=dp(8); bottomMargin=dp(8) })
        logs.addView(label("STARFORGE v1.0.0\nReady to stack images...\nLoaded ${frames.values.sumOf { it.size }} frames.",10f,Color.rgb(99,203,221),false).apply { typeface=Typeface.MONOSPACE }); home.addView(logs,margin(0,0,0,8))
        // 1 — FRAME LIBRARY
        val framePage = page()
        framePage.addView(pageHeading("Frame Library", "Organize source and calibration frames"))
        val libraryIntro = card()
        libraryIntro.addView(label("SOURCE FRAME SET", 10f, accent, true))
        libraryIntro.addView(label("LIGHT frames are the main exposures. DARK, FLAT and BIAS frames are optional calibration data.", 11f, muted, false), margin(0, 6, 0, 0))
        libraryIntro.addView(label("DNG  ·  JPEG  ·  MULTI-FILE IMPORT", 9f, accent, true), margin(0, 10, 0, 0))
        framePage.addView(libraryIntro, margin(0, 0, 0, 13))
        framePage.addView(sectionTitle("FRAME GROUPS"))
        FrameType.values().forEach { type ->
            framePage.addView(createFrameCard(type), margin(0, 0, 0, 10))
        }

        // 2 — PROCESSING STUDIO
        val processPage = page()
        processPage.addView(pageHeading("Processing Studio", "Configure the stacking pipeline"))
        val pipeline = card()
        pipeline.addView(label("PROCESSING PIPELINE", 10f, accent, true))
        val pipelineRows = listOf(
            "01  Frame preparation" to "Decode RAW / JPEG source frames",
            "02  Star registration" to "Detect stars and align exposures",
            "03  Calibration" to "Apply available DARK / FLAT / BIAS",
            "04  Integration" to "Combine registered pixels in 16-bit"
        )
        pipelineRows.forEachIndexed { index, pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(7))
            }
            row.addView(label(pair.first, 12f, white, true))
            row.addView(label(pair.second, 10f, muted, false), margin(0, 2, 0, 0))
            pipeline.addView(row)
            if (index != pipelineRows.lastIndex) {
                val line = android.view.View(this).apply { setBackgroundColor(Color.rgb(43, 57, 70)) }
                pipeline.addView(line, LinearLayout.LayoutParams(-1, dp(1)))
            }
        }
        processPage.addView(pipeline, margin(0, 0, 0, 12))
        val profile = card()
        profile.addView(label("STACK METHOD", 10f, accent, true))
        val methods = listOf("Average", "Median", "Sigma Clipping", "Kappa-Sigma Clipping", "Median Kappa-Sigma")
        stackingMethodSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, methods).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(3)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    selectedStackingMethod = when (position) {
                        1 -> RgbStackingManager.METHOD_MEDIAN
                        2 -> RgbStackingManager.METHOD_SIGMA_CLIPPING
                        3 -> RgbStackingManager.METHOD_KAPPA_SIGMA_CLIPPING
                        4 -> RgbStackingManager.METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING
                        else -> RgbStackingManager.METHOD_AVERAGE
                    }
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {
                    selectedStackingMethod = RgbStackingManager.METHOD_KAPPA_SIGMA_CLIPPING
                }
            }
        }
        profile.addView(stackingMethodSpinner, margin(0, 7, 0, 0))

        // DSS-style result framing modes with a small geometric preview per mode.
        profile.addView(label("STACKING MODE", 10f, accent, true), margin(0, 16, 0, 5))
        profile.addView(label("Pilih area keluaran setelah seluruh frame disejajarkan.", 10f, muted, false), margin(0, 0, 0, 8))
        val modeRows = listOf(
            Triple("Standard Mode", "Mengikuti bidang frame referensi. Area di luar frame referensi tidak dimasukkan.", StackModeDiagramView.Mode.STANDARD),
            Triple("Mosaic Mode", "Menggabungkan cakupan seluruh frame untuk mempertahankan bidang pandang terluas.", StackModeDiagramView.Mode.MOSAIC),
            Triple("Intersection Mode", "Memakai area irisan yang valid pada semua frame. Ini yang saat ini digunakan engine STARFORGE.", StackModeDiagramView.Mode.INTERSECTION),
            Triple("Custom Rectangle", "Memungkinkan pengguna menentukan sendiri batas area hasil.", StackModeDiagramView.Mode.CUSTOM)
        )
        modeRows.forEach { item ->
            val active = item.third == StackModeDiagramView.Mode.INTERSECTION
            val modeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = rounded(if (active) Color.rgb(37, 48, 60) else Color.rgb(25, 35, 46), 10)
            }
            modeRow.addView(StackModeDiagramView(this, item.third), LinearLayout.LayoutParams(dp(112), dp(76)))
            val modeText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            modeText.addView(label(item.first, 12f, white, true))
            modeText.addView(label(item.second, 9f, muted, false), margin(0, 3, 0, 0))
            modeText.addView(label(if (active) "AKTIF · DIDUKUNG ENGINE" else "REFERENSI DSS · BELUM DIDUKUNG ENGINE", 8f, if (active) accent else Color.rgb(190, 150, 120), true), margin(0, 4, 0, 0))
            modeRow.addView(modeText, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(9) })
            profile.addView(modeRow, margin(0, 0, 0, 7))
        }
        profile.addView(label("Catatan: saat ini proses 16-bit memakai Intersection Mode otomatis. Mode lain ditampilkan sebagai panduan dan belum mengubah hasil stacking.", 9f, muted, false), margin(0, 2, 0, 0))
        profile.addView(label("CALIBRATION FRAMES", 10f, accent, true), margin(0, 14, 0, 5))
        profile.addView(label("DARK  ·  FLAT  ·  BIAS\nOptional; add matching frames in Frame Library.", 11f, muted, false))
        processPage.addView(profile, margin(0, 0, 0, 12))

        val engineCard = card()
        engineCard.addView(label("NATIVE 16-BIT ENGINE", 10f, accent, true))
        engineCard.addView(label("Star registration, calibration and pixel integration", 12f, white, true), margin(0, 5, 0, 0))
        inspectionStatus = label("Ready. Add at least two LIGHT frames.", 11f, muted, false)
        engineCard.addView(inspectionStatus, margin(0, 7, 0, 0))
        process16Button = actionButton("START 16-BIT STACKING", accent)
        process16Button.setTextColor(Color.rgb(11, 16, 24))
        process16Button.setOnClickListener { start16BitStacking() }
        engineCard.addView(process16Button, margin(0, 13, 0, 0))
        processButton = actionButton("LEGACY DNG STACK", Color.rgb(34, 46, 59))
        processButton.setOnClickListener { startStacking() }
        engineCard.addView(processButton, margin(0, 7, 0, 0))
        processPage.addView(engineCard)

        // 3 — LIVE STACKING (separate destination, not embedded in processing).
        val livePage = page()
        livePage.addView(pageHeading("Live Stacking", "Monitor progressive integration"))
        val liveOverview = card()
        liveOverview.addView(label("LIVE INTEGRATION", 10f, accent, true))
        liveOverview.addView(label("Progressive frame registration", 15f, white, true), margin(0, 6, 0, 0))
        liveOverview.addView(label("A preview is refreshed as accepted frames are aligned and combined. This session uses the LIGHT group from Frame Library.", 11f, muted, false), margin(0, 5, 0, 0))
        val liveStats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("LIGHT" to "SOURCE", "ALIGN" to "REGISTER", "16-BIT" to "OUTPUT").forEach { pair ->
            val statBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), dp(8), dp(8), dp(8))
                background = rounded(Color.rgb(25, 36, 48), 10)
                addView(label(pair.first, 12f, white, true))
                addView(label(pair.second, 8f, muted, true), margin(0, 2, 0, 0))
            }
            liveStats.addView(statBox, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        }
        liveOverview.addView(liveStats, margin(0, 12, 0, 0))
        livePage.addView(liveOverview, margin(0, 0, 0, 12))
        val liveCard = card()
        liveCard.addView(label("SESSION STATUS", 10f, accent, true))
        val liveStatus = label("Ready · waiting for LIGHT frames", 13f, white, true)
        liveCard.addView(liveStatus, margin(0, 7, 0, 0))
        liveCard.addView(label("The preview updates as frames are registered and integrated. At least two LIGHT frames are required.", 11f, muted, false), margin(0, 7, 0, 0))
        val liveButton = actionButton("START LIVE STACKING", accent)
        liveButton.setTextColor(Color.rgb(11, 16, 24))
        liveButton.setOnClickListener { startLiveStacking(liveButton, liveStatus) }
        liveCard.addView(liveButton, margin(0, 14, 0, 0))
        livePage.addView(liveCard)

        // 4 — SETTINGS & DIAGNOSTICS
        val settingsPage = page()
        settingsPage.addView(pageHeading("Settings", "Output destination and diagnostics"))
        val preferencesCard = card()
        preferencesCard.addView(label("WORKSPACE PREFERENCES", 10f, accent, true))
        preferencesCard.addView(label("STARFORGE keeps temporary processing data separate from exported results. Choose a permanent destination below.", 11f, muted, false), margin(0, 6, 0, 0))
        settingsPage.addView(preferencesCard, margin(0, 0, 0, 12))
        val outputCard = card()
        outputCard.addView(label("OUTPUT FOLDER", 10f, accent, true))
        outputFolderStatus = label("Default: Pictures/STARFORGE", 12f, white, true)
        outputCard.addView(outputFolderStatus, margin(0, 7, 0, 0))
        outputCard.addView(actionButton("CHOOSE OUTPUT FOLDER", Color.rgb(34, 46, 59)).apply {
            setOnClickListener { chooseOutputFolder() }
        }, margin(0, 10, 0, 0))
        outputCard.addView(actionButton("USE DEFAULT PICTURES FOLDER", Color.rgb(34, 46, 59)).apply {
            setOnClickListener {
                outputPrefs.edit().remove("tree_uri").apply()
                updateOutputFolderStatus()
                Toast.makeText(this@MainActivity, "Output kembali ke Pictures/STARFORGE", Toast.LENGTH_LONG).show()
            }
        }, margin(0, 7, 0, 0))
        settingsPage.addView(outputCard, margin(0, 0, 0, 12))

        val inspector = card()
        inspector.addView(label("FILE DIAGNOSTICS", 10f, accent, true))
        inspectionResults = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inspector.addView(actionButton("VALIDATE IMPORTED FILES", Color.rgb(34, 46, 59)).apply {
            setOnClickListener { inspectAllFrames() }
        }, margin(0, 8, 0, 0))
        inspector.addView(actionButton("DECODE FIRST DNG", Color.rgb(34, 46, 59)).apply {
            setOnClickListener { decodeFirstDng() }
        }, margin(0, 7, 0, 0))
        inspector.addView(actionButton("DEVELOP FIRST DNG TO RGB", Color.rgb(34, 46, 59)).apply {
            setOnClickListener { demosaicFirstDng() }
        }, margin(0, 7, 0, 0))
        inspector.addView(inspectionResults, margin(0, 10, 0, 0))
        settingsPage.addView(inspector)


        // Dedicated GraXpert background-extraction workspace.
        val backgroundPage = page()
        backgroundPage.addView(pageHeading("Photo Editor", "GraXpert AI · Background Extraction"))
        val bgIntro = card()
        bgIntro.addView(label("GRAXPERT AI MODEL", 10f, accent, true))
        bgIntro.addView(label("Import the official GraXpert background-extraction ONNX model. It is stored privately on this device and is not bundled into the APK.", 11f, muted, false), margin(0, 6, 0, 0))
        bgIntro.addView(label("ON-DEVICE · PRIVATE MODEL · NO CLOUD UPLOAD", 9f, accent, true), margin(0, 10, 0, 0))
        backgroundPage.addView(bgIntro, margin(0, 0, 0, 12))
        val imageCard = card()
        imageCard.addView(label("IMAGE TO EDIT", 10f, accent, true))
        graXpertImageStatus = label("No image selected", 12f, white, false)
        imageCard.addView(graXpertImageStatus, margin(0, 7, 0, 0))
        imageCard.addView(actionButton("SELECT IMAGE", Color.rgb(34, 46, 59)).apply {
            setOnClickListener {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(pick, requestGraXpertImage)
            }
        }, margin(0, 10, 0, 0))
        backgroundPage.addView(imageCard, margin(0, 0, 0, 12))
        val modelCard = card()
        modelCard.addView(label("MODEL STATUS", 10f, accent, true))
        graXpertModelStatus = label(GraXpertModelManager.status(this), 12f, white, false)
        modelCard.addView(graXpertModelStatus, margin(0, 7, 0, 0))
        modelCard.addView(actionButton("IMPORT GRAXPERT ONNX MODEL", Color.rgb(34, 46, 59)).apply {
            setOnClickListener {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/onnx", "application/octet-stream"))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(pick, requestGraXpertModel)
            }
        }, margin(0, 12, 0, 0))
        modelCard.addView(actionButton("VALIDATE MODEL", Color.rgb(34, 46, 59)).apply {
            setOnClickListener {
                graXpertModelStatus.text = "Validating ONNX graph…"
                inspectionExecutor.execute {
                    val result = GraXpertModelManager.validate(this@MainActivity)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            graXpertModelStatus.text = result
                            Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }, margin(0, 7, 0, 0))
        backgroundPage.addView(modelCard, margin(0, 0, 0, 12))
        val starNetCard = card()
        starNetCard.addView(label("STARNET++ · STAR REMOVAL", 10f, accent, true))
        starNetCard.addView(label("Import a StarNet-compatible ONNX model to prepare starless processing. The model remains private on this device; STARFORGE does not redistribute StarNet weights.", 11f, muted, false), margin(0, 6, 0, 0))
        starNetModelStatus = label(StarNetModelManager.status(this), 12f, white, false)
        starNetCard.addView(starNetModelStatus, margin(0, 7, 0, 0))
        starNetCard.addView(actionButton("IMPORT STARNET ONNX MODEL", Color.rgb(34, 46, 59)).apply {
            setOnClickListener {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/onnx", "application/octet-stream"))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(pick, requestStarNetModel)
            }
        }, margin(0, 10, 0, 0))
        starNetCard.addView(actionButton("VALIDATE STARNET MODEL", Color.rgb(34, 46, 59)).apply {
            setOnClickListener {
                starNetModelStatus.text = "Validating ONNX graph…"
                inspectionExecutor.execute {
                    val result = StarNetModelManager.validate(this@MainActivity)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            starNetModelStatus.text = result
                            Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }, margin(0, 7, 0, 0))
        starNetCard.addView(label("Starless inference and star-layer reconstruction are not enabled until the exact model's input/output pipeline is verified.", 10f, Color.rgb(210, 174, 125), false), margin(0, 8, 0, 0))
        backgroundPage.addView(starNetCard, margin(0, 0, 0, 12))

        // Lightroom-inspired basic controls and Photoshop-style layer workspace.
        val editorTabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val basicPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val layersPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = android.view.View.GONE }
        val basicTab = actionButton("BASIC EDITING", Color.rgb(35, 58, 74))
        val layersTab = actionButton("LAYERS", Color.rgb(24, 35, 47))
        basicTab.setOnClickListener {
            basicPanel.visibility = android.view.View.VISIBLE
            layersPanel.visibility = android.view.View.GONE
            basicTab.setBackgroundColor(Color.rgb(35, 58, 74))
            layersTab.setBackgroundColor(Color.rgb(24, 35, 47))
        }
        layersTab.setOnClickListener {
            basicPanel.visibility = android.view.View.GONE
            layersPanel.visibility = android.view.View.VISIBLE
            basicTab.setBackgroundColor(Color.rgb(24, 35, 47))
            layersTab.setBackgroundColor(Color.rgb(35, 58, 74))
        }
        editorTabs.addView(basicTab, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(5) })
        editorTabs.addView(layersTab, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(5) })
        backgroundPage.addView(editorTabs, margin(0, 0, 0, 10))

        val toneCard = card()
        toneCard.addView(label("LIGHT & TONE", 10f, accent, true))
        fun addEditSlider(parent: LinearLayout, title: String, initial: Int = 50) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val value = label(initial.toString(), 10f, muted, false)
            row.addView(label(title, 11f, white, false), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(value)
            parent.addView(row, margin(0, 9, 0, 0))
            val seek = SeekBar(this).apply {
                max = 100
                progress = initial
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) { value.text = (progress - 50).toString() }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            parent.addView(seek, margin(0, 0, 0, 2))
        }
        listOf("Exposure", "Contrast", "Highlights", "Shadows", "Whites", "Blacks").forEach { addEditSlider(toneCard, it) }
        basicPanel.addView(toneCard, margin(0, 0, 0, 10))
        val colorCard = card()
        colorCard.addView(label("COLOR", 10f, accent, true))
        listOf("Temperature", "Tint", "Saturation", "Vibrance").forEach { addEditSlider(colorCard, it) }
        basicPanel.addView(colorCard, margin(0, 0, 0, 10))
        val detailCard = card()
        detailCard.addView(label("DETAIL & EFFECTS", 10f, accent, true))
        listOf("Clarity", "Dehaze", "Sharpening", "Noise Reduction").forEach { addEditSlider(detailCard, it) }
        basicPanel.addView(detailCard, margin(0, 0, 0, 10))
        basicPanel.addView(label("Adjustment controls are present; image-rendering pipeline is not connected yet.", 10f, Color.rgb(210, 174, 125), false))
        backgroundPage.addView(basicPanel)

        val layerCard = card()
        layerCard.addView(label("LAYER STACK", 10f, accent, true))
        layerCard.addView(label("Build a non-destructive layer workflow with visibility, opacity, blend modes and masks.", 11f, muted, false), margin(0, 6, 0, 0))
        editorLayerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        editorLayerList.addView(label("No additional layers", 11f, muted, false), margin(0, 10, 0, 0))
        layerCard.addView(editorLayerList)
        layerCard.addView(actionButton("＋ ADD IMAGE LAYER", Color.rgb(34, 46, 59)).apply {
            setOnClickListener {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(pick, requestEditorLayer)
            }
        }, margin(0, 12, 0, 0))
        val opacityCard = card()
        opacityCard.addView(label("LAYER OPACITY", 10f, accent, true))
        addEditSlider(opacityCard, "Opacity")
        layerCard.addView(opacityCard, margin(0, 10, 0, 0))
        val blendCard = card()
        blendCard.addView(label("BLEND MODE", 10f, accent, true))
        val blendSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, listOf("Normal", "Screen", "Multiply", "Lighten", "Darken", "Overlay", "Soft Light", "Add")).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }
        blendCard.addView(blendSpinner, margin(0, 6, 0, 0))
        blendCard.addView(label("Blend and mask compositing will activate when the layer renderer is integrated.", 10f, Color.rgb(210, 174, 125), false), margin(0, 6, 0, 0))
        layerCard.addView(blendCard, margin(0, 10, 0, 0))
        layersPanel.addView(layerCard)
        backgroundPage.addView(layersPanel)

        val bgEngine = card()
        bgEngine.addView(label("BACKGROUND EXTRACTION ENGINE", 10f, accent, true))
        bgEngine.addView(label("Model import and ONNX graph validation are implemented first. Full-resolution 16-bit inference and subtraction will be enabled only after numerical-parity and memory tests pass.", 11f, muted, false), margin(0, 6, 0, 0))
        val methodCard = card()
        methodCard.addView(label("SELECT METHOD", 10f, accent, true))
        val methodNames = listOf("GraXpert AI (Recommended)", "Polynomial", "RBF")
        val methodSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, methodNames).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }
        methodCard.addView(methodSpinner, margin(0, 7, 0, 0))
        methodCard.addView(label("The selected method is a UI setting; extraction engines are not yet connected.", 10f, muted, false), margin(0, 6, 0, 0))
        methodCard.addView(actionButton("RUN EXTRACTION", Color.rgb(40, 102, 125)).apply {
            isEnabled = false
            alpha = 0.55f
        }, margin(0, 12, 0, 0))
        backgroundPage.addView(methodCard, margin(0, 0, 0, 12))
        backgroundPage.addView(bgEngine)

        // 6 — ABOUT: dedicated destination for the bottom navigation item.
        val aboutPage = page()
        aboutPage.addView(pageHeading("About STARFORGE", "Astrophotography processing workspace"))
        val aboutCard = card()
        aboutCard.addView(label("STARFORGE", 19f, white, true))
        aboutCard.addView(label("Version 1.0.0", 12f, accent, true), margin(0, 5, 0, 0))
        aboutCard.addView(label("Native 16-bit stacking · LibRaw DNG decoding · Rust processing core", 11f, muted, false), margin(0, 9, 0, 0))
        aboutPage.addView(aboutCard, margin(0, 0, 0, 12))
        val aboutEngine = card()
        aboutEngine.addView(label("ENGINE STATUS", 10f, accent, true))
        aboutEngine.addView(label("DNG decoding and RGB16 stacking are available. CFA-domain calibration and RAW-domain integration remain under development; they are not represented as completed features.", 11f, muted, false), margin(0, 7, 0, 0))
        aboutPage.addView(aboutEngine, margin(0, 0, 0, 12))
        val aboutCredits = card()
        aboutCredits.addView(label("COMPONENTS & CREDITS", 10f, accent, true))
        aboutCredits.addView(label("STARFORGE uses LibRaw for camera RAW decoding and a native Rust processing core. Component licenses and image credits are documented in the source repository.", 11f, muted, false), margin(0, 7, 0, 0))
        aboutPage.addView(aboutCredits)

        root.addView(pages, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(Color.rgb(14, 20, 28))
        }
        val navLabels = listOf("⌂\nHome", "▱\nLibrary", "▥\nProcessing", "ⓘ\nAbout")
        val navPageIndices = listOf(0, 1, 2, 6)
        navLabels.forEachIndexed { index, name ->
            val pageIndex = navPageIndices[index]
            val item = TextView(this).apply {
                text = name
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(if (index == 0) white else muted)
                setPadding(dp(3), dp(12), dp(3), dp(12))
                background = rounded(if (index == 0) Color.rgb(37, 51, 65) else Color.TRANSPARENT, 9)
                setOnClickListener { navigateTo(pageIndex) }
            }
            nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            })
        }
        navBar = nav
        root.addView(nav)
        setContentView(root)
        // Respect status bar, camera cutout/notch and bottom system navigation area.
        root.setOnApplyWindowInsetsListener { view, insets ->
            val cutoutTop = if (android.os.Build.VERSION.SDK_INT >= 28) {
                insets.displayCutout?.safeInsetTop ?: 0
            } else 0
            val cutoutBottom = if (android.os.Build.VERSION.SDK_INT >= 28) {
                insets.displayCutout?.safeInsetBottom ?: 0
            } else 0
            val topInset = maxOf(insets.systemWindowInsetTop, cutoutTop)
            val bottomInset = maxOf(insets.systemWindowInsetBottom, cutoutBottom)
            view.setPadding(0, topInset, 0, bottomInset)
            insets
        }
        root.requestApplyInsets()
        loadMilkyWayBanner(milkyWayPhoto)
        navigateTo(currentPageIndex)
        updateOutputFolderStatus()
    }

    /**
     * Decode the decorative hero image away from the main thread. A failure to
     * allocate this optional bitmap must never prevent the stacking workspace
     * from launching.
     */
    private fun loadMilkyWayBanner(target: ImageView) {
        Thread({
            var bitmap: android.graphics.Bitmap? = null
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resources.openRawResource(R.drawable.starforge_milkyway).use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@Thread

                val maxWidth = (resources.displayMetrics.widthPixels - dp(32)).coerceAtLeast(dp(240))
                val maxHeight = dp(124)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxWidth ||
                    bounds.outHeight / (sample * 2) >= maxHeight) {
                    sample *= 2
                }
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                }
                bitmap = resources.openRawResource(R.drawable.starforge_milkyway).use {
                    BitmapFactory.decodeStream(it, null, options)
                }
            } catch (error: OutOfMemoryError) {
                android.util.Log.e("STARFORGE", "Optional hero image skipped: insufficient memory", error)
            } catch (error: Exception) {
                android.util.Log.w("STARFORGE", "Optional hero image could not be decoded", error)
            }

            val decoded = bitmap ?: return@Thread
            runOnUiThread {
                if (!isFinishing && !isDestroyed) target.setImageBitmap(decoded)
                else decoded.recycle()
            }
        }, "starforge-banner-loader").start()
    }

    private fun chooseOutputFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, requestOutputFolder)
    }

    private fun updateOutputFolderStatus() {
        if (!::outputFolderStatus.isInitialized) return
        val uri = outputFolderUri
        outputFolderStatus.text = if (uri == null) {
            "Folder default: Pictures/STARFORGE"
        } else {
            "Folder pilihan tersimpan:\n" + (uri.lastPathSegment ?: uri.toString())
        }
    }

    private fun publishOutput(sourcePath: String, mimeType: String) {
        val source = File(sourcePath)
        val tree = outputFolderUri
        if (tree == null) {
            StarforgeOutputPublisher.publish(this, source, mimeType)
        } else {
            StarforgeOutputPublisher.publishToTree(this, source, mimeType, tree)
        }
    }

    private fun showPage(index: Int, pages: List<ScrollView>) {
        pages.forEachIndexed { i, view -> view.visibility = if (i == index) android.view.View.VISIBLE else android.view.View.GONE }
    }

    // --------------------------------------------------
    // EXISTING 8-BIT STACKING
    // --------------------------------------------------

    private fun startStacking() {
        val lightFrames = frames[FrameType.LIGHT].orEmpty().toList()

        if (lightFrames.size < 2) {
            Toast.makeText(
                this,
                "Import at least two LIGHT frames.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        if (lightFrames.any {
            !displayName(it).endsWith(".dng", ignoreCase = true)
        }) {
            Toast.makeText(
                this,
                "Pengujian awal hanya mendukung frame DNG.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        processButton.isEnabled = false
        processButton.text = "PROCESSING..."

        inspectionStatus.text = "STARFORGE stacking started..."

        inspectionExecutor.execute {
            val result = StarforgeStackingWorkflow.process(
                this@MainActivity,
                lightFrames,
                RgbStackingManager.METHOD_AVERAGE
            )

            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }

                processButton.isEnabled = true
                processButton.text = "STACK IMAGES"

                inspectionStatus.text = "Stacking result: $result"

                if (result.startsWith("OK|")) {
                    val outputPath = Regex("""OUTPUT:([^|]+)""").find(result)?.groupValues?.getOrNull(1)

                    if (!outputPath.isNullOrBlank()) {
                        val stackedFile = File(outputPath)
                        StackPreviewDialog.show(this@MainActivity, stackedFile)
                        inspectionStatus.text = "Stack selesai. Membuat JPEG untuk Galeri…"
                        inspectionExecutor.execute {
                            val saved = ImageExportManager.savePpmPreviewToGallery(
                                this@MainActivity, stackedFile, is16Bit = false,
                                outputTreeUri = outputFolderUri
                            )
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) {
                                    inspectionStatus.text = saved.fold(
                                        { if (outputFolderUri == null) "JPEG tersimpan di Galeri • Pictures/STARFORGE ($it)" else "JPEG tersimpan • folder pilihan ($it)" },
                                        { "Stack selesai, tetapi JPEG Galeri gagal: ${it.message ?: "kesalahan ekspor"}" }
                                    )
                                    Toast.makeText(this@MainActivity, inspectionStatus.text, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    } else {
                        inspectionStatus.text = "Stack selesai tetapi jalur file hasil tidak tersedia."
                    }
                }
            }
        }
    }

    // --------------------------------------------------
    // 16-BIT STACKING
    // --------------------------------------------------

    private fun start16BitStacking() {
        if (process16Button.text.toString() == "CANCEL PROCESSING") {
            cancelStackRequested = true
            inspectionStatus.text = "Meminta pembatalan… menunggu tahap aman berikutnya"
            process16Button.text = "CANCELLING…"
            activeStackThread?.interrupt()
            return
        }
        val lightFrames = frames[FrameType.LIGHT].orEmpty().toList()

        if (lightFrames.size < 2) {
            Toast.makeText(
                this,
                "Import at least two LIGHT frames.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val method = selectedStackingMethod

        if (
            method in RgbStackingManager.METHOD_SIGMA_CLIPPING..RgbStackingManager.METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING &&
            lightFrames.size < 3
        ) {
            Toast.makeText(
                this,
                "Sigma Clipping memerlukan minimal tiga frame.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        cancelStackRequested = false
        sessionPrefs.edit().putBoolean("stacking_active", true).apply()
        process16Button.isEnabled = true
        process16Button.text = "CANCEL PROCESSING"

        // Immediate UI feedback while the background worker is queued.
        inspectionStatus.text = "Menyiapkan stacking 16-bit…" 
        process16Button.text = "CANCEL PROCESSING"
        process16Button.isEnabled = true
        Toast.makeText(this, "STARFORGE: stacking dimulai…", Toast.LENGTH_SHORT).show()

        inspectionExecutor.execute {
            activeStackThread = Thread.currentThread()
            if (cancelStackRequested) Thread.currentThread().interrupt()
            val result = try {
                Starforge16StackingWorkflow.process(
                    this@MainActivity,
                    lightFrames,
                    method,
                    frames[FrameType.DARK].orEmpty().toList(),
                    frames[FrameType.FLAT].orEmpty().toList(),
                    frames[FrameType.BIAS].orEmpty().toList(),
                    onProgress = { stage ->
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) inspectionStatus.text = stage
                        }
                    },
                    outputTreeUri = outputFolderUri
                )
            } catch (error: Exception) {
                "ERROR|${error.javaClass.simpleName}: ${error.message ?: "stacking gagal"}"
            } finally {
                activeStackThread = null
                sessionPrefs.edit().putBoolean("stacking_active", false).apply()
                Thread.interrupted() // clear cancellation flag before executor reuse
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }

                process16Button.isEnabled = true
                process16Button.text = "STACK 16-BIT"

                inspectionStatus.text =
                    "16-bit stacking result: $result"

                if (result.startsWith("OK|")) {
                    val outputPath = Regex("""OUTPUT:([^|]+)""").find(result)?.groupValues?.getOrNull(1)
                    if (!outputPath.isNullOrBlank()) {
                        Stack16PreviewDialog.show(this@MainActivity, File(outputPath), outputFolderUri)
                    }
                    val fitsPath = Regex("""FITS:([^|]+)""").find(result)?.groupValues?.getOrNull(1)
                    val tiffPath = Regex("""TIFF:([^|]+)""").find(result)?.groupValues?.getOrNull(1)
                    val galleryStatus = Regex("""GALLERY:([^|]+)""").find(result)?.groupValues?.getOrNull(1)
                    // The processing files intentionally live in app cache. Publish the
                    // user-facing exports automatically so they are actually visible in
                    // Pictures/STARFORGE without requiring a second manual save step.
                    if (!fitsPath.isNullOrBlank()) {
                        inspectionStatus.text = "Stack selesai. Menyimpan hasil ke Pictures/STARFORGE…"
                        inspectionExecutor.execute {
                            val published = mutableListOf<String>()
                            val failures = mutableListOf<String>()
                            if (!fitsPath.isNullOrBlank()) {
                                try {
                                    publishOutput(fitsPath, "application/fits")
                                    published.add("FITS")
                                } catch (error: Exception) {
                                    failures.add("FITS: " + (error.message ?: "gagal disimpan"))
                                }
                            }
                            runOnUiThread {
                                val message = buildString {
                                    if (published.isNotEmpty()) {
                                        append(published.joinToString(" + "))
                                        append(" tersimpan di ")
                                        append(if (outputFolderUri == null) "Pictures/STARFORGE" else "folder pilihan")
                                    }
                                    if (failures.isNotEmpty()) {
                                        if (isNotEmpty()) append("\\n")
                                        append("Gagal: ")
                                        append(failures.joinToString("; "))
                                    }
                                    if (!galleryStatus.isNullOrBlank()) {
                                        if (isNotEmpty()) append("\\n")
                                        append(
                                            if (galleryStatus.startsWith("SAVED:")) {
                                                if (outputFolderUri == null) "JPEG Galeri tersimpan • Pictures/STARFORGE"
                                                else "JPEG tersimpan • folder pilihan"
                                            } else {
                                                "JPEG Galeri gagal: " + galleryStatus.removePrefix("ERROR:")
                                            }
                                        )
                                    }
                                }
                                inspectionStatus.text = message
                                Toast.makeText(this@MainActivity, message.ifBlank { "Export gagal" }, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }

                Toast.makeText(
                    this,
                    if (result.startsWith("OK|")) {
                        "STARFORGE 16-bit stacking successful!"
                    } else {
                        result
                    },
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun publishLiveStackExports(result: String, status: TextView) {
        val fitsPath = Regex("""FITS:([^|]+)""").find(result)?.groupValues?.getOrNull(1)
        val tiffPath = Regex("""TIFF:([^|]+)""").find(result)?.groupValues?.getOrNull(1)
        if (fitsPath.isNullOrBlank()) {
            status.text = "Live stack selesai. TIFF sudah disimpan ke Pictures/STARFORGE."
            return
        }
        status.text = "Live stack selesai • menyimpan hasil…"
        inspectionExecutor.execute {
            val saved = mutableListOf<String>()
            val errors = mutableListOf<String>()
            if (!fitsPath.isNullOrBlank()) {
                try { publishOutput(fitsPath, "application/fits"); saved.add("FITS") }
                catch (e: Exception) { errors.add("FITS: " + (e.message ?: "gagal")) }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val destination = if (outputFolderUri == null) "Pictures/STARFORGE" else "folder pilihan"
                status.text = buildString {
                    if (saved.isNotEmpty()) append(saved.joinToString(" + ")).append(" tersimpan di ").append(destination)
                    if (errors.isNotEmpty()) {
                        if (isNotEmpty()) append("\\n")
                        append("Gagal: ").append(errors.joinToString("; "))
                    }
                }
                Toast.makeText(this@MainActivity, status.text, Toast.LENGTH_LONG).show()
            }
        }
    }

    // --------------------------------------------------
    // PROGRESSIVE LIVE STACKING
    // --------------------------------------------------

    private fun startLiveStacking(button: Button, status: TextView) {
        val lightFrames = frames[FrameType.LIGHT].orEmpty().toList()
        if (lightFrames.size < 2) {
            Toast.makeText(this, "Import at least two LIGHT frames first.", Toast.LENGTH_LONG).show()
            return
        }
        val method = selectedStackingMethod
        if (method in RgbStackingManager.METHOD_SIGMA_CLIPPING..RgbStackingManager.METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING &&
            lightFrames.size < 3) {
            Toast.makeText(this, "Sigma Clipping memerlukan minimal tiga frame.", Toast.LENGTH_LONG).show()
            return
        }

        button.isEnabled = false
        button.text = "LIVE STACKING..."
        status.text = "Mempersiapkan registrasi bintang…"
        LiveStackPreviewDialog.show(this)

        inspectionExecutor.execute {
            val result = Starforge16StackingWorkflow.process(
                this@MainActivity,
                lightFrames,
                method,
                frames[FrameType.DARK].orEmpty().toList(),
                frames[FrameType.FLAT].orEmpty().toList(),
                frames[FrameType.BIAS].orEmpty().toList(),
                onProgress = { stage ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) status.text = stage
                    }
                },
                onLivePreview = { preview, count, total ->
                    LiveStackPreviewDialog.update(this@MainActivity, preview, count, total)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) status.text = "Live preview • $count / $total frame"
                    }
                },
                outputTreeUri = outputFolderUri
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                button.isEnabled = true
                button.text = "START LIVE STACKING  ✦"
                if (result.startsWith("OK|")) {
                    status.text = "Live stack complete • ${lightFrames.size} source frames"
                    LiveStackPreviewDialog.finish(this@MainActivity, "Integration complete • final 16-bit result ready")
                    val outputPath = Regex("""OUTPUT:([^|]+)""").find(result)?.groupValues?.getOrNull(1)
                    if (!outputPath.isNullOrBlank()) {
                        Stack16PreviewDialog.show(this@MainActivity, File(outputPath))
                    }
                    publishLiveStackExports(result, status)
                } else {
                    status.text = result.removePrefix("ERROR|")
                    LiveStackPreviewDialog.finish(this@MainActivity, "Stopped • ${result.removePrefix("ERROR|")}")
                }
            }
        }
    }

    // --------------------------------------------------
    // RAW FILE OPERATIONS
    // --------------------------------------------------

    private fun findFirstDng(): Uri? {
        return frames.values
            .flatten()
            .firstOrNull {
                displayName(it).endsWith(".dng", ignoreCase = true)
            }
    }

    private fun decodeFirstDng() {
        val target = findFirstDng()

        if (target == null) {
            Toast.makeText(
                this,
                "Import a DNG file first.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        inspectionStatus.text = "Decoding RAW pixels..."

        inspectionExecutor.execute {
            val result = RawMosaicDecoder.decode(
                this@MainActivity,
                target
            )

            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }

                inspectionStatus.text = "RAW decoder: $result"

                Toast.makeText(
                    this,
                    if (result.startsWith("OK|")) {
                        "RAW decoding successful"
                    } else {
                        result
                    },
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun demosaicFirstDng() {
        val target = findFirstDng()

        if (target == null) {
            Toast.makeText(
                this,
                "Import a DNG file first.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        inspectionStatus.text = "Converting RAW Bayer to RGB..."

        inspectionExecutor.execute {
            val result = RawMosaicDecoder.demosaic(
                this@MainActivity,
                target
            )

            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }

                inspectionStatus.text = "Demosaicing: $result"

                Toast.makeText(
                    this,
                    if (result.startsWith("OK|")) {
                        "RAW to RGB conversion successful"
                    } else {
                        result
                    },
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // --------------------------------------------------
    // FRAME MANAGEMENT
    // --------------------------------------------------

    private fun createFrameCard(type: FrameType): LinearLayout {
        val box = card()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val typeSubtitle = when (type) {
            FrameType.LIGHT -> "Main exposures used for stacking"
            FrameType.DARK -> "Sensor noise and thermal signal"
            FrameType.FLAT -> "Vignetting and dust correction"
            FrameType.BIAS -> "Readout offset calibration"
        }
        val titleBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBlock.addView(label(type.title, 15f, white, true))
        titleBlock.addView(label(typeSubtitle, 9f, muted, false), margin(0, 2, 0, 0))
        header.addView(titleBlock, LinearLayout.LayoutParams(0, -2, 1f))

        val count = label("0 files", 12f, accent, true)

        header.addView(count)
        frameCounts[type] = count
        box.addView(header)

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        frameLists[type] = list

        // Keep each frame category compact; long lists scroll inside the card.
        val listScroll = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            overScrollMode = android.view.View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(list)
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN,
                    android.view.MotionEvent.ACTION_MOVE ->
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL ->
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
        }
        frameListScrolls[type] = listScroll
        box.addView(listScroll, margin(0, 8, 0, 8).apply {
            height = 0
        })

        val button = actionButton("+ Add ${type.title} frames", accent)

        button.setOnClickListener {
            openPicker(type)
        }

        box.addView(button)

        return box
    }

    private fun openPicker(type: FrameType) {
        val requestCode = when (type) {
            FrameType.LIGHT -> 1101
            FrameType.DARK -> 1102
            FrameType.FLAT -> 1103
            FrameType.BIAS -> 1104
        }

        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            this.type = "*/*"

            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)

            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "image/jpeg",
                    "image/png",
                    "image/tiff",
                    "image/x-adobe-dng",
                    "application/octet-stream"
                )
            )

            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }

        startActivityForResult(intent, requestCode)
    }

    @Deprecated("Legacy activity result API")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == requestGraXpertImage) {
            if (resultCode != RESULT_OK || data?.data == null) return
            try {
                val uri = data.data!!
                val flags = data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
                if (flags != 0) contentResolver.takePersistableUriPermission(uri, flags)
                graXpertImageStatus.text = displayName(uri)
            } catch (error: Exception) {
                graXpertImageStatus.text = "Unable to open image: " + (error.message ?: "unknown error")
            }
            return
        }

        if (requestCode == requestEditorLayer) {
            if (resultCode != RESULT_OK || data?.data == null) return
            try {
                val uri = data.data!!
                val flags = data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
                if (flags != 0) contentResolver.takePersistableUriPermission(uri, flags)
                editorLayers.add(displayName(uri))
                editorLayerList.removeAllViews()
                editorLayers.forEachIndexed { index, name ->
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    row.addView(label("▧  $name", 11f, white, false), LinearLayout.LayoutParams(0, -2, 1f))
                    row.addView(actionButton("REMOVE", Color.rgb(65, 43, 48)).apply {
                        setOnClickListener {
                            editorLayers.removeAt(index)
                            editorLayerList.removeAllViews()
                            if (editorLayers.isEmpty()) editorLayerList.addView(label("No additional layers", 11f, muted, false))
                            else editorLayers.forEach { layer -> editorLayerList.addView(label("▧  $layer", 11f, white, false), margin(0, 8, 0, 0)) }
                        }
                    })
                    editorLayerList.addView(row, margin(0, 8, 0, 0))
                }
            } catch (error: Exception) {
                Toast.makeText(this, "Layer import failed: " + (error.message ?: "unknown error"), Toast.LENGTH_LONG).show()
            }
            return
        }

        if (requestCode == requestStarNetModel) {
            if (resultCode != RESULT_OK || data?.data == null) return
            try {
                val uri = data.data!!
                val flags = data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
                if (flags != 0) contentResolver.takePersistableUriPermission(uri, flags)
                val message = StarNetModelManager.importModel(this, uri)
                starNetModelStatus.text = message
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                starNetModelStatus.text = "Import failed: " + (error.message ?: "unknown error")
            }
            return
        }

        if (requestCode == requestGraXpertModel) {
            if (resultCode != RESULT_OK || data?.data == null) return
            try {
                val uri = data.data!!
                val flags = data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
                if (flags != 0) contentResolver.takePersistableUriPermission(uri, flags)
                val message = GraXpertModelManager.importModel(this, uri)
                graXpertModelStatus.text = message
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                graXpertModelStatus.text = "Import failed: " + (error.message ?: "unknown error")
            }
            return
        }

        if (requestCode == requestOutputFolder) {
            if (resultCode != RESULT_OK || data?.data == null) return
            val uri = data.data!!
            val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            try {
                contentResolver.takePersistableUriPermission(uri, flags)
                outputPrefs.edit().putString("tree_uri", uri.toString()).apply()
                updateOutputFolderStatus()
                Toast.makeText(this, "Folder output berhasil dipilih", Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                Toast.makeText(this, "Tidak dapat menyimpan izin folder: ${error.message}", Toast.LENGTH_LONG).show()
            }
            return
        }

        if (resultCode != RESULT_OK || data == null) return

        val type = when (requestCode) {
            1101 -> FrameType.LIGHT
            1102 -> FrameType.DARK
            1103 -> FrameType.FLAT
            1104 -> FrameType.BIAS
            else -> return
        }

        val clip = data.clipData

        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                addFrame(type, clip.getItemAt(i).uri, data.flags)
            }
        } else {
            data.data?.let {
                addFrame(type, it, data.flags)
            }
        }

        saveFrames()
        updateFrameList(type)
        updateTotalCount()
    }

    private fun addFrame(type: FrameType, uri: Uri, flags: Int) {
        val list = frames[type] ?: return

        if (list.contains(uri)) return
        try {
            val persistable = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            if (persistable != 0) contentResolver.takePersistableUriPermission(uri, persistable)
        } catch (_: Exception) { }
        list.add(uri)
    }

    private fun removeFrame(type: FrameType, uri: Uri) {
        frames[type]?.remove(uri)
        saveFrames()
        updateFrameList(type)
        updateTotalCount()
    }

    // Persist selected document URIs so Android can recreate the activity after
    // reclaiming the process while a large native stacking job is running.
    private fun saveFrames() {
        val editor = sessionPrefs.edit()
        FrameType.values().forEach { type ->
            editor.putStringSet("frames_" + type.name, frames[type].orEmpty().map { it.toString() }.toSet())
        }
        editor.apply()
    }

    private fun updateFrameList(type: FrameType) {
        val list = frames[type] ?: return
        val container = frameLists[type] ?: return

        container.removeAllViews()
        frameCounts[type]?.text = "${list.size} files"
        dashboardFrameCounts[type]?.text = list.size.toString()
        frameListScrolls[type]?.layoutParams?.let { params ->
            // Show up to three rows; extra frames stay accessible in this small pane.
            params.height = dp(minOf(list.size, 3) * 40)
            frameListScrolls[type]?.layoutParams = params
        }

        list.forEachIndexed { index, uri ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            row.addView(
                label(
                    "${index + 1}. ${displayName(uri)}",
                    12f,
                    white,
                    false
                ),
                LinearLayout.LayoutParams(0, dp(40), 1f)
            )

            val remove = TextView(this).apply {
                text = "REMOVE"
                textSize = 10f
                setTextColor(Color.rgb(255, 120, 120))
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))

                setOnClickListener {
                    removeFrame(type, uri)
                }
            }

            row.addView(remove)
            container.addView(row)
        }
    }

    // --------------------------------------------------
    // FILE INSPECTION
    // --------------------------------------------------

    private fun inspectAllFrames() {
        val targets = FrameType.values().flatMap { type ->
            frames[type].orEmpty().map { uri ->
                type to uri
            }
        }

        if (targets.isEmpty()) {
            inspectionStatus.text = "No files to inspect."
            inspectionResults.removeAllViews()
            return
        }

        inspectionStatus.text =
            "Inspecting ${targets.size} files..."

        inspectionResults.removeAllViews()

        inspectionExecutor.execute {
            val reports = targets.map { (type, uri) ->
                val result = RawFileInspector.inspect(
                    contentResolver,
                    uri
                )
                type to result
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }

                inspectionResults.removeAllViews()

                reports.forEach { (type, result) ->
                    val reportCard = card()

                    reportCard.addView(
                        label(type.title, 11f, accent, true)
                    )

                    reportCard.addView(
                        label(result.fileName, 14f, white, true),
                        margin(0, 6, 0, 6)
                    )

                    reportCard.addView(
                        label(
                            "Format: ${result.format}",
                            12f,
                            white,
                            false
                        )
                    )

                    reportCard.addView(
                        label(
                            "Size: ${formatFileSize(result.fileSize)}",
                            12f,
                            muted,
                            false
                        )
                    )

                    reportCard.addView(
                        label(
                            "Readable: ${if (result.readable) "YES" else "NO"}",
                            12f,
                            muted,
                            false
                        )
                    )

                    reportCard.addView(
                        label(
                            "Signature: ${
                                if (result.signatureValid) {
                                    "RECOGNIZED"
                                } else {
                                    "NOT RECOGNIZED"
                                }
                            }",
                            12f,
                            muted,
                            false
                        )
                    )

                    reportCard.addView(
                        label(result.message, 12f, muted, false),
                        margin(0, 5, 0, 0)
                    )

                    inspectionResults.addView(
                        reportCard,
                        margin(0, 0, 0, 8)
                    )
                }

                inspectionStatus.text =
                    "Inspection complete: ${reports.size} files."
            }
        }
    }

    private fun formatFileSize(size: Long): String {
        if (size < 0) return "Unknown"

        return when {
            size < 1024 -> "$size B"
            size < 1024 * 1024 -> "${size / 1024} KB"
            else -> "${size / (1024 * 1024)} MB"
        }
    }

    // --------------------------------------------------
    // GENERAL HELPERS
    // --------------------------------------------------

    private fun displayName(uri: Uri): String {
        return try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0) ?: "Image file"
                } else {
                    "Image file"
                }
            } ?: "Image file"
        } catch (_: Exception) {
            uri.lastPathSegment ?: "Image file"
        }
    }

    private fun updateTotalCount() {
        val total = frames.values.sumOf { it.size }
        totalCount.text = "Total: $total images"
    }

    private fun updateEngineStatus() {
        if (!::engineStatus.isInitialized) return
        val status = try {
            NativeBridge.engineStatus()
        } catch (error: LinkageError) {
            android.util.Log.e("STARFORGE", "Native engine could not be loaded", error)
            "Native library unavailable"
        } catch (error: Exception) {
            android.util.Log.e("STARFORGE", "Native engine status check failed", error)
            "Native core unavailable"
        }
        engineStatus.text = "ϟ  Engine : $status"
    }

    override fun onDestroy() {
        inspectionExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun sectionTitle(value: String): TextView {
        return label(value, 12f, accent, true).apply {
            setPadding(2, 0, 0, dp(10))
        }
    }

    private fun card(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), dp(9), dp(11), dp(9))
            background = rounded(panel, 12)
        }
    }

    private fun label(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean
    ): TextView {
        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)

            if (bold) {
                setTypeface(null, Typeface.BOLD)
            }
        }
    }

    private fun actionButton(
        value: String,
        color: Int
    ): Button {
        return Button(this).apply {
            text = value
            textSize = 13f
            setTextColor(white)
            isAllCaps = false
            background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.rgb(55, 76, 92))
            }
        }
    }

    private fun rounded(
        color: Int,
        radius: Int
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
    }

    private fun margin(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(
                dp(left),
                dp(top),
                dp(right),
                dp(bottom)
            )
        }
    }

    private fun dp(value: Int): Int {
        return (
            value * resources.displayMetrics.density
        ).toInt()
    }
}

// CI: trigger verification of the professional UI redesign on pull requests.
