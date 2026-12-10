
#include <jni.h>
#include <string>
#include <exception>

namespace starforge {

constexpr int NATIVE_API_VERSION = 1;

const char* engineStatus() noexcept {
    return "STARFORGE native core loaded. "
           "JNI interface ready. "
           "DSS processing engine integration pending.";
}

} // namespace starforge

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
