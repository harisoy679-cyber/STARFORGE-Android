
package org.starforge.android

/**
 * JNI interface for the STARFORGE native engine.
 */
object NativeBridge {

    init {
        System.loadLibrary("starforge_native")
    }

    external fun engineStatus(): String

    external fun decodeRawMosaic(
        inputPath: String,
        outputPath: String
    ): String

    external fun demosaicRawToPpm(
        inputPath: String,
        outputPath: String
    ): String
}
