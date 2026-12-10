#include <jni.h>

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_engineStatus(JNIEnv* env, jobject /* thiz */) {
    constexpr char kStatus[] =
        "Native bridge loaded. DSS engine port is not integrated yet.";
    return env->NewStringUTF(kStatus);
}
