#include "jni_arguments.h"

/* The validator must never call main(), init(), listen_socket(), or run(). */
extern int parse_args(int argc, char **argv);
extern int main(int argc, char **argv);
extern void request_stop(void);
extern int listener_is_bound(void);

JNIEXPORT jint JNICALL
Java_io_github_firstagentdev_byezapret_ByedpiNativeBridge_nativeValidate(
    JNIEnv *env, jobject instance, jobjectArray arguments) {
    int argc = 0;
    char **argv = read_arguments(env, arguments, &argc);
    if (!argv) return -2;
    /* parse_args() returns zero on success. The caller runs this in a disposable process. */
    const int result = parse_args(argc, argv);
    free_arguments(argv, argc);
    return result;
}

JNIEXPORT jint JNICALL
Java_io_github_firstagentdev_byezapret_ByedpiNativeBridge_nativeRun(
    JNIEnv *env, jobject instance, jobjectArray arguments) {
    int argc = 0;
    char **argv = read_arguments(env, arguments, &argc);
    if (!argv) return -2;
    /* Ignore ambient plugin options: only the validated, typed argv may reach main(). */
    unsetenv("SS_PLUGIN_OPTIONS");
    const int result = main(argc, argv);
    free_arguments(argv, argc);
    return result;
}

JNIEXPORT void JNICALL
Java_io_github_firstagentdev_byezapret_ByedpiNativeBridge_nativeRequestStop(
    JNIEnv *env, jobject instance) {
    request_stop();
}

JNIEXPORT jboolean JNICALL
Java_io_github_firstagentdev_byezapret_ByedpiNativeBridge_nativeListenerBound(
    JNIEnv *env, jobject instance) {
    return listener_is_bound() ? JNI_TRUE : JNI_FALSE;
}
