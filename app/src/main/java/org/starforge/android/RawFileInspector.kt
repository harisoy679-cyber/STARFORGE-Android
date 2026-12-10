
package org.starforge.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale

object RawFileInspector {

    data class InspectionResult(
        val fileName: String,
        val format: String,
        val mimeType: String,
        val fileSize: Long,
        val readable: Boolean,
        val signatureValid: Boolean,
        val message: String
    )

    private const val MAX_HEADER_BYTES = 1024 * 1024

    fun inspect(
        resolver: ContentResolver,
        uri: Uri
    ): InspectionResult {

        val fileName = getFileName(resolver, uri)
        val mimeType = resolver.getType(uri) ?: "unknown"
        val fileSize = getFileSize(resolver, uri)

        val extension = fileName
            .substringAfterLast('.', "")
            .lowercase(Locale.ROOT)

        var readable = false
        var signatureValid = false
        var format = "UNKNOWN"
        var message = "Unsupported image format"

        try {
            val header = resolver.openInputStream(uri)?.use {
                readPrefix(it, MAX_HEADER_BYTES)
            }

            if (header == null || header.isEmpty()) {
                message = "Unable to read file data"
            } else {
                readable = true

                when {
                    isJpeg(header) -> {
                        format = "JPEG"
                        signatureValid = true
                        message = "JPEG signature detected"
                    }

                    isPng(header) -> {
                        format = "PNG"
                        signatureValid = true
                        message = "PNG signature detected"
                    }

                    isTiff(header) -> {
                        val isDng = extension == "dng" ||
                            mimeType.contains("dng", true)

                        format = if (isDng) "DNG" else "TIFF"
                        signatureValid = true

                        val metadata = readTiffMetadata(header)

                        message = buildString {
                            append("TIFF/DNG signature recognized.")

                            if (metadata.isNotEmpty()) {
                                append("\n")
                                metadata.forEach { (key, value) ->
                                    append("\n$key: $value")
                                }
                            } else {
                                append("\nNo readable metadata found.")
                            }

                            append(
                                "\nHeader inspection only. " +
                                "Full RAW decoding is not performed."
                            )
                        }
                    }

                    else -> {
                        format = detectByExtension(extension)
                        message =
                            "File is readable, but signature is not recognized."
                    }
                }
            }

        } catch (e: Exception) {
            readable = false
            message = "Read error: ${e.message ?: "Unknown error"}"
        }

        return InspectionResult(
            fileName = fileName,
            format = format,
            mimeType = mimeType,
            fileSize = fileSize,
            readable = readable,
            signatureValid = signatureValid,
            message = message
        )
    }

    private fun readPrefix(
        input: InputStream,
        limit: Int
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16384)

        while (output.size() < limit) {
            val remaining = limit - output.size()
            val count = input.read(
                buffer,
                0,
                minOf(buffer.size, remaining)
            )

            if (count <= 0) break
            output.write(buffer, 0, count)
        }

