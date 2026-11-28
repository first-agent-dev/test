#include <jni.h>
#include <stdint.h>
#include <stddef.h>
#include <pthread.h>

#include <lwip/init.h>
#include <hev-task-system.h>
#include <hev-socks5-misc.h>

#include "hev-config.h"
#include "hev-logger.h"
#include "hev-main.h"
#include "hev-socks5-logger.h"
#include "hev-socks5-tunnel.h"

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

/* The service owns the ParcelFileDescriptor; this code only borrows its fd. */
static pthread_mutex_t hev_runner_mutex = PTHREAD_MUTEX_INITIALIZER;
static int hev_runner_active;
static int hev_runner_initialized;

static void
notify_initialization(JNIEnv *env, jobject callback, jint result)
{
    jclass klass = (*env)->GetObjectClass(env, callback);
    if (klass == NULL)
        return;

    jmethodID method = (*env)->GetMethodID(env, klass, "onInitialized", "(I)V");
    if (method != NULL)
        (*env)->CallVoidMethod(env, callback, method, result);
    (*env)->DeleteLocalRef(env, klass);
}

JNIEXPORT jint JNICALL
Java_io_github_firstagentdev_byezapret_HevNativeBridge_nativeRun(
    JNIEnv *env, jobject instance, jstring config, jint tun_fd, jobject callback)
{
    (void)instance;
    const char *config_bytes = NULL;
    int logger_ready = 0;
    int socks5_logger_ready = 0;
    int task_system_ready = 0;
    int lwip_ready = 0;
    int tunnel_ready = 0;
    int result = -1;
    jboolean notified = JNI_FALSE;

    pthread_mutex_lock(&hev_runner_mutex);
    if (hev_runner_active) {
        pthread_mutex_unlock(&hev_runner_mutex);
        notify_initialization(env, callback, -1);
        return -1;
    }
    hev_runner_active = 1;
    hev_runner_initialized = 0;
    pthread_mutex_unlock(&hev_runner_mutex);

    if (config == NULL || tun_fd < 0)
        goto cleanup;

    config_bytes = (*env)->GetStringUTFChars(env, config, NULL);
    if (config_bytes == NULL)
        goto cleanup;

    if (hev_config_init_from_str((const unsigned char *)config_bytes,
                                 (unsigned int)(*env)->GetStringUTFLength(env, config)) < 0)
        goto cleanup;
    (*env)->ReleaseStringUTFChars(env, config, config_bytes);
    config_bytes = NULL;

    const char *log_file = hev_config_get_misc_log_file();
    int log_level = hev_config_get_misc_log_level();
    hev_socks5_set_connect_timeout(hev_config_get_misc_connect_timeout());
    hev_socks5_set_tcp_timeout(hev_config_get_misc_tcp_read_write_timeout());
    hev_socks5_set_udp_timeout(hev_config_get_misc_udp_read_write_timeout());
    hev_socks5_set_udp_recv_buffer_size(hev_config_get_misc_udp_recv_buffer_size());

    if (hev_logger_init(log_level, log_file) < 0)
        goto cleanup;
    logger_ready = 1;
    if (hev_socks5_logger_init(log_level, log_file) < 0)
        goto cleanup;
    socks5_logger_ready = 1;
    if (hev_task_system_init() < 0)
        goto cleanup;
    task_system_ready = 1;

    lwip_init();
    lwip_ready = 1;
    if (hev_socks5_tunnel_init(tun_fd) < 0)
        goto cleanup;
    tunnel_ready = 1;

    pthread_mutex_lock(&hev_runner_mutex);
    hev_runner_initialized = 1;
    pthread_mutex_unlock(&hev_runner_mutex);
    notify_initialization(env, callback, 0);
    notified = JNI_TRUE;

    result = hev_socks5_tunnel_run();

cleanup:
    if (config_bytes != NULL)
        (*env)->ReleaseStringUTFChars(env, config, config_bytes);
    if (tunnel_ready)
        hev_socks5_tunnel_fini();
    if (lwip_ready)
        lwip_fini();
    if (task_system_ready)
        hev_task_system_fini();
    if (socks5_logger_ready)
        hev_socks5_logger_fini();
    if (logger_ready)
        hev_logger_fini();

    pthread_mutex_lock(&hev_runner_mutex);
    hev_runner_initialized = 0;
    hev_runner_active = 0;
    pthread_mutex_unlock(&hev_runner_mutex);

    if (!notified)
        notify_initialization(env, callback, -1);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_io_github_firstagentdev_byezapret_HevNativeBridge_nativeStop(
    JNIEnv *env, jobject instance)
{
    (void)env;
    (void)instance;
    pthread_mutex_lock(&hev_runner_mutex);
    int initialized = hev_runner_initialized;
    pthread_mutex_unlock(&hev_runner_mutex);

    if (!initialized)
        return JNI_FALSE;
    hev_socks5_tunnel_stop();
    return JNI_TRUE;
}
