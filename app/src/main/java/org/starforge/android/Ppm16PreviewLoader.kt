package org.starforge.android

import android.graphics.Bitmap
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.pow

/**
 * Builds a display-only 8-bit preview from a linear 16-bit RGB stack.
 * The scientific PPM/FITS/TIFF masters are never modified by this stretch.
 */
object Ppm16PreviewLoader {
    private data class Header(val width: Int, val height: Int, val maxValue: Int)

    private fun readHeader(input: BufferedInputStream): Header? {
        fun token(): String? {
            val value = StringBuilder()
            var c: Int
            while (true) {
                c = input.read()
                if (c < 0) return null
                if (c == '#'.code) {
                    while (true) {
                        val comment = input.read()
                        if (comment < 0 || comment == '\n'.code) break
                    }
                    continue
                }
                if (!c.toChar().isWhitespace()) break
            }
            while (c >= 0 && !c.toChar().isWhitespace()) {
                value.append(c.toChar())
                c = input.read()
            }
            // PPM uses one whitespace separator after maxval. Consume LF after CR.
            if (c == '\r'.code && input.markSupported()) {
                input.mark(1)
                if (input.read() != '\n'.code) input.reset()
            }
            return value.toString()
        }

        if (token() != "P6") return null
        val width = token()?.toIntOrNull() ?: return null
        val height = token()?.toIntOrNull() ?: return null
        val maxValue = token()?.toIntOrNull() ?: return null
        if (width <= 0 || height <= 0 || maxValue != 65535) return null
        return Header(width, height, maxValue)
    }

    private fun readRow(input: BufferedInputStream, row: ByteArray): Boolean {
        var offset = 0
        while (offset < row.size) {
            val count = input.read(row, offset, row.size - offset)
            if (count <= 0) return false
            offset += count
        }
        return true
    }

    private fun percentile(histogram: LongArray, total: Long, fraction: Double): Int {
        val target = (total * fraction).toLong().coerceAtLeast(1L)
        var accumulated = 0L
        for (i in histogram.indices) {
            accumulated += histogram[i]
            if (accumulated >= target) return i * 16
        }
        return 65535
    }

