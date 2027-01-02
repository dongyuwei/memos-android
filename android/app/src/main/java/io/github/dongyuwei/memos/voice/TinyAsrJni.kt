package io.github.dongyuwei.memos.voice

/**
 * tinyasr C API 的 JNI 入口（句柄 = 裸指针转 Long，0 = NULL）。
 * available=false（缺原生库）时上层收起语音入口；所有调用必须收在单线程上
 * （tinyasr 对象非线程安全，见 DictationController）。
 */
object TinyAsrJni {
    val available: Boolean = try {
        System.loadLibrary("tinyasr_jni")
        true
    } catch (_: Throwable) {
        false
    }

    /** 加载模型（tinyasr_load_file + 大核绑定 + set_threads）。错误信息返回值，句柄经 outHandle[0]。 */
    external fun loadModel(asrPath: String, vadPath: String, outHandle: LongArray): String?

    external fun freeModel(handle: Long)

    /** 开听写会话。错误信息返回值，会话句柄经 outHandle[0]。 */
    external fun sessionNew(models: Long, lang: String, outHandle: LongArray): String?

    /** 推 PCM（16kHz mono float）；返回事件 JSON 数组（无事件为 null）。 */
    external fun sessionPush(session: Long, pcm: FloatArray): String?

    external fun sessionFinish(session: Long): String?
    external fun sessionFree(session: Long)

    /** 模型支持的语言码，如 ["zh-Hans","zh-Hant"]。 */
    external fun langs(models: Long): Array<String>?
}
