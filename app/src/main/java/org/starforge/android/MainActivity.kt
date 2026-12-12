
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
import android.widget.ScrollView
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

    private var selectedStackingMethod =
        RgbStackingManager.METHOD_AVERAGE

    private val inspectionExecutor = Executors.newSingleThreadExecutor()

    private val bg = Color.rgb(8, 11, 16)
    private val panel = Color.rgb(26, 29, 36)
    private val accent = Color.rgb(160, 166, 184)
    private val white = Color.WHITE
    private val muted = Color.rgb(176, 182, 193)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        buildWorkspace()
        updateEngineStatus()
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
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(9))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.starforge_logo)
            contentDescription = "STARFORGE galaxy logo"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        header.addView(logo, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            marginEnd = dp(11)
        })
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(label("STARFORGE", 22f, white, true))
        brand.addView(label("ASTROPHOTOGRAPHY STACKING", 9f, muted, true), margin(0, 2, 0, 0))
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(label("16-BIT  •  NATIVE", 9f, accent, true).apply {
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = rounded(Color.rgb(35, 38, 46), 18)
        })
        root.addView(header)

        val pages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(3), dp(12), dp(6))
        }
        val pageViews = mutableListOf<ScrollView>()
        fun page(): Pair<ScrollView, LinearLayout> {
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(4), 0, dp(12))
            }
            val scroll = ScrollView(this).apply {
                isFillViewport = true
                clipToPadding = false
                addView(body)
            }
            pageViews.add(scroll)
            pages.addView(scroll, LinearLayout.LayoutParams(-1, -1))
            return scroll to body
        }

        // HOME / SESSION OVERVIEW
        val (_, home) = page()
        val hero = card().apply {
            setPadding(dp(15), dp(14), dp(15), dp(14))
            background = rounded(panel, 16)
        }
        hero.addView(label("ASTROPHOTOGRAPHY  /  STACKING SESSION", 9f, accent, true))
        hero.addView(label("Turn frames into\na deeper sky.", 28f, white, true), margin(0, 8, 0, 6))
        hero.addView(label("A focused workspace for RAW lights, calibration and high-bit-depth integration.", 11f, muted, false))
        totalCount = label("0 FRAMES LOADED", 11f, white, true)
        hero.addView(totalCount, margin(0, 12, 0, 0))
        home.addView(hero, margin(0, 0, 0, 10))

        home.addView(sectionTitle("WORKSPACE"))
        val quick = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val frameQuick = card().apply {
            addView(label("01  /  FRAMES", 9f, accent, true))
            addView(label("LIGHT + CALIBRATION", 12f, white, true), margin(0, 7, 0, 0))
            addView(label("Manage source files", 10f, muted, false), margin(0, 3, 0, 0))
            setOnClickListener { showPage(1, pageViews) }
        }
        val processQuick = card().apply {
            addView(label("02  /  PROCESSING", 9f, accent, true))
            addView(label("16-BIT STACK", 12f, white, true), margin(0, 7, 0, 0))
            addView(label("Register and integrate", 10f, muted, false), margin(0, 3, 0, 0))
            setOnClickListener { showPage(2, pageViews) }
        }
        quick.addView(frameQuick, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        quick.addView(processQuick, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        home.addView(quick, margin(0, 0, 0, 15))
        home.addView(sectionTitle("ENGINE STATUS"))
        val statusCard = card()
        engineStatus = label("Checking native core…", 13f, white, true)
        statusCard.addView(engineStatus)
        statusCard.addView(label("RAW conversion  •  Calibration  •  Star registration  •  16-bit integration", 11f, muted, false), margin(0, 7, 0, 0))
        home.addView(statusCard)

        // FRAMES
        val (_, framePage) = page()
        framePage.addView(actionButton("←  BACK TO OVERVIEW", Color.rgb(45, 48, 57)).apply {
            setOnClickListener { showPage(0, pageViews) }
        }, margin(0, 0, 0, 12))
        framePage.addView(label("Frame library", 24f, white, true))
        framePage.addView(label("Keep each frame class in its own compact tray. Lists are capped in height; add or remove batches without a long page.", 11f, muted, false), margin(0, 5, 0, 13))
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        FrameType.values().forEachIndexed { index, type ->
            if (index % 2 == 0) grid.addView(LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL })
            val row = grid.getChildAt(grid.childCount - 1) as LinearLayout
            val lp = LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index % 2 == 0) marginEnd = dp(5) else marginStart = dp(5)
                bottomMargin = dp(10)
            }
            row.addView(createFrameCard(type), lp)
        }
        framePage.addView(grid)

        // PROCESSING
        val (_, processPage) = page()
        processPage.addView(actionButton("←  BACK TO OVERVIEW", Color.rgb(45, 48, 57)).apply {
            setOnClickListener { showPage(0, pageViews) }
        }, margin(0, 0, 0, 12))
        processPage.addView(label("Processing studio", 24f, white, true))
        processPage.addView(label("Configure integration, then run the native 16-bit pipeline.", 11f, muted, false), margin(0, 5, 0, 13))
        val profile = card()
        profile.addView(label("INTEGRATION METHOD", 10f, accent, true))
        profile.addView(label("Choose how outliers and signal samples are combined.", 11f, muted, false), margin(0, 5, 0, 9))
        val methods = listOf("Average", "Median", "Sigma Clipping", "Kappa-Sigma Clipping", "Median Kappa-Sigma")
        stackingMethodSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, methods).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(0)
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
                    selectedStackingMethod = RgbStackingManager.METHOD_AVERAGE
                }
            }
        }
        profile.addView(stackingMethodSpinner)
        profile.addView(label("CALIBRATION", 10f, accent, true), margin(0, 15, 0, 0))
        profile.addView(label("Calibration is optional: stack LIGHT frames on their own. Add DARK or BIAS when available. FLAT correction requires matching BIAS frames.", 11f, muted, false), margin(0, 5, 0, 0))
        processPage.addView(profile, margin(0, 0, 0, 12))

        val outputCard = card()
        outputCard.addView(label("OUTPUT DESTINATION", 10f, accent, true))
        outputCard.addView(label("Pilih folder tujuan ekspor. STARFORGE akan menyimpan FITS/TIFF langsung ke folder ini.", 11f, muted, false), margin(0, 5, 0, 0))
        outputFolderStatus = label("Folder default: Pictures/STARFORGE", 12f, white, true)
        outputCard.addView(outputFolderStatus, margin(0, 9, 0, 0))
        outputCard.addView(actionButton("CHOOSE OUTPUT FOLDER", Color.rgb(55, 58, 68)).apply {
            setOnClickListener { chooseOutputFolder() }
        }, margin(0, 10, 0, 0))
        outputCard.addView(actionButton("USE DEFAULT PICTURES FOLDER", Color.rgb(45, 48, 57)).apply {
            setOnClickListener {
                outputPrefs.edit().remove("tree_uri").apply()
                updateOutputFolderStatus()
                Toast.makeText(this@MainActivity, "Output kembali ke Pictures/STARFORGE", Toast.LENGTH_LONG).show()
            }
        }, margin(0, 7, 0, 0))
        processPage.addView(outputCard, margin(0, 0, 0, 12))
        val engineCard = card()
        engineCard.addView(label("NATIVE 16-BIT ENGINE", 10f, accent, true))
        engineCard.addView(label("Registration + calibration + pixel integration", 13f, white, true), margin(0, 6, 0, 0))
        inspectionStatus = label("Ready. Add at least two LIGHT frames.", 11f, muted, false)
        engineCard.addView(inspectionStatus, margin(0, 6, 0, 0))
        process16Button = actionButton("START 16-BIT INTEGRATION  →", Color.rgb(160, 166, 184))
        process16Button.setOnClickListener { start16BitStacking() }
        engineCard.addView(process16Button, margin(0, 15, 0, 0))
        processButton = actionButton("LEGACY DNG STACK", Color.rgb(55, 58, 68))
        processButton.setOnClickListener { startStacking() }
        engineCard.addView(processButton, margin(0, 8, 0, 0))
        processPage.addView(engineCard, margin(0, 0, 0, 12))

        // LIVE STACKING — progressive preview from the imported LIGHT sequence.
        val liveCard = card()
        liveCard.addView(label("LIVE STACKING", 10f, accent, true))
        liveCard.addView(label("Progressive sky preview", 16f, white, true), margin(0, 6, 0, 0))
        liveCard.addView(
            label("STARFORGE menyelaraskan frame LIGHT, lalu memperbarui preview secara bertahap saat jumlah frame yang digabung bertambah. Gunakan minimal dua frame.", 11f, muted, false),
            margin(0, 5, 0, 0)
        )
        val liveStatus = label("Ready • menunggu frame LIGHT", 11f, muted, true)
        liveCard.addView(liveStatus, margin(0, 10, 0, 0))
        val liveButton = actionButton("START PROGRESSIVE STACKING", accent)
        liveButton.setOnClickListener { startLiveStacking(liveButton, liveStatus) }
        liveCard.addView(liveButton, margin(0, 12, 0, 0))
        processPage.addView(liveCard)

        // TOOLS / DIAGNOSTICS
        val (_, toolsPage) = page()
        toolsPage.addView(label("Diagnostics", 24f, white, true))
        toolsPage.addView(label("File validation and RAW decoder tools. These are separated from the main stacking workflow.", 11f, muted, false), margin(0, 5, 0, 13))
        val inspector = card()
        inspectionResults = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val inspectButton = actionButton("VALIDATE ALL IMPORTED FILES", Color.rgb(55, 58, 68))
        inspectButton.setOnClickListener { inspectAllFrames() }
        inspector.addView(inspectButton)
        val decodeButton = actionButton("DECODE FIRST DNG", Color.rgb(55, 58, 68))
        decodeButton.setOnClickListener { decodeFirstDng() }
        inspector.addView(decodeButton, margin(0, 7, 0, 0))
        val demosaicButton = actionButton("DEVELOP FIRST DNG TO RGB", Color.rgb(55, 58, 68))
        demosaicButton.setOnClickListener { demosaicFirstDng() }
        inspector.addView(demosaicButton, margin(0, 7, 0, 0))
        inspector.addView(inspectionResults, margin(0, 12, 0, 0))
        toolsPage.addView(inspector)

        root.addView(pages, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(5), dp(6), dp(6))
            setBackgroundColor(Color.rgb(15, 17, 22))
        }
        val navLabels = listOf("Overview", "Frames", "Process", "Tools")
        navLabels.forEachIndexed { index, name ->
            val item = TextView(this).apply {
                text = name
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(if (index == 0) white else muted)
                setPadding(dp(4), dp(13), dp(4), dp(13))
                background = if (index == 0) rounded(Color.rgb(55, 58, 70), 12) else rounded(Color.TRANSPARENT, 12)
                setOnClickListener {
                    showPage(index, pageViews)
                    for (i in navLabels.indices) {
                        val child = nav.getChildAt(i) as TextView
                        child.setTextColor(if (i == index) white else muted)
                        child.background = rounded(if (i == index) Color.rgb(55, 58, 70) else Color.TRANSPARENT, 12)
                    }
                }
            }
            nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }
        root.addView(nav)
        setContentView(root)
        showPage(0, pageViews)
        updateOutputFolderStatus()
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
                    val outputPath = result.split("|").getOrNull(3)

                    if (!outputPath.isNullOrBlank()) {
                        val stackedFile = File(outputPath)
                        StackPreviewDialog.show(this@MainActivity, stackedFile)
                        inspectionStatus.text = "Stack selesai. Menyimpan file hasil…"
                        inspectionExecutor.execute {
                            try {
                                publishOutput(stackedFile.absolutePath, "application/x-portable-pixmap")
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        inspectionStatus.text = "Hasil PPM tersimpan • " +
                                            if (outputFolderUri == null) "Pictures/STARFORGE" else "folder pilihan"
                                        Toast.makeText(this@MainActivity, inspectionStatus.text, Toast.LENGTH_LONG).show()
                                    }
                                }
                            } catch (error: Exception) {
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        inspectionStatus.text = "Gagal menyimpan hasil: " + (error.message ?: "kesalahan I/O")
                                        Toast.makeText(this@MainActivity, inspectionStatus.text, Toast.LENGTH_LONG).show()
                                    }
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

        process16Button.isEnabled = false
        process16Button.text = "PROCESSING 16-BIT..."

        inspectionStatus.text =
            "STARFORGE 16-bit stacking started..."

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
                        if (!isFinishing && !isDestroyed) inspectionStatus.text = stage
                    }
                }
            )

            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }

                process16Button.isEnabled = true
                process16Button.text = "STACK 16-BIT"

                inspectionStatus.text =
                    "16-bit stacking result: $result"

                if (result.startsWith("OK|")) {
                    val outputPath = result.split("|").getOrNull(3)
                    if (!outputPath.isNullOrBlank()) {
                        Stack16PreviewDialog.show(this@MainActivity, File(outputPath))
                    }
                    val fitsPath = Regex("""FITS:([^|]+)""").find(result)?.groupValues?.getOrNull(1)
                    val tiffPath = Regex("""TIFF:([^|]+)""").find(result)?.groupValues?.getOrNull(1)
                    // The processing files intentionally live in app cache. Publish the
                    // user-facing exports automatically so they are actually visible in
                    // Pictures/STARFORGE without requiring a second manual save step.
                    if (!fitsPath.isNullOrBlank() || !tiffPath.isNullOrBlank()) {
                        inspectionStatus.text = "Stack selesai. Menyimpan hasil ke Pictures/STARFORGE…"
                        inspectionExecutor.execute {
                            val published = mutableListOf<String>()
                            val failures = mutableListOf<String>()
                            if (!tiffPath.isNullOrBlank()) {
                                try {
                                    publishOutput(tiffPath, "image/tiff")
                                    published.add("TIFF")
                                } catch (error: Exception) {
                                    failures.add("TIFF: " + (error.message ?: "gagal disimpan"))
                                }
                            }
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
        if (fitsPath.isNullOrBlank() && tiffPath.isNullOrBlank()) {
            status.text = "Live stack selesai, tetapi file ekspor tidak ditemukan."
            return
        }
        status.text = "Live stack selesai • menyimpan hasil…"
        inspectionExecutor.execute {
            val saved = mutableListOf<String>()
            val errors = mutableListOf<String>()
            if (!tiffPath.isNullOrBlank()) {
                try { publishOutput(tiffPath, "image/tiff"); saved.add("TIFF") }
                catch (e: Exception) { errors.add("TIFF: " + (e.message ?: "gagal")) }
            }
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
                }
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                button.isEnabled = true
                button.text = "START LIVE STACKING  ✦"
                if (result.startsWith("OK|")) {
                    status.text = "Live stack complete • ${lightFrames.size} source frames"
                    LiveStackPreviewDialog.finish(this@MainActivity, "Integration complete • final 16-bit result ready")
                    val outputPath = result.split("|").getOrNull(3)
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

        header.addView(
            label(type.title, 16f, white, true),
            LinearLayout.LayoutParams(0, dp(36), 1f)
        )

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

        list.add(uri)
    }

    private fun removeFrame(type: FrameType, uri: Uri) {
        frames[type]?.remove(uri)
        saveFrames()
        updateFrameList(type)
        updateTotalCount()
    }

    // Frame selections are intentionally session-only. Nothing is persisted.
    private fun saveFrames() = Unit

    private fun updateFrameList(type: FrameType) {
        val list = frames[type] ?: return
        val container = frameLists[type] ?: return

        container.removeAllViews()
        frameCounts[type]?.text = "${list.size} files"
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
