package com.battlesbudz.jarvis.v2.voice

/** Thin, content-free JNI surface. The native shim selects one vendor runtime before dlopen. */
internal object PhononNative {
    init { System.loadLibrary("microwakeword") }
    external fun nativeLoad(modelDirectory: String): Long
    external fun nativeDescribe(model: Long): String
    external fun nativeFreeModel(model: Long)
    external fun nativeOpen(model: Long): Long
    external fun nativeFeed(stream: Long, pcm: ShortArray): Array<String>?
    external fun nativeClose(stream: Long): String?
    external fun nativeFreeStream(stream: Long)
    external fun nativeTranscribe(model: Long, pcm: ShortArray): String?
    external fun nativeLastError(): String
    external fun nativeRuntime(): String
}

internal interface PhononBackend {
    fun load(directory: String): Long
    fun describe(model: Long): String
    fun freeModel(model: Long)
    fun open(model: Long): Long
    fun feed(stream: Long, pcm: ShortArray): Array<String>
    fun closeStream(stream: Long): String
    fun freeStream(stream: Long)
    fun transcribe(model: Long, pcm: ShortArray): String
}

internal object JniPhononBackend : PhononBackend {
    override fun load(directory: String) = PhononNative.nativeLoad(directory)
    override fun describe(model: Long) = PhononNative.nativeDescribe(model)
    override fun freeModel(model: Long) = PhononNative.nativeFreeModel(model)
    override fun open(model: Long) = PhononNative.nativeOpen(model)
    override fun feed(stream: Long, pcm: ShortArray) = PhononNative.nativeFeed(stream, pcm) ?: error(PhononNative.nativeLastError())
    override fun closeStream(stream: Long) = PhononNative.nativeClose(stream) ?: error(PhononNative.nativeLastError())
    override fun freeStream(stream: Long) = PhononNative.nativeFreeStream(stream)
    override fun transcribe(model: Long, pcm: ShortArray) = PhononNative.nativeTranscribe(model, pcm) ?: error(PhononNative.nativeLastError())
    fun runtime() = PhononNative.nativeRuntime()
}

internal fun ByteArray.toPcm16(): ShortArray = ShortArray(size / 2) { i ->
    ((this[i * 2].toInt() and 255) or (this[i * 2 + 1].toInt() shl 8)).toShort()
}

