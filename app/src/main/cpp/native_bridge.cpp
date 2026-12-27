#include <jni.h>
#include <android/log.h>
#include "uinput_engine.h"
#include "evdev_monitor.h"

#define LOG_TAG "GamyHubNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static gamyhub::UinputEngine gEngine;
static gamyhub::EvdevMonitor gEvdev;

static JavaVM* gJvm = nullptr;
static jobject gCallbackObj = nullptr;
static jmethodID gOnKeyMethod = nullptr;
static jmethodID gOnRelMethod = nullptr;
static jmethodID gOnBtnMethod = nullptr;

static JNIEnv* getEnv(bool& didAttach) {
    didAttach = false;
    if (!gJvm) return nullptr;
    JNIEnv* env = nullptr;
    jint res = gJvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (res == JNI_EDETACHED) {
        if (gJvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            didAttach = true;
        } else {
            return nullptr;
        }
    }
    return env;
}

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /* reserved */) {
    gJvm = vm;
    return JNI_VERSION_1_6;
}

// --- uinput multi-touch ---

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeOpen(
    JNIEnv* /* env */, jobject /* thiz */, jint width, jint height
) {
    bool ok = gEngine.openDevice(width, height);
    if (ok) LOGI("Virtual touch device opened (%dx%d)", width, height);
    else LOGE("Failed to open /dev/uinput");
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeClose(JNIEnv* /* env */, jobject /* thiz */) {
    gEngine.closeDevice();
    LOGI("Virtual touch device closed");
}

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeIsOpen(JNIEnv* /* env */, jobject /* thiz */) {
    return gEngine.isOpen() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeTouchDown(
    JNIEnv* /* env */, jobject /* thiz */, jint slot, jint x, jint y
) {
    return gEngine.touchDown(slot, x, y) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeTouchMove(
    JNIEnv* /* env */, jobject /* thiz */, jint slot, jint x, jint y
) {
    return gEngine.touchMove(slot, x, y) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeTouchUp(
    JNIEnv* /* env */, jobject /* thiz */, jint slot
) {
    return gEngine.touchUp(slot) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeReleaseAll(JNIEnv* /* env */, jobject /* thiz */) {
    gEngine.releaseAll();
}

// --- evdev monitor (EVIOCGRAB) ---

JNIEXPORT jboolean JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeStartEvdev(
    JNIEnv* env, jobject /* thiz */, jobject callbackObj
) {
    gEvdev.stop();
    if (gCallbackObj) {
        env->DeleteGlobalRef(gCallbackObj);
        gCallbackObj = nullptr;
    }

    if (!callbackObj) return JNI_FALSE;
    jclass cls = env->GetObjectClass(callbackObj);
    gOnKeyMethod = env->GetMethodID(cls, "onNativeKey", "(II)V");
    gOnRelMethod = env->GetMethodID(cls, "onNativeRel", "(II)V");
    gOnBtnMethod = env->GetMethodID(cls, "onNativeBtn", "(II)V");
    if (!gOnKeyMethod || !gOnRelMethod || !gOnBtnMethod) {
        LOGE("Missing callback methods on EvdevCallback");
        return JNI_FALSE;
    }

    gCallbackObj = env->NewGlobalRef(callbackObj);

    bool ok = gEvdev.start(
        [](int linuxCode, int value) {
            bool attached = false;
            JNIEnv* e = getEnv(attached);
            if (e && gCallbackObj && gOnKeyMethod) {
                e->CallVoidMethod(gCallbackObj, gOnKeyMethod, linuxCode, value);
            }
            if (attached && gJvm) gJvm->DetachCurrentThread();
        },
        [](int dx, int dy) {
            bool attached = false;
            JNIEnv* e = getEnv(attached);
            if (e && gCallbackObj && gOnRelMethod) {
                e->CallVoidMethod(gCallbackObj, gOnRelMethod, dx, dy);
            }
            if (attached && gJvm) gJvm->DetachCurrentThread();
        },
        [](int btn, int value) {
            bool attached = false;
            JNIEnv* e = getEnv(attached);
            if (e && gCallbackObj && gOnBtnMethod) {
                e->CallVoidMethod(gCallbackObj, gOnBtnMethod, btn, value);
            }
            if (attached && gJvm) gJvm->DetachCurrentThread();
        }
    );

    LOGI("Evdev monitor started=%d devices=%d", ok ? 1 : 0, gEvdev.openDeviceCount());
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeSetEvdevGrab(
    JNIEnv* /* env */, jobject /* thiz */, jboolean grabKeyboard, jboolean grabPointer
) {
    gEvdev.setGrabState(grabKeyboard == JNI_TRUE, grabPointer == JNI_TRUE);
}

JNIEXPORT jint JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeEvdevDeviceCount(
    JNIEnv* /* env */, jobject /* thiz */
) {
    return gEvdev.openDeviceCount();
}

JNIEXPORT void JNICALL
Java_com_gamyhub_x_engine_NativeUinputBridge_nativeStopEvdev(JNIEnv* env, jobject /* thiz */) {
    gEvdev.stop();
    if (gCallbackObj) {
        env->DeleteGlobalRef(gCallbackObj);
        gCallbackObj = nullptr;
    }
    LOGI("Evdev monitor stopped");
}

} // extern "C"
