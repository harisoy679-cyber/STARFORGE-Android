
package org.starforge.android

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

object StackPreviewDialog {

    private val executor = Executors.newSingleThreadExecutor()

    fun show(activity: Activity, imageFile: File) {
        if (!imageFile.exists()) return

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 20, 20, 20)
            setBackgroundColor(Color.rgb(15, 20, 32))
        }

        val title = TextView(activity).apply {
            text = "STACKED IMAGE PREVIEW"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val status = TextView(activity).apply {
            text = "Loading image..."
            textSize = 12f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }

        val progress = ProgressBar(activity)

        val imageView = ImageView(activity).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = ColorDrawable(Color.BLACK)
        }

        container.addView(title)

        container.addView(
            status,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 12
                bottomMargin = 12
            }
        )

        container.addView(
            progress,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER
            }
        )

        container.addView(
            imageView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                320
            )
        )

        val dialog = AlertDialog.Builder(activity)
            .setView(container)
            .setNegativeButton("SAVE JPEG", null)
            .setNeutralButton("SAVE PNG", null)
            .setPositiveButton("CLOSE", null)
            .create()

        dialog.show()

        fun exportImage(format: ImageExportManager.Format) {
            status.text = "Preparing full-resolution image..."
            progress.visibility = View.VISIBLE

            executor.execute {
                var fullBitmap: Bitmap? = null

                try {
                    fullBitmap = PpmPreviewLoader.load(
                        imageFile,
                        Int.MAX_VALUE
                    )

                    if (fullBitmap == null) {
                        activity.runOnUiThread {
                            if (dialog.isShowing) {
                                progress.visibility = View.GONE
                                status.text = "Unable to read original image"
                            }
                        }
                        return@execute
                    }

                    val result = ImageExportManager.saveToGallery(
                        activity,
                        fullBitmap,
                        format
                    )

                    activity.runOnUiThread {
                        if (activity.isFinishing ||
                            activity.isDestroyed ||
                            !dialog.isShowing) {
                            return@runOnUiThread
                        }

                        progress.visibility = View.GONE

                        result.onSuccess { fileName ->
                            status.text = "Saved: $fileName"

                            Toast.makeText(
                                activity,
                                "Image saved to Pictures/STARFORGE",
                                Toast.LENGTH_LONG
                            ).show()
                        }.onFailure { error ->
                            status.text =
                                "Export failed: ${error.message}"
                        }
                    }

                } catch (error: OutOfMemoryError) {
                    activity.runOnUiThread {
                        if (dialog.isShowing) {
                            progress.visibility = View.GONE
                            status.text =
                                "Not enough memory to export full resolution"
                        }
                    }
                } catch (error: Exception) {
                    activity.runOnUiThread {
                        if (dialog.isShowing) {
                            progress.visibility = View.GONE
                            status.text =
                                "Export failed: ${error.message}"
                        }
                    }
                } finally {
                    fullBitmap?.recycle()
                }
            }
        }

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            exportImage(ImageExportManager.Format.PNG)
        }

        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            exportImage(ImageExportManager.Format.JPEG)
        }

        executor.execute {
            val bitmap = PpmPreviewLoader.load(imageFile)

            activity.runOnUiThread {
                if (activity.isFinishing ||
                    activity.isDestroyed ||
                    !dialog.isShowing) {
                    bitmap?.recycle()
                    return@runOnUiThread
                }

                progress.visibility = View.GONE

                if (bitmap != null) {
                    imageView.setImageBitmap(bitmap)
                    status.text = "Preview loaded successfully"
                } else {
                    status.text = "Unable to load preview image"
                }
            }
        }
    }
}
