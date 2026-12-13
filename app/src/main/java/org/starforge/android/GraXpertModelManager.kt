package org.starforge.android

import android.content.Context
import android.net.Uri
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.io.FileOutputStream

/** Private storage and graph validation for a user-supplied GraXpert ONNX model. */
object GraXpertModelManager {
    private const val MODEL_NAME = "graxpert_background.onnx"
    private fun modelFile(context: Context) = File(context.filesDir, MODEL_NAME)

    fun status(context: Context): String {
        val file = modelFile(context)
        return if (file.isFile && file.length() > 0L) "Imported · " + (file.length() / (1024 * 1024)) + " MiB · not validated" else "No model imported"
    }

    fun importModel(context: Context, uri: Uri): String {
        val target = modelFile(context)
        val temp = File(context.filesDir, MODEL_NAME + ".part")
        context.contentResolver.openInputStream(uri)?.use { input -> FileOutputStream(temp).use { output -> input.copyTo(output, 1024 * 1024) } } ?: error("Cannot open model")
        require(temp.length() > 1024L * 1024L) { "File too small for GraXpert model" }
        require(temp.length() <= 1024L * 1024L * 1024L) { "Model exceeds 1 GiB limit" }
        if (target.exists() && !target.delete()) error("Cannot replace existing model")
        if (!temp.renameTo(target)) { temp.copyTo(target, overwrite = true); temp.delete() }
        return "Imported · " + (target.length() / (1024 * 1024)) + " MiB · tap Validate Model"
    }

    fun validate(context: Context): String {
        val file = modelFile(context)
        if (!file.isFile || file.length() == 0L) return "No GraXpert model imported"
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(2)
        options.setInterOpNumThreads(1)
        try {
            OrtEnvironment.getEnvironment().createSession(file.absolutePath, options).use { session ->
                if (!session.inputNames.contains("gen_input_image")) return "Invalid model: missing gen_input_image input"
                val info = session.inputInfo["gen_input_image"]?.info as? TensorInfo
                val shape = info?.shape
                if (shape != null && shape.size == 4 && ((shape[1] > 0 && shape[1] != 256L) || (shape[2] > 0 && shape[2] != 256L) || (shape[3] > 0 && shape[3] != 3L))) return "Input shape mismatch; expected [1,256,256,3]"
                if (session.outputNames.isEmpty()) return "Invalid model: no output tensor"
                return "VALIDATED · gen_input_image · 256 × 256 RGB · ONNX Runtime CPU"
            }
        } catch (error: Exception) { return "Validation failed: " + (error.message ?: "invalid ONNX graph") }
        finally { options.close() }
    }
}