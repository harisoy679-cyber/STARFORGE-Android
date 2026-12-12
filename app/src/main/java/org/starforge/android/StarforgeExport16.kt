package org.starforge.android

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile

/** Lossless RGB 16-bit FITS and baseline TIFF exporters. */
object StarforgeExport16 {
    private data class Ppm(val width: Int, val height: Int, val offset: Long)

    private fun inspect(file: File): Ppm {
        RandomAccessFile(file, "r").use { raf ->
            fun token(): String {
                val out = StringBuilder()
                var b: Int
                while (true) {
                    b = raf.read()
                    if (b < 0) error("PPM header terpotong")
                    if (b == 35) {
                        while (raf.read() != 10 && raf.filePointer < raf.length()) {}
                        continue
                    }
                    if (b.toChar().isWhitespace()) continue
                    break
                }
                while (b >= 0 && !b.toChar().isWhitespace()) {
                    out.append(b.toChar()); b = raf.read()
                }
                if (b == 13 && raf.filePointer < raf.length()) {
                    val next = raf.read()
                    if (next != 10) raf.seek(raf.filePointer - 1)
                }
                return out.toString()
            }
            require(token() == "P6") { "Hasil bukan PPM RGB" }
            val w = token().toInt()
            val h = token().toInt()
            require(w > 0 && h > 0 && token() == "65535") { "Header PPM16 tidak valid" }
            require(w.toLong() * h.toLong() * 6L <= raf.length() - raf.filePointer) { "Data PPM tidak lengkap" }
            return Ppm(w, h, raf.filePointer)
        }
    }

    fun exportFits(ppm: File, output: File): File {
        val p = inspect(ppm)
        val cards = listOf(
            "SIMPLE  =                    T",
            "BITPIX  =                   16",
            "NAXIS   =                    3",
            "NAXIS1  =                    3",
            "NAXIS2  = ${p.width.toString().padStart(20)}",
            "NAXIS3  = ${p.height.toString().padStart(20)}",
            "BSCALE  =                    1",
            "BZERO   =                32768",
            "EXTEND  =                    T",
            "END"
        )
        output.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(output)).use { out ->
            val header = cards.joinToString("") { it.padEnd(80, ' ') }
            out.write(header.padEnd(((header.length + 2879) / 2880) * 2880, ' ').toByteArray(Charsets.US_ASCII))
            BufferedInputStream(FileInputStream(ppm)).use { input ->
                input.skipFully(p.offset)
                val buffer = ByteArray(64 * 1024)
                var n: Int
                while (input.read(buffer).also { n = it } >= 0) {
                    if (n % 2 != 0) error("Data RGB terpotong")
                    // FITS BZERO=32768: signed big-endian sample is the
                    // original unsigned sample with its high bit toggled.
                    var i = 0
                    while (i < n) {
                        buffer[i] = (buffer[i].toInt() xor 0x80).toByte()
                        i += 2
                    }
                    out.write(buffer, 0, n)
                }
            }
            val dataBytes = p.width.toLong() * p.height.toLong() * 6L
            repeat(((2880 - dataBytes % 2880) % 2880).toInt()) { out.write(0) }
        }
        return output
    }

    fun exportTiff(ppm: File, output: File): File {
        val p = inspect(ppm)
        val pixelBytes = p.width.toLong() * p.height.toLong() * 6L
        require(pixelBytes <= 0xffffffffL - 512L) { "TIFF klasik maksimum sekitar 4 GB" }
        val entries = 11
        val ifdOffset = 8
        val bitsOffset = ifdOffset + 2 + entries * 12 + 4
        val xResOffset = bitsOffset + 6
        val yResOffset = xResOffset + 8
        val pixelOffset = yResOffset + 8
        output.parentFile?.mkdirs()
        RandomAccessFile(output, "rw").use { out ->
            out.setLength(0)
            out.write(byteArrayOf(0x49, 0x49, 42, 0))
            out.writeU32(ifdOffset.toLong())
            out.seek(ifdOffset.toLong())
            out.writeU16(entries)
            fun entry(tag: Int, type: Int, count: Long, value: Long) {
                out.writeU16(tag); out.writeU16(type); out.writeU32(count); out.writeU32(value)
            }
            entry(256, 4, 1, p.width.toLong())
            entry(257, 4, 1, p.height.toLong())
            entry(258, 3, 3, bitsOffset.toLong())
            entry(259, 3, 1, 1)
            entry(262, 3, 1, 2)
            entry(273, 4, 1, pixelOffset.toLong())
            entry(277, 3, 1, 3)
            entry(278, 4, 1, p.height.toLong())
            entry(279, 4, 1, pixelBytes)
            entry(282, 5, 1, xResOffset.toLong())
            entry(283, 5, 1, yResOffset.toLong())
            out.writeU32(0)
            out.seek(bitsOffset.toLong()); repeat(3) { out.writeU16(16) }
            out.seek(xResOffset.toLong()); out.writeU32(72); out.writeU32(1)
            out.seek(yResOffset.toLong()); out.writeU32(72); out.writeU32(1)
        }
        // Bulk buffered writes avoid millions of tiny RandomAccessFile.write()
        // calls, which were a major export bottleneck on slower phone storage.
        RandomAccessFile(ppm, "r").use { src ->
            src.seek(p.offset)
            BufferedOutputStream(FileOutputStream(output, true), 1024 * 1024).use { out ->
                val buffer = ByteArray(1024 * 1024)
                var remaining = pixelBytes
                while (remaining > 0) {
                    val wanted = minOf(buffer.size.toLong(), remaining).toInt()
                    val n = src.read(buffer, 0, wanted)
                    if (n <= 0) error("Data PPM terpotong")
                    if (n % 2 != 0) error("Sampel 16-bit terpotong")
                    var i = 0
                    while (i < n) {
                        val first = buffer[i]
                        buffer[i] = buffer[i + 1]
                        buffer[i + 1] = first
                        i += 2
                    }
                    out.write(buffer, 0, n)
                    remaining -= n
                }
            }
        }
        return output
    }

    private fun RandomAccessFile.writeU16(value: Int) {
        write(value and 255); write((value ushr 8) and 255)
    }
    private fun RandomAccessFile.writeU32(value: Long) {
        write((value and 255).toInt()); write(((value ushr 8) and 255).toInt())
        write(((value ushr 16) and 255).toInt()); write(((value ushr 24) and 255).toInt())
    }
    private fun java.io.InputStream.skipFully(count: Long) {
        var left = count
        while (left > 0) {
            val skipped = skip(left)
            if (skipped > 0) left -= skipped else {
                if (read() < 0) error("Offset PPM di luar file")
                left--
            }
        }
    }
}
