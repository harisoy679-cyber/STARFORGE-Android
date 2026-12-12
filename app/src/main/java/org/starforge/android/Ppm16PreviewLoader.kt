
package org.starforge.android

import android.graphics.Bitmap
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.ceil
import kotlin.math.max

object Ppm16PreviewLoader {

    fun load(
        file: File,
        maxDimension: Int = 1600
    ): Bitmap? {

        if (!file.exists() || !file.isFile || maxDimension <= 0) {
            return null
        }

        return try {
            BufferedInputStream(FileInputStream(file)).use { input ->

                fun readToken(): String? {
                    val token = StringBuilder()
                    var value: Int

                    while (true) {
                        value = input.read()
                        if (value == -1) return null

                        if (value == '#'.code) {
                            while (true) {
                                val c = input.read()
                                if (c == -1 || c == '\n'.code) break
                            }
                            continue
                        }

                        if (!value.toChar().isWhitespace()) break
                    }

                    while (value != -1 &&
                        !value.toChar().isWhitespace()) {
                        token.append(value.toChar())
                        value = input.read()
                    }

                    return token.toString()
                }

                if (readToken() != "P6") return null

                val width = readToken()?.toIntOrNull() ?: return null
                val height = readToken()?.toIntOrNull() ?: return null
                val maxValue = readToken()?.toIntOrNull() ?: return null

                if (width <= 0 || height <= 0 ||
                    maxValue != 65535) {
                    return null
                }

                val rowBytesLong = width.toLong() * 6L
                if (rowBytesLong > Int.MAX_VALUE) return null

                val sample = max(
                    1,
                    ceil(
                        max(width.toDouble(), height.toDouble()) /
                            maxDimension
                    ).toInt()
                )

                val previewWidth = (width + sample - 1) / sample
                val previewHeight = (height + sample - 1) / sample

                val bitmap = Bitmap.createBitmap(
                    previewWidth,
                    previewHeight,
                    Bitmap.Config.ARGB_8888
                )

                val sourceRow = ByteArray(rowBytesLong.toInt())
                val outputRow = IntArray(previewWidth)

                var outputY = 0

                for (y in 0 until height) {
                    var offset = 0

                    while (offset < sourceRow.size) {
                        val count = input.read(
                            sourceRow,
                            offset,
                            sourceRow.size - offset
                        )

                        if (count <= 0) {
                            bitmap.recycle()
                            return null
                        }

                        offset += count
                    }

                    if (y % sample != 0) continue

                    var outputX = 0
                    var x = 0

                    while (x < width && outputX < previewWidth) {
                        val pixelOffset = x * 6

                        fun read16(index: Int): Int {
                            val high = sourceRow[index].toInt() and 0xFF
                            val low = sourceRow[index + 1].toInt() and 0xFF
                            return (high shl 8) or low
                        }

                        // Keep the scientific 16-bit FITS/TIFF data untouched;
                        // apply a small display-only exposure reduction to the preview.
                        // This prevents the on-screen stack preview from looking washed out.
                        fun displayChannel(index: Int): Int {
                            val linear = read16(index).toDouble() / maxValue
                            val compensated = (linear * 0.94).coerceIn(0.0, 1.0)
                            return (compensated * 255.0).toInt().coerceIn(0, 255)
                        }
                        val red = displayChannel(pixelOffset)
                        val green = displayChannel(pixelOffset + 2)
                        val blue = displayChannel(pixelOffset + 4)

                        outputRow[outputX] =
                            (0xFF shl 24) or
                            (red shl 16) or
                            (green shl 8) or
                            blue

                        outputX++
                        x += sample
                    }

                    bitmap.setPixels(
                        outputRow,
                        0,
                        previewWidth,
                        0,
                        outputY,
                        previewWidth,
                        1
                    )

                    outputY++
                }

                bitmap
            }
        } catch (_: Exception) {
            null
        }
    }
}
