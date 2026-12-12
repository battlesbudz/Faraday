package com.battlesbudz.jarvis.v2.voice.solovoice

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import java.util.ArrayDeque
import kotlin.math.sqrt

/** Call-only, warmup-free VoxLock TSE stream. All public entry points degrade to raw audio on failure. */
object SoloVoiceEngine {
    private const val PREFS = "solovoice"
    private const val PREF_ENROLLED = "enrolled"
    private const val PREF_ENABLED = "solovoice_enabled"
    private const val ENROLLMENT_VERSION = 1
    private const val STEP = 512
    private const val HOP = 256
    private const val MODEL_RATE = 16_000
    private const val ENROLL_SAMPLES = 48_000
    private val lock = Any()
    @Volatile var enabled: Boolean = false
        private set
    @Volatile private var context: Context? = null
    @Volatile private var lastError: String? = null
    private var enrollSession: OrtSession? = null
    private var chunkSession: OrtSession? = null
    private var enrollNTensor: OnnxTensor? = null
    private var keyTensor: OnnxTensor? = null
    private var valueTensor: OnnxTensor? = null
    private var env: OrtEnvironment? = null
    private var enrollN = FloatArray(0)
    private var keys = FloatArray(0)
    private var values = FloatArray(0)
    private var eqAlpha = 0f
    private var lowDb = 0f
    private var high500Db = 0f
    private var high1800Db = 0f
    private var renormGain = 1f
    private var enrollmentStats = SoloVoiceEq.SpectrumStats(0f, 0f, 0f, 0f, 0f, 0, -120f)
    private var eq: SoloVoiceEq? = null
    private var h = FloatArray(4 * 32 * 128)
    private var c = FloatArray(4 * 32 * 128)
    private var hist = FloatArray(HOP + STEP)
    private var ola = FloatArray(512 + STEP)
    private var envOla = FloatArray(512 + STEP)
    private val win2 = FloatArray(512) { i ->
        val w = 0.5 - 0.5 * kotlin.math.cos(2.0 * Math.PI * i / 512.0)
        (w * w).toFloat()
    }
    private var inputPending = FloatArray(0)
    private val outputPending = ArrayDeque<Float>()
    private var rawMic = FloatArray(0)
    private var rawMicSize = 0
    private var steps = 0L
    private var totalInferenceMs = 0.0
    private var maxInferenceMs = 0.0
    private var resets = 0L
    private var continuousSinceMs = 0L
    private var enrolledAt: Long? = null
    private var assetSizes = "unknown"

    fun initialize(context: Context) = synchronized(lock) {
        this.context = context.applicationContext
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        enabled = preferences.getBoolean(PREF_ENABLED, false)
        if (preferences.getBoolean(PREF_ENROLLED, false)) loadPersistedLocked()
        enabled = enabled && isEnrolledLocked()
    }

    fun setEnabled(value: Boolean) = synchronized(lock) {
        enabled = value && isEnrolledLocked()
        context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putBoolean(PREF_ENABLED, enabled)?.apply()
    }

    fun isEnrolled(): Boolean = synchronized(lock) { isEnrolledLocked() }
    fun currentEqAlpha(): Float = synchronized(lock) { eqAlpha }

