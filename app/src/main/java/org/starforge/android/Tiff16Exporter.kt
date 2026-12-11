
package org.starforge.android

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream

object Tiff16Exporter {

    private const val TIFF_ENTRY_COUNT = 11

    fun saveToGallery(
        context: Context,
        ppmFile: File
    ): Result<String> {

        if (!ppmFile.exists() || !ppmFile.isFile) {
            return Result.failure(
                Exception("File PPM16 tidak ditemukan")
            )
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return Result.failure(
                Exception("Ekspor TIFF ke Galeri memerlukan Android 10 atau lebih baru")
            )
        }

        val fileName =
            "STARFORGE_16BIT_${System.currentTimeMillis()}.tiff"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/tiff")
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_PICTURES}/STARFORGE"
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        var imageUri: android.net.Uri? = null

        return try {
            val resolver = context.contentResolver

            imageUri = resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: throw Exception("Tidak dapat membuat file di Galeri")

            resolver.openOutputStream(imageUri, "w")?.use { output ->
                writeTiff16(ppmFile, output)
            } ?: throw Exception("Tidak dapat membuka file tujuan")

            val completedValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }

            resolver.update(
                imageUri,
                completedValues,
                null,
                null
            )

            Result.success(
                "Pictures/STARFORGE/$fileName"
            )

        } catch (error: Exception) {
            imageUri?.let {
                try {
                    context.contentResolver.delete(it, null, null)
                } catch (_: Exception) {
                }
            }

            Result.failure(
                Exception(
                    error.message ?: "Ekspor TIFF 16-bit gagal"
                )
            )
        }
    }

    private fun writeTiff16(
        ppmFile: File,
        output: OutputStream
    ) {
        BufferedInputStream(
            FileInputStream(ppmFile)
        ).use { input ->

            val magic = readToken(input)

            if (magic != "P6") {
                throw Exception("Format file bukan PPM P6")
            }

            val width = readToken(input)?.toIntOrNull()
                ?: throw Exception("Lebar gambar tidak valid")

            val height = readToken(input)?.toIntOrNull()
                ?: throw Exception("Tinggi gambar tidak valid")

            val maxValue = readToken(input)?.toIntOrNull()
                ?: throw Exception("Nilai maksimum PPM tidak valid")

            if (width <= 0 || height <= 0) {
                throw Exception("Dimensi gambar tidak valid")
            }

            if (maxValue != 65535) {
                throw Exception("File sumber bukan RGB 16-bit")
            }

            val rowBytesLong = width.toLong() * 6L
            val pixelBytes = rowBytesLong * height.toLong()

            if (rowBytesLong > Int.MAX_VALUE ||
                pixelBytes > 0xFFFFFFFFL
            ) {
                throw Exception("Ukuran gambar terlalu besar untuk TIFF klasik")
            }

            val rowBytes = rowBytesLong.toInt()

            val ifdOffset = 8L
            val ifdSize = 2L + TIFF_ENTRY_COUNT * 12L + 4L

            val bitsOffset = ifdOffset + ifdSize
            val sampleFormatOffset = bitsOffset + 6L
            val pixelDataOffset = sampleFormatOffset + 6L

            // TIFF header: little-endian
            output.write('I'.code)
            output.write('I'.code)
            writeShortLE(output, 42)
            writeIntLE(output, ifdOffset)

            // Image File Directory
            writeShortLE(output, TIFF_ENTRY_COUNT)

            // ImageWidth
            writeEntry(output, 256, 4, 1, width.toLong())

            // ImageLength
            writeEntry(output, 257, 4, 1, height.toLong())

            // BitsPerSample: R=16, G=16, B=16
            writeEntry(output, 258, 3, 3, bitsOffset)

            // Compression: none
            writeEntry(output, 259, 3, 1, 1)

            // PhotometricInterpretation: RGB
            writeEntry(output, 262, 3, 1, 2)

            // StripOffsets
            writeEntry(output, 273, 4, 1, pixelDataOffset)

            // SamplesPerPixel: RGB
            writeEntry(output, 277, 3, 1, 3)

            // RowsPerStrip
            writeEntry(output, 278, 4, 1, height.toLong())

            // StripByteCounts
            writeEntry(output, 279, 4, 1, pixelBytes)

            // PlanarConfiguration: chunky RGB
            writeEntry(output, 284, 3, 1, 1)

            // SampleFormat: unsigned integer for all channels
            writeEntry(output, 339, 3, 3, sampleFormatOffset)

            // Next IFD offset: none
            writeIntLE(output, 0)

            // BitsPerSample array
            writeShortLE(output, 16)
            writeShortLE(output, 16)
            writeShortLE(output, 16)

            // SampleFormat array: unsigned integer
            writeShortLE(output, 1)
            writeShortLE(output, 1)
            writeShortLE(output, 1)

            // Convert PPM big-endian samples to TIFF little-endian
            val row = ByteArray(rowBytes)

            repeat(height) {
                var offset = 0

                while (offset < row.size) {
                    val count = input.read(
                        row,
                        offset,
                        row.size - offset
                    )

                    if (count <= 0) {
                        throw Exception("Data piksel PPM16 tidak lengkap")
                    }

                    offset += count
                }

                var index = 0

                while (index < row.size) {
                    val high = row[index]
                    row[index] = row[index + 1]
                    row[index + 1] = high
                    index += 2
                }

                output.write(row)
            }

            output.flush()
        }
    }

    private fun readToken(
        input: BufferedInputStream
    ): String? {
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
            !value.toChar().isWhitespace()
        ) {
            token.append(value.toChar())
            value = input.read()
        }

        if (value == '\r'.code) {
            input.mark(1)
            val next = input.read()

            if (next != '\n'.code && next != -1) {
                input.reset()
            }
        }

        return token.toString()
    }

    private fun writeEntry(
        output: OutputStream,
        tag: Int,
        type: Int,
        count: Int,
        value: Long
    ) {
        writeShortLE(output, tag)
        writeShortLE(output, type)
        writeIntLE(output, count.toLong())

        if (type == 3 && count == 1) {
            writeShortLE(output, value.toInt())
            writeShortLE(output, 0)
        } else {
            writeIntLE(output, value)
        }
    }

    private fun writeShortLE(
        output: OutputStream,
        value: Int
    ) {
        output.write(value and 0xFF)
        output.write((value shr 8) and 0xFF)
    }

    private fun writeIntLE(
        output: OutputStream,
        value: Long
    ) {
        output.write((value and 0xFF).toInt())
        output.write(((value shr 8) and 0xFF).toInt())
        output.write(((value shr 16) and 0xFF).toInt())
        output.write(((value shr 24) and 0xFF).toInt())
    }
}
