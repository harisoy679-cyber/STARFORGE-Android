package org.starforge.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/** Converts Android-decodable RGB images to STARFORGE's 16-bit P6 working format. */
object StandardImage16Converter {
    fun convert(context: Context, uri: Uri): Result<File> {
        var bitmap: Bitmap? = null
        var output: File? = null
        return try {
            val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: throw IllegalArgumentException("Format gambar tidak didukung atau file rusak")
            val image = bitmap ?: throw IllegalArgumentException("Gagal membaca gambar")
            val w = image.width
            val h = image.height
            if (w < 16 || h < 16) throw IllegalArgumentException("Resolusi gambar terlalu kecil")
            if (w.toLong() * h.toLong() > 80_000_000L) throw IllegalArgumentException("Gambar terlalu besar untuk memori perangkat")
            // Use an atomically reserved unique file instead of a generated timestamp.
            output = File.createTempFile("starforge_rgb16_", ".ppm", context.cacheDir)
            BufferedOutputStream(FileOutputStream(output), 1024 * 1024).use { out ->
                out.write("P6\n$w $h\n65535\n".toByteArray(Charsets.US_ASCII))
                val pixels = IntArray(w)
                val bytes = ByteArray(w * 6)
                for (y in 0 until h) {
                    image.getPixels(pixels, 0, w, 0, y, w, 1)
                    var p = 0
                    for (argb in pixels) {
                        bytes[p++] = ((argb ushr 16) and 0xff).toByte(); bytes[p++] = ((argb ushr 16) and 0xff).toByte()
                        bytes[p++] = ((argb ushr 8) and 0xff).toByte(); bytes[p++] = ((argb ushr 8) and 0xff).toByte()
                        bytes[p++] = (argb and 0xff).toByte(); bytes[p++] = (argb and 0xff).toByte()
                    }
                    out.write(bytes)
                }
                out.flush()
            }
            if (output.length() <= 0L) throw IllegalStateException("Konversi gambar kosong")
            Result.success(output)
        } catch (e: OutOfMemoryError) {
            output?.delete()
            Result.failure(IllegalStateException("Memori tidak cukup untuk membuka gambar ini", e))
        } catch (e: Exception) {
            output?.delete()
            Result.failure(e)
        } finally {
            bitmap?.recycle()
        }
    }
}
