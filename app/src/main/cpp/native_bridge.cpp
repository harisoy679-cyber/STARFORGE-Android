
package org.starforge.android

/**
 * JNI interface for STARFORGE native processing core.
 *
 * This interface prepares communication between
 * Kotlin and the native C++ engine.
 */
object NativeBridge {

    init {
        System.loadLibrary("starforge_native")
    }

    /**
     * Returns native engine status.
     */
    external fun engineStatus(): String

    /**
     * Returns native API version from C++.
     */
    external fun nativeApiVersion(): Int

    /**
     * Checks native API compatibility.
     */
    fun isCompatible(): Boolean {
        return try {
            nativeApiVersion() == 1 &&
                engineStatus().isNotBlank()
        } catch (error: Exception) {
            false
        } catch (error: UnsatisfiedLinkError) {
            false
        }
    }
}
