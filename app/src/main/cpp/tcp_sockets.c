/*
 * Reads the kernel's view of the engine's outgoing sockets (TCP_INFO). The engine is not patched:
 * its sockets belong to this process, so the reader only looks through the process' own descriptors.
 */
#include <arpa/inet.h>
#include <dirent.h>
#include <jni.h>
#include <linux/tcp.h>
#include <netinet/in.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>

#define MAX_SOCKETS 32
#define FIELDS 5

/* The engine may use IPv4-mapped IPv6 sockets, so both sides are compared in the 16-byte form. */
static int peer_is(int fd, const struct in6_addr *address, int port) {
    struct sockaddr_storage peer;
    socklen_t size = sizeof peer;
    if (getpeername(fd, (struct sockaddr *)&peer, &size)) return 0;
    if (peer.ss_family == AF_INET6) {
        const struct sockaddr_in6 *six = (const struct sockaddr_in6 *)&peer;
        return ntohs(six->sin6_port) == port && !memcmp(&six->sin6_addr, address, sizeof *address);
    }
    if (peer.ss_family == AF_INET) {
        const struct sockaddr_in *four = (const struct sockaddr_in *)&peer;
        return ntohs(four->sin_port) == port && IN6_IS_ADDR_V4MAPPED(address) &&
            !memcmp(&four->sin_addr, &address->s6_addr[12], 4);
    }
    return 0;
}

/* Five numbers per socket: state, bytes acked, bytes received, segments unacked, retransmits. */
JNIEXPORT jlongArray JNICALL
Java_io_github_firstagentdev_byezapret_ByedpiNativeBridge_nativeTcpSockets(
    JNIEnv *env, jobject instance, jbyteArray ip, jint port) {
    (void)instance;
    struct in6_addr address = {0};
    const jsize length = ip ? (*env)->GetArrayLength(env, ip) : 0;
    if (length == 4) {
        address.s6_addr[10] = address.s6_addr[11] = 0xff;
        (*env)->GetByteArrayRegion(env, ip, 0, 4, (jbyte *)&address.s6_addr[12]);
    } else if (length == 16) {
        (*env)->GetByteArrayRegion(env, ip, 0, 16, (jbyte *)address.s6_addr);
    } else {
        return NULL;
    }

    DIR *descriptors = opendir("/proc/self/fd");
    if (!descriptors) return NULL;
    jlong values[MAX_SOCKETS * FIELDS];
    int count = 0;
    struct dirent *entry;
    while (count < MAX_SOCKETS && (entry = readdir(descriptors))) {
        if (entry->d_name[0] == '.') continue;
        const int fd = atoi(entry->d_name);
        struct tcp_info info;
        socklen_t size = sizeof info;
        memset(&info, 0, sizeof info);
        if (!peer_is(fd, &address, port)) continue;
        if (getsockopt(fd, IPPROTO_TCP, TCP_INFO, &info, &size)) continue;
        /* An old kernel returns a shorter structure without the byte counters. */
        if (size < offsetof(struct tcp_info, tcpi_bytes_received) + sizeof info.tcpi_bytes_received) continue;
        jlong *row = values + count++ * FIELDS;
        row[0] = info.tcpi_state;
        row[1] = (jlong)info.tcpi_bytes_acked;
        row[2] = (jlong)info.tcpi_bytes_received;
        row[3] = info.tcpi_unacked;
        row[4] = info.tcpi_total_retrans;
    }
    closedir(descriptors);

    jlongArray result = (*env)->NewLongArray(env, count * FIELDS);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, count * FIELDS, values);
    return result;
}
