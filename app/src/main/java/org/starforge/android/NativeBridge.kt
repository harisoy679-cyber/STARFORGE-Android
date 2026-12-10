
package org.starforge.android

/**
 * Kotlin interface for the STARFORGE native processing engine.
 *
 * This stage establishes the JNI boundary.
 * DSS processing functions will be added after
 * the native session implementation is ready.
 */
object NativeBridge {

    const val API_VERSION = 1

    init {
        System.loadLibrary("starforge_native")
    }

    /**
     * Returns the native engine status.
     */
    external fun engineStatus(): String

    /**
     * Returns the native API version.
     */
    fun apiVersion(): Int = API_VERSION

    /**
     * Checks whether the native library is available.
     */
    fun isLoaded(): Boolean {
        return try {
            engineStatus().isNotBlank()
        } catch (error: UnsatisfiedLinkError) {
            false
        } catch (error: Exception) {
            false
        }
    }
}
