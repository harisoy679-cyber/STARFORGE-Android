
#include <jni.h>
#include <exception>

namespace starforge {

constexpr jint NATIVE_API_VERSION = 1;

// Status native core STARFORGE.
const char* engineStatus() noexcept {
    return "STARFORGE native core loaded. "
           "JNI interface ready. "
           "DSS processing engine integration pending.";
}

// Versi API native.
jint apiVersion() noexcept {
    return NATIVE_API_VERSION;
}

} // namespace starforge

// JNI: mengambil status native core.
extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_engineStatus(
        JNIEnv* env,
        jobject /* thiz */) {

    try {
        return env->NewStringUTF(starforge::engineStatus());
    } catch (...) {
        return env->NewStringUTF(
            "STARFORGE native core error."
        );
    }
}

// JNI: mengambil versi API native.
extern "C"
JNIEXPORT jint JNICALL
Java_org_starforge_android_NativeBridge_nativeApiVersion(
        JNIEnv* /* env */,
        jobject /* thiz */) {

    return starforge::apiVersion();
}
