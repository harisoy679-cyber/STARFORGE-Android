
#include <jni.h>
#include <libraw/libraw.h>
#include <cstdio>

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_engineStatus(
        JNIEnv* env,
        jobject /* thiz */) {

    char status[160];

    const char* version = LibRaw::version();

    if (version != nullptr) {
        std::snprintf(
            status,
            sizeof(status),
            "STARFORGE native core loaded. LibRaw %s connected.",
            version
        );
    } else {
        std::snprintf(
            status,
            sizeof(status),
            "STARFORGE native core loaded, but LibRaw version is unavailable."
        );
    }

    return env->NewStringUTF(status);
}
