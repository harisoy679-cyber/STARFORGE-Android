
package org.starforge.android

import java.io.File

object RgbStacking16Manager {

    fun stack(
        inputFiles: List<File>,
        outputFile: File,
        method: Int
    ): String {

        if (inputFiles.size < 2) {
            return "ERROR|Minimal dua foto diperlukan"
        }

        if (method !in RgbStackingManager.METHOD_AVERAGE..RgbStackingManager.METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING) {
            return "ERROR|Metode stacking tidak valid"
        }

        for ((index, file) in inputFiles.withIndex()) {
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                return "ERROR|File RGB16 ke-${index + 1} tidak ditemukan"
            }
        }

        return try {
            outputFile.parentFile?.mkdirs()

            val paths = inputFiles.map {
                it.absolutePath
            }.toTypedArray()

            val result = NativeBridge.stackRgbPpm16Files(
                paths,
                outputFile.absolutePath,
                method
            )

            if (!result.startsWith("OK|")) {
                outputFile.delete()
                return result
            }

            if (!outputFile.exists() || outputFile.length() <= 0L) {
                outputFile.delete()
                return "ERROR|File hasil stacking 16-bit tidak ditemukan"
            }

            "$result|${outputFile.length()}"

        } catch (error: UnsatisfiedLinkError) {
            "ERROR|Native 16-bit stacking engine tidak tersedia"
        } catch (error: Exception) {
            "ERROR|${error.message ?: "Kesalahan stacking 16-bit"}"
        }
    }
}
