
package org.starforge.android

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

object StackPreviewDialog {

    private val executor = Executors.newSingleThreadExecutor()

    fun show(
        activity: Activity,
        imageFile: File
    ) {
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
            .setPositiveButton("CLOSE", null)
            .create()

        dialog.show()

        executor.execute {
            val bitmap = PpmPreviewLoader.load(imageFile)

            activity.runOnUiThread {
                if (activity.isFinishing ||
                    activity.isDestroyed ||
                    !dialog.isShowing) {
                    bitmap?.recycle()
                    return@runOnUiThread
                }

                progress.visibility = android.view.View.GONE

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
