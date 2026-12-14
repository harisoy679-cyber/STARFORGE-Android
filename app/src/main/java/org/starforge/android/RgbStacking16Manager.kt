
package org.starforge.android

import java.io.File

object RgbStacking16Manager {

    fun stack(
        inputFiles: List<File>,
        outputFile: File,
        method: Int,
        onProgress: ((Float) -> Unit)? = null,
        memoryBudgetMb: Int = 32
    ): String {

        if (Thread.currentThread().isInterrupted) throw InterruptedException("Proses stacking dibatalkan")

        if (inputFiles.size < 2) {
            return "ERROR|Minimal dua foto diperlukan"
        }

        if (method !in RgbStackingManager.METHOD_AVERAGE..RgbStackingManager.METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING) {
            return "ERROR|Metode stacking tidak valid"
        }

        val canonicalPaths = try {
            inputFiles.mapIndexed { index, file ->
                if (!file.exists() || !file.isFile || file.length() <= 0L) {
                    return "ERROR|File RGB16 ke-${index + 1} tidak tersedia: ${file.absolutePath}"
                }
                file.canonicalPath
            }
        } catch (error: Exception) {
            return "ERROR|Tidak dapat memeriksa file RGB16: ${error.message}"
        }
        if (canonicalPaths.toSet().size != canonicalPaths.size) {
            return "ERROR|Ada frame RGB16 duplikat yang menunjuk file sementara sama"
        }

        return try {
            val parent = outputFile.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return "ERROR|Tidak dapat membuat folder output native: ${parent.absolutePath}"
            }

            val paths = canonicalPaths.toTypedArray()
            // Reset progress/cancellation before starting the poller; cancellation after
            // this point is never overwritten by the Rust stack entry point.
            NativeBridge.setStackMemoryBudgetMb(memoryBudgetMb.coerceIn(8, 128))
            NativeBridge.prepareStacking16()
            onProgress?.invoke(0f)

            val poller = onProgress?.let { callback ->
                Thread {
                    try {
                        while (!Thread.currentThread().isInterrupted) {
                            callback(NativeBridge.stackingProgress16().coerceIn(0f, 1f))
                            Thread.sleep(400)
                        }
                    } catch (_: InterruptedException) {
                    } catch (_: Throwable) {
                    }
                }.apply { name = "STARFORGE-stack-progress"; isDaemon = true; start() }
            }
            val result = try {
                NativeBridge.stackRgbPpm16Files(paths, outputFile.absolutePath, method)
            } finally {
                poller?.interrupt()
            }

            if (result.startsWith("CANCELLED|")) {
                outputFile.delete()
                throw InterruptedException("Proses stacking dibatalkan")
            }

            if (!result.startsWith("OK|")) {
                // Keep any previous valid output intact; Rust writes to a unique temporary file.
                return result
            }

            if (!outputFile.exists() || outputFile.length() <= 0L) {
                outputFile.delete()
                return "ERROR|File hasil stacking 16-bit tidak ditemukan"
            }

            "$result|${outputFile.length()}"

        } catch (error: InterruptedException) {
            throw error
        } catch (error: UnsatisfiedLinkError) {
            "ERROR|Native 16-bit stacking engine tidak tersedia"
        } catch (error: Exception) {
            "ERROR|${error.message ?: "Kesalahan stacking 16-bit"}"
        }
    }
}
