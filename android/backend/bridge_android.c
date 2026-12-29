#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "_cgo_export.h"

static JavaVM *vm;
static jclass service;
static jmethodID protect;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *jvm, void *reserved) {
    JNIEnv *env;
    if ((*jvm)->GetEnv(jvm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    vm = jvm;
    jclass local = (*env)->FindClass(env, "app/waevue/demo/TunnelService");
    if (!local) return JNI_ERR;
    service = (*env)->NewGlobalRef(env, local);
    if (!service) return JNI_ERR;
    protect = (*env)->GetStaticMethodID(env, service, "protectSocket", "(I)Z");
    return protect ? JNI_VERSION_1_6 : JNI_ERR;
}

// Called once per outbound socket. No packet data crosses JNI.
int protectSocket(int fd) {
    JNIEnv *env;
    jint state = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6);
    if (state == JNI_EDETACHED) {
        if ((*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return 0;
    } else if (state != JNI_OK) return 0;
    jboolean ok = (*env)->CallStaticBooleanMethod(env, service, protect, fd);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        ok = JNI_FALSE;
    }
    if (state == JNI_EDETACHED) (*vm)->DetachCurrentThread(vm);
    return ok;
}

JNIEXPORT jboolean JNICALL Java_app_waevue_demo_Engine_launch(
        JNIEnv *env, jclass cls, jint fd, jstring path, jbyteArray json, jint mtu, jboolean ads, jbyteArray routes) {
    const char *dir = (*env)->GetStringUTFChars(env, path, NULL);
    if (!dir) return JNI_FALSE;
    jbyte *buf = (*env)->GetByteArrayElements(env, json, NULL);
    int ok = 0;
    if (buf) {
        jbyte *local = (*env)->GetByteArrayElements(env, routes, NULL);
        if (local) {
            ok = RunCore(fd, (char *)dir, buf, (*env)->GetArrayLength(env, json), mtu, ads,
                         local, (*env)->GetArrayLength(env, routes));
            (*env)->ReleaseByteArrayElements(env, routes, local, JNI_ABORT);
        }
        (*env)->ReleaseByteArrayElements(env, json, buf, JNI_ABORT);
    }
    (*env)->ReleaseStringUTFChars(env, path, dir);
    return ok;
}

JNIEXPORT void JNICALL Java_app_waevue_demo_Engine_stop(JNIEnv *env, jclass cls) {
    StopCore();
}

JNIEXPORT jlong JNICALL Java_app_waevue_demo_Engine_traffic(JNIEnv *env, jclass cls, jint i) {
    return Traffic(i);
}

// Go strings may hold any bytes. Java decodes them, NewStringUTF would reject invalid UTF-8.
static jbyteArray bytes(JNIEnv *env, char *text) {
    if (!text) return NULL;
    jsize n = (jsize)strlen(text);
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)text);
    free(text);
    return out;
}

JNIEXPORT jint JNICALL Java_app_waevue_demo_Engine_probe(JNIEnv *env, jclass cls, jstring path, jbyteArray json) {
    const char *dir = (*env)->GetStringUTFChars(env, path, NULL);
    if (!dir) return -1;
    jint ms = -1;
    jbyte *buf = (*env)->GetByteArrayElements(env, json, NULL);
    if (buf) {
        ms = ProbeCore((char *)dir, buf, (*env)->GetArrayLength(env, json));
        (*env)->ReleaseByteArrayElements(env, json, buf, JNI_ABORT);
    }
    (*env)->ReleaseStringUTFChars(env, path, dir);
    return ms;
}

JNIEXPORT jbyteArray JNICALL Java_app_waevue_demo_Engine_info(JNIEnv *env, jclass cls, jboolean full) {
    return bytes(env, InfoCore(full));
}

JNIEXPORT jint JNICALL Java_app_waevue_demo_Engine_ipv6(JNIEnv *env, jclass cls) {
    return Ipv6Core();
}

JNIEXPORT void JNICALL Java_app_waevue_demo_Engine_logLevel(JNIEnv *env, jclass cls, jint level, jboolean access) {
    SetLogLevel(level, access);
}

JNIEXPORT jbyteArray JNICALL Java_app_waevue_demo_Engine_logs(JNIEnv *env, jclass cls, jlong after) {
    return bytes(env, ReadLogs(after));
}

JNIEXPORT void JNICALL Java_app_waevue_demo_Engine_clearLogs(JNIEnv *env, jclass cls) {
    ClearLogs();
}

JNIEXPORT void JNICALL Java_app_waevue_demo_Engine_note(JNIEnv *env, jclass cls, jint severity, jstring line) {
    const char *text = (*env)->GetStringUTFChars(env, line, NULL);
    if (!text) return;
    NoteLog(severity, (char *)text);
    (*env)->ReleaseStringUTFChars(env, line, text);
}

JNIEXPORT jint JNICALL Java_app_waevue_demo_Engine_directPing(JNIEnv *env, jclass cls, jstring ip, jint port, jboolean udp) {
    const char *text = (*env)->GetStringUTFChars(env, ip, NULL);
    if (!text) return -1;
    jint ms = DirectPing((char *)text, port, udp);
    (*env)->ReleaseStringUTFChars(env, ip, text);
    return ms;
}

JNIEXPORT jbyteArray JNICALL Java_app_waevue_demo_Engine_check(JNIEnv *env, jclass cls, jstring ip, jint port, jboolean tls, jstring sni) {
    const char *address = (*env)->GetStringUTFChars(env, ip, NULL);
    if (!address) return NULL;
    const char *name = (*env)->GetStringUTFChars(env, sni, NULL);
    if (!name) {
        (*env)->ReleaseStringUTFChars(env, ip, address);
        return NULL;
    }
    char *result = CheckTarget((char *)address, port, tls, (char *)name);
    (*env)->ReleaseStringUTFChars(env, sni, name);
    (*env)->ReleaseStringUTFChars(env, ip, address);
    return bytes(env, result);
}

JNIEXPORT jbyteArray JNICALL Java_app_waevue_demo_Engine_geoIndex(JNIEnv *env, jclass cls, jstring path) {
    const char *dir = (*env)->GetStringUTFChars(env, path, NULL);
    if (!dir) return NULL;
    char *text = GeoIndex((char *)dir);
    (*env)->ReleaseStringUTFChars(env, path, dir);
    return bytes(env, text);
}

JNIEXPORT jint JNICALL Java_app_waevue_demo_Engine_ruleKind(JNIEnv *env, jclass cls, jstring rule) {
    const char *text = (*env)->GetStringUTFChars(env, rule, NULL);
    if (!text) return 0;
    jint kind = RuleKind((char *)text);
    (*env)->ReleaseStringUTFChars(env, rule, text);
    return kind;
}

JNIEXPORT void JNICALL Java_app_waevue_demo_Engine_trim(JNIEnv *env, jclass cls) {
    TrimMemory();
}
