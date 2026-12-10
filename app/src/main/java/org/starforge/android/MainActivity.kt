
package org.starforge.android

import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var frameList: LinearLayout
    private lateinit var frameCount: TextView
    private lateinit var engineStatus: TextView

    private val selectedFrames = mutableListOf<Uri>()

    private val bg = Color.rgb(10, 14, 25)
    private val panel = Color.rgb(22, 29, 45)
    private val accent = Color.rgb(104, 155, 255)
    private val white = Color.WHITE
    private val muted = Color.rgb(160, 173, 195)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(32))
        }

        scroll.addView(root)

        // HEADER
        root.addView(label(
            "STARFORGE",
            29f,
            white,
            true
        ))

        root.addView(label(
            "DEEP SKY IMAGE PROCESSING",
            11f,
            accent,
            true
        ), margin(0, 4, 0, 24))

        // PROJECT CARD
        val project = card()

        project.addView(label(
            "ASTROPHOTOGRAPHY PROJECT",
            11f,
            muted,
            true
        ))

        project.addView(label(
            "New stacking session",
            21f,
            white,
            true
        ), margin(0, 10, 0, 5))

        project.addView(label(
            "Import your astronomical images and prepare them for stacking.",
            13f,
            muted,
            false
        ))

        root.addView(project, margin(0, 0, 0, 18))

        // FRAME SECTION
        root.addView(sectionTitle("IMAGE FRAMES"))

        val frames = card()

        frameCount = label(
            "0 images selected",
            13f,
            muted,
            false
        )

        frames.addView(frameCount)

        frameList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        frames.addView(frameList, margin(0, 12, 0, 12))

        val importButton = actionButton(
            "+  Import images",
            accent
        )

        importButton.setOnClickListener {
            openImagePicker()
        }

        frames.addView(importButton)

        root.addView(frames, margin(0, 0, 0, 20))

        // STACKING SETTINGS
        root.addView(sectionTitle("STACKING SETTINGS"))

        val settings = card()

        settings.addView(label(
            "Stacking method",
            13f,
            muted,
            true
        ))

        settings.addView(label(
            "Average",
            17f,
            white,
            true
        ), margin(0, 7, 0, 15))

        settings.addView(label(
            "Calibration frames",
            13f,
            muted,
            true
        ))

        settings.addView(label(
            "Dark  •  Flat  •  Bias",
            15f,
            white,
            false
        ), margin(0, 7, 0, 0))

        root.addView(settings, margin(0, 0, 0, 20))

        // ENGINE STATUS
        root.addView(sectionTitle("NATIVE ENGINE"))

        val engine = card()

        engineStatus = label(
            "Checking native core...",
            13f,
            muted,
            false
        )

        engine.addView(engineStatus)

        engine.addView(label(
            "DSS processing integration is still under development.",
            12f,
            muted,
            false
        ), margin(0, 9, 0, 0))

        root.addView(engine, margin(0, 0, 0, 20))

        // PROCESS BUTTON
        val processButton = actionButton(
            "STACK IMAGES",
            Color.rgb(49, 67, 96)
        )

        processButton.setOnClickListener {
            Toast.makeText(
                this,
                "DSS processing engine is not integrated yet.",
                Toast.LENGTH_LONG
            ).show()
        }

        root.addView(processButton)

        root.addView(label(
            "STARFORGE  •  ANDROID",
            11f,
            muted,
            false
        ).apply {
            gravity = Gravity.CENTER
        }, margin(0, 24, 0, 0))

        setContentView(scroll)

        updateEngineStatus()
    }

    private fun openImagePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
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
        }

        startActivityForResult(intent, 1001)
    }

    @Deprecated("Legacy activity result API")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode != 1001 ||
            resultCode != RESULT_OK ||
            data == null
        ) return

        val clip = data.clipData

        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                addFrame(clip.getItemAt(i).uri)
            }
        } else {
            data.data?.let { addFrame(it) }
        }

        updateFrameList()
    }

    private fun addFrame(uri: Uri) {
        if (!selectedFrames.contains(uri)) {
            selectedFrames.add(uri)

            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
                // Some document providers do not support persistence.
            }
        }
    }

    private fun updateFrameList() {
        frameList.removeAllViews()

        frameCount.text =
            "${selectedFrames.size} images selected"

        selectedFrames.forEachIndexed { index, uri ->
            val name = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?: "Image ${index + 1}"

            frameList.addView(label(
                "${index + 1}. $name",
                12f,
                white,
                false
            ), margin(0, 5, 0, 5))
        }
    }

    private fun updateEngineStatus() {
        engineStatus.text = try {
            NativeBridge.engineStatus()
        } catch (e: Exception) {
            "Native core unavailable"
        } catch (e: UnsatisfiedLinkError) {
            "Native library could not be loaded"
        }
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
        return (value * resources.displayMetrics.density).toInt()
    }
}
