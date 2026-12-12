package org.starforge.android

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Modern, actual Camera2 sensor preview (not a generated still-image preview). */
class CameraLiveViewDialog(private val activity: Activity) {
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private lateinit var texture: TextureView
    private lateinit var status: TextView
    private var dialog: Dialog? = null

    fun show() {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 18, 20, 18)
            setBackgroundColor(Color.rgb(8, 13, 25))
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(activity).apply {
            text = "STARFORGE  /  LIVE VIEW"
            textSize = 16f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        status = TextView(activity).apply {
            text = "Connecting to camera…"
            textSize = 11f
            setTextColor(Color.rgb(143, 222, 195))
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(TextView(activity).apply {
            text = "SENSOR PREVIEW"
            textSize = 9f
            setTextColor(Color.rgb(143, 222, 195))
        })
        texture = TextureView(activity).apply {
            surfaceTextureListener = surfaceListener
        }
        val footer = TextView(activity).apply {
            text = "Camera preview • 4:3 framing • exposure controlled by camera driver"
            textSize = 11f
            setTextColor(Color.LTGRAY)
        }
        val close = Button(activity).apply {
            text = "CLOSE LIVE VIEW"
            setOnClickListener { dialog?.dismiss() }
        }
        root.addView(header)
        root.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })
        root.addView(texture, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = 12
            bottomMargin = 12
        })
        root.addView(footer)
        root.addView(close)
        dialog = Dialog(activity).apply {
            setContentView(root)
            setOnDismissListener { closeCamera() }
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            show()
            window?.setLayout(
                (activity.resources.displayMetrics.widthPixels * 0.96f).toInt(),
                (activity.resources.displayMetrics.heightPixels * 0.88f).toInt()
            )
        }
        startThread()
        if (texture.isAvailable) openCamera()
    }

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            openCamera()
        }
        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    }

    private fun startThread() {
        if (thread != null) return
        thread = HandlerThread("StarforgeCameraPreview").also {
            it.start()
            handler = Handler(it.looper)
        }
    }

    private fun openCamera() {
        if (!texture.isAvailable || activity.isFinishing || activity.isDestroyed) return
        if (activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            status.text = "Camera permission required"
            return
        }
        try {
            val manager = activity.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = manager.cameraIdList.firstOrNull { cameraId ->
                manager.getCameraCharacteristics(cameraId)
                    .get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) ==
                    android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
                ?: throw IllegalStateException("No camera available")
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    createPreview(device)
                }
                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    if (camera === device) camera = null
                    status.text = "Camera disconnected"
                }
                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    if (camera === device) camera = null
                    status.text = "Camera error ($error)"
                }
            }, handler)
        } catch (e: Exception) {
            status.text = "Cannot start camera: ${e.message ?: "unknown error"}"
        }
    }

    private fun createPreview(device: CameraDevice) {
        val surfaceTexture = texture.surfaceTexture ?: return
        val width = 1280
        val height = 960
        surfaceTexture.setDefaultBufferSize(width, height)
        val surface = Surface(surfaceTexture)
        try {
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            }
            device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (camera !== device) {
                        configured.close()
                        surface.release()
                        return
                    }
                    session = configured
                    try {
                        configured.setRepeatingRequest(request.build(), null, handler)
                        activity.runOnUiThread { status.text = "LIVE • camera sensor connected" }
                    } catch (e: Exception) {
                        activity.runOnUiThread { status.text = "Preview failed: ${e.message}" }
                    }
                }
                override fun onConfigureFailed(configured: CameraCaptureSession) {
                    activity.runOnUiThread { status.text = "Camera preview configuration failed" }
                    configured.close()
                    surface.release()
                }
            }, handler)
        } catch (e: Exception) {
            surface.release()
            activity.runOnUiThread { status.text = "Preview error: ${e.message}" }
        }
    }

    private fun closeCamera() {
        try { session?.stopRepeating() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { camera?.close() } catch (_: Exception) {}
        camera = null
        thread?.quitSafely()
        try { thread?.join(500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        thread = null
        handler = null
    }
}