    fun load(file: File, maxDimension: Int = 1600): Bitmap? {
        if (!file.isFile || file.length() <= 0L || maxDimension <= 0) return null

        return try {
            // Pass 1: estimate robust black/white points from sampled luminance.
            val histogram = LongArray(4096)
            var histogramCount = 0L
            BufferedInputStream(FileInputStream(file)).use { input ->
                val header = readHeader(input) ?: return null
                val row = ByteArray(header.width * 6)
                val sampleStep = max(1, max(header.width, header.height) / 1200)
                for (y in 0 until header.height) {
                    if (!readRow(input, row)) return null
                    if (y % sampleStep != 0) continue
                    for (x in 0 until header.width step sampleStep) {
                        val p = x * 6
                        fun channel(offset: Int): Int {
                            val hi = row[offset].toInt() and 0xFF
                            val lo = row[offset + 1].toInt() and 0xFF
                            return (hi shl 8) or lo
                        }
                        val luminance = (0.2126 * channel(p) +
                            0.7152 * channel(p + 2) +
                            0.0722 * channel(p + 4)).toInt().coerceIn(0, 65535)
                        histogram[(luminance / 16).coerceIn(0, 4095)]++
                        histogramCount++
                    }
                }
            }
            if (histogramCount == 0L) return null

            val black = percentile(histogram, histogramCount, 0.005)
            val white = percentile(histogram, histogramCount, 0.9995)
                .coerceAtLeast(black + 512).coerceAtMost(65535)
            val range = (white - black).toDouble().coerceAtLeast(512.0)
            // Asinh is a standard astronomical display stretch: it lifts faint
            // nebulosity while compressing bright stars more gently than gamma.
            val stretchStrength = 10.0
            fun asinh(value: Double): Double = ln(value + sqrt(value * value + 1.0))
            val denominator = asinh(stretchStrength)
            fun display(value: Int): Int {
                val normalized = ((value - black) / range).coerceIn(0.0, 1.0)
                val stretched = (asinh(stretchStrength * normalized) / denominator)
                    .coerceIn(0.0, 1.0)
                val perceptual = stretched.pow(0.92)
                return (perceptual * 255.0 + 0.5).toInt().coerceIn(0, 255)
            }

            // Pass 2: render the stretched preview. Original 16-bit data is untouched.
            BufferedInputStream(FileInputStream(file)).use { input ->
                val header = readHeader(input) ?: return null
                val sample = max(1, ceil(
                    max(header.width.toDouble(), header.height.toDouble()) / maxDimension
                ).toInt())
                val previewWidth = (header.width + sample - 1) / sample
                val previewHeight = (header.height + sample - 1) / sample
                val bitmap = Bitmap.createBitmap(
                    previewWidth, previewHeight, Bitmap.Config.ARGB_8888
                )
                val sourceRow = ByteArray(header.width * 6)
                val outputRow = IntArray(previewWidth)
                var outputY = 0

                for (y in 0 until header.height) {
                    if (!readRow(input, sourceRow)) {
                        bitmap.recycle()
                        return null
                    }
                    if (y % sample != 0) continue

                    var outputX = 0
                    var x = 0
                    while (x < header.width && outputX < previewWidth) {
                        val p = x * 6
                        fun read16(offset: Int): Int {
                            val hi = sourceRow[offset].toInt() and 0xFF
                            val lo = sourceRow[offset + 1].toInt() and 0xFF
                            return (hi shl 8) or lo
                        }
                        val sourceRed = read16(p)
                        val sourceGreen = read16(p + 2)
                        val sourceBlue = read16(p + 4)
                        // Stretch luminance once, then apply the same gain to
                        // all three channels. Independent per-channel asinh
                        // stretches can shift faint nebula hues toward odd
                        // greens/cyans or magenta. Luminance-only stretching
                        // preserves the original RGB ratios (colour) as far
                        // as the 8-bit display range allows.
                        val luminance = (0.2126 * sourceRed +
                            0.7152 * sourceGreen + 0.0722 * sourceBlue)
                            .coerceIn(0.0, 65535.0)
                        val normalized = ((luminance - black) / range)
                            .coerceIn(0.0, 1.0)
                        val stretched = (asinh(stretchStrength * normalized) /
                            denominator).coerceIn(0.0, 1.0).pow(0.92)
                        val targetLuminance = stretched * 65535.0
                        val gain = if (luminance > 0.0)
                            targetLuminance / luminance else 0.0
                        fun scaled(channel: Int): Int =
                            (channel * gain / 257.0 + 0.5).toInt().coerceIn(0, 255)
                        val red = scaled(sourceRed)
                        val green = scaled(sourceGreen)
                        val blue = scaled(sourceBlue)
                        outputRow[outputX] = (0xFF shl 24) or
                            (red shl 16) or (green shl 8) or blue
                        outputX++
                        x += sample
                    }
                    bitmap.setPixels(outputRow, 0, previewWidth, 0, outputY,
                        previewWidth, 1)
                    outputY++
                }
                // Display-only, edge-aware denoise. It reduces fine grain in
                // smooth sky areas while protecting high-contrast stars and
                // nebula boundaries. The 16-bit scientific master is untouched.
                val pixels = IntArray(previewWidth * previewHeight)
                bitmap.getPixels(pixels, 0, previewWidth, 0, 0, previewWidth, previewHeight)
                val denoised = pixels.copyOf()
                fun lum(color: Int): Double =
                    0.2126 * ((color shr 16) and 0xFF) +
                    0.7152 * ((color shr 8) and 0xFF) +
                    0.0722 * (color and 0xFF)
                for (yy in 1 until previewHeight - 1) {
                    for (xx in 1 until previewWidth - 1) {
                        val index = yy * previewWidth + xx
                        val center = pixels[index]
                        val centerY = lum(center)
                        // Leave stars and bright compact details untouched.
                        if (centerY > 150.0) continue
                        var sumR = 0.0; var sumG = 0.0; var sumB = 0.0
                        var sumW = 0.0
                        for (dy in -1..1) for (dx in -1..1) {
                            val sample = pixels[(yy + dy) * previewWidth + xx + dx]
                            val delta = lum(sample) - centerY
                            val spatial = if (dx == 0 && dy == 0) 1.0 else
                                if (dx == 0 || dy == 0) 0.65 else 0.45
                            val edge = kotlin.math.exp(-(delta * delta) / (2.0 * 18.0 * 18.0))
                            val weight = spatial * edge
                            sumR += ((sample shr 16) and 0xFF) * weight
                            sumG += ((sample shr 8) and 0xFF) * weight
                            sumB += (sample and 0xFF) * weight
                            sumW += weight
                        }
                        if (sumW > 0.0) {
                            val smooth = (0xFF shl 24) or
                                ((sumR / sumW).toInt().coerceIn(0,255) shl 16) or
                                ((sumG / sumW).toInt().coerceIn(0,255) shl 8) or
                                (sumB / sumW).toInt().coerceIn(0,255)
                            // Gentle blend: avoid waxy backgrounds or erased filaments.
                            val amount = 0.35
                            fun mix(shift: Int): Int {
                                val a = (center shr shift) and 0xFF
                                val b = (smooth shr shift) and 0xFF
                                return (a * (1.0 - amount) + b * amount + 0.5)
                                    .toInt().coerceIn(0,255)
                            }
                            denoised[index] = (0xFF shl 24) or
                                (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
                        }
                    }
                }
                bitmap.setPixels(denoised, 0, previewWidth, 0, 0,
                    previewWidth, previewHeight)
                bitmap
            }
        } catch (_: Exception) {
            null
        }
    }
}
