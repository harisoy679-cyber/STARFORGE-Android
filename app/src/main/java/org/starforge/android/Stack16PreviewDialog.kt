
package org.starforge.android

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.net.Uri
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

object Stack16PreviewDialog {

    private val executor = Executors.newSingleThreadExecutor()

    fun show(activity: Activity, imageFile: File, outputTreeUri: Uri? = null) {
        if (!imageFile.exists()) return

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 20, 20, 20)
            setBackgroundColor(Color.rgb(15, 20, 32))
        }

        val title = TextView(activity).apply {
            text = "16-BIT STACKED IMAGE"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val status = TextView(activity).apply {
            text = "Loading 16-bit preview..."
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
                bottomMargin = 8
            }
        )

        container.addView(progress)

        container.addView(
            imageView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                320
            )
        )

        val dialog = AlertDialog.Builder(activity)
            .setView(container)
            .setPositiveButton("CLOSE", null)
            .setNeutralButton("SAVE TIFF 16-BIT", null)
            .create()

        dialog.setOnDismissListener {
            // The full-resolution PPM is a temporary preview/master copy.
            // The permanent TIFF and FITS exports have already been published.
            if (imageFile.name.startsWith("STARFORGE_Stacked16_")) imageFile.delete()
        }
        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            .setOnClickListener {

                if (!imageFile.exists()) {
                    status.text = "Stacked image file not found"
                    return@setOnClickListener
                }

                val saveButton =
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)

                saveButton.isEnabled = false
                saveButton.text = "SAVING..."

                status.text = "Exporting original 16-bit TIFF..."

                executor.execute {
                    val result = Tiff16Exporter.saveToGallery(
                        activity,
                        imageFile,
                        outputTreeUri
                    )

                    activity.runOnUiThread {
                        if (activity.isFinishing ||
                            activity.isDestroyed ||
                            !dialog.isShowing
                        ) {
                            return@runOnUiThread
                        }

                        saveButton.isEnabled = true
                        saveButton.text = "SAVE TIFF 16-BIT"

                        if (result.isSuccess) {
                            val location = result.getOrThrow()

                            status.text = "16-bit TIFF saved successfully"

                            Toast.makeText(
                                activity,
                                "Saved to $location",
                                Toast.LENGTH_LONG
                            ).show()

                        } else {
                            val message =
                                result.exceptionOrNull()?.message
                                    ?: "TIFF export failed"

                            status.text = message

                            Toast.makeText(
                                activity,
                                message,
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }

        executor.execute {
            val bitmap = Ppm16PreviewLoader.load(imageFile)

            activity.runOnUiThread {
                if (activity.isFinishing ||
                    activity.isDestroyed ||
                    !dialog.isShowing
                ) {
                    bitmap?.recycle()
                    return@runOnUiThread
                }

                progress.visibility = View.GONE

                if (bitmap != null) {
                    imageView.setImageBitmap(bitmap)
                    status.text = "16-bit preview loaded"
                } else {
                    status.text = "Unable to load 16-bit preview"
                }
            }
        }
    }
}
