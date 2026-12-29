package com.voiceinput.core

/**
 * The tinyasr C API as bridged by cpp/tinyasr_jni.c.
 *
 * Handles are raw pointers: 0 is "none", and each one must only be used on the thread that owns the
 * models it came from (see [TinyAsrEngine]). [load] and [open] throw IllegalStateException with the
 * library's own reason.
 */
internal object TinyAsrNative {
    init {
        System.loadLibrary("tinyasr_jni")
    }

    external fun load(modelPath: String, vadPath: String, maxThreads: Int): Long
    external fun free(models: Long)

    external fun open(models: Long, language: String, beam: Int): Long
    external fun setWords(file: Long, utf8: ByteArray)
    external fun push(file: Long, pcm16: ByteArray)
    external fun finish(file: Long)

    /** The next piece of final words as UTF-8 JSON, or null when more audio is needed or nothing is left. */
    external fun next(file: Long): ByteArray?
    external fun close(file: Long)
}
