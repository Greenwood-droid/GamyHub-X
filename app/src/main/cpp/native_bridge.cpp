#include <jni.h>
#include <android/log.h>
#include "uinput_engine.h"

#define LOG_TAG "GamyHubUinput"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static gamyhub::UinputEngine gEngine;

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeOpen(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint width,
    jint height
) {
    bool ok = gEngine.openDevice(width, height);
    if (ok) {
        LOGI("Virtual touch device opened (%dx%d)", width, height);
    } else {
        LOGE("Failed to open /dev/uinput");
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeClose(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    gEngine.closeDevice();
    LOGI("Virtual touch device closed");
}

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeIsOpen(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    return gEngine.isOpen() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeTouchDown(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint slot,
    jint x,
    jint y
) {
    return gEngine.touchDown(slot, x, y) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeTouchMove(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint slot,
    jint x,
    jint y
) {
    return gEngine.touchMove(slot, x, y) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeTouchUp(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint slot
) {
    return gEngine.touchUp(slot) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeReleaseAll(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    gEngine.releaseAll();
}

} // extern "C"
