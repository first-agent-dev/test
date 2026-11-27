#include <jni.h>
#include <stdlib.h>
#include <string.h>

/* The validator must never call main(), init(), listen_socket(), or run(). */
extern int parse_args(int argc, char **argv);

JNIEXPORT jint JNICALL
Java_io_github_firstagentdev_byezapret_ByedpiNativeBridge_nativeValidate(
    JNIEnv *env, jobject instance, jobjectArray arguments) {
    if (arguments == NULL) return -2;

    const jsize count = (*env)->GetArrayLength(env, arguments);
    if (count > 128) return -2;

    char **argv = calloc((size_t)count + 2, sizeof(char *));
    if (argv == NULL) return -2;
    argv[0] = strdup("byedpi");
    if (argv[0] == NULL) {
        free(argv);
        return -2;
    }

    jint result = -2;
    for (jsize i = 0; i < count; ++i) {
        jstring value = (jstring)(*env)->GetObjectArrayElement(env, arguments, i);
        if (value == NULL) goto cleanup;

        const char *utf = (*env)->GetStringUTFChars(env, value, NULL);
        if (utf == NULL) {
            (*env)->DeleteLocalRef(env, value);
            goto cleanup;
        }
        argv[i + 1] = strdup(utf);
        (*env)->ReleaseStringUTFChars(env, value, utf);
        (*env)->DeleteLocalRef(env, value);
        if (argv[i + 1] == NULL) goto cleanup;
    }

    /* parse_args() returns zero on success. The caller runs this in a disposable process. */
    result = parse_args((int)count + 1, argv);

cleanup:
    for (jsize i = 0; i <= count; ++i) free(argv[i]);
    free(argv);
    return result;
}
