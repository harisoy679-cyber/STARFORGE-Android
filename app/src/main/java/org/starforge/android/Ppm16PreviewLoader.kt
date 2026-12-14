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

    private fun boxBlur(src: ShortArray, w: Int, h: Int, radius: Int): ShortArray {
        val tmp = ShortArray(src.size); val out = ShortArray(src.size)
        val window = 2 * radius + 1
        for (y in 0 until h) {
            val base = y * w; var sum = 0
            for (k in -radius..radius) sum += src[base + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[base + x] = (sum / window).toShort()
                sum += src[base + (x + radius + 1).coerceIn(0, w - 1)] -
                    src[base + (x - radius).coerceIn(0, w - 1)]
            }
        }
        for (x in 0 until w) {
            var sum = 0
            for (k in -radius..radius) sum += tmp[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = (sum / window).toShort()
                sum += tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x] -
                    tmp[(y - radius).coerceIn(0, h - 1) * w + x]
            }
        }
        return out
    }

    private fun smoothChroma(pixels: IntArray, w: Int, h: Int) {
        val cb = ShortArray(pixels.size); val cr = ShortArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]; val r = (c shr 16) and 255
            val g = (c shr 8) and 255; val b = c and 255
            val y = 0.299 * r + 0.587 * g + 0.114 * b
            cb[i] = (b - y).toInt().toShort(); cr[i] = (r - y).toInt().toShort()
        }
        val cbBlur = boxBlur(cb, w, h, 3); val crBlur = boxBlur(cr, w, h, 3)
        for (i in pixels.indices) {
            val c = pixels[i]; val r = (c shr 16) and 255
            val g = (c shr 8) and 255; val b = c and 255
            val y = 0.299 * r + 0.587 * g + 0.114 * b
            val weight = ((190.0 - y) / 80.0).coerceIn(0.0, 1.0) * 0.55
            val cbMix = cb[i] * (1.0 - weight) + cbBlur[i] * weight
            val crMix = cr[i] * (1.0 - weight) + crBlur[i] * weight
            val nr = y + crMix; val nb = y + cbMix
            val ng = (y - 0.299 * nr - 0.114 * nb) / 0.587
            pixels[i] = (0xFF shl 24) or (nr.toInt().coerceIn(0,255) shl 16) or
                (ng.toInt().coerceIn(0,255) shl 8) or nb.toInt().coerceIn(0,255)
        }
    }

    fun load(file: File, maxDimension: Int = 1600): Bitmap? {
        if (!file.isFile || file.length() <= 0L || maxDimension <= 0) return null

        return try {
            // Estimate channel-wise sky pedestal for display only.
            val channelHistogram = Array(3) { LongArray(4096) }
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
                        for (ch in 0 until 3) {
                            val v = ((row[p + ch * 2].toInt() and 255) shl 8) or
                                (row[p + ch * 2 + 1].toInt() and 255)
                            channelHistogram[ch][(v / 16).coerceIn(0, 4095)]++
                        }
                        histogramCount++
                    }
                }
            }
            if (histogramCount == 0L) return null
            val skyLevel = IntArray(3) { percentile(channelHistogram[it], histogramCount, 0.25) }
            val histogram = LongArray(4096)
            BufferedInputStream(FileInputStream(file)).use { input ->
                val header = readHeader(input) ?: return null
                val row = ByteArray(header.width * 6)
                val sampleStep = max(1, max(header.width, header.height) / 1200)
                for (y in 0 until header.height) {
                    if (!readRow(input, row)) return null
                    if (y % sampleStep != 0) continue
                    for (x in 0 until header.width step sampleStep) {
                        val p = x * 6
                        fun neutral(ch: Int): Int {
                            val v = ((row[p + ch * 2].toInt() and 255) shl 8) or
                                (row[p + ch * 2 + 1].toInt() and 255)
                            return (v - skyLevel[ch]).coerceAtLeast(0)
                        }
                        val lum = (0.2126 * neutral(0) + 0.7152 * neutral(1) +
                            0.0722 * neutral(2)).toInt().coerceIn(0,65535)
                        histogram[(lum / 16).coerceIn(0,4095)]++
                    }
                }
            }
            // Keep the low black percentile to avoid crushing faint nebulosity.
            val black = percentile(histogram, histogramCount, 0.001)
            val white = percentile(histogram, histogramCount, 0.9995)
                .coerceAtLeast(black + 512).coerceAtMost(65535)
            val range = (white - black).toDouble().coerceAtLeast(512.0)
            // Asinh is a standard astronomical display stretch: it lifts faint
            // nebulosity while compressing bright stars more gently than gamma.
            val stretchStrength = 14.0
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
                        val sourceRed = (read16(p) - skyLevel[0]).coerceAtLeast(0)
                        val sourceGreen = (read16(p + 2) - skyLevel[1]).coerceAtLeast(0)
                        val sourceBlue = (read16(p + 4) - skyLevel[2]).coerceAtLeast(0)
                        val luminance = (0.2126 * sourceRed + 0.7152 * sourceGreen +
                            0.0722 * sourceBlue).coerceIn(0.0,65535.0)
                        val normalized = ((luminance - black) / range).coerceIn(0.0,1.0)
                        val stretched = (asinh(stretchStrength * normalized) /
                            denominator).coerceIn(0.0,1.0).pow(0.92)
                        val targetLuminance = stretched * 65535.0
                        val gain = if (luminance > 0.0) targetLuminance / luminance else 0.0
                        var rf = sourceRed * gain / 257.0
                        var gf = sourceGreen * gain / 257.0
                        var bf = sourceBlue * gain / 257.0
                        val peak = max(rf, max(gf, bf))
                        if (peak > 255.0) {
                            val k = 255.0 / peak
                            rf *= k; gf *= k; bf *= k
                        }
                        val red = (rf + 0.5).toInt().coerceIn(0,255)
                        val green = (gf + 0.5).toInt().coerceIn(0,255)
                        val blue = (bf + 0.5).toInt().coerceIn(0,255)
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
                            val amount = 0.20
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
                smoothChroma(denoised, previewWidth, previewHeight)
                bitmap.setPixels(denoised, 0, previewWidth, 0, 0,
                    previewWidth, previewHeight)
                bitmap
            }
        } catch (_: Exception) {
            null
        }
    }
}
