package org.starforge.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

object Starforge16StackingWorkflow {
    private const val REGISTRATION_TOLERANCE_PX = 1.0
    // DNG is TIFF-based. Some SAF providers return a generic MIME type and
    // hide the filename, so inspect IFD0 for the mandatory DNGVersion tag.
    private fun hasDngHeader(context: Context, uri: Uri): Boolean {
        return try {
            val bytes = ByteArray(64 * 1024)
            var count = 0
            context.contentResolver.openInputStream(uri)?.use { input ->
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read <= 0) break
                    count += read
                }
            } ?: return false
            if (count < 14) return false
            val littleEndian = bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte()
            val bigEndian = bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte()
            if (!littleEndian && !bigEndian) return false
            fun u16(offset: Int): Int {
                if (offset < 0 || offset + 2 > count) return -1
                val a = bytes[offset].toInt() and 0xff
                val b = bytes[offset + 1].toInt() and 0xff
                return if (littleEndian) a or (b shl 8) else (a shl 8) or b
            }
            fun u32(offset: Int): Long {
                if (offset < 0 || offset + 4 > count) return -1L
                val a = bytes[offset].toLong() and 0xff
                val b = bytes[offset + 1].toLong() and 0xff
                val d = bytes[offset + 2].toLong() and 0xff
                val e = bytes[offset + 3].toLong() and 0xff
                return if (littleEndian) a or (b shl 8) or (d shl 16) or (e shl 24)
                    else (a shl 24) or (b shl 16) or (d shl 8) or e
            }
            if (u16(2) != 42) return false
            val ifd = u32(4)
            if (ifd < 8 || ifd > count - 2L) return false
            val entries = u16(ifd.toInt())
            if (entries < 0) return false
            for (index in 0 until entries) {
                val entry = ifd.toInt() + 2 + index * 12
                if (entry + 12 > count) break
                // Tag 50706 (0xC612), type BYTE, count >= 4: DNGVersion.
                if (u16(entry) == 0xC612 && u16(entry + 2) == 1 &&
                    u32(entry + 4) >= 4L) return true
            }
            false
        } catch (_: Exception) { false }
    }

    private fun convert(context: Context, uri: Uri, inUse: Collection<File> = emptyList()): Result<File> {
        val name = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0).orEmpty() else ""
            }.orEmpty()
        } catch (_: Exception) { uri.lastPathSegment.orEmpty() }
        // SAF providers do not always expose the original filename. Prefer
        // the provider MIME type as a second DNG signal so valid RAW files are
        // not accidentally sent through the ordinary bitmap decoder.
        val mimeType = try { context.contentResolver.getType(uri).orEmpty() } catch (_: Exception) { "" }
        val isDng = name.endsWith(".dng", true) || mimeType.contains("dng", true) || hasDngHeader(context, uri)
        return when {
            isDng -> Raw16DemosaicManager.convert(context, uri, inUse)
            name.endsWith(".fits", true) || name.endsWith(".fit", true) ||
                name.endsWith(".fts", true) -> Fits16Converter.convert(context, uri)
            else -> StandardImage16Converter.convert(context, uri)
        }
    }


    private data class Crop(val left: Int, val top: Int, val width: Int, val height: Int)

    private fun checkCancelled() {
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedException("Proses stacking dibatalkan")
        }
    }

    /**
     * Remove orphaned working images left behind when Android kills the process,
     * the device runs out of storage, or the user force-closes STARFORGE.
     * Only STARFORGE-owned transient files are eligible; calibration and decoded
     * RAW caches are deliberately preserved.
     */
    private fun cleanupOrphanedWorkingFiles(cacheDir: File) {
        val now = System.currentTimeMillis()
        val staleAfter = 6L * 60L * 60L * 1000L
        val prefixes = listOf(
            "starforge_rgb16_", "starforge_luma_", "starforge_aligned_",
            "starforge_calibrated_", "starforge_live_preview_"
        )
        cacheDir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val ownedWorking = prefixes.any { file.name.startsWith(it) }
            val oldStackMaster = file.name.startsWith("STARFORGE_Stacked16_") &&
                now - file.lastModified() > staleAfter
            // A new stacking run is serialized by MainActivity, so no valid
            // working file from a previous run is still in use here.
            if (ownedWorking || oldStackMaster) file.delete()
        }
    }

    private fun cacheKey(label: String, files: List<File>): String {
        val source = buildString {
            // Bump this whenever master-frame construction semantics change.
            // Prevents old Average-only masters from being silently reused after
            // switching to robust outlier rejection.
            append("STARFORGE_MASTER_CALIBRATION_V2|")
            append(label)
            files.forEach { file ->
                append('|').append(file.canonicalPath)
                append('|').append(file.length())
                append('|').append(file.lastModified())
            }
        }
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(source.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun trimMasterCache(directory: File, keep: File) {
        val files = directory.listFiles()?.filter {
            it.isFile && it.name.startsWith("master_") && it != keep
        }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() } + keep.length()
        val limit = 768L * 1024L * 1024L
        for (file in files) {
            if (total <= limit) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    private fun readPpmDimensions(file: File): Pair<Int, Int> {
        file.inputStream().buffered().use { input ->
            fun token(): String {
                val b = StringBuilder()
                var c: Int
                do {
                    c = input.read()
                    if (c == '#'.code) { while (input.read() != '\n'.code) {} }
                } while (c >= 0 && c.toChar().isWhitespace())
                while (c >= 0 && !c.toChar().isWhitespace()) { b.append(c.toChar()); c = input.read() }
                // CRLF is one logical header separator; consume the LF so it
                // cannot be mistaken for the first byte of 16-bit pixel data.
                if (c == '\r'.code && input.markSupported()) {
                    input.mark(1)
                    if (input.read() != '\n'.code) input.reset()
                }
                return b.toString()
            }
            require(token() == "P6") { "Header PPM tidak valid" }
            val w = token().toInt()
            val h = token().toInt()
            require(w > 0 && h > 0) { "Dimensi PPM tidak valid" }
            require(token() == "65535") { "Frame bukan PPM 16-bit" }
            return w to h
        }
    }

    // Find the largest conservative rectangle that remains valid in every transformed frame.
    private fun commonValidCrop(width: Int, height: Int, transforms: List<DoubleArray>): Crop? {
        // First calculate the valid horizontal interval for every output row.
        // The previous implementation intersected every row in a long run and
        // only evaluated the rectangle when that run ended. With even a small
        // field rotation this could choose a nearly zero-width full-height crop
        // instead of a much larger rectangle covering almost the whole image.
        val rowLeft = IntArray(height)
        val rowRight = IntArray(height) { width - 1 }
        val rowValid = BooleanArray(height)

        for (y in 0 until height) {
            var left = 0.0
            var right = (width - 1).toDouble()
            var valid = true
            for (t in transforms) {
                fun constrain(a: Double, b: Double, low: Double, high: Double): Boolean {
                    if (kotlin.math.abs(a) < 1e-9) return b in low..high
                    val x1 = (low - b) / a
                    val x2 = (high - b) / a
                    left = maxOf(left, minOf(x1, x2))
                    right = minOf(right, maxOf(x1, x2))
                    return left <= right
                }
                if (!constrain(t[0], t[1] * y + t[2], 1.0, width - 2.0) ||
                    !constrain(t[3], t[4] * y + t[5], 1.0, height - 2.0)) {
                    valid = false
                    break
                }
            }
            val l = kotlin.math.ceil(left).toInt().coerceAtLeast(0)
            val r = kotlin.math.floor(right).toInt().coerceAtMost(width - 1)
            if (valid && r - l + 1 >= 16) {
                rowLeft[y] = l
                rowRight[y] = r
                rowValid[y] = true
            }
        }

        // Search for the maximum-area axis-aligned rectangle shared by all
        // transforms. Intersecting intervals can only shrink as rows are added,
        // so each top row can stop as soon as the overlap becomes invalid.
        var best: Crop? = null
        var bestArea = 0L
        for (top in 0 until height) {
            if (!rowValid[top]) continue
            var left = 0
            var right = width - 1
            for (bottom in top until height) {
                if (!rowValid[bottom]) break
                left = maxOf(left, rowLeft[bottom])
                right = minOf(right, rowRight[bottom])
                val cropWidth = right - left + 1
                if (cropWidth < 16) break
                val cropHeight = bottom - top + 1
                if (cropHeight < 16) continue
                val area = cropWidth.toLong() * cropHeight.toLong()
                if (area > bestArea) {
                    bestArea = area
                    best = Crop(left, top, cropWidth, cropHeight)
                }
            }
        }
        return best
    }

    fun process(
        context: Context, lightFrames: List<Uri>, method: Int,
        darkFrames: List<Uri> = emptyList(), flatFrames: List<Uri> = emptyList(),
        biasFrames: List<Uri> = emptyList(),
        onProgress: (String) -> Unit = {},
        onLivePreview: ((File, Int, Int) -> Unit)? = null,
        outputTreeUri: Uri? = null
    ): String {
        if (lightFrames.size < 2) return "ERROR|Minimal dua frame LIGHT diperlukan"
        if (method !in 0..RgbStackingManager.METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING) return "ERROR|Metode stacking tidak valid"
        // FLAT-only calibration is supported by the native engine: when no BIAS
        // is supplied, the flat's own pedestal is retained. BIAS remains optional.
        val temporary = mutableListOf<File>()
        // Includes persistent decoded DNG cache files as well as this run's temporary frames.
        // The RAW cache trimmer must never evict a frame already collected for this stack.
        val activeConvertedFiles = linkedSetOf<File>()
        var failureMessage = ""
        fun convertAll(items: List<Uri>, label: String): List<File>? {
            val result = mutableListOf<File>()
            for ((index, uri) in items.withIndex()) {
                checkCancelled()
                onProgress("Membaca " + label + " " + (index + 1) + "/" + items.size)
                val converted = convert(context, uri, activeConvertedFiles)
                if (converted.isFailure) {
                    failureMessage = "Gagal membaca " + label + " " + (index + 1) + ": " +
                        (converted.exceptionOrNull()?.message ?: "format tidak didukung")
                    return null
                }
                val file = converted.getOrThrow()
                if (!file.exists() || !file.isFile || file.length() <= 0L) {
                    failureMessage = "Konversi " + label + " " + (index + 1) +
                        " tidak menghasilkan file PPM yang valid: " + file.absolutePath
                    return null
                }
                val canonical = file.canonicalFile
                if (label == "LIGHT" && index == 0) {
                    // PPM16 is approximately six bytes per pixel. Peak workspace includes
                    // all converted inputs, aligned LIGHT frames, one integration output,
                    // and up to three calibration masters, plus safety headroom.
                    val frameBytes = canonical.length().toDouble()
                    val allInputs = lightFrames + darkFrames + flatFrames + biasFrames
                    // Reused DNG-to-PPM cache files already occupy storage and must not
                    // be counted as new writes against usableSpace on repeat stacks.
                    val cachedInputs = allInputs.filter {
                        Raw16DemosaicManager.cachedPpm(context, it) != null
                    }.toSet()
                    val uncachedInputs = allInputs.size.toLong() - cachedInputs.size
                    val cachedLightInputs = lightFrames.count { it in cachedInputs }.toLong()
                    val masterCount = listOf(darkFrames, flatFrames, biasFrames).count { it.size > 1 }
                    // LIGHT conversions are replaced by aligned outputs one at a time.
                    // Do not count a second complete LIGHT set when calibration is off:
                    // that false 2x estimate rejects valid 100-frame sessions on phones.
                    // With calibration, decoded RAW caches may coexist with calibrated LIGHTs.
                    val calibrationRequested = darkFrames.isNotEmpty() ||
                        flatFrames.isNotEmpty() || biasFrames.isNotEmpty()
                    // Only cached LIGHTs need an additional calibrated copy; ordinary
                    // temporary conversions are deleted as each calibrated frame is written.
                    val calibrationCopies = if (calibrationRequested) cachedLightInputs else 0L
                    // Reserve two full-frame equivalents for integration + denoised master,
                    // plus calibration masters and 10% filesystem/header safety margin.
                    val estimatedPeak = frameBytes *
                        (uncachedInputs + calibrationCopies + 2L + masterCount) * 1.10
                    val available = context.cacheDir.usableSpace.toDouble()
                    if (estimatedPeak > available) {
                        failureMessage = "Ruang penyimpanan tidak cukup untuk stacking aman. " +
                            "Perkiraan kebutuhan sementara " + (estimatedPeak / (1024.0 * 1024.0 * 1024.0)).let { "%.2f GB".format(java.util.Locale.US, it) } +
                            ", tersedia " + (available / (1024.0 * 1024.0 * 1024.0)).let { "%.2f GB".format(java.util.Locale.US, it) } +
                            ". Kurangi jumlah frame atau kosongkan penyimpanan terlebih dahulu."
                        canonical.takeIf { it.name.startsWith("starforge_rgb16_") }?.delete()
                        return null
                    }
                }
                if (result.any { it.canonicalFile == canonical }) {
                    failureMessage = "Dua frame " + label + " menunjuk file sementara yang sama: " +
                        canonical.absolutePath
                    return null
                }
                result.add(canonical)
                activeConvertedFiles.add(canonical)
                // Decoded DNG cache files persist across sessions; ordinary
                // conversion intermediates remain session-scoped.
                if (!canonical.name.startsWith("starforge_raw16_cache_")) {
                    temporary.add(canonical)
                }
            }
            return result
        }
        return try {
            onProgress("Memeriksa ruang kerja sementara")
            if (!context.cacheDir.exists() && !context.cacheDir.mkdirs()) {
                return "ERROR|Tidak dapat membuat folder cache STARFORGE"
            }
            // Reclaim stale intermediates from earlier force-closed/failed runs
            // before creating dozens of large 16-bit working frames.
            cleanupOrphanedWorkingFiles(context.cacheDir)
            val lights = convertAll(lightFrames, "LIGHT") ?: return "ERROR|" + failureMessage
            val darks = convertAll(darkFrames, "DARK") ?: return "ERROR|" + failureMessage
            val flats = convertAll(flatFrames, "FLAT") ?: return "ERROR|" + failureMessage
            val biases = convertAll(biasFrames, "BIAS") ?: return "ERROR|" + failureMessage

            fun master(files: List<File>, label: String): File? {
                if (files.isEmpty()) return null
                checkCancelled()
                if (files.size == 1) return files.first()
                val cacheDir = File(context.cacheDir, "calibration_masters")
                if (!cacheDir.exists() && !cacheDir.mkdirs()) {
                    throw IllegalStateException("Tidak dapat membuat cache master kalibrasi")
                }
                val target = File(cacheDir, "master_" + cacheKey(label, files) + ".ppm")
                if (target.isFile && target.length() > 0L) {
                    target.setLastModified(System.currentTimeMillis())
                    onProgress("Memakai master " + label + " dari cache")
                    return target
                }
                val working = File(cacheDir, "working_" + System.nanoTime() + ".ppm")
                // Robust calibration masters reject transient hot pixels, cosmic
                // rays and occasional frame defects instead of allowing them to bias
                // every calibrated LIGHT. The native implementation falls back to
                // averaging when fewer than three source frames are available.
                onProgress("Menyusun master " + label.uppercase() +
                    " dengan Median Kappa-Sigma (" + files.size + " frame)")
                val result = RgbStacking16Manager.stack(
                    files, working, RgbStackingManager.METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING
                )
                if (!result.startsWith("OK|") || !working.isFile || working.length() <= 0L) {
                    working.delete()
                    throw IllegalStateException("Master " + label + " gagal: " + result)
                }
                if (target.exists()) target.delete()
                if (!working.renameTo(target)) {
                    working.copyTo(target, overwrite = true)
                    working.delete()
                }
                trimMasterCache(cacheDir, target)
                return target
            }
            onProgress("Membuat master kalibrasi")
            val masterDark = master(darks, "dark")
            val masterFlat = master(flats, "flat")
            val masterBias = master(biases, "bias")
            val hasCalibration = masterDark != null || masterFlat != null || masterBias != null
            // Avoid a full-resolution read/write pass when no calibration frames were supplied.
            val calibratedLights = if (!hasCalibration) {
                lights
            } else {
                val calibrated = mutableListOf<File>()
                for ((index, light) in lights.withIndex()) {
                    checkCancelled()
                    val target = File(context.cacheDir, "starforge_calibrated_" + System.nanoTime() + "_" + index + ".ppm")
                    val ok = DssNativeBridge.calibrateRgbPpm16(
                        light.absolutePath, masterDark?.absolutePath, masterFlat?.absolutePath,
                        masterBias?.absolutePath, target.absolutePath
                    )
                    if (!ok || !target.exists() || target.length() <= 0L) {
                        target.delete()
                        return "ERROR|Kalibrasi LIGHT " + (index + 1) +
                            " gagal. Periksa resolusi dan kombinasi DARK/FLAT/BIAS."
                    }
                    calibrated.add(target); temporary.add(target)
                    // Once calibration has been materialized, discard the
                    // uncalibrated full-resolution conversion immediately.
                    if (!light.name.startsWith("starforge_raw16_cache_")) {
                        light.delete()
                        temporary.remove(light)
                    }
                }
                calibrated
            }
            // Use 2x binned luminance for registration. Full-resolution registration
            // multiplies native detector memory (16-bit image + float detector image)
            // for every frame pair without materially improving global affine fitting.
            // The fitted transform is mapped back to full-resolution coordinates below.
            val registrationScale = 2
            val binCentre = (registrationScale - 1) / 2.0
            val grayFiles = calibratedLights.mapIndexed { index, file ->
                checkCancelled()
                onProgress("Menyiapkan luminance " + (index + 1) + "/" + calibratedLights.size)
                val gray = File(context.cacheDir, "starforge_luma_" + System.nanoTime() + "_" + index + ".pgm")
                if (!DssNativeBridge.createLuminancePgm16(file.absolutePath, gray.absolutePath, registrationScale)) {
                    gray.delete()
                    throw IllegalStateException("Gagal membuat luminance frame " + (index + 1) + " untuk registrasi bintang")
                }
                temporary.add(gray)
                gray
            }
            // Pick the sharpest/highest-star-count frame as the registration reference,
            // rather than assuming the first imported exposure is the best one.
            // Large runs cap detector feature counts to keep per-frame registration
            // work and temporary detector allocations bounded. The 2,500-star cap
            // still provides ample spatial coverage for the affine fit.
            val registrationStarLimit = if (grayFiles.size >= 500) 2500 else 4000
            val quality = grayFiles.mapIndexed { index, gray ->
                checkCancelled()
                onProgress("Menilai kualitas frame " + (index + 1) + "/" + grayFiles.size)
                val q = DssNativeBridge.measureFrameQuality(gray.absolutePath, 1200.0, registrationStarLimit)
                if (q.size >= 4) q else doubleArrayOf(0.0, 0.0, 1.0, 0.0)
            }
            val starCounts = quality.map { it[0].toInt() }
            val referenceIndex = quality.indices.maxByOrNull { quality[it][3] } ?: 0
            if (starCounts[referenceIndex] < 8 || quality[referenceIndex][3] <= 0.0) {
                return "ERROR|Tidak ditemukan cukup bintang tajam untuk registrasi pada seluruh LIGHT"
            }
            // Quality selects the sharpest registration reference, but is not
            // a hard LIGHT-frame rejection criterion. A softer frame can still
            // contribute real nebula signal and improve final SNR when its stars
            // register reliably. Reject it only if registration/overlap checks fail.
            val rejectedForQuality = emptySet<Int>()
            val transforms = mutableListOf(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0))
            val registrationReports = mutableListOf<String>()
            val registeredLights = mutableListOf<File>()
            registeredLights.add(calibratedLights[referenceIndex])
            registrationReports.add("F" + (referenceIndex + 1) + ":REFERENCE_" + starCounts[referenceIndex] + "STARS_Q" + "%.3f".format(java.util.Locale.US, quality[referenceIndex][3]))
            for (index in grayFiles.indices) {
                if (index == referenceIndex) continue
                if (index in rejectedForQuality) {
                    registrationReports.add("F" + (index + 1) + ":REJECTED_BLURRY_Q" +
                        "%.3f".format(java.util.Locale.US, quality[index][3]))
                    calibratedLights[index].delete()
                    temporary.remove(calibratedLights[index])
                    continue
                }
                onProgress("Menyelaraskan bintang " + (index + 1) + "/" + grayFiles.size)
                val fit = DssNativeBridge.registerAffine(
                    grayFiles[referenceIndex].absolutePath, grayFiles[index].absolutePath,
                    1200.0, registrationStarLimit, REGISTRATION_TOLERANCE_PX
                )
                if (fit.size < 9) {
                    registrationReports.add("F" + (index + 1) + ":REJECTED_NO_MATCH_Q" + "%.3f".format(java.util.Locale.US, quality[index][3]))
                    calibratedLights[index].delete()
                    temporary.remove(calibratedLights[index])
                    continue
                }
                val inliers = fit[6].toInt()
                val matches = fit[7].toInt()
                val ratio = if (matches > 0) inliers.toDouble() / matches else 0.0
                val scaleX = kotlin.math.hypot(fit[0], fit[3])
                val scaleY = kotlin.math.hypot(fit[1], fit[4])
                val determinant = fit[0] * fit[4] - fit[1] * fit[3]
                val residualP95 = fit[8]
                val valid = inliers >= 12 && ratio >= 0.12 && determinant > 0.0 &&
                    scaleX in 0.85..1.15 && scaleY in 0.85..1.15 &&
                    residualP95.isFinite() && residualP95 <= REGISTRATION_TOLERANCE_PX &&
                    fit.take(6).all { it.isFinite() }
                if (!valid) {
                    registrationReports.add("F" + (index + 1) + ":REJECTED_" + inliers + "of" + matches + "_Q" + "%.3f".format(java.util.Locale.US, quality[index][3]))
                    calibratedLights[index].delete()
                    temporary.remove(calibratedLights[index])
                    continue
                }
                transforms.add(doubleArrayOf(
                    fit[0], fit[1], fit[2] * registrationScale +
                        (1.0 - fit[0] - fit[1]) * binCentre,
                    fit[3], fit[4], fit[5] * registrationScale +
                        (1.0 - fit[3] - fit[4]) * binCentre
                ))
                registeredLights.add(calibratedLights[index])
                registrationReports.add("F" + (index + 1) + ":KEEP_" + inliers + "of" + matches + "_Q" + "%.3f".format(java.util.Locale.US, quality[index][3]))
            }
            // Luminance proxies are no longer needed after registration. Remove
            // them now instead of retaining one extra file per LIGHT until export.
            grayFiles.forEach { gray ->
                gray.delete()
                temporary.remove(gray)
            }
            if (registeredLights.size < 2) {
                return "ERROR|Frame yang lolos registrasi kurang dari dua. Laporan: " +
                    registrationReports.joinToString(",")
            }

            // Registration may reject and delete the original first LIGHT.
            // Use the first surviving registered frame as the reference.
            val referenceFrame = registeredLights.firstOrNull()
                ?: return "ERROR|Tidak ada frame LIGHT yang tersisa setelah registrasi"
            if (!referenceFrame.isFile || referenceFrame.length() <= 0L) {
                return "ERROR|Frame referensi hasil registrasi tidak ditemukan: " + referenceFrame.name
            }
            val dimensions = try {
                readPpmDimensions(referenceFrame)
            } catch (error: Exception) {
                return "ERROR|PPM frame referensi tidak dapat dibaca (" +
                    referenceFrame.absolutePath + "): " + (error.message ?: "header rusak")
            }
            val crop = commonValidCrop(dimensions.first, dimensions.second, transforms)
                ?: return "ERROR|Area overlap antar frame terlalu kecil untuk stacking"
            val alignedLights = mutableListOf<File>()
            val fullFrameCrop = crop.left == 0 && crop.top == 0 &&
                crop.width == dimensions.first && crop.height == dimensions.second
            for ((index, light) in registeredLights.withIndex()) {
                checkCancelled()
                onProgress("Mengoreksi posisi frame " + (index + 1) + "/" + registeredLights.size)
                val t = transforms[index]
                val identity = kotlin.math.abs(t[0] - 1.0) < 1e-9 &&
                    kotlin.math.abs(t[1]) < 1e-9 && kotlin.math.abs(t[2]) < 1e-9 &&
                    kotlin.math.abs(t[3]) < 1e-9 && kotlin.math.abs(t[4] - 1.0) < 1e-9 &&
                    kotlin.math.abs(t[5]) < 1e-9
                // Skip unnecessary resampling when the transform and crop are both identity.
                if (identity && fullFrameCrop) {
                    alignedLights.add(light)
                    continue
                }
                val aligned = File(context.cacheDir, "starforge_aligned_" + System.nanoTime() + "_" + index + ".ppm")
                if (!DssNativeBridge.warpRgbPpm16(light.absolutePath, aligned.absolutePath,
                        t, crop.left, crop.top, crop.width, crop.height)) {
                    aligned.delete()
                    return "ERROR|Penyelarasan frame " + (index + 1) + " gagal saat resampling"
                }
                alignedLights.add(aligned); temporary.add(aligned)
                // The registered output replaces this full-size source frame.
                light.delete()
                temporary.remove(light)
            }

            // Optional progressive integration for the Live Stacking workspace.
            // Refresh at a few milestones rather than after every frame so that
            // preview generation does not dominate the final integration time.
            // Repeated full-resolution preview integrations multiply disk I/O
            // dramatically on large sessions. For 101+ frames, skip optional
            // milestones and reserve storage bandwidth for the final master.
            if (onLivePreview != null && alignedLights.size in 2..100) {
                val livePreview = File(context.cacheDir, "starforge_live_preview_" + System.nanoTime() + ".ppm")
                temporary.add(livePreview)
                // Full-frame integration is expensive on mobile: rebuilding an
                // average from 1/8-step milestones repeatedly performs near-quadratic
                // work for large sessions. Use at most three useful checkpoints.
                val milestones = sortedSetOf(2, maxOf(2, alignedLights.size / 2), alignedLights.size)
                    .filter { it <= alignedLights.size }
                for (count in milestones.sorted()) {
                    onProgress("Live stacking: memperbarui preview " + count + "/" + alignedLights.size)
                    val previewResult = RgbStacking16Manager.stack(
                        alignedLights.take(count), livePreview, RgbStackingManager.METHOD_AVERAGE
                    )
                    if (previewResult.startsWith("OK|") && livePreview.isFile && livePreview.length() > 0L) {
                        onLivePreview(livePreview, count, alignedLights.size)
                    }
                }
            }

            // Keep the full-resolution PPM preview in cache, not the user's
            // permanent output folder. FITS/TIFF are the exported deliverables.
            val output = File(context.cacheDir, "STARFORGE_Stacked16_" + System.currentTimeMillis() + ".ppm")
            onProgress("Menggabungkan " + alignedLights.size + " frame 16-bit — tahap integrasi")
            val missingBeforeIntegration = alignedLights.withIndex().firstOrNull {
                !it.value.isFile || it.value.length() <= 0L
            }
            if (missingBeforeIntegration != null) {
                val missing = missingBeforeIntegration.value
                return "ERROR|Frame hilang sebelum integrasi (" +
                    (missingBeforeIntegration.index + 1) + "/" + alignedLights.size +
                    "): " + missing.absolutePath
            }
            val result = RgbStacking16Manager.stack(alignedLights, output, method)
            if (!result.startsWith("OK|")) { output.delete(); return result }
            // Apply restrained, edge-aware denoising after integration. The native
            // pass streams three scanlines only: chroma speckle is reduced more
            // strongly than luminance so faint nebula structure and star edges remain.
            // Keep the untouched integrated master as a fallback if denoising fails.
            onProgress("Mengurangi noise warna dan luminance secara edge-aware")
            val exportSource = output
            val enhanced = File(output.parentFile, output.nameWithoutExtension + "_denoised.ppm")
            val denoiseApplied = try {
                AstroPostProcessing.denoiseChroma16(output.absolutePath, enhanced.absolutePath, 0.55)
            } catch (_: Throwable) { false }
            val finalSource = if (denoiseApplied && enhanced.isFile && enhanced.length() > 32L) enhanced else output
            val gradientCorrected = File(output.parentFile, output.nameWithoutExtension + "_gradient.ppm")
            val fits = File(context.getExternalFilesDir(null) ?: context.filesDir,
                "STARFORGE_16BIT_" + System.currentTimeMillis() + ".fits")
            var tiffGalleryResult = "TIFF:NOT_SAVED"
            var galleryResult = "GALLERY:NOT_SAVED"
            try {
                onProgress("Mengekspor master FITS 16-bit")
                StarforgeExport16.exportFits(finalSource, fits)
                // Publish a real 16-bit TIFF directly to Pictures/STARFORGE
                // through MediaStore. A cacheDir TIFF is not a Gallery export.
                onProgress("Menyimpan TIFF 16-bit ke Pictures/STARFORGE")
                tiffGalleryResult = Tiff16Exporter.saveToGallery(context, finalSource, outputTreeUri).fold(
                    { "TIFF:SAVED:$it" },
                    { "TIFF:ERROR:${it.message ?: "ekspor TIFF gagal"}" }
                )
                // A TIFF provider failure must not cancel the JPEG preview export.
                // Keep the error in the result string and continue with other formats.
                // Create a Gallery-friendly JPEG view; preserve the 16-bit masters.
                onProgress("Membuat JPEG pratinjau untuk Galeri")
                val gallery = ImageExportManager.savePpmPreviewToGallery(
                    context, finalSource, is16Bit = true, maxDimension = 2560,
                    outputTreeUri = outputTreeUri
                )
                galleryResult = gallery.fold(
                    { "GALLERY:SAVED:$it" },
                    { "GALLERY:ERROR:${it.message ?: "ekspor JPEG gagal"}" }
                )
                // Keep the PPM master in cache until the preview dialog closes.
                // The dialog owns cleanup; deleting here made the preview and its
                // "Save TIFF" action point at a file that no longer existed.
            } catch (exportError: OutOfMemoryError) {
                fits.delete()
                enhanced.delete()
                output.delete()
                return "ERROR|Memori habis saat ekspor. File sementara dibersihkan; coba ekspor JPEG saja atau gunakan resolusi lebih rendah."
            } catch (exportError: Exception) {
                fits.delete()
                enhanced.delete()
                output.delete()
                return "ERROR|Stack berhasil tetapi ekspor FITS/TIFF gagal: " +
                    (exportError.message ?: "kesalahan format")
            } finally {
                // FITS and TIFF are the deliverables. Full-size PPM files are
                // working buffers and must not accumulate in user storage.
                // The preview dialog owns the denoised PPM when it is the
                // selected result. Remove it only when denoising failed.
                if (finalSource != enhanced && enhanced.exists()) enhanced.delete()
                if (finalSource != output && output.exists()) output.delete()
                if (gradientCorrected.exists()) gradientCorrected.delete()
                        }
            "OK|OUTPUT:" + finalSource.absolutePath + "|REGISTERED:" + registrationReports.joinToString(",") +
                "|CROP:" + crop.width + "x" + crop.height +
                "|BACKGROUND:" + (exportSource == gradientCorrected) + "|DENOISE:" + (finalSource == enhanced) + "|FITS:" + fits.absolutePath + "|" + tiffGalleryResult + "|" + galleryResult
        } catch (error: InterruptedException) {
            "ERROR|Proses stacking dibatalkan"
        } catch (error: OutOfMemoryError) {
            "ERROR|Memori perangkat tidak cukup pada tahap stacking/ekspor. Frame kerja akan dibersihkan; kurangi resolusi atau jumlah frame untuk sesi ini."
        } catch (error: UnsatisfiedLinkError) {
            "ERROR|Native RGB calibration engine tidak tersedia"
        } catch (error: Exception) {
            "ERROR|" + (error.message ?: "Stacking 16-bit gagal")
        } finally {
            temporary.forEach { it.delete() }
        }
    }
}