        return output.toByteArray()
    }

    private fun readTiffMetadata(
        data: ByteArray
    ): Map<String, String> {

        if (!isTiff(data)) return emptyMap()

        val little = data[0] == 0x49.toByte()
        val firstIfd = uint32(data, 4, little)
            ?: return emptyMap()

        val entries = readIfd(data, firstIfd, little)

        if (entries.isEmpty()) return emptyMap()

        val result = linkedMapOf<String, String>()

        entries[256]?.let { result["Image width"] = it }
        entries[257]?.let { result["Image height"] = it }
        entries[258]?.let { result["Bits per sample"] = it }
        entries[271]?.let { result["Camera manufacturer"] = it }
        entries[272]?.let { result["Camera model"] = it }
        entries[274]?.let { result["Orientation"] = it }
        entries[277]?.let { result["Samples per pixel"] = it }
        entries[305]?.let { result["Software"] = it }
        entries[306]?.let { result["Date/time"] = it }
        entries[50706]?.let { result["DNG version"] = it }
        entries[50708]?.let { result["Unique camera model"] = it }
        entries[50717]?.let { result["White level"] = it }
        entries[50714]?.let { result["Black level"] = it }

        if (entries.containsKey(33422)) {
            result["CFA pattern"] = "Present"
        }

        return result
    }

    private fun readIfd(
        data: ByteArray,
        offset: Long,
        little: Boolean
    ): Map<Int, String> {

        if (offset < 0 || offset > Int.MAX_VALUE) {
            return emptyMap()
        }

        val start = offset.toInt()

        if (start + 2 > data.size) return emptyMap()

        val count = uint16(data, start, little)
            ?: return emptyMap()

        if (count > 4096) return emptyMap()

        if (start.toLong() + 2L + count * 12L > data.size) {
            return emptyMap()
        }

        val result = mutableMapOf<Int, String>()

        for (i in 0 until count) {
            val entry = start + 2 + i * 12

            val tag = uint16(data, entry, little) ?: continue
            val type = uint16(data, entry + 2, little) ?: continue
            val valueCount = uint32(data, entry + 4, little) ?: continue

            val typeSize = when (type) {
                1, 2, 6, 7 -> 1
                3, 8 -> 2
                4, 9, 11 -> 4
                5, 10, 12 -> 8
                else -> continue
            }

            if (valueCount > 65536) continue

            val totalBytes = valueCount * typeSize

            val valueOffset = if (totalBytes <= 4) {
                (entry + 8).toLong()
            } else {
                uint32(data, entry + 8, little) ?: continue
            }

            if (valueOffset < 0 ||
                valueOffset + totalBytes > data.size
            ) continue

            val pos = valueOffset.toInt()

            val value = when (type) {
                2 -> {
                    val end = (pos until pos + totalBytes.toInt())
                        .firstOrNull {
                            data[it] == 0.toByte()
                        } ?: (pos + totalBytes.toInt())

                    String(
                        data,
                        pos,
                        end - pos,
                        Charset.forName("US-ASCII")
                    ).trim()
                }

                1, 6, 7 -> {
                    if (tag == 50706) {
                        (0 until totalBytes.toInt()).joinToString(".") {
                            (data[pos + it].toInt() and 0xff).toString()
                        }
                    } else {
                        "Present"
                    }
                }

                3 -> readNumbers(
                    data, pos, valueCount.toInt(), 2, little
                )

                4 -> readNumbers(
                    data, pos, valueCount.toInt(), 4, little
                )

                else -> continue
            }

            if (value.isNotBlank()) {
                result[tag] = value
            }
        }

        return result
    }

    private fun readNumbers(
        data: ByteArray,
        pos: Int,
        count: Int,
        size: Int,
        little: Boolean
    ): String {

        val values = (0 until count.coerceAtMost(16))
            .mapNotNull { i ->
                if (size == 2) {
                    uint16(data, pos + i * 2, little)?.toString()
                } else {
                    uint32(data, pos + i * 4, little)?.toString()
                }
            }

        return values.joinToString(", ")
    }

    private fun uint16(
        data: ByteArray,
        offset: Int,
        little: Boolean
    ): Int? {

        if (offset < 0 || offset + 2 > data.size) return null

        val a = data[offset].toInt() and 0xff
        val b = data[offset + 1].toInt() and 0xff

        return if (little) {
            a or (b shl 8)
        } else {
            (a shl 8) or b
        }
    }

    private fun uint32(
        data: ByteArray,
        offset: Int,
        little: Boolean
    ): Long? {

        if (offset < 0 || offset + 4 > data.size) return null

        val a = data[offset].toLong() and 0xff
        val b = data[offset + 1].toLong() and 0xff
        val c = data[offset + 2].toLong() and 0xff
        val d = data[offset + 3].toLong() and 0xff

        return if (little) {
            a or (b shl 8) or (c shl 16) or (d shl 24)
        } else {
            (a shl 24) or (b shl 16) or (c shl 8) or d
        }
    }

    private fun getFileName(
        resolver: ContentResolver,
        uri: Uri
    ): String {
        return try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null, null, null
            )?.use {
                if (it.moveToFirst()) {
                    it.getString(0) ?: "Unknown file"
                } else {
                    "Unknown file"
                }
            } ?: "Unknown file"
        } catch (_: Exception) {
            uri.lastPathSegment ?: "Unknown file"
        }
    }

    private fun getFileSize(
        resolver: ContentResolver,
        uri: Uri
    ): Long {
        return try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null, null, null
            )?.use {
                if (it.moveToFirst() && !it.isNull(0)) {
                    it.getLong(0)
                } else {
                    -1L
                }
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    private fun isJpeg(bytes: ByteArray): Boolean {
        return bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
    }

    private fun isPng(bytes: ByteArray): Boolean {
        val signature = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47,
            0x0D, 0x0A, 0x1A, 0x0A
        )

        return bytes.size >= signature.size &&
            signature.indices.all {
                bytes[it] == signature[it]
            }
    }

    private fun isTiff(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false

        val little =
            bytes[0] == 0x49.toByte() &&
            bytes[1] == 0x49.toByte() &&
            bytes[2] == 0x2A.toByte() &&
            bytes[3] == 0x00.toByte()

        val big =
            bytes[0] == 0x4D.toByte() &&
            bytes[1] == 0x4D.toByte() &&
            bytes[2] == 0x00.toByte() &&
            bytes[3] == 0x2A.toByte()

        return little || big
    }

    private fun detectByExtension(
        extension: String
    ): String {
        return when (extension) {
            "dng" -> "DNG candidate"
            "tif", "tiff" -> "TIFF candidate"
            "jpg", "jpeg" -> "JPEG candidate"
            "png" -> "PNG candidate"
            "cr2" -> "Canon RAW candidate"
            "nef" -> "Nikon RAW candidate"
            "arw" -> "Sony RAW candidate"
            "raf" -> "Fujifilm RAW candidate"
            "orf" -> "Olympus RAW candidate"
            "rw2" -> "Panasonic RAW candidate"
            else -> "UNKNOWN"
        }
    }
}
