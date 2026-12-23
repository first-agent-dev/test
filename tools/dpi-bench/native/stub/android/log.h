#pragma once
#include <stdio.h>
#define ANDROID_LOG_DEBUG 3
#define ANDROID_LOG_INFO 4
#define ANDROID_LOG_WARN 5
#define ANDROID_LOG_ERROR 6
#define __android_log_print(p,t,...) (0)
#define __android_log_vprint(p,t,f,a) (0)
#define __android_log_write(p,t,m) (0)
