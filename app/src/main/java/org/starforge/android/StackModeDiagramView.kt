package org.starforge.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * Compact DSS-inspired framing diagram. It is illustrative only; the active
 * Intersection diagram matches the crop currently produced by the 16-bit workflow.
 */
class StackModeDiagramView(context: Context, private val mode: Mode) : View(context) {
    enum class Mode { STANDARD, MOSAIC, INTERSECTION, CUSTOM }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.6f }
    private val frameColor = 0xFFD5D9E2.toInt()
    private val resultColor = 0xFF9DA5BA.toInt()
    private val skyColor = 0xFF10141D.toInt()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val sx = width / 112f
        val sy = height / 76f
        canvas.save()
        canvas.scale(sx, sy)
        paint.style = Paint.Style.FILL
        paint.color = skyColor
        canvas.drawRoundRect(RectF(0f, 0f, 112f, 76f), 7f, 7f, paint)

        // Small fixed star field, intentionally subtle.
        paint.color = 0xFF778196.toInt()
        val stars = arrayOf(
            9f to 12f, 22f to 58f, 35f to 18f, 47f to 64f, 61f to 10f,
            73f to 55f, 88f to 14f, 101f to 62f, 16f to 36f, 96f to 39f
        )
        stars.forEach { canvas.drawCircle(it.first, it.second, 0.8f, paint) }

        fun frame(cx: Float, cy: Float, w: Float, h: Float, angle: Float) {
            canvas.save()
            canvas.rotate(angle, cx, cy)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.4f
            paint.color = frameColor
            canvas.drawRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, paint)
            canvas.restore()
        }
        frame(44f, 39f, 62f, 42f, -7f)
        frame(64f, 34f, 62f, 42f, 6f)
        frame(56f, 43f, 62f, 42f, -2f)

        val result = when (mode) {
            Mode.STANDARD -> RectF(25f, 18f, 87f, 60f)
            Mode.MOSAIC -> RectF(12f, 12f, 101f, 65f)
            Mode.INTERSECTION -> RectF(39f, 27f, 73f, 51f)
            Mode.CUSTOM -> RectF(32f, 22f, 80f, 55f)
        }
        paint.style = Paint.Style.FILL
        paint.color = 0x339DA5BA
        canvas.drawRect(result, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = resultColor
        canvas.drawRect(result, paint)
        canvas.restore()
    }
}
