/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
#include "windows-security.h"
#include <jni.h>

JNIEXPORT void JNICALL
Java_de_richmarkdown_plugins_runtime_NativeSandbox_install(JNIEnv *env, jclass type) {
    (void)type;
    if (!sandbox_token(GetCurrentProcess(), NULL) || !sandbox_job(NULL)) {
        jclass failure = (*env)->FindClass(env, "java/lang/SecurityException");
        if (failure != NULL) (*env)->ThrowNew(env, failure, "Mandatory AppContainer and Job Object limits unavailable");
    }
}
