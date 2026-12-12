package org.starforge.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

object Starforge16StackingWorkflow {
    fun process(context: Context, lightFrames: List<Uri>, method: Int): String {
        if (lightFrames.size < 2) return "ERROR|Minimal dua frame LIGHT diperlukan"
        if (method !in 0..2) return "ERROR|Metode stacking tidak valid"
        val rgb16Files = mutableListOf<File>()
        return try {
            for ((index, uri) in lightFrames.withIndex()) {
                val name = try {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0).orEmpty() else ""
                    }.orEmpty()
                } catch (_: Exception) { uri.lastPathSegment.orEmpty() }
                val conversion = if (name.endsWith(".dng", true)) {
                    Raw16DemosaicManager.convert(context, uri)
                } else {
                    StandardImage16Converter.convert(context, uri)
                }
                if (conversion.isFailure) {
                    return "ERROR|Gagal membaca frame LIGHT ${index + 1} ($name): ${conversion.exceptionOrNull()?.message}"
                }
                rgb16Files.add(conversion.getOrThrow())
            }
            val outputFile = File(context.getExternalFilesDir(null), "STARFORGE_Stacked16_${System.currentTimeMillis()}.ppm")
            val result = RgbStacking16Manager.stack(rgb16Files, outputFile, method)
            if (!result.startsWith("OK|")) { outputFile.delete(); return result }
            result
        } catch (error: Exception) {
            "ERROR|${error.message ?: "Stacking 16-bit gagal"}"
        } finally {
            rgb16Files.forEach { it.delete() }
        }
    }
}
