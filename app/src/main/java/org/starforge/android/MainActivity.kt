
package org.starforge.android

import android.app.Activity
import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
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

    private var selectedStackingMethod =
        RgbStackingManager.METHOD_AVERAGE

    private val inspectionExecutor = Executors.newSingleThreadExecutor()

    private val preferences by lazy {
        getSharedPreferences("starforge_frames", Context.MODE_PRIVATE)
    }

    private val bg = Color.rgb(8, 12, 23)
    private val panel = Color.rgb(19, 27, 43)
    private val accent = Color.rgb(126, 163, 255)
    private val white = Color.WHITE
    private val muted = Color.rgb(160, 173, 195)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadFrames()

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(36))
        }
        scroll.addView(root)

        // New STARFORGE workspace header
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(label("STARFORGE", 27f, white, true))
        brand.addView(label("DEEP-SKY WORKSPACE", 10f, accent, true), margin(0, 2, 0, 0))
        top.addView(brand, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val version = TextView(this).apply {
            text = "BETA  •  16-BIT"
            textSize = 10f
            setTextColor(Color.rgb(166, 190, 255))
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = rounded(Color.rgb(31, 48, 78), 20)
        }
        top.addView(version)
        root.addView(top, margin(0, 0, 0, 20))

        // Session hero panel
        val hero = card().apply {
            setPadding(dp(19), dp(20), dp(19), dp(19))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(29, 49, 83), Color.rgb(19, 28, 48), Color.rgb(35, 31, 67))
            ).apply { cornerRadius = dp(22).toFloat() }
        }
        hero.addView(label("ASTROPHOTOGRAPHY / IMAGE STACKING", 10f, Color.rgb(166, 190, 255), true))
        hero.addView(label("Build a cleaner\nnight sky.", 29f, white, true), margin(0, 10, 0, 8))
        hero.addView(label("Organize your LIGHT and calibration frames, then process them with the native 16-bit pipeline.", 13f, Color.rgb(198, 207, 225), false))
        val heroStats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        totalCount = label("0 FRAMES", 11f, white, true)
        heroStats.addView(totalCount, LinearLayout.LayoutParams(0, dp(38), 1f))
        val nativePill = label("NATIVE CORE", 10f, Color.rgb(148, 224, 197), true).apply {
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = rounded(Color.rgb(27, 66, 61), 18)
        }
        heroStats.addView(nativePill)
        hero.addView(heroStats, margin(0, 16, 0, 0))
        root.addView(hero, margin(0, 0, 0, 22))

        root.addView(sectionTitle("01  /  FRAME LIBRARY"))
        root.addView(label("Add your source exposures and calibration frames. Imported selections remain saved between sessions.", 12f, muted, false), margin(0, 0, 0, 12))
        val frameGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val frameRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        frameGrid.addView(frameRow)
        FrameType.values().forEachIndexed { index, type ->
            val frameCard = createFrameCard(type)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.setMargins(if (index % 2 == 0) 0 else dp(6), dp(4), if (index % 2 == 0) dp(6) else 0, dp(6))
            if (index % 2 == 0) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(frameCard, lp)
                frameGrid.addView(row)
            } else {
                (frameGrid.getChildAt(frameGrid.childCount - 1) as LinearLayout).addView(frameCard, lp)
            }
        }
        root.addView(frameGrid, margin(0, 0, 0, 20))

        root.addView(sectionTitle("02  /  PROCESSING PROFILE"))
        val settings = card()
        settings.addView(label("STACKING REJECTION", 10f, accent, true))
        settings.addView(label("Choose how pixel values from each exposure are combined.", 12f, muted, false), margin(0, 5, 0, 10))
        val methods = listOf("Average", "Median", "Sigma Clipping")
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
                        else -> RgbStackingManager.METHOD_AVERAGE
                    }
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {
                    selectedStackingMethod = RgbStackingManager.METHOD_AVERAGE
                }
            }
        }
        settings.addView(stackingMethodSpinner)
        val calibrationNote = label("CALIBRATION INPUTS   •   DARK / FLAT / BIAS", 10f, Color.rgb(181, 190, 210), true)
        settings.addView(calibrationNote, margin(0, 15, 0, 0))
        settings.addView(label("Calibration frames are applied by the current 16-bit workflow when supplied.", 12f, muted, false), margin(0, 5, 0, 0))
        root.addView(settings, margin(0, 0, 0, 20))

        root.addView(sectionTitle("03  /  RUN ENGINE"))
        val engine = card()
        engineStatus = label("Checking native core…", 13f, white, true)
        engine.addView(engineStatus)
        engine.addView(label("Current pipeline: RAW conversion, RGB calibration, and 16-bit stacking. Star registration and the remaining DSS processing modules are not yet integrated.", 12f, muted, false), margin(0, 7, 0, 0))
        process16Button = actionButton("RUN 16-BIT STACK  〉", Color.rgb(91, 78, 177))
        process16Button.setOnClickListener { start16BitStacking() }
        engine.addView(process16Button, margin(0, 16, 0, 0))
        processButton = actionButton("LEGACY DNG STACK", Color.rgb(42, 83, 126))
        processButton.setOnClickListener { startStacking() }
        engine.addView(processButton, margin(0, 8, 0, 0))
        root.addView(engine, margin(0, 0, 0, 20))

        root.addView(sectionTitle("04  /  FILE INSPECTOR"))
        val inspector = card()
        inspectionStatus = label("Ready. Import frames to begin.", 12f, muted, false)
        inspector.addView(inspectionStatus)
        val inspectButton = actionButton("INSPECT ALL FRAMES", Color.rgb(48, 91, 111))
        inspectButton.setOnClickListener { inspectAllFrames() }
        inspector.addView(inspectButton, margin(0, 12, 0, 0))
        val decodeButton = actionButton("DECODE FIRST DNG", Color.rgb(48, 91, 111))
        decodeButton.setOnClickListener { decodeFirstDng() }
        inspector.addView(decodeButton, margin(0, 7, 0, 0))
        val demosaicButton = actionButton("DEMOSAIC FIRST DNG", Color.rgb(48, 91, 111))
        demosaicButton.setOnClickListener { demosaicFirstDng() }
        inspector.addView(demosaicButton, margin(0, 7, 0, 0))
        inspectionResults = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inspector.addView(inspectionResults, margin(0, 10, 0, 0))
        root.addView(inspector)

        root.addView(label("STARFORGE  •  ANDROID ASTROPHOTOGRAPHY", 9f, muted, false).apply {
            gravity = Gravity.CENTER
        }, margin(0, 24, 0, 0))

        setContentView(scroll)
        updateEngineStatus()
        FrameType.values().forEach { updateFrameList(it) }
        updateTotalCount()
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
                        StackPreviewDialog.show(
                            this@MainActivity,
                            File(outputPath)
                        )
                    }
                }

                Toast.makeText(
                    this,
                    if (result.startsWith("OK|")) {
                        "STARFORGE stacking successful!"
                    } else {
                        result
                    },
                    Toast.LENGTH_LONG
                ).show()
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
            method == RgbStackingManager.METHOD_SIGMA_CLIPPING &&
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
                frames[FrameType.BIAS].orEmpty().toList()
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
                        Stack16PreviewDialog.show(
                            this@MainActivity,
                            File(outputPath)
                        )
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

        val permissionFlags =
            flags and Intent.FLAG_GRANT_READ_URI_PERMISSION

        try {
            contentResolver.takePersistableUriPermission(
                uri,
                permissionFlags
            )
        } catch (_: Exception) {
            // Keep URI if access remains available.
        }

        list.add(uri)
    }

    private fun removeFrame(type: FrameType, uri: Uri) {
        frames[type]?.remove(uri)
        saveFrames()
        updateFrameList(type)
        updateTotalCount()
    }

    private fun saveFrames() {
        val editor = preferences.edit()

        FrameType.values().forEach { type ->
            val array = JSONArray()

            frames[type]?.forEach { uri ->
                array.put(uri.toString())
            }

            editor.putString(type.name, array.toString())
        }

        editor.apply()
    }

    private fun loadFrames() {
        FrameType.values().forEach { type ->
            val stored = preferences.getString(type.name, null)
                ?: return@forEach

            try {
                val array = JSONArray(stored)
                val list = frames[type] ?: return@forEach

                for (i in 0 until array.length()) {
                    val uri = Uri.parse(array.getString(i))

                    val hasPermission =
                        contentResolver.persistedUriPermissions.any {
                            it.uri == uri && it.isReadPermission
                        }

                    if (hasPermission) {
                        list.add(uri)
                    }
                }
            } catch (_: Exception) {
                // Ignore invalid saved entries.
            }
        }

        saveFrames()
    }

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
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(panel, 18)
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
            background = rounded(color, 14)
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
