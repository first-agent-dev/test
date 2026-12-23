/*
 * Runs several ByeDPI engines in one process (INV9). The engine keeps its state in globals, so every
 * engine is a library file of its own: the same file opened twice would give the same globals.
 * A copy is unloaded only after its run has returned; the lock keeps a stop request away from an unload.
 */
#include "jni_arguments.h"

#include <dlfcn.h>
#include <getopt.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/log.h>
#define FAILED(...) __android_log_print(ANDROID_LOG_WARN, "ByedpiCopies", __VA_ARGS__)
#else
#define FAILED(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

#define COPIES 6
#define RESERVED_DESCRIPTORS 2

static struct copy {
    void *library;
    int (*run)(int, char **);
    void (*request_stop)(void);
    int (*is_bound)(void);
    int *reserved;
} copies[COPIES];
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;

#define BRIDGE(name) Java_io_github_firstagentdev_byezapret_ByedpiNativeBridge_##name

static struct copy *copy_at(jint slot) {
    return slot >= 0 && slot < COPIES ? &copies[slot] : NULL;
}

static void library_name(jint slot, char *name, size_t size) {
    snprintf(name, size, "libbyedpi_c%d.so", (int)slot);
}

JNIEXPORT jboolean JNICALL
BRIDGE(nativeCopyLoad)(JNIEnv *env, jobject instance, jint slot) {
    (void)env, (void)instance;
    if (!copy_at(slot) || copy_at(slot)->library) return JNI_FALSE;
    char name[32];
    library_name(slot, name, sizeof name);
    struct copy next = {.library = dlopen(name, RTLD_NOW | RTLD_LOCAL)};
    if (!next.library) {
        FAILED("%s", dlerror());
        return JNI_FALSE;
    }
    next.run = (int (*)(int, char **))dlsym(next.library, "main");
    next.request_stop = (void (*)(void))dlsym(next.library, "request_stop");
    next.is_bound = (int (*)(void))dlsym(next.library, "listener_is_bound");
    next.reserved = (int *)dlsym(next.library, "res_fds");
    if (!next.run || !next.request_stop || !next.is_bound || !next.reserved) {
        FAILED("%s is not a ByeDPI copy", name);
        dlclose(next.library);
        return JNI_FALSE;
    }
    pthread_mutex_lock(&lock);
    copies[slot] = next;
    pthread_mutex_unlock(&lock);
    return JNI_TRUE;
}

/* Blocks until the copy ends. Copies start one after another: libc keeps one getopt state for all. */
JNIEXPORT jint JNICALL
BRIDGE(nativeCopyRun)(JNIEnv *env, jobject instance, jint slot, jobjectArray arguments) {
    (void)instance;
    struct copy *copy = copy_at(slot);
    int argc = 0;
    char **argv = copy && copy->library ? read_arguments(env, arguments, &argc) : NULL;
    if (!argv) return -2;
    /* Ignore ambient plugin options: only the validated argv may reach the engine. */
    unsetenv("SS_PLUGIN_OPTIONS");
    unsetenv("SS_LOCAL_PORT");
    optind = 0;
    const int result = copy->run(argc, argv);
    free_arguments(argv, argc);
    return result;
}

JNIEXPORT jboolean JNICALL
BRIDGE(nativeCopyBound)(JNIEnv *env, jobject instance, jint slot) {
    (void)env, (void)instance;
    pthread_mutex_lock(&lock);
    const struct copy *copy = copy_at(slot);
    const int bound = copy && copy->library && copy->is_bound();
    pthread_mutex_unlock(&lock);
    return bound ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
BRIDGE(nativeCopyRequestStop)(JNIEnv *env, jobject instance, jint slot) {
    (void)env, (void)instance;
    pthread_mutex_lock(&lock);
    const struct copy *copy = copy_at(slot);
    if (copy && copy->library) copy->request_stop();
    pthread_mutex_unlock(&lock);
}

/*
 * The engine opens two spare descriptors at every start and never closes them. They are duplicates of
 * descriptor 0. After an accept() failure the engine leaves numbers it has already closed, and another
 * thread may own them by now: whatever is not the same file as descriptor 0 is not touched.
 */
static void close_reserved(const int *reserved) {
    struct stat origin, spare;
    if (fstat(0, &origin)) return;
    for (int i = 0; i < RESERVED_DESCRIPTORS; i++) {
        if (reserved[i] > 2 && !fstat(reserved[i], &spare) &&
            spare.st_dev == origin.st_dev && spare.st_ino == origin.st_ino) close(reserved[i]);
    }
}

/* Every engine points these at itself. After the unload that address is empty, and the default action is what an app has anyway. */
static void forget_signal_handlers(void) {
    signal(SIGINT, SIG_DFL);
    signal(SIGTERM, SIG_DFL);
    signal(SIGHUP, SIG_DFL);
}

/* Only after nativeCopyRun has returned. False: the library is still in memory, the copy is not usable. */
JNIEXPORT jboolean JNICALL
BRIDGE(nativeCopyUnload)(JNIEnv *env, jobject instance, jint slot) {
    (void)env, (void)instance;
    if (!copy_at(slot)) return JNI_FALSE;
    pthread_mutex_lock(&lock);
    const struct copy last = copies[slot];
    memset(&copies[slot], 0, sizeof last);
    pthread_mutex_unlock(&lock);
    if (!last.library) return JNI_TRUE;
    char name[32];
    library_name(slot, name, sizeof name);
    close_reserved(last.reserved);
    forget_signal_handlers();
    dlclose(last.library);
    void *left = dlopen(name, RTLD_NOW | RTLD_NOLOAD);
    if (!left) return JNI_TRUE;
    dlclose(left);
    FAILED("%s was not unloaded", name);
    return JNI_FALSE;
}
