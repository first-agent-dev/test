#include "jni_arguments.h"

/* The validator must never call main(), init(), listen_socket(), or run(). Engines run in copies: engine_copies.c. */
extern int parse_args(int argc, char **argv);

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
