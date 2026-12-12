package org.starforge.android

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/** A single updating preview surface for progressive live integration. */
object LiveStackPreviewDialog {
    private val loader = Executors.newSingleThreadExecutor()
    @Volatile private var dialog: AlertDialog? = null
    @Volatile private var image: ImageView? = null
    @Volatile private var status: TextView? = null
    @Volatile private var currentBitmap: Bitmap? = null

    fun show(activity: Activity) {
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            dismiss()
            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(18, 18, 18, 18)
                setBackgroundColor(Color.rgb(15, 20, 32))
            }
            val heading = TextView(activity).apply {
                text = "LIVE STACKING PREVIEW"
                textSize = 16f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            }
            val state = TextView(activity).apply {
                text = "Preparing aligned frames…"
                textSize = 12f
                setTextColor(Color.LTGRAY)
                gravity = Gravity.CENTER
            }
            val preview = ImageView(activity).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = ColorDrawable(Color.BLACK)
            }
            root.addView(heading)
            root.addView(state, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = 10
                bottomMargin = 10
            })
            root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f).apply {
                height = 360
            })
            val created = AlertDialog.Builder(activity)
                .setView(root)
                .setNegativeButton("CLOSE", null)
                .create()
            created.setOnDismissListener {
                currentBitmap?.recycle()
                currentBitmap = null
                if (dialog === created) {
                    dialog = null
                    image = null
                    status = null
                }
            }
            dialog = created
            image = preview
            status = state
            created.show()
            created.window?.setLayout(
                (activity.resources.displayMetrics.widthPixels * 0.92f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    fun update(activity: Activity, file: File, count: Int, total: Int) {
        // Decode while the temporary preview file is still guaranteed to exist:
        // the workflow replaces/deletes it as the next integration milestone starts.
        val bitmap = Ppm16PreviewLoader.load(file) ?: return
        activity.runOnUiThread {
            val target = image
            val active = dialog
            if (activity.isFinishing || activity.isDestroyed || active?.isShowing != true || target == null) {
                bitmap.recycle()
                return@runOnUiThread
            }
            val old = currentBitmap
            currentBitmap = bitmap
            target.setImageBitmap(bitmap)
            status?.text = "Preview updated • $count / $total aligned LIGHT frames"
            if (old != null && old !== bitmap && !old.isRecycled) old.recycle()
        }
    }

    fun finish(activity: Activity, message: String) {
        activity.runOnUiThread {
            if (dialog?.isShowing == true) {
                status?.text = message
            }
        }
    }

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
        image = null
        status = null
    }
}