    fun enroll(audio: FloatArray): Result<Unit> = runCatching {
        synchronized(lock) {
            val ctx = requireNotNull(context) { "SoloVoice is not initialized." }
            require(audio.size >= 12 * MODEL_RATE) { "Enrollment needs at least 12 seconds of audio." }
            require(audio.size <= 20 * MODEL_RATE) { "Enrollment must be at most 20 seconds." }
            ensureSessionsLocked(ctx)
            val stats = SoloVoiceEq.spectrumStats(audio)
            val alpha = SoloVoiceEq.deriveAlpha(stats.centroidHz)
            val channelEq = SoloVoiceEq(alpha)
            val eqAll = channelEq.process(audio)
            val rawRms = rms(audio)
            val gain = rawRms / rms(eqAll).coerceAtLeast(1e-8f)
            Log.i("SoloVoice", "enrollment ${SoloVoiceEq.statsText(stats)} alpha=$alpha lowShelfDb=${-14f * alpha / 1.25f} " +
                "high500Db=${10f * alpha / 1.25f} high1800Db=${10f * alpha / 1.25f} renormGain=$gain warmup=false")
            val eqPhrase = loudestPhrase(eqAll)
            for (i in eqPhrase.indices) eqPhrase[i] *= gain
            val session = requireNotNull(enrollSession)
            val input = tensor(eqPhrase, longArrayOf(1, ENROLL_SAMPLES.toLong()))
            val outputs = session.run(mapOf("enroll" to input))
            try {
                enrollN = floatValue(outputs.get("enroll_n").value)
                keys = floatValue(outputs.get("k").value)
                values = floatValue(outputs.get("v").value)
                require(enrollN.size == 257 * 188 && keys.size == 32 * 2 * 32 * 298 && values.size == 32 * 2 * 298 * 32) {
                    "Enrollment model returned unexpected tensor shapes."
                }
            } finally { outputs.close(); input.close() }
            cacheEnrollmentTensorsLocked()
            eqAlpha = alpha
            lowDb = -14f * alpha / 1.25f
            high500Db = 10f * alpha / 1.25f
            high1800Db = 10f * alpha / 1.25f
            renormGain = gain
            enrollmentStats = stats
            eq = SoloVoiceEq(alpha)
            savePersistedLocked(ctx)
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(PREF_ENROLLED, true).putBoolean(PREF_ENABLED, true).apply()
            enabled = true
            lastError = null
        }
    }.onFailure { failure ->
        synchronized(lock) { lastError = describe(failure) }
        Log.e("SoloVoice", "enrollment failed: ${describe(failure)}", failure)
    }

    fun loadPersisted(): Boolean = synchronized(lock) {
        val ctx = context ?: return false
        loadPersistedLocked(ctx)
    }

    fun beginCall(context: Context) = synchronized(lock) {
        initialize(context)
        if (isEnrolledLocked()) runCatching { loadPersistedLocked(context.applicationContext); ensureSessionsLocked(context.applicationContext) }
            .onFailure { lastError = describe(it) }
        resetStreamLocked()
        rawMic = FloatArray(0); rawMicSize = 0
    }

    fun resetStream() = synchronized(lock) { resetStreamLocked() }

    /** Accepts PCM16 little-endian; output length always matches input length. */
    fun processChunk(pcm16: ByteArray): ByteArray = synchronized(lock) {
        if (pcm16.size < 2) return pcm16.copyOf()
        try {
            val original = FloatArray(pcm16.size / 2) { i ->
                val sample = ((pcm16[i * 2].toInt() and 0xff) or (pcm16[i * 2 + 1].toInt() shl 8)).toShort()
                sample / 32768f
            }
            appendRawMic(original)
            if (!isEnrolledLocked()) return pcm16.copyOf()
            val filter = eq ?: SoloVoiceEq(eqAlpha).also { eq = it }
            val adjusted = filter.process(original)
            for (i in adjusted.indices) adjusted[i] *= renormGain
            inputPending += adjusted
            while (inputPending.size >= STEP) {
                val step = inputPending.copyOfRange(0, STEP)
                inputPending = inputPending.copyOfRange(STEP, inputPending.size)
                outputPending.addAll(stepLocked(step).toList())
            }
            val selected = FloatArray(original.size) { if (outputPending.isEmpty()) 0f else outputPending.removeFirst() }
            val out = ByteArray(pcm16.size)
            for (i in selected.indices) {
                val value = if (enabled) selected[i] else original[i]
                val sample = (value.coerceIn(-1f, 0.9999695f) * 32768f).toInt().toShort().toInt()
                out[i * 2] = sample.toByte(); out[i * 2 + 1] = (sample shr 8).toByte()
            }
            out
        } catch (failure: Throwable) {
            val message = describe(failure)
            if (lastError != message) Log.e("SoloVoice", "stream processing failed: $message", failure)
            lastError = message
            pcm16.copyOf()
        }
    }

