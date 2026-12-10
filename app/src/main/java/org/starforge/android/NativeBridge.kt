package org.starforge.android

/**
 * JNI boundary for the future adapted DSS processing engine.
 * This bootstrap implementation only reports its development status.
 */
object NativeBridge {
    init {
        System.loadLibrary("starforge_native")
    }

    external fun engineStatus(): String
}
