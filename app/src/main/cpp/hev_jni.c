#include <jni.h>
#include <stdint.h>
#include <stddef.h>

#include "hev-main.h"

#ifndef HEV_PINNED_REVISION
#error "The application must compile HEV with an immutable source revision"
#endif

JNIEXPORT jstring JNICALL
Java_io_github_firstagentdev_byezapret_HevNativeBridge_nativeRevision(
    JNIEnv *env, jobject instance) {
    (void)instance;
    return (*env)->NewStringUTF(env, HEV_PINNED_REVISION);
}

JNIEXPORT jlongArray JNICALL
Java_io_github_firstagentdev_byezapret_HevNativeBridge_nativeStats(
    JNIEnv *env, jobject instance) {
    (void)instance;
    size_t tx_packets = SIZE_MAX;
    size_t tx_bytes = SIZE_MAX;
    size_t rx_packets = SIZE_MAX;
    size_t rx_bytes = SIZE_MAX;
    jlong values[4];

    hev_socks5_tunnel_stats(&tx_packets, &tx_bytes, &rx_packets, &rx_bytes);
    values[0] = tx_packets == SIZE_MAX ? -1 : (jlong)tx_packets;
    values[1] = tx_bytes == SIZE_MAX ? -1 : (jlong)tx_bytes;
    values[2] = rx_packets == SIZE_MAX ? -1 : (jlong)rx_packets;
    values[3] = rx_bytes == SIZE_MAX ? -1 : (jlong)rx_bytes;

    jlongArray result = (*env)->NewLongArray(env, 4);
    if (result == NULL) return NULL;
    (*env)->SetLongArrayRegion(env, result, 0, 4, values);
    return result;
}
