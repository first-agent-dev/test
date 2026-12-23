#ifndef JNI_ARGUMENTS_H
#define JNI_ARGUMENTS_H

#include <jni.h>
#include <stdlib.h>
#include <string.h>

#define MAX_ENGINE_ARGUMENTS 128

static inline void free_arguments(char **argv, int argc) {
    if (!argv) return;
    for (int i = 0; i < argc; i++) free(argv[i]);
    free(argv);
}

/* argv for the engine: "byedpi" and the strings of the array. NULL: too many, a null string or no memory. */
static inline char **read_arguments(JNIEnv *env, jobjectArray arguments, int *argc) {
    const jsize count = arguments ? (*env)->GetArrayLength(env, arguments) : 0;
    if (!arguments || count > MAX_ENGINE_ARGUMENTS) return NULL;
    char **argv = calloc((size_t)count + 2, sizeof *argv);
    if (!argv) return NULL;
    *argc = (int)count + 1;
    argv[0] = strdup("byedpi");
    int complete = argv[0] != NULL;
    for (jsize i = 0; complete && i < count; i++) {
        jstring value = (jstring)(*env)->GetObjectArrayElement(env, arguments, i);
        const char *text = value ? (*env)->GetStringUTFChars(env, value, NULL) : NULL;
        if (text) {
            argv[i + 1] = strdup(text);
            (*env)->ReleaseStringUTFChars(env, value, text);
        }
        if (value) (*env)->DeleteLocalRef(env, value);
        complete = argv[i + 1] != NULL;
    }
    if (complete) return argv;
    free_arguments(argv, *argc);
    return NULL;
}

#endif
