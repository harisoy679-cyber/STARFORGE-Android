
package org.starforge.android

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.net.Uri
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream

object Tiff16Exporter {

    private const val TIFF_ENTRY_COUNT = 13
    private const val IMAGE_DESCRIPTION =
        "STARFORGE 16-bit RGB stacked image"
    private const val SOFTWARE_NAME = "STARFORGE Android"

    fun saveToGallery(
        context: Context,
        ppmFile: File,
        outputTreeUri: Uri? = null
    ): Result<String> {
        if (!ppmFile.exists() || !ppmFile.isFile || ppmFile.length() <= 0L) {
            return Result.failure(Exception("File PPM16 tidak ditemukan atau kosong"))
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && outputTreeUri == null) {
            return Result.failure(Exception("Ekspor TIFF ke Galeri memerlukan Android 10 atau lebih baru"))
        }
        val fileName = "STARFORGE_16BIT_${System.currentTimeMillis()}.tiff"
        var destination: Uri? = null
        return try {
            val resolver = context.contentResolver
            if (outputTreeUri != null) {
                val parentId = DocumentsContract.getTreeDocumentId(outputTreeUri)
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(outputTreeUri, parentId)
                destination = DocumentsContract.createDocument(resolver, parentUri, "image/tiff", fileName)
                    ?: throw Exception("Tidak dapat membuat TIFF di folder pilihan")
                resolver.openOutputStream(destination!!, "w")?.use { output ->
                    writeTiff16(ppmFile, output)
                } ?: throw Exception("Tidak dapat membuka TIFF di folder pilihan")
                Result.success("$fileName (folder pilihan)")
            } else {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/tiff")
                    put(MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/STARFORGE")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                destination = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw Exception("Tidak dapat membuat file TIFF di Galeri")
                resolver.openOutputStream(destination!!, "w")?.use { output ->
                    writeTiff16(ppmFile, output)
                } ?: throw Exception("Tidak dapat membuka file TIFF tujuan")
                val completed = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                if (resolver.update(destination!!, completed, null, null) != 1) {
                    throw Exception("TIFF dibuat tetapi gagal dipublikasikan ke Galeri")
                }
                Result.success("Pictures/STARFORGE/$fileName")
            }
        } catch (error: Exception) {
            destination?.let { uri ->
                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            }
            Result.failure(Exception(error.message ?: "Ekspor TIFF 16-bit gagal"))
        }
    }

    private fun resolverDelete(
        context: Context,
        uri: android.net.Uri
    ) {
        context.contentResolver.delete(uri, null, null)
    }

    private fun writeTiff16(
        ppmFile: File,
        output: OutputStream
    ) {
        BufferedInputStream(FileInputStream(ppmFile)).use { input ->

            if (readToken(input) != "P6") {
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
                throw Exception("Ukuran gambar terlalu besar")
            }

            val descriptionBytes =
                (IMAGE_DESCRIPTION + "\u0000").toByteArray(Charsets.US_ASCII)

            val softwareBytes =
                (SOFTWARE_NAME + "\u0000").toByteArray(Charsets.US_ASCII)

            val ifdOffset = 8L
            val ifdSize = 2L + TIFF_ENTRY_COUNT * 12L + 4L

            val bitsOffset = ifdOffset + ifdSize
            val sampleFormatOffset = bitsOffset + 6L
            val descriptionOffset = sampleFormatOffset + 6L
            val softwareOffset =
                descriptionOffset + descriptionBytes.size

            val pixelDataOffset =
                (softwareOffset + softwareBytes.size + 1L) and -2L

            if (pixelDataOffset + pixelBytes > 0xFFFFFFFFL) {
                throw Exception("Gambar terlalu besar untuk TIFF klasik")
            }

            // TIFF header: little-endian
            output.write('I'.code)
            output.write('I'.code)
            writeShortLE(output, 42)
            writeIntLE(output, ifdOffset)

            // Image File Directory
            writeShortLE(output, TIFF_ENTRY_COUNT)

            writeEntry(output, 256, 4, 1, width.toLong())
            writeEntry(output, 257, 4, 1, height.toLong())
            writeEntry(output, 258, 3, 3, bitsOffset)
            writeEntry(output, 259, 3, 1, 1)
            writeEntry(output, 262, 3, 1, 2)

            // ImageDescription
            writeEntry(
                output,
                270,
                2,
                descriptionBytes.size,
                descriptionOffset
            )

            writeEntry(output, 273, 4, 1, pixelDataOffset)
            writeEntry(output, 277, 3, 1, 3)
            writeEntry(output, 278, 4, 1, height.toLong())
            writeEntry(output, 279, 4, 1, pixelBytes)
            writeEntry(output, 284, 3, 1, 1)

            // Software
            writeEntry(
                output,
                305,
                2,
                softwareBytes.size,
                softwareOffset
            )

            // SampleFormat
            writeEntry(output, 339, 3, 3, sampleFormatOffset)

            // No next IFD
            writeIntLE(output, 0)

            // BitsPerSample: RGB 16-bit
            writeShortLE(output, 16)
            writeShortLE(output, 16)
            writeShortLE(output, 16)

            // SampleFormat: unsigned integer
            writeShortLE(output, 1)
            writeShortLE(output, 1)
            writeShortLE(output, 1)

            // Metadata strings
            output.write(descriptionBytes)
            output.write(softwareBytes)

            if ((softwareOffset + softwareBytes.size) % 2L != 0L) {
                output.write(0)
            }

            // Read PPM big-endian and write TIFF little-endian
            val rowBytes = rowBytesLong.toInt()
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