    private fun stepLocked(step: FloatArray): FloatArray {
        val started = System.nanoTime()
        System.arraycopy(hist, STEP, hist, 0, HOP)
        System.arraycopy(step, 0, hist, HOP, STEP)
        val session = requireNotNull(chunkSession) { "Chunk model session is unavailable." }
        val inputs = linkedMapOf<String, OnnxTensor>()
        try {
            inputs["wav"] = tensor(hist, longArrayOf(1, 768))
            inputs["enroll_n"] = requireNotNull(enrollNTensor) { "Enrollment tensor is unavailable." }
            inputs["k"] = requireNotNull(keyTensor) { "Enrollment key tensor is unavailable." }
            inputs["v"] = requireNotNull(valueTensor) { "Enrollment value tensor is unavailable." }
            inputs["h"] = tensor(h, longArrayOf(4, 32, 128))
            inputs["c"] = tensor(c, longArrayOf(4, 32, 128))
            val result = session.run(inputs)
            try {
                val frames = floatValue(result.get("frames").value)
                h = floatValue(result.get("h_out").value)
                c = floatValue(result.get("c_out").value)
                for (j in 0..1) for (i in 0 until 512) {
                    ola[j * HOP + i] += frames[j * STEP + i]
                    envOla[j * HOP + i] += win2[i]
                }
                val output = FloatArray(STEP) { i ->
                    val denominator = envOla[i].takeIf { it > 1e-11f } ?: 1f
                    ola[i] / denominator * -0.5f
                }
                System.arraycopy(ola, STEP, ola, 0, ola.size - STEP)
                java.util.Arrays.fill(ola, ola.size - STEP, ola.size, 0f)
                System.arraycopy(envOla, STEP, envOla, 0, envOla.size - STEP)
                java.util.Arrays.fill(envOla, envOla.size - STEP, envOla.size, 0f)
                steps++
                val elapsed = (System.nanoTime() - started) / 1_000_000.0
                totalInferenceMs += elapsed
                maxInferenceMs = maxOf(maxInferenceMs, elapsed)
                return output
            } finally { result.close() }
        } finally {
            inputs["wav"]?.close(); inputs["h"]?.close(); inputs["c"]?.close()
        }
    }

    private fun resetStreamLocked() {
        h = FloatArray(4 * 32 * 128); c = FloatArray(4 * 32 * 128)
        hist = FloatArray(768); ola = FloatArray(512 + STEP); envOla = FloatArray(512 + STEP)
        for (i in 0 until HOP) envOla[i] = win2[i + HOP]
        inputPending = FloatArray(0); outputPending.clear()
        // One model step of startup latency keeps arbitrary 1600-sample capture
        // chunk boundaries from creating output gaps while 512-step OLA runs.
        repeat(STEP) { outputPending.addLast(0f) }
        eq?.reset()
        steps = 0; totalInferenceMs = 0.0; maxInferenceMs = 0.0
        resets++; continuousSinceMs = System.currentTimeMillis()
    }

    private fun appendRawMic(samples: FloatArray) {
        val count = minOf(samples.size, 90 * MODEL_RATE - rawMicSize)
        if (count <= 0) return
        val needed = rawMicSize + count
        if (needed > rawMic.size) rawMic = rawMic.copyOf(maxOf(needed, maxOf(4096, rawMic.size * 2)))
        samples.copyInto(rawMic, rawMicSize, 0, count)
        rawMicSize = needed
    }

    private fun loudestPhrase(audio: FloatArray): FloatArray {
        if (audio.size <= ENROLL_SAMPLES) return FloatArray(ENROLL_SAMPLES).also { audio.copyInto(it) }
        val block = 1600
        val blocks = audio.size / block
        val windowBlocks = ENROLL_SAMPLES / block
        val energy = DoubleArray(blocks) { b ->
            var sum = 0.0
            for (i in b * block until (b + 1) * block) sum += audio[i] * audio[i]
            sum
        }
        var best = 0; var bestEnergy = -1.0
        for (start in 0..(blocks - windowBlocks)) {
            var sum = 0.0
            for (i in start until start + windowBlocks) sum += energy[i]
            if (sum > bestEnergy) { bestEnergy = sum; best = start }
        }
        return audio.copyOfRange(best * block, best * block + ENROLL_SAMPLES)
    }

