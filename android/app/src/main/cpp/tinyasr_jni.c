/* tinyasr 的 JNI 桥（GPL-3.0，见 tinyasr.h）。
 * 句柄 = 裸指针转 jlong，0 一律视为 NULL（库本身对 NULL 安全，直接透传）。
 * 线程约束（tinyasr.h）：对象级非线程安全——Kotlin 侧所有调用收在单线程 executor；
 * 绑大核在本线程做，库起的额外线程会继承亲和性（tinyasr.h 的 Android 说明）。
 * 事件 JSON 字符串由库拥有、下次调用前有效——立即转 jstring。
 */
#define _GNU_SOURCE /* CPU_SETSIZE / sched_setaffinity（bionic） */
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <time.h>
#include "tinyasr.h"

static double mono_clock(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec / 1e9;
}

/* tinyasr.h 给的 Android 配方：按 /sys 的 cpu_capacity 绑大核，返回大核数（0 = 未知，不绑）。 */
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
        if (max > 0 && cap[i] * 10 >= max * 9) { CPU_SET(i, &set); big++; }
    if (big > 0) sched_setaffinity(0, sizeof set, &set);
    return big;
}

static jstring err_or_null(JNIEnv *env, const char *err) {
    if (err == NULL || err[0] == '\0') return NULL;
    return (*env)->NewStringUTF(env, err);
}

/* 返回错误信息（null = 成功）；句柄经 outHandle[0] 带回（失败为 0）。 */
JNIEXPORT jstring JNICALL
Java_io_github_dongyuwei_memos_voice_TinyAsrJni_loadModel(
    JNIEnv *env, jobject thiz, jstring asr_path, jstring vad_path, jlongArray out_handle) {
    const char *asr = (*env)->GetStringUTFChars(env, asr_path, NULL);
    if (asr == NULL) return (*env)->NewStringUTF(env, "GetStringUTFChars failed");
    const char *vad = vad_path == NULL ? NULL : (*env)->GetStringUTFChars(env, vad_path, NULL);

    /* 大核绑定要在真正跑 session 的线程上——本库约定 Kotlin 侧用单线程 executor，
     * load 与 push 同线程，所以在这里绑一次即可。 */
    int big = pin_to_big_cores();

    char err[512] = {0};
    tinyasr_models *m = tinyasr_load_file(asr, vad, err, sizeof err);
    if (m != NULL && big > 0) tinyasr_set_threads(m, (uint32_t)big);

    (*env)->ReleaseStringUTFChars(env, asr_path, asr);
    if (vad != NULL) (*env)->ReleaseStringUTFChars(env, vad_path, vad);

    jlong h = (jlong)(intptr_t)m;
    if (out_handle != NULL && (*env)->GetArrayLength(env, out_handle) > 0)
        (*env)->SetLongArrayRegion(env, out_handle, 0, 1, &h);
    return err_or_null(env, err);
}

JNIEXPORT void JNICALL
Java_io_github_dongyuwei_memos_voice_TinyAsrJni_freeModel(JNIEnv *env, jobject thiz, jlong handle) {
    tinyasr_free((tinyasr_models *)(intptr_t)handle);
}

/* 返回错误信息（null = 成功）；会话句柄经 outHandle[0] 带回（失败为 0）。 */
JNIEXPORT jstring JNICALL
Java_io_github_dongyuwei_memos_voice_TinyAsrJni_sessionNew(
    JNIEnv *env, jobject thiz, jlong models, jstring lang, jlongArray out_handle) {
    if (lang == NULL) return (*env)->NewStringUTF(env, "language is null");
    const char *lang_p = (*env)->GetStringUTFChars(env, lang, NULL);
    if (lang_p == NULL) return (*env)->NewStringUTF(env, "GetStringUTFChars failed");

    char err[512] = {0};
    tinyasr_session *s = tinyasr_session_new((const tinyasr_models *)(intptr_t)models, lang_p, mono_clock, 0, 0,
                                             err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, lang, lang_p);

    jlong h = (jlong)(intptr_t)s;
    if (out_handle != NULL && (*env)->GetArrayLength(env, out_handle) > 0)
        (*env)->SetLongArrayRegion(env, out_handle, 0, 1, &h);
    return err_or_null(env, err);
}

/* 返回事件 JSON 数组（无事件或参数无效返回 null）。 */
JNIEXPORT jstring JNICALL
Java_io_github_dongyuwei_memos_voice_TinyAsrJni_sessionPush(
    JNIEnv *env, jobject thiz, jlong session, jfloatArray pcm) {
    if (session == 0 || pcm == NULL) return NULL;
    jsize n = (*env)->GetArrayLength(env, pcm);
    if (n <= 0) return NULL;
    jfloat *p = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (p == NULL) return NULL;
    const char *json = tinyasr_session_push((tinyasr_session *)(intptr_t)session, p, (size_t)n);
    jstring out = (json != NULL && json[0] != '\0') ? (*env)->NewStringUTF(env, json) : NULL;
    (*env)->ReleaseFloatArrayElements(env, pcm, p, JNI_ABORT);
    return out;
}

JNIEXPORT jstring JNICALL
Java_io_github_dongyuwei_memos_voice_TinyAsrJni_sessionFinish(JNIEnv *env, jobject thiz, jlong session) {
    if (session == 0) return NULL;
    const char *json = tinyasr_session_finish((tinyasr_session *)(intptr_t)session);
    return (json != NULL && json[0] != '\0') ? (*env)->NewStringUTF(env, json) : NULL;
}

JNIEXPORT void JNICALL
Java_io_github_dongyuwei_memos_voice_TinyAsrJni_sessionFree(JNIEnv *env, jobject thiz, jlong session) {
    tinyasr_session_free((tinyasr_session *)(intptr_t)session);
}

/* 模型支持的语言码数组（ models 加载失败返回 NULL）。 */
JNIEXPORT jobjectArray JNICALL
Java_io_github_dongyuwei_memos_voice_TinyAsrJni_langs(JNIEnv *env, jobject thiz, jlong models) {
    const tinyasr_models *m = (const tinyasr_models *)(intptr_t)models;
    if (m == NULL) return NULL;
    uint32_t n = tinyasr_lang_count(m);
    jclass str_cls = (*env)->FindClass(env, "java/lang/String");
    jobjectArray arr = (*env)->NewObjectArray(env, n, str_cls, NULL);
    if (arr == NULL) return NULL;
    for (uint32_t i = 0; i < n; i++) {
        const char *code = tinyasr_lang(m, i);
        if (code == NULL) break;
        jstring s = (*env)->NewStringUTF(env, code);
        if (s == NULL) break;
        (*env)->SetObjectArrayElement(env, arr, i, s);
        (*env)->DeleteLocalRef(env, s);
    }
    return arr;
}
