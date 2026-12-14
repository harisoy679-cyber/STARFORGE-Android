
package org.starforge.android

/**
 * JNI interface for the STARFORGE native engine.
 */
object NativeBridge {

    init {
        System.loadLibrary("starforge_native")
    }

    // Native engine status
    external fun engineStatus(): String

    // Runs a deterministic Rust-kernel smoke test through JNI.
    external fun rustCoreSelfTest(): String

    // Verifies bounded Rust tile extraction and layer recomposition through JNI.
    external fun rustTileSelfTest(): String

    // Stream RGB32F layer files through bounded Rust tiles.
    external fun processStarLayerFiles(
        firstPath: String,
        secondPath: String,
        outputPath: String,
        width: Int,
        height: Int,
        tilePixels: Int,
        mode: Int,
        opacity: Float
    ): String

    // Decode RAW DNG into 16-bit grayscale PGM mosaic
    external fun decodeRawMosaic(
        inputPath: String,
        outputPath: String
    ): String

    // Convert RAW DNG to 8-bit RGB PPM
    external fun demosaicRawToPpm(
        inputPath: String,
        outputPath: String
    ): String

    // Convert RAW DNG to 16-bit RGB PPM
    external fun demosaicRawToPpm16(
        inputPath: String,
        outputPath: String
    ): String

    // Existing 8-bit RGB stacking
    external fun stackRgbPpmFiles(
        inputPaths: Array<String>,
        outputPath: String,
        method: Int
    ): String

    // New 16-bit RGB stacking
    external fun stackRgbPpm16Files(
        inputPaths: Array<String>,
        outputPath: String,
        method: Int
    ): String

    // Controls the active Rust out-of-core stack. Progress is a fraction from 0.0 to 1.0.
    external fun prepareStacking16()
    external fun cancelStacking16()
    external fun stackingProgress16(): Float
    external fun setStackMemoryBudgetMb(megabytes: Int)
}
