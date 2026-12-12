package org.starforge.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

object Starforge16StackingWorkflow {
    private fun convert(context: Context, uri: Uri): Result<File> {
        val name = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0).orEmpty() else ""
            }.orEmpty()
        } catch (_: Exception) { uri.lastPathSegment.orEmpty() }
        return if (name.endsWith(".dng", true)) Raw16DemosaicManager.convert(context, uri)
        else StandardImage16Converter.convert(context, uri)
    }

    fun process(
        context: Context, lightFrames: List<Uri>, method: Int,
        darkFrames: List<Uri> = emptyList(), flatFrames: List<Uri> = emptyList(),
        biasFrames: List<Uri> = emptyList()
    ): String {
        if (lightFrames.size < 2) return "ERROR|Minimal dua frame LIGHT diperlukan"
        if (method !in 0..2) return "ERROR|Metode stacking tidak valid"
        if (flatFrames.isNotEmpty() && biasFrames.isEmpty())
            return "ERROR|FLAT memerlukan frame BIAS untuk koreksi yang benar"

        val temporary = mutableListOf<File>()
        var failureMessage = ""
        fun convertAll(items: List<Uri>, label: String): List<File>? {
            val result = mutableListOf<File>()
            for ((index, uri) in items.withIndex()) {
                val converted = convert(context, uri)
                if (converted.isFailure) {
                    failureMessage = "Gagal membaca " + label + " " + (index + 1) + ": " +
                        (converted.exceptionOrNull()?.message ?: "format tidak didukung")
                    return null
                }
                val file = converted.getOrThrow()
                result.add(file); temporary.add(file)
            }
            return result
        }
        return try {
            val lights = convertAll(lightFrames, "LIGHT") ?: return "ERROR|" + failureMessage
            val darks = convertAll(darkFrames, "DARK") ?: return "ERROR|" + failureMessage
            val flats = convertAll(flatFrames, "FLAT") ?: return "ERROR|" + failureMessage
            val biases = convertAll(biasFrames, "BIAS") ?: return "ERROR|" + failureMessage

            fun master(files: List<File>, label: String): File? {
                if (files.isEmpty()) return null
                if (files.size == 1) return files.first()
                val target = File(context.cacheDir, "starforge_master_" + label + "_" + System.nanoTime() + ".ppm")
                val result = RgbStacking16Manager.stack(files, target, RgbStackingManager.METHOD_AVERAGE)
                if (!result.startsWith("OK|")) {
                    target.delete(); throw IllegalStateException("Master " + label + " gagal: " + result)
                }
                temporary.add(target); return target
            }
            val masterDark = master(darks, "dark")
            val masterFlat = master(flats, "flat")
            val masterBias = master(biases, "bias")
            val calibratedLights = mutableListOf<File>()
            for ((index, light) in lights.withIndex()) {
                val calibrated = File(context.cacheDir, "starforge_calibrated_" + System.nanoTime() + "_" + index + ".ppm")
                val ok = DssNativeBridge.calibrateRgbPpm16(
                    light.absolutePath, masterDark?.absolutePath, masterFlat?.absolutePath,
                    masterBias?.absolutePath, calibrated.absolutePath
                )
                if (!ok || !calibrated.exists() || calibrated.length() <= 0L) {
                    calibrated.delete()
                    return "ERROR|Kalibrasi LIGHT " + (index + 1) +
                        " gagal. Periksa resolusi dan kombinasi DARK/FLAT/BIAS."
                }
                calibratedLights.add(calibrated); temporary.add(calibrated)
            }
            val output = File(context.getExternalFilesDir(null), "STARFORGE_Stacked16_" + System.currentTimeMillis() + ".ppm")
            val result = RgbStacking16Manager.stack(calibratedLights, output, method)
            if (!result.startsWith("OK|")) { output.delete(); return result }
            result
        } catch (error: UnsatisfiedLinkError) {
            "ERROR|Native RGB calibration engine tidak tersedia"
        } catch (error: Exception) {
            "ERROR|" + (error.message ?: "Stacking 16-bit gagal")
        } finally {
            temporary.forEach { it.delete() }
        }
    }
}
