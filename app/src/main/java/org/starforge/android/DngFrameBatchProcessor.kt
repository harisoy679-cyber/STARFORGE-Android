
package org.starforge.android

import android.content.Context
import android.net.Uri
import java.io.File

object DngFrameBatchProcessor {

    fun convert(
        context: Context,
        inputUris: List<Uri>
    ): Result<List<File>> {

        if (inputUris.size < 2) {
            return Result.failure(
                Exception("Minimal dua frame DNG diperlukan")
            )
        }

        val outputFiles = mutableListOf<File>()

        for ((index, uri) in inputUris.withIndex()) {

            val result = RawMosaicDecoder.demosaic(
                context,
                uri
            )

            if (!result.startsWith("OK|")) {
                outputFiles.forEach { it.delete() }

                return Result.failure(
                    Exception(
                        "Gagal memproses frame ${index + 1}: $result"
                    )
                )
            }

            val outputPath = result.split("|").lastOrNull()

            if (outputPath.isNullOrBlank()) {
                outputFiles.forEach { it.delete() }

                return Result.failure(
                    Exception("Lokasi RGB frame ${index + 1} tidak ditemukan")
                )
            }

            val outputFile = File(outputPath)

            if (!outputFile.exists() || outputFile.length() <= 0L) {
                outputFiles.forEach { it.delete() }

                return Result.failure(
                    Exception("RGB frame ${index + 1} tidak valid")
                )
            }

            outputFiles.add(outputFile)
        }

        return Result.success(outputFiles)
    }
}
