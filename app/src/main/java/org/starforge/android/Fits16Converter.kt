package org.starforge.android

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * Minimal, linear FITS primary-HDU reader for monochrome 16-bit astronomical frames.
 * Produces 16-bit RGB PPM with the mono plane copied to R/G/B so the existing
 * calibration, registration and stacking pipeline can be exercised without stretching.
 */
object Fits16Converter {
    private const val FITS_BLOCK = 2880
    private const val MAX_PIXELS = 150_000_000L

    fun convert(context: Context, uri: Uri): Result<File> = runCatching {
        val input = BufferedInputStream(
            context.contentResolver.openInputStream(uri)
                ?: error("Tidak dapat membuka file FITS")
        )
        val outputFile = File(context.cacheDir, "starforge_fits_${System.nanoTime()}.ppm")
        try {
            input.use { source ->
                val header = LinkedHashMap<String, String>()
                var foundEnd = false
                val block = ByteArray(FITS_BLOCK)
                while (!foundEnd) {
                    readFully(source, block)
                    for (offset in 0 until FITS_BLOCK step 80) {
                        val card = String(block, offset, 80, Charsets.US_ASCII)
                        val key = card.substring(0, 8).trim()
                        if (key == "END") {
                            foundEnd = true
                            break
                        }
                        if (card.length >= 10 && card[8] == '=') {
                            val raw = card.substring(10).substringBefore('/').trim()
                            if (key.isNotEmpty()) header[key] = raw
                        }
                    }
                }

                require(header["SIMPLE"]?.startsWith("T") == true) {
                    "FITS bukan file SIMPLE standar"
                }
                val bitpix = header["BITPIX"]?.toIntOrNull()
                    ?: error("Header FITS tidak memiliki BITPIX")
                require(bitpix == 16) {
                    "FITS saat ini harus BITPIX=16 (ditemukan $bitpix)"
                }
                val naxis = header["NAXIS"]?.toIntOrNull()
                    ?: error("Header FITS tidak memiliki NAXIS")
                require(naxis == 2) {
                    "FITS harus berupa gambar mono 2D (NAXIS=$naxis)"
                }
                val width = header["NAXIS1"]?.toIntOrNull()
                    ?: error("NAXIS1 tidak valid")
                val height = header["NAXIS2"]?.toIntOrNull()
                    ?: error("NAXIS2 tidak valid")
                require(width in 16..30000 && height in 16..30000 &&
                    width.toLong() * height.toLong() <= MAX_PIXELS) {
                    "Dimensi FITS di luar batas aman: ${width}x$height"
                }
                val bscale = header["BSCALE"]?.toDoubleOrNull() ?: 1.0
                val hasBzero = header.containsKey("BZERO")
                val bzero = header["BZERO"]?.toDoubleOrNull() ?: 0.0
                require(bscale.isFinite() && bscale != 0.0 && bzero.isFinite()) {
                    "BSCALE/BZERO FITS tidak valid"
                }

                BufferedOutputStream(FileOutputStream(outputFile), 1 shl 20).use { out ->
                    out.write("P6\n$width $height\n65535\n".toByteArray(Charsets.US_ASCII))
                    val rawRow = ByteArray(width * 2)
                    val rgbRow = ByteArray(width * 6)
                    repeat(height) {
                        readFully(source, rawRow)
                        for (x in 0 until width) {
                            val p = x * 2
                            val unsigned = ((rawRow[p].toInt() and 0xff) shl 8) or
                                (rawRow[p + 1].toInt() and 0xff)
                            val signed = if (unsigned >= 32768) unsigned - 65536 else unsigned
                            // FITS signed 16-bit data without BZERO is shifted to unsigned
                            // sensor range. Standard unsigned FITS (BZERO=32768) is preserved.
                            val offset = if (hasBzero) bzero else 32768.0
                            val value = (signed * bscale + offset).roundToInt().coerceIn(0, 65535)
                            val hi = (value ushr 8).toByte()
                            val lo = value.toByte()
                            val q = x * 6
                            rgbRow[q] = hi; rgbRow[q + 1] = lo
                            rgbRow[q + 2] = hi; rgbRow[q + 3] = lo
                            rgbRow[q + 4] = hi; rgbRow[q + 5] = lo
                        }
                        out.write(rgbRow)
                    }
                }
            }
            require(outputFile.exists() && outputFile.length() > 32) {
                "Konversi FITS menghasilkan file kosong"
            }
            outputFile
        } catch (error: Exception) {
            outputFile.delete()
            throw error
        }
    }

    private fun readFully(input: BufferedInputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count < 0) error("Data FITS terpotong atau tidak lengkap")
            offset += count
        }
    }
}
