package org.starforge.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

object Starforge16StackingWorkflow {
    private const val REGISTRATION_TOLERANCE_PX = 1.0
    private const val MIN_RELATIVE_QUALITY = 0.6
    private fun convert(context: Context, uri: Uri, inUse: Collection<File> = emptyList()): Result<File> {
        val name = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0).orEmpty() else ""
            }.orEmpty()
        } catch (_: Exception) { uri.lastPathSegment.orEmpty() }
        return when {
            name.endsWith(".dng", true) -> Raw16DemosaicManager.convert(context, uri, inUse)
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
                // Mean integration is linear and fast. Cache it by the exact
                // source paths, sizes and timestamps to avoid rebuilding unchanged
                // masters on every stacking session.
                val result = RgbStacking16Manager.stack(
                    files, working, RgbStackingManager.METHOD_AVERAGE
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
            // A 2,500-star cap is already used for very large runs and provides
            // ample spatial coverage for the affine fit. Apply it from 100 frames
            // onward to reduce detector/matcher work on common 120-frame sessions.
            val registrationStarLimit = if (grayFiles.size >= 100) 2500 else 4000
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
            val bestScore = quality[referenceIndex][3]
            val qualityRejected = quality.indices.filter {
                it != referenceIndex && quality[it][3] < bestScore * MIN_RELATIVE_QUALITY
            }.toSet()
            val survivingByQuality = grayFiles.size - qualityRejected.size
            val rejectedForQuality = if (survivingByQuality >= 2) qualityRejected else emptySet()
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
            // A full preview integration at eight milestones repeatedly rereads the
            // same frames (roughly 4.5x the final integration work for 120 frames).
            // Generate one lightweight quarter-stack preview, then publish the final
            // master after the real integration below. This keeps live feedback while
            // limiting preview overhead to about 25% for large sessions.
            var livePreview: File? = null
            if (onLivePreview != null && alignedLights.size >= 8) {
                val count = (alignedLights.size / 4).coerceIn(2, 32)
                val preview = File(context.cacheDir, "starforge_live_preview_" + System.nanoTime() + ".ppm")
                temporary.add(preview)
                onProgress("Live stacking: preview awal dari " + count + "/" + alignedLights.size + " frame")
                val previewResult = RgbStacking16Manager.stack(
                    alignedLights.take(count), preview, RgbStackingManager.METHOD_AVERAGE
                )
                if (previewResult.startsWith("OK|") && preview.isFile && preview.length() > 0L) {
                    livePreview = preview
                    onLivePreview(preview, count, alignedLights.size)
                } else {
                    preview.delete()
                    temporary.remove(preview)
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
            // Size Rust tiles from the device's app memory class and currently
            // available RAM. Larger tiles reduce per-frame seeks and tile setup for
            // 1K-5K frame runs, while the cap avoids consuming the whole app heap.
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val memoryInfo = android.app.ActivityManager.MemoryInfo()
            activityManager?.getMemoryInfo(memoryInfo)
            val memoryClassMb = activityManager?.memoryClass ?: 128
            val availableMb = (memoryInfo.availMem / (1024L * 1024L)).toInt().coerceAtLeast(24)
            val stackBudgetMb = minOf(memoryClassMb / 4, availableMb / 8).coerceIn(24, 128)
            onProgress("Mengatur buffer stacking: " + stackBudgetMb + " MB untuk " + alignedLights.size + " frame")
            val result = RgbStacking16Manager.stack(
                alignedLights, output, method,
                onProgress = { fraction ->
                    onProgress("Integrasi Rust: ${(fraction * 100f).toInt().coerceIn(0, 100)}%")
                },
                memoryBudgetMb = stackBudgetMb
            )
            if (!result.startsWith("OK|")) { output.delete(); return result }
            // Reuse the completed master for the final live-preview refresh; do not
            // run another full integration merely to display the final frame count.
            if (onLivePreview != null && output.isFile && output.length() > 0L) {
                onLivePreview(output, alignedLights.size, alignedLights.size)
            }
            livePreview?.delete()
            livePreview?.let { temporary.remove(it) }
            // Correct only broad illumination gradients before denoising. The
            // coarse 128 px model and restrained strength reduce vignetting/airglow
            // without trying to model small nebula structures as background.
            val gradientCorrected = File(output.parentFile, output.nameWithoutExtension + "_gradient.ppm")
            onProgress("Mengestimasi dan mengoreksi gradien background secara konservatif")
            val backgroundApplied = try {
                AstroPostProcessing.removeBackgroundGradient16(
                    output.absolutePath, gradientCorrected.absolutePath,
                    // A broader, weaker model is less likely to subtract diffuse
                    // nebula emission as if it were a background gradient.
                    gridSize = 256, strength = 0.25
                )
            } catch (_: Throwable) { false }
            val backgroundSource = if (
                backgroundApplied && gradientCorrected.isFile && gradientCorrected.length() > 32L
            ) gradientCorrected else output

            // Reduce chroma speckle after background correction. Preserve the
            // 16-bit integrated master as fallback if either optional stage fails.
            onProgress("Mengurangi noise warna secara edge-aware")
            val enhanced = File(output.parentFile, output.nameWithoutExtension + "_denoised.ppm")
            val denoiseApplied = try {
                AstroPostProcessing.denoiseChroma16(
                    backgroundSource.absolutePath, enhanced.absolutePath, 0.35
                )
            } catch (_: Throwable) { false }
            val finalSource = if (
                denoiseApplied && enhanced.isFile && enhanced.length() > 32L
            ) enhanced else backgroundSource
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
                gradientCorrected.delete()
                output.delete()
                return "ERROR|Memori habis saat ekspor. File sementara dibersihkan; coba ekspor JPEG saja atau gunakan resolusi lebih rendah."
            } catch (exportError: Exception) {
                fits.delete()
                enhanced.delete()
                gradientCorrected.delete()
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
                if (finalSource != gradientCorrected && gradientCorrected.exists()) gradientCorrected.delete()
                        }
            "OK|OUTPUT:" + finalSource.absolutePath + "|REGISTERED:" + registrationReports.joinToString(",") +
                "|CROP:" + crop.width + "x" + crop.height +
                "|BACKGROUND:" + backgroundApplied + "|DENOISE:" + (finalSource == enhanced) + "|FITS:" + fits.absolutePath + "|" + tiffGalleryResult + "|" + galleryResult
        } catch (error: InterruptedException) {
            "ERROR|Proses stacking dibatalkan"
        } catch (error: OutOfMemoryError) {
            "ERROR|Memori perangkat tidak cukup pada tahap stacking/ekspor. Frame kerja akan dibersihkan; kurangi resolusi atau jumlah frame untuk sesi ini."
        } catch (error: UnsatisfiedLinkError) {
            "ERROR|Native RGB calibration engine tidak tersedia"
        } catch (error: InterruptedException) {
            throw error
        } catch (error: Exception) {
            "ERROR|" + (error.message ?: "Stacking 16-bit gagal")
        } finally {
            temporary.forEach { it.delete() }
        }
    }
}
