package org.starforge.android

import android.content.Context
import android.net.Uri
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.io.FileOutputStream

/** User-supplied StarNet-family ONNX model storage and graph validation.
 * StarNet/StarNet2 weights are not redistributed or bundled by STARFORGE.
 */
object StarNetModelManager {
    private const val MODEL_NAME = "starnet_star_removal.onnx"
    private fun modelFile(context: Context) = File(context.filesDir, MODEL_NAME)

    fun status(context: Context): String {
        val file = modelFile(context)
        return if (file.isFile && file.length() > 0L) "Imported · " + (file.length() / (1024 * 1024)) + " MiB · not validated" else "No StarNet model imported"
    }

    fun importModel(context: Context, uri: Uri): String {
        val target = modelFile(context)
        val temp = File(context.filesDir, MODEL_NAME + ".part")
        context.contentResolver.openInputStream(uri)?.use { input -> FileOutputStream(temp).use { output -> input.copyTo(output, 1024 * 1024) } } ?: error("Cannot open StarNet model")
        require(temp.length() > 1024L * 1024L) { "File too small for a StarNet ONNX model" }
        require(temp.length() <= 1024L * 1024L * 1024L) { "Model exceeds 1 GiB limit" }
        if (target.exists() && !target.delete()) error("Cannot replace previous StarNet model")
        if (!temp.renameTo(target)) { temp.copyTo(target, overwrite = true); temp.delete() }
        return "Imported · " + (target.length() / (1024 * 1024)) + " MiB · validate ONNX graph"
    }

    fun validate(context: Context): String {
        val file = modelFile(context)
        if (!file.isFile || file.length() == 0L) return "No StarNet model imported"
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(2)
        options.setInterOpNumThreads(1)
        try {
            OrtEnvironment.getEnvironment().createSession(file.absolutePath, options).use { session ->
                if (session.inputNames.isEmpty()) return "Invalid ONNX: no input tensors"
                if (session.outputNames.isEmpty()) return "Invalid ONNX: no output tensors"
                val summary = session.inputNames.joinToString()
                return "ONNX GRAPH VALID · inputs: " + summary + " · outputs: " + session.outputNames.joinToString() + ". Inference compatibility still requires model-specific tests."
            }
        } catch (error: Exception) { return "StarNet validation failed: " + (error.message ?: "invalid ONNX graph") }
        finally { options.close() }
    }
}