#include <arpa/inet.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#include "_cgo_export.h"

enum { MAX_CONFIG_BYTES = 256 * 1024 };

static void wipe_and_free(void *buffer, size_t size)
{
    volatile unsigned char *bytes = buffer;
    while (size-- > 0)
        *bytes++ = 0;
    free(buffer);
}

static int open_resolver(JNIEnv *env, jobject vpn, const char *ip, int port)
{
    struct sockaddr_in v4 = { .sin_family = AF_INET, .sin_port = htons(port) };
    struct sockaddr_in6 v6 = { .sin6_family = AF_INET6, .sin6_port = htons(port) };
    const struct sockaddr *address;
    socklen_t size;
    if (inet_pton(AF_INET, ip, &v4.sin_addr) == 1) {
        address = (const struct sockaddr *)&v4;
        size = sizeof(v4);
    } else if (inet_pton(AF_INET6, ip, &v6.sin6_addr) == 1) {
        address = (const struct sockaddr *)&v6;
        size = sizeof(v6);
    } else {
        return -1;
    }

    jclass type = (*env)->GetObjectClass(env, vpn);
    if (!type)
        return -1;
    jmethodID protect = (*env)->GetMethodID(env, type, "protect", "(I)Z");
    (*env)->DeleteLocalRef(env, type);
    if (!protect)
        return -1;

    int fd = socket(address->sa_family, SOCK_DGRAM | SOCK_CLOEXEC, IPPROTO_UDP);
    if (fd < 0)
        return -1;
    jboolean allowed = (*env)->CallBooleanMethod(env, vpn, protect, (jint)fd);
    if ((*env)->ExceptionCheck(env) || !allowed || connect(fd, address, size) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

JNIEXPORT jstring JNICALL
Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_startProxy(JNIEnv *env, jobject self, jstring dns1, jstring dns2)
{
    const char *primary = (*env)->GetStringUTFChars(env, dns1, NULL);
    if (!primary)
        return NULL;
    const char *secondary = (*env)->GetStringUTFChars(env, dns2, NULL);
    if (!secondary) {
        (*env)->ReleaseStringUTFChars(env, dns1, primary);
        return NULL;
    }
    char *password = GoStartProxy((char *)primary, (char *)secondary);
    (*env)->ReleaseStringUTFChars(env, dns2, secondary);
    (*env)->ReleaseStringUTFChars(env, dns1, primary);
    if (!password)
        return NULL;
    jstring result = (*env)->NewStringUTF(env, password);
    wipe_and_free(password, strlen(password));
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_proxyRunning(JNIEnv *env, jobject self)
{
    return GoProxyRunning() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_stopProxy(JNIEnv *env, jobject self)
{
    GoStopProxy();
}

JNIEXPORT jlong JNICALL
Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_addClone(JNIEnv *env, jobject self, jint weight)
{
    return GoAddClone(weight);
}

JNIEXPORT void JNICALL
Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_removeClone(JNIEnv *env, jobject self, jlong handle)
{
    GoRemoveClone(handle);
}

JNIEXPORT jboolean JNICALL
Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_setDraining(JNIEnv *env, jobject self, jlong handle, jboolean draining)
{
    return GoSetDraining(handle, draining == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_setWeight(JNIEnv *env, jobject self, jlong handle, jint weight)
{
    GoSetWeight(handle, weight);
}

JNIEXPORT void JNICALL
Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_setLoadBalancing(JNIEnv *env, jobject self, jint mode)
{
    GoSetLoadBalancing(mode);
}

JNIEXPORT jlongArray JNICALL
Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_cloneStats(JNIEnv *env, jobject self, jlong handle)
{
    int64_t stats[6];
    if (!GoCloneStats(handle, stats))
        return NULL;
    jlong values[] = { stats[0], stats[1], stats[2], stats[3], stats[4], stats[5] };
    jlongArray result = (*env)->NewLongArray(env, 6);
    if (result)
        (*env)->SetLongArrayRegion(env, result, 0, 6, values);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_connectClone(JNIEnv *env, jobject self, jlong handle,
                                                  jstring ip, jint port, jbyteArray config,
                                                  jobject vpn)
{
    const char *address = (*env)->GetStringUTFChars(env, ip, NULL);
    if (!address)
        return NULL;
    int fd = open_resolver(env, vpn, address, port);
    (*env)->ReleaseStringUTFChars(env, ip, address);
    if (fd < 0) {
        if ((*env)->ExceptionCheck(env))
            return NULL;
        return (*env)->NewStringUTF(env, "resolver");
    }

    jsize size = (*env)->GetArrayLength(env, config);
    if (size <= 0 || size > MAX_CONFIG_BYTES) {
        close(fd);
        return (*env)->NewStringUTF(env, "settings");
    }
    char *payload = malloc(size);
    if (!payload) {
        close(fd);
        return (*env)->NewStringUTF(env, "config");
    }
    (*env)->GetByteArrayRegion(env, config, 0, size, (jbyte *)payload);
    if ((*env)->ExceptionCheck(env)) {
        wipe_and_free(payload, size);
        close(fd);
        return NULL;
    }
    char *status = GoConnectClone(handle, fd, payload, size);
    wipe_and_free(payload, size);
    jstring result = (*env)->NewStringUTF(env, status);
    free(status);
    return result;
}
