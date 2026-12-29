/*
 * JNI bridge between com.voiceinput.core.TinyAsrNative and the tinyasr C API, version 10
 * (https://github.com/dkaraush/tinyasr, Apache-2.0; pinned in android/tinyasr/build.ps1).
 *
 * Audio crosses as the app's own PCM16 little-endian bytes. Results cross as UTF-8 bytes, not jstring:
 * NewStringUTF wants modified UTF-8 and aborts on 4-byte characters.
 * A models handle and everything made from it must be used from one thread; TinyAsrEngine owns that thread.
 */
#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "tinyasr.h"

#define FN(name) Java_com_voiceinput_core_TinyAsrNative_##name
#define ERR_LEN 512
#define PCM_BLOCK 4096

static void throw_state(JNIEnv *env, const char *message) {
    jclass c = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (c != NULL) (*env)->ThrowNew(env, c, message);
}

static jbyteArray to_bytes(JNIEnv *env, const char *s) {
    if (s == NULL) return NULL;
    jsize n = (jsize)strlen(s);
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out != NULL) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)s);
    return out;
}

/* Pins the calling thread to the fastest cores; the library's own threads inherit it. 0: unknown or refused. */
static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE], n = 0, max = 0, big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++)
        if (max > 0 && cap[i] * 10 >= max * 9) {
            CPU_SET(i, &set);
            big++;
        }
    return big > 0 && sched_setaffinity(0, sizeof set, &set) == 0 ? big : 0;
}

/* Loads a pack and the VAD. maxThreads caps the threads used on the big cores. Throws with the library's reason. */
JNIEXPORT jlong JNICALL FN(load)(JNIEnv *env, jobject self, jstring model, jstring vad, jint maxThreads) {
    (void)self;
    char err[ERR_LEN] = "out of memory";
    const char *m = (*env)->GetStringUTFChars(env, model, NULL);
    const char *v = m == NULL ? NULL : (*env)->GetStringUTFChars(env, vad, NULL);
    tinyasr_models *models = v == NULL ? NULL : tinyasr_load_file(m, v, err, sizeof err);
    if (v != NULL) (*env)->ReleaseStringUTFChars(env, vad, v);
    if (m != NULL) (*env)->ReleaseStringUTFChars(env, model, m);
    if (models == NULL) {
        if (!(*env)->ExceptionCheck(env)) throw_state(env, err);
        return 0;
    }
    int threads = pin_to_big_cores();
    if (threads < 1) threads = 1;
    if (threads > maxThreads) threads = maxThreads;
    tinyasr_set_threads(models, (uint32_t)threads);
    return (jlong)(intptr_t)models;
}

JNIEXPORT void JNICALL FN(free)(JNIEnv *env, jobject self, jlong models) {
    (void)env; (void)self;
    tinyasr_free((tinyasr_models *)(intptr_t)models);
}

/* Starts a recognition in exactly one language. Throws with the library's reason for any other request. */
JNIEXPORT jlong JNICALL FN(open)(JNIEnv *env, jobject self, jlong models, jstring lang, jint beam) {
    (void)self;
    char err[ERR_LEN] = "models are not loaded";
    const char *l = (*env)->GetStringUTFChars(env, lang, NULL);
    if (l == NULL) return 0;
    tinyasr_file *f = tinyasr_file_new((const tinyasr_models *)(intptr_t)models, l, (uint32_t)beam, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, lang, l);
    if (f == NULL) throw_state(env, err);
    return (jlong)(intptr_t)f;
}

/* Words to prefer where the audio allows them, as plain UTF-8 text; at the library's own strength. */
JNIEXPORT void JNICALL FN(setWords)(JNIEnv *env, jobject self, jlong file, jbyteArray utf8) {
    (void)self;
    jsize n = (*env)->GetArrayLength(env, utf8);
    char *words = malloc((size_t)n + 1);
    if (words == NULL) return;
    (*env)->GetByteArrayRegion(env, utf8, 0, n, (jbyte *)words);
    words[n] = '\0';
    tinyasr_file_set_context((tinyasr_file *)(intptr_t)file, words, NULL, NULL, 0.0f);
    free(words);
}

JNIEXPORT void JNICALL FN(push)(JNIEnv *env, jobject self, jlong file, jbyteArray pcm16) {
    (void)self;
    jsize bytes = (*env)->GetArrayLength(env, pcm16);
    int16_t in[PCM_BLOCK];
    float out[PCM_BLOCK];
    for (jsize at = 0; at + 1 < bytes;) {
        jsize n = (bytes - at) / 2;
        if (n > PCM_BLOCK) n = PCM_BLOCK;
        (*env)->GetByteArrayRegion(env, pcm16, at, n * 2, (jbyte *)in);
        for (jsize i = 0; i < n; i++) out[i] = (float)in[i] / 32768.0f;
        tinyasr_file_push((tinyasr_file *)(intptr_t)file, out, (size_t)n);
        at += n * 2;
    }
}

JNIEXPORT void JNICALL FN(finish)(JNIEnv *env, jobject self, jlong file) {
    (void)env; (void)self;
    tinyasr_file_finish((tinyasr_file *)(intptr_t)file);
}

/* The next sentence-sized piece of final words as JSON, or null when more audio (or nothing) is left. */
JNIEXPORT jbyteArray JNICALL FN(next)(JNIEnv *env, jobject self, jlong file) {
    (void)self;
    return to_bytes(env, tinyasr_file_next((tinyasr_file *)(intptr_t)file));
}

JNIEXPORT void JNICALL FN(close)(JNIEnv *env, jobject self, jlong file) {
    (void)env; (void)self;
    tinyasr_file_free((tinyasr_file *)(intptr_t)file);
}