    private fun ensureSessionsLocked(ctx: Context) {
        if (chunkSession != null && enrollSession != null) return
        val directory = File(ctx.filesDir, "solovoice").apply { mkdirs() }
        val enrollFile = copyAsset(ctx, "solovoice/enroll.onnx", File(directory, "enroll.onnx"))
        val chunkFile = copyAsset(ctx, "solovoice/chunk_q8_mlp.onnx", File(directory, "chunk_q8_mlp.onnx"))
        assetSizes = "enroll=${enrollFile.length()} chunk=${chunkFile.length()}"
        Log.i("SoloVoice", "model assets $assetSizes")
        val environment = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1); setInterOpNumThreads(1) }
        env = environment
        try {
            enrollSession = environment.createSession(enrollFile.absolutePath, options)
            chunkSession = environment.createSession(chunkFile.absolutePath, options)
        } finally { options.close() }
        if (isEnrolledLocked()) cacheEnrollmentTensorsLocked()
    }

    private fun cacheEnrollmentTensorsLocked() {
        if (env == null || enrollN.isEmpty()) return
        enrollNTensor?.close(); keyTensor?.close(); valueTensor?.close()
        enrollNTensor = tensor(enrollN, longArrayOf(257, 188))
        keyTensor = tensor(keys, longArrayOf(32, 2, 32, 298))
        valueTensor = tensor(values, longArrayOf(32, 2, 298, 32))
    }

    private fun copyAsset(ctx: Context, name: String, target: File): File {
        val assetLength = ctx.assets.open(name).use { it.available().toLong() }
        if (!target.exists() || target.length() != assetLength) {
            val temp = File(target.parentFile, target.name + ".tmp")
            ctx.assets.open(name).use { input -> FileOutputStream(temp).use { input.copyTo(it) } }
            check(temp.length() == assetLength) { "Incomplete model asset copy: $name" }
            if (!temp.renameTo(target)) { temp.copyTo(target, overwrite = true); temp.delete() }
        }
        check(target.length() == assetLength) { "Model asset size mismatch: $name" }
        return target
    }

    private fun savePersistedLocked(ctx: Context) {
        val file = File(ctx.filesDir, "solovoice/enrollment.bin")
        val temp = File(file.parentFile, "enrollment.bin.tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(temp))).use { out ->
            out.writeInt(ENROLLMENT_VERSION); out.writeUTF("warmup=false;sampleRate=16000;step=512;hop=256;format=v1")
            out.writeLong(System.currentTimeMillis())
            out.writeFloat(eqAlpha); out.writeFloat(lowDb); out.writeFloat(high500Db); out.writeFloat(high1800Db); out.writeFloat(renormGain)
            writeStats(out, enrollmentStats)
            writeFloats(out, enrollN); writeFloats(out, keys); writeFloats(out, values)
        }
        if (!temp.renameTo(file)) { temp.copyTo(file, overwrite = true); temp.delete() }
        enrolledAt = System.currentTimeMillis()
    }

    private fun loadPersistedLocked(ctx: Context = requireNotNull(context)): Boolean {
        val file = File(ctx.filesDir, "solovoice/enrollment.bin")
        if (!file.exists()) return false
        return runCatching {
            DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
                require(input.readInt() == ENROLLMENT_VERSION) { "Unsupported SoloVoice enrollment format." }
                require(input.readUTF() == "warmup=false;sampleRate=16000;step=512;hop=256;format=v1") {
                    "Unsupported SoloVoice enrollment metadata."
                }
                enrolledAt = input.readLong(); eqAlpha = input.readFloat(); lowDb = input.readFloat()
                high500Db = input.readFloat(); high1800Db = input.readFloat(); renormGain = input.readFloat()
                enrollmentStats = readStats(input)
                enrollN = readFloats(input, 257 * 188); keys = readFloats(input, 32 * 2 * 32 * 298)
                values = readFloats(input, 32 * 2 * 298 * 32)
            }
            eq = SoloVoiceEq(eqAlpha)
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(PREF_ENROLLED, true).apply()
            true
        }.onFailure { lastError = describe(it) }.getOrDefault(false)
    }

    private fun isEnrolledLocked() = enrollN.size == 257 * 188 && keys.size == 32 * 2 * 32 * 298 && values.size == 32 * 2 * 298 * 32
    private fun tensor(data: FloatArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(requireNotNull(env), FloatBuffer.wrap(data), shape)
    private fun floatValue(value: Any): FloatArray {
        if (value is OnnxTensor) return FloatArray(value.floatBuffer.remaining()).also { value.floatBuffer.get(it) }
        fun count(item: Any?): Int = when {
            item == null -> 0
            item is FloatArray -> item.size
            item is Number -> 1
            item.javaClass.isArray -> (0 until java.lang.reflect.Array.getLength(item))
                .sumOf { count(java.lang.reflect.Array.get(item, it)) }
            else -> error("Unexpected ONNX output type ${item.javaClass.name}")
        }
        val result = FloatArray(count(value))
        var index = 0
        fun visit(item: Any?) {
            when {
                item == null -> Unit
                item is FloatArray -> { item.copyInto(result, index); index += item.size }
                item is Number -> result[index++] = item.toFloat()
                item.javaClass.isArray -> for (i in 0 until java.lang.reflect.Array.getLength(item)) visit(java.lang.reflect.Array.get(item, i))
                else -> error("Unexpected ONNX output type ${item.javaClass.name}")
            }
        }
        visit(value)
        return result
    }
    private fun writeFloats(out: DataOutputStream, values: FloatArray) { out.writeInt(values.size); values.forEach(out::writeFloat) }
    private fun readFloats(input: DataInputStream, expected: Int): FloatArray {
        val size = input.readInt(); require(size == expected) { "Invalid enrollment tensor size $size (expected $expected)." }
        return FloatArray(size) { input.readFloat() }
    }
    private fun writeStats(out: DataOutputStream, s: SoloVoiceEq.SpectrumStats) {
        out.writeFloat(s.centroidHz); out.writeFloat(s.below300); out.writeFloat(s.band300To1k); out.writeFloat(s.band1kTo3k)
        out.writeFloat(s.band3kTo8k); out.writeInt(s.frames); out.writeFloat(s.rmsDbfs)
    }
    private fun readStats(input: DataInputStream) = SoloVoiceEq.SpectrumStats(
        input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat(), input.readInt(), input.readFloat())
    private fun rms(x: FloatArray) = sqrt(x.sumOf { it.toDouble() * it } / x.size.coerceAtLeast(1)).toFloat()
    private fun describe(error: Throwable) = "${error.javaClass.simpleName}: ${error.message ?: "no message"}".take(500)

    internal data class Diagnostics(
        val enrolled: Boolean, val enrolledAt: Long?, val alpha: Float, val lowDb: Float, val high500Db: Float,
        val high1800Db: Float, val renormGain: Float, val enrollmentStats: SoloVoiceEq.SpectrumStats,
        val rawMicStats: SoloVoiceEq.SpectrumStats, val enabled: Boolean, val steps: Long, val resets: Long,
        val continuousSinceMs: Long, val totalInferenceMs: Double, val meanMsPerStep: Double,
        val maxMsPerStep: Double, val rtf: Double, val error: String?, val assetSizes: String, val ortVersion: String,
    )
    internal fun diagnostics(): Diagnostics {
        val (base, micSnapshot) = synchronized(lock) {
            val mean = if (steps > 0) totalInferenceMs / steps else 0.0
            val emptyStats = SoloVoiceEq.SpectrumStats(0f, 0f, 0f, 0f, 0f, 0, -120f)
            Diagnostics(isEnrolledLocked(), enrolledAt, eqAlpha, lowDb, high500Db, high1800Db, renormGain,
                enrollmentStats, emptyStats, enabled, steps, resets, continuousSinceMs,
                totalInferenceMs, mean, maxInferenceMs, mean / 32.0, lastError ?: "none", assetSizes,
                runCatching { OrtEnvironment.getVersion() }.getOrDefault("unavailable")) to rawMic.copyOf(rawMicSize)
        }
        return base.copy(rawMicStats = SoloVoiceEq.spectrumStats(micSnapshot))
    }
}
