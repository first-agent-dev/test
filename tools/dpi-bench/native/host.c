/*
 * Runs several unpatched ByeDPI copies in one process, one library copy per strategy.
 *
 *   engine-host serve <dir> <first-port> "<args 0>" ["<args 1>" ...]
 *   engine-host reload <dir> <times>        start/stop/unload one copy again and again
 *
 * serve also reads the kernel's TCP state of the engine's outgoing sockets once per 200 ms and prints a
 * line when it changes. No engine patch and no root: the reader lives in the same process.
 */
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <dlfcn.h>
#include <getopt.h>
#include <linux/tcp.h>
#include <netinet/in.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

typedef int (*main_fn)(int, char **);
struct engine { void *lib; main_fn run; int argc, result; char *argv[64]; pthread_t thread; };

static void *body(void *arg) {
    struct engine *e = arg;
    optind = 0; /* getopt state lives in libc and is shared by every copy: reset before each start */
    e->result = e->run(e->argc, e->argv);
    return NULL;
}

/* Copies must start one after another because of the shared getopt state. */
static int start(struct engine *e, const char *dir, int copy, int port, const char *args) {
    char path[512], line[1024], *save = NULL;
    snprintf(path, sizeof path, "%s/libbyedpi%d.so", dir, copy);
    if (!e->lib && !(e->lib = dlopen(path, RTLD_NOW | RTLD_LOCAL))) { puts(dlerror()); return -1; }
    e->run = (main_fn)dlsym(e->lib, "main");
    int (*bound)(void) = dlsym(e->lib, "listener_is_bound");
    snprintf(line, sizeof line, "byedpi -i 127.0.0.1 -p %d %s", port, args);
    e->argc = 0;
    for (char *t = strtok_r(strdup(line), " ", &save); t && e->argc < 63; t = strtok_r(NULL, " ", &save))
        e->argv[e->argc++] = t;
    e->argv[e->argc] = NULL;
    pthread_create(&e->thread, NULL, body, e);
    for (int i = 0; i < 300; i++) { if (bound()) return 0; usleep(1000); }
    return -1;
}

/* IPv4 address as text, or 0 for loopback and other families. The engine may use IPv4-mapped IPv6. */
static int remote_v4(const struct sockaddr_storage *a, char *text, size_t size, int *port) {
    struct in_addr v4;
    if (a->ss_family == AF_INET) {
        v4 = ((const struct sockaddr_in *)a)->sin_addr;
        *port = ntohs(((const struct sockaddr_in *)a)->sin_port);
    } else if (a->ss_family == AF_INET6 && IN6_IS_ADDR_V4MAPPED(&((const struct sockaddr_in6 *)a)->sin6_addr)) {
        memcpy(&v4, &((const struct sockaddr_in6 *)a)->sin6_addr.s6_addr[12], 4);
        *port = ntohs(((const struct sockaddr_in6 *)a)->sin6_port);
    } else return 0;
    return (ntohl(v4.s_addr) >> 24) != 127 && inet_ntop(AF_INET, &v4, text, size);
}

static void peek(void) {
    static char seen[1024][256];
    for (int fd = 3; fd < 1024; fd++) {
        struct sockaddr_storage peer;
        struct tcp_info t;
        socklen_t a = sizeof peer, n = sizeof t;
        char ip[INET_ADDRSTRLEN], line[256];
        int port;
        memset(&t, 0, sizeof t);
        if (getpeername(fd, (void *)&peer, &a) || !remote_v4(&peer, ip, sizeof ip, &port)) continue;
        if (getsockopt(fd, IPPROTO_TCP, TCP_INFO, &t, &n)) continue;
        snprintf(line, sizeof line, "TCP %s:%d fd=%d state=%u acked=%llu received=%llu unacked=%u retrans=%u", ip, port, fd,
                 t.tcpi_state, (unsigned long long)t.tcpi_bytes_acked, (unsigned long long)t.tcpi_bytes_received,
                 t.tcpi_unacked, t.tcpi_total_retrans);
        if (strcmp(line, seen[fd])) { puts(line); strcpy(seen[fd], line); }
    }
}

static int serve(int argc, char **argv) {
    static struct engine engines[16];
    for (int i = 4; i < argc && i < 20; i++) {
        if (start(&engines[i - 4], argv[2], i - 4, atoi(argv[3]) + i - 4, argv[i])) { printf("START FAILED %d\n", i - 4); return 1; }
    }
    printf("READY %d\n", argc - 4);
    for (;;) { peek(); usleep(200000); }
}

static int reload(const char *dir, int times) {
    const char *lines[] = {"-s1+s", "-d1", "-o1 -r-6+se -s3+s"};
    for (int i = 0; i < times; i++) {
        struct engine e = {0};
        if (start(&e, dir, 0, 1391, lines[i % 3])) { printf("run %d did not start\n", i); return 1; }
        ((void (*)(void))dlsym(e.lib, "request_stop"))();
        pthread_join(e.thread, NULL);
        if (e.result) { printf("run %d returned %d\n", i, e.result); return 1; }
        dlclose(e.lib);
    }
    printf("RELOAD OK %d\n", times);
    return 0;
}

int main(int argc, char **argv) {
    setvbuf(stdout, NULL, _IOLBF, 0);
    if (argc >= 5 && !strcmp(argv[1], "serve")) return serve(argc, argv);
    if (argc == 4 && !strcmp(argv[1], "reload")) return reload(argv[2], atoi(argv[3]));
    fprintf(stderr, "usage: engine-host serve <dir> <port> <args>... | reload <dir> <times>\n");
    return 2;
}
