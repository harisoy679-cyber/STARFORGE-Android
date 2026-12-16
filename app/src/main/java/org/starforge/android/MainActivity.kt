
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
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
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
    private val homeFrameCounts = mutableMapOf<FrameType, TextView>()
    private lateinit var homeProcessingStatus: TextView
    private lateinit var homeProcessingSpinner: ProgressBar
    private lateinit var homeProcessingLog: TextView

    private lateinit var totalCount: TextView
    private lateinit var engineStatus: TextView
    private lateinit var inspectionStatus: TextView
    private lateinit var inspectionResults: LinearLayout
    private lateinit var processingProgressBar: ProgressBar
    private lateinit var processingPercent: TextView
    private lateinit var processingLogText: TextView
    private val processingLogEntries = mutableListOf<String>()
    private var lastProcessingStage = ""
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

    private val bg = Color.rgb(8, 11, 16)
    private val panel = Color.rgb(26, 29, 36)
    private val accent = Color.rgb(160, 166, 184)
    private val white = Color.WHITE
    private val muted = Color.rgb(176, 182, 193)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        restoreSession()
        restoredInterruptedStack = sessionPrefs.getBoolean("stacking_active", false)
        // A worker thread cannot survive Android killing the app process. Never
        // pretend the old run is still active; restore the workspace and report it.
        if (restoredInterruptedStack) {
            sessionPrefs.edit().putBoolean("stacking_active", false).apply()
        }
        currentPageIndex = sessionPrefs.getInt("selected_page", 0).coerceIn(0, 5)
        buildWorkspace()
        updateEngineStatus()
        FrameType.values().forEach { updateFrameList(it) }
        updateTotalCount()
        if (restoredInterruptedStack && ::inspectionStatus.isInitialized) {
            inspectionStatus.text = "Proses stacking sebelumnya terhenti ketika Android menutup aplikasi. Periksa file sementara sebelum memulai ulang."
            process16Button.isEnabled = true
            process16Button.text = "STACK 16-BIT"
        }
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
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(Color.rgb(9, 11, 20))
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val logo = ImageView(this).apply { setImageResource(R.drawable.starforge_logo); scaleType = ImageView.ScaleType.FIT_CENTER }
        brand.addView(logo, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(8) })
        brand.addView(label("STARFORGE", 19f, white, true))
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)

        val pages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
        }
        val pageViews = mutableListOf<ScrollView>()
        var navBar: LinearLayout? = null
        val navTargets = listOf(0, 1, 2, 4)
        fun navigateTo(index: Int) {
            val safeIndex = index.coerceIn(0, pageViews.lastIndex)
            showPage(safeIndex, pageViews)
            currentPageIndex = safeIndex
            sessionPrefs.edit().putInt("selected_page", safeIndex).apply()
            navBar?.let { bar ->
                for (i in 0 until bar.childCount) {
                    val item = bar.getChildAt(i) as? TextView ?: continue
                    val selected = navTargets.getOrNull(i) == safeIndex
                    item.setTextColor(if (selected) white else muted)
                    item.background = rounded(if (selected) Color.rgb(48, 51, 61) else Color.TRANSPARENT, 9)
                }
            }
        }
        val settingsShortcut = TextView(this).apply {
            text = "⚙"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(white)
            contentDescription = "Open Settings"
            isClickable = true
            isFocusable = true
            setPadding(dp(12), dp(8), dp(4), dp(8))
            setOnClickListener { navigateTo(4) }
        }
        header.addView(settingsShortcut, LinearLayout.LayoutParams(dp(44), dp(44)))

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
                background = rounded(Color.rgb(39, 42, 52), 11)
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

        // 0 — HOME: compact operational dashboard.
        val home = page()
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(34, 43, 61), Color.rgb(17, 23, 34), Color.rgb(13, 17, 25))
            ).apply { cornerRadius = dp(16).toFloat() }
        }
        hero.addView(label("DEEP-SKY IMAGE INTEGRATION", 9f, accent, true))
        hero.addView(label("STARFORGE", 26f, white, true), margin(0, 5, 0, 1))
        hero.addView(label("Precision stacking workspace", 11f, muted, false))
        home.addView(hero, margin(0, 0, 0, 12))

        home.addView(sectionTitle("FRAME LIBRARY"))
        val counters = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        FrameType.values().forEach { type ->
            val counter = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(10), dp(4), dp(10))
                background = rounded(Color.rgb(27, 31, 40), 11)
            }
            counter.addView(label("0", 19f, white, true).also { homeFrameCounts[type] = it })
            counter.addView(label(type.title, 9f, muted, true), margin(0, 2, 0, 0))
            counter.setOnClickListener { navigateTo(1) }
            counters.addView(counter, LinearLayout.LayoutParams(0, dp(62), 1f).apply {
                if (type != FrameType.BIAS) marginEnd = dp(6)
            })
        }
        home.addView(counters, margin(0, 0, 0, 12))

        val stackNow = actionButton("＋  STACK IMAGES", Color.rgb(111, 132, 190)).apply {
            textSize = 15f
            setTextColor(Color.rgb(10, 14, 22))
            minHeight = dp(54)
            setOnClickListener {
                if (frames[FrameType.LIGHT].orEmpty().size < 2) {
                    Toast.makeText(this@MainActivity, "Tambahkan minimal 2 LIGHT frame di Frame Library.", Toast.LENGTH_LONG).show()
                    navigateTo(1)
                } else {
                    navigateTo(2)
                    start16BitStacking()
                }
            }
        }
        home.addView(stackNow, margin(0, 0, 0, 14))

        home.addView(sectionTitle("STACKING SETTINGS"))
        val settingsStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            Triple("METHOD", "Kappa-Sigma", 2),
            Triple("FORMAT", "16-bit", 2),
            Triple("CALIBRATION", "Optional", 1)
        ).forEach { item ->
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(9), dp(6), dp(9))
                background = rounded(Color.rgb(27, 31, 40), 10)
                setOnClickListener { navigateTo(item.third) }
            }
            tile.addView(label(item.first, 8f, accent, true))
            tile.addView(label(item.second, 10f, white, true), margin(0, 4, 0, 0))
            settingsStrip.addView(tile, LinearLayout.LayoutParams(0, dp(58), 1f).apply {
                if (item != null && settingsStrip.childCount < 2) marginEnd = dp(6)
            })
        }
        home.addView(settingsStrip, margin(0, 0, 0, 12))

        home.addView(sectionTitle("PROCESSING STATUS"))
        val homeStatusCard = card()
        val statusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        homeProcessingSpinner = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = android.view.View.GONE
        }
        statusRow.addView(homeProcessingSpinner, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(10) })
        homeProcessingStatus = label("Ready · waiting for LIGHT frames", 11f, white, true)
        statusRow.addView(homeProcessingStatus, LinearLayout.LayoutParams(0, -2, 1f))
        homeStatusCard.addView(statusRow)
        homeProcessingLog = label("Belum ada aktivitas.", 9f, muted, false).apply {
            typeface = Typeface.MONOSPACE
            setPadding(dp(9), dp(8), dp(9), dp(8))
            background = rounded(Color.rgb(15, 18, 24), 8)
        }
        homeStatusCard.addView(homeProcessingLog, margin(0, 9, 0, 0))
        homeStatusCard.addView(actionButton("OPEN PROCESSING LOG", Color.rgb(43, 47, 58)).apply {
            setOnClickListener { navigateTo(2) }
        }, margin(0, 8, 0, 0))
        home.addView(homeStatusCard, margin(0, 0, 0, 12))

        home.addView(sectionTitle("NATIVE ENGINE"))
        val engineCard = card()
        engineStatus = label("Checking native core…", 11f, white, true)
        engineCard.addView(engineStatus)
        engineCard.addView(label("RAW decode · Star registration · Calibration · 16-bit integration", 9f, muted, false), margin(0, 5, 0, 0))
        home.addView(engineCard)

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
                val line = android.view.View(this).apply { setBackgroundColor(Color.rgb(48, 50, 60)) }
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
            setSelection(sessionPrefs.getInt("stacking_method_index", 3).coerceIn(0, methods.lastIndex))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    selectedStackingMethod = when (position) {
                        1 -> RgbStackingManager.METHOD_MEDIAN
                        2 -> RgbStackingManager.METHOD_SIGMA_CLIPPING
                        3 -> RgbStackingManager.METHOD_KAPPA_SIGMA_CLIPPING
                        4 -> RgbStackingManager.METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING
                        else -> RgbStackingManager.METHOD_AVERAGE
                    }
                    if (sessionPrefs.getInt("stacking_method_index", 3) != position) {
                        sessionPrefs.edit().putInt("stacking_method_index", position).apply()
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
                background = rounded(if (active) Color.rgb(43, 45, 57) else Color.rgb(30, 32, 40), 10)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val message = if (item.third == StackModeDiagramView.Mode.INTERSECTION) {
                        "Intersection Mode aktif dan dipakai engine 16-bit."
                    } else {
                        item.first + " belum tersedia di engine. Pilihan ini tidak akan diterapkan diam-diam; Intersection Mode tetap aktif."
                    }
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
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

        val stackingEngineCard = card()
        stackingEngineCard.addView(label("NATIVE 16-BIT ENGINE", 10f, accent, true))
        stackingEngineCard.addView(label("Star registration, calibration and pixel integration", 12f, white, true), margin(0, 5, 0, 0))
        inspectionStatus = label("Ready. Add at least two LIGHT frames.", 11f, muted, false)
        stackingEngineCard.addView(inspectionStatus, margin(0, 7, 0, 0))
        process16Button = actionButton("START 16-BIT STACKING", accent)
        process16Button.setTextColor(Color.rgb(12, 14, 19))
        process16Button.setOnClickListener { start16BitStacking() }
        stackingEngineCard.addView(process16Button, margin(0, 13, 0, 0))
        processButton = actionButton("LEGACY DNG STACK", Color.rgb(45, 48, 57))
        processButton.setOnClickListener { startStacking() }
        stackingEngineCard.addView(processButton, margin(0, 7, 0, 0))
        processPage.addView(stackingEngineCard)
        val monitorCard = card()
        val monitorHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        monitorHeader.addView(label("PROCESSING STATUS", 10f, accent, true), LinearLayout.LayoutParams(0, -2, 1f))
        processingPercent = label("READY", 10f, Color.rgb(151, 190, 165), true)
        monitorHeader.addView(processingPercent)
        monitorCard.addView(monitorHeader)
        processingProgressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = 0; isIndeterminate = false }
        monitorCard.addView(processingProgressBar, margin(0, 9, 0, 0))
        monitorCard.addView(label("PROCESSING LOG", 10f, accent, true), margin(0, 13, 0, 5))
        processingLogText = label("Belum ada aktivitas. Log muncul saat stacking dimulai.", 10f, muted, false).apply {
            typeface = Typeface.MONOSPACE
            setPadding(dp(9), dp(8), dp(9), dp(8))
            background = rounded(Color.rgb(17, 20, 27), 9)
        }
        monitorCard.addView(processingLogText)
        val logActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        logActions.addView(actionButton("VIEW ALL LOGS", Color.rgb(45, 48, 57)).apply {
            setOnClickListener {
                val content = TextView(this@MainActivity).apply {
                    text = processingLogEntries.joinToString("\n").ifBlank { "Belum ada log." }
                    textSize = 11f; setTextColor(white); typeface = Typeface.MONOSPACE
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                }
                val scroll = ScrollView(this@MainActivity).apply { addView(content) }
                android.app.AlertDialog.Builder(this@MainActivity).setTitle("STARFORGE Processing Log")
                    .setView(scroll).setPositiveButton("CLOSE", null).show()
            }
        }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(5) })
        logActions.addView(actionButton("CLEAR LOG", Color.rgb(45, 48, 57)).apply {
            setOnClickListener { processingLogEntries.clear(); processingLogText.text = "Log dibersihkan." }
        }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(5) })
        monitorCard.addView(logActions, margin(0, 8, 0, 0))
        processPage.addView(monitorCard, margin(0, 12, 0, 0))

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
                background = rounded(Color.rgb(34, 36, 46), 10)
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
        liveButton.setTextColor(Color.rgb(12, 14, 19))
        liveButton.setOnClickListener { startLiveStacking(liveButton, liveStatus) }
        liveCard.addView(liveButton, margin(0, 14, 0, 0))
        livePage.addView(liveCard)

        // 4 — SETTINGS & DIAGNOSTICS
        val settingsPage = page()
        settingsPage.addView(pageHeading("More", "Live stacking, editor and diagnostics"))
        val shortcuts = card()
        shortcuts.addView(label("WORKSPACES", 10f, accent, true))
        shortcuts.addView(actionButton("LIVE STACKING", Color.rgb(45, 48, 57)).apply { setOnClickListener { navigateTo(3) } }, margin(0, 8, 0, 0))
        shortcuts.addView(actionButton("PHOTO EDITOR", Color.rgb(45, 48, 57)).apply { setOnClickListener { navigateTo(5) } }, margin(0, 6, 0, 0))
        settingsPage.addView(shortcuts, margin(0, 0, 0, 12))
        val preferencesCard = card()
        preferencesCard.addView(label("WORKSPACE PREFERENCES", 10f, accent, true))
        preferencesCard.addView(label("STARFORGE keeps temporary processing data separate from exported results. Choose a permanent destination below.", 11f, muted, false), margin(0, 6, 0, 0))
        settingsPage.addView(preferencesCard, margin(0, 0, 0, 12))
        val outputCard = card()
        outputCard.addView(label("OUTPUT FOLDER", 10f, accent, true))
        outputFolderStatus = label("Default: Pictures/STARFORGE", 12f, white, true)
        outputCard.addView(outputFolderStatus, margin(0, 7, 0, 0))
        outputCard.addView(actionButton("CHOOSE OUTPUT FOLDER", Color.rgb(45, 48, 57)).apply {
            setOnClickListener { chooseOutputFolder() }
        }, margin(0, 10, 0, 0))
        outputCard.addView(actionButton("USE DEFAULT PICTURES FOLDER", Color.rgb(45, 48, 57)).apply {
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
        inspector.addView(actionButton("VALIDATE IMPORTED FILES", Color.rgb(45, 48, 57)).apply {
            setOnClickListener { inspectAllFrames() }
        }, margin(0, 8, 0, 0))
        inspector.addView(actionButton("DECODE FIRST DNG", Color.rgb(45, 48, 57)).apply {
            setOnClickListener { decodeFirstDng() }
        }, margin(0, 7, 0, 0))
        inspector.addView(actionButton("DEVELOP FIRST DNG TO RGB", Color.rgb(45, 48, 57)).apply {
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
        imageCard.addView(actionButton("SELECT IMAGE", Color.rgb(45, 48, 57)).apply {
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
        modelCard.addView(actionButton("IMPORT GRAXPERT ONNX MODEL", Color.rgb(45, 48, 57)).apply {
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
        modelCard.addView(actionButton("VALIDATE MODEL", Color.rgb(45, 48, 57)).apply {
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
        starNetCard.addView(actionButton("IMPORT STARNET ONNX MODEL", Color.rgb(45, 48, 57)).apply {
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
        starNetCard.addView(actionButton("VALIDATE STARNET MODEL", Color.rgb(45, 48, 57)).apply {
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
        val basicTab = actionButton("BASIC EDITING", Color.rgb(57, 62, 91))
        val layersTab = actionButton("LAYERS", Color.rgb(39, 42, 51))
        basicTab.setOnClickListener {
            basicPanel.visibility = android.view.View.VISIBLE
            layersPanel.visibility = android.view.View.GONE
            basicTab.setBackgroundColor(Color.rgb(57, 62, 91))
            layersTab.setBackgroundColor(Color.rgb(39, 42, 51))
        }
        layersTab.setOnClickListener {
            basicPanel.visibility = android.view.View.GONE
            layersPanel.visibility = android.view.View.VISIBLE
            basicTab.setBackgroundColor(Color.rgb(39, 42, 51))
            layersTab.setBackgroundColor(Color.rgb(57, 62, 91))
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
        layerCard.addView(actionButton("＋ ADD IMAGE LAYER", Color.rgb(45, 48, 57)).apply {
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
        methodCard.addView(actionButton("RUN EXTRACTION", Color.rgb(76, 48, 210)).apply {
            isEnabled = false
            alpha = 0.55f
        }, margin(0, 12, 0, 0))
        backgroundPage.addView(methodCard, margin(0, 0, 0, 12))
        backgroundPage.addView(bgEngine)

        root.addView(pages, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(Color.rgb(15, 17, 22))
        }
        val navLabels = listOf("Home", "Library", "Process", "More")
        navLabels.forEachIndexed { index, name ->
            val item = TextView(this).apply {
                text = name
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(if (index == 0) white else muted)
                setPadding(dp(3), dp(12), dp(3), dp(12))
                background = rounded(if (index == 0) Color.rgb(48, 51, 61) else Color.TRANSPARENT, 9)
                setOnClickListener { navigateTo(navTargets[index]) }
            }
            nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            })
        }
        navBar = nav
        root.addView(nav)
        root.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        root.requestApplyInsets()
        setContentView(root)
        navigateTo(currentPageIndex)
        updateOutputFolderStatus()
    }

    private fun appendProcessingLog(message: String) {
        val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        processingLogEntries.add(timestamp + "  " + message)
        if (processingLogEntries.size > 500) processingLogEntries.removeAt(0)
        val recent = processingLogEntries.takeLast(4).joinToString("\n").ifBlank { "Belum ada aktivitas." }
        if (::processingLogText.isInitialized) processingLogText.text = recent
        if (::homeProcessingLog.isInitialized) homeProcessingLog.text = recent
        if (::homeProcessingStatus.isInitialized) homeProcessingStatus.text = message
    }

    private fun updateProcessingStage(stage: String) {
        if (stage != lastProcessingStage) { lastProcessingStage = stage; appendProcessingLog(stage) }
        if (!::processingProgressBar.isInitialized) return
        processingProgressBar.isIndeterminate = false
        val match = Regex("([0-9]+)\\s*/\\s*([0-9]+)").find(stage)
        if (match != null) {
            val current = match.groupValues[1].toIntOrNull() ?: 0
            val total = (match.groupValues[2].toIntOrNull() ?: 1).coerceAtLeast(1)
            val ratio = (current * 100 / total).coerceIn(0, 100)
            val base = when {
                stage.contains("Membaca", true) -> 3
                stage.contains("Menyiapkan luminance", true) -> 22
                stage.contains("Menilai kualitas", true) -> 35
                stage.contains("Menyelaraskan bintang", true) -> 48
                stage.contains("Mengoreksi posisi", true) -> 70
                else -> 5
            }
            val span = when {
                stage.contains("Membaca", true) -> 17
                stage.contains("Menyiapkan luminance", true) -> 13
                stage.contains("Menilai kualitas", true) -> 13
                stage.contains("Menyelaraskan bintang", true) -> 22
                stage.contains("Mengoreksi posisi", true) -> 14
                else -> 8
            }
            processingProgressBar.progress = base + ratio * span / 100
        } else {
            processingProgressBar.progress = when {
                stage.contains("integrasi", true) || stage.contains("Menggabungkan", true) -> 88
                stage.contains("noise", true) -> 92
                stage.contains("Mengekspor", true) || stage.contains("Menyimpan TIFF", true) -> 96
                stage.contains("JPEG", true) -> 98
                else -> processingProgressBar.progress.coerceAtLeast(1)
            }
        }
        processingPercent.text = processingProgressBar.progress.toString() + "% • RUNNING"
        if (::homeProcessingStatus.isInitialized) homeProcessingStatus.text = stage
        if (::homeProcessingSpinner.isInitialized) homeProcessingSpinner.visibility = android.view.View.VISIBLE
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
        processingLogEntries.clear()
        lastProcessingStage = ""
        processingProgressBar.progress = 0
        processingProgressBar.isIndeterminate = true
        processingPercent.text = "STARTING"
        if (::homeProcessingSpinner.isInitialized) homeProcessingSpinner.visibility = android.view.View.VISIBLE
        if (::homeProcessingStatus.isInitialized) homeProcessingStatus.text = "Stacking dimulai · ${lightFrames.size} LIGHT frame"
        appendProcessingLog("Stacking dimulai; " + lightFrames.size + " LIGHT frame; method=" + method)
        sessionPrefs.edit().putBoolean("stacking_active", true).apply()
        process16Button.isEnabled = true
        process16Button.text = "CANCEL PROCESSING"

        inspectionStatus.text =
            "STARFORGE 16-bit stacking started..."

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
                        if (!isFinishing && !isDestroyed) {
                            inspectionStatus.text = stage
                            updateProcessingStage(stage)
                        }
                    }
                },
                outputTreeUri = outputFolderUri
                )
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

                inspectionStatus.text = "16-bit stacking result: $result"
                if (result.startsWith("OK|")) {
                    processingProgressBar.isIndeterminate = false
                    processingProgressBar.progress = 100
                    processingPercent.text = "100% • COMPLETE"
                    if (::homeProcessingSpinner.isInitialized) homeProcessingSpinner.visibility = android.view.View.GONE
                    appendProcessingLog("Stacking selesai; hasil 16-bit berhasil dibuat.")
                } else {
                    processingProgressBar.isIndeterminate = false
                    processingPercent.text = if (result.contains("dibatalkan", true)) "CANCELLED" else "FAILED"
                    if (::homeProcessingSpinner.isInitialized) homeProcessingSpinner.visibility = android.view.View.GONE
                    appendProcessingLog("ERROR • " + result.removePrefix("ERROR|"))
                }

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
        homeFrameCounts[type]?.text = list.size.toString()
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
        engineStatus.text = try {
            NativeBridge.engineStatus()
        } catch (_: UnsatisfiedLinkError) {
            "Native library unavailable"
        } catch (_: Exception) {
            "Native core unavailable"
        }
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
            setPadding(dp(13), dp(12), dp(13), dp(12))
            background = rounded(panel, 13)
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
            background = rounded(color, 12)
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
