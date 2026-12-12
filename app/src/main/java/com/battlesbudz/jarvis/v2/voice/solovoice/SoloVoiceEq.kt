package com.battlesbudz.jarvis.v2.voice.solovoice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Causal matched-channel shelf EQ and lightweight enrollment spectrum analysis. */
class SoloVoiceEq(
    val alpha: Float,
    sampleRateHz: Int = SAMPLE_RATE,
) {
    data class SpectrumStats(
        val centroidHz: Float,
        val below300: Float,
        val band300To1k: Float,
        val band1kTo3k: Float,
        val band3kTo8k: Float,
        val frames: Int,
        val rmsDbfs: Float,
    ) {
        fun bandsText() = "<300=${below300} 300-1k=${band300To1k} 1-3k=${band1kTo3k} 3-8k=${band3kTo8k}"
    }

    val lowShelfDb = -14f * (alpha / 1.25f)
    val high500Db = 10f * (alpha / 1.25f)
    val high1800Db = 10f * (alpha / 1.25f)
    private val filters = listOf(
        Biquad.shelf(sampleRateHz, 200f, lowShelfDb, low = true),
        Biquad.shelf(sampleRateHz, 500f, high500Db, low = false),
        Biquad.shelf(sampleRateHz, 1800f, high1800Db, low = false),
    )

    fun process(input: FloatArray): FloatArray = FloatArray(input.size) { i ->
        var value = input[i]
        filters.forEach { value = it.process(value) }
        value
    }

    fun reset() = filters.forEach(Biquad::reset)

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val FFT_SIZE = 1024
        private const val FFT_HOP = 512

        fun deriveAlpha(centroidHz: Float): Float =
            (0.75f * log2(1100f / centroidHz.coerceAtLeast(1f))).coerceIn(0f, 1.6f)

        /** Long-term spectrum over voiced 1024/512 frames; RMS gate is relative to peak frame. */
        fun spectrumStats(audio: FloatArray, sampleRateHz: Int = SAMPLE_RATE): SpectrumStats {
            if (audio.isEmpty()) return SpectrumStats(0f, 0f, 0f, 0f, 0f, 0, -120f)
            val frameCount = if (audio.size < FFT_SIZE) 1 else 1 + (audio.size - FFT_SIZE) / FFT_HOP
            val rmsValues = FloatArray(frameCount)
            var peakRms = 0f
            for (frame in 0 until frameCount) {
                val start = if (audio.size < FFT_SIZE) 0 else frame * FFT_HOP
                val length = minOf(FFT_SIZE, audio.size - start)
                var energy = 0.0
                for (i in 0 until length) energy += audio[start + i] * audio[start + i]
                val rms = sqrt((energy / length.coerceAtLeast(1)).toFloat())
                rmsValues[frame] = rms
                peakRms = maxOf(peakRms, rms)
            }
            val spectrum = DoubleArray(FFT_SIZE / 2 + 1)
            var selected = 0
            for (frame in 0 until frameCount) {
                if (peakRms <= 0f || rmsValues[frame] < peakRms * 0.01f) continue
                selected++
                val start = if (audio.size < FFT_SIZE) 0 else frame * FFT_HOP
                val length = minOf(FFT_SIZE, audio.size - start)
                val real = DoubleArray(FFT_SIZE)
                val imaginary = DoubleArray(FFT_SIZE)
                for (n in 0 until length) {
                    val window = if (length == 1) 1.0 else 0.5 - 0.5 * cos(2.0 * PI * n / (length - 1))
                    real[n] = audio[start + n] * window
                }
                fft(real, imaginary)
                for (bin in spectrum.indices) spectrum[bin] += real[bin] * real[bin] + imaginary[bin] * imaginary[bin]
            }
            val bands = DoubleArray(4)
            var total = 0.0
            var weighted = 0.0
            for (bin in spectrum.indices) {
                val hz = bin.toDouble() * sampleRateHz / FFT_SIZE
                if (hz > 8_000.0) continue
                val e = spectrum[bin]
                total += e
                weighted += hz * e
                val band = when {
                    hz < 300 -> 0
                    hz < 1_000 -> 1
                    hz < 3_000 -> 2
                    else -> 3
                }
                bands[band] += e
            }
            val fullRms = sqrt(audio.sumOf { it.toDouble() * it } / audio.size)
            fun fraction(index: Int) = if (total > 0) (bands[index] / total).toFloat() else 0f
            val centroid = if (total > 0) (weighted / total).toFloat() else 0f
            val dbfs = (20.0 * kotlin.math.log10(fullRms.coerceAtLeast(1e-6))).toFloat()
            return SpectrumStats(centroid, fraction(0), fraction(1), fraction(2), fraction(3), selected,
                dbfs.coerceIn(-120f, 0f))
        }

        fun statsText(stats: SpectrumStats) = "centroidHz=${stats.centroidHz} ${stats.bandsText()} frames=${stats.frames} rmsDbfs=${stats.rmsDbfs}"

        private fun fft(real: DoubleArray, imaginary: DoubleArray) {
            val n = real.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) {
                    val r = real[i]; real[i] = real[j]; real[j] = r
                    val im = imaginary[i]; imaginary[i] = imaginary[j]; imaginary[j] = im
                }
            }
            var size = 2
            while (size <= n) {
                val angle = -2.0 * PI / size
                val stepReal = cos(angle)
                val stepImaginary = sin(angle)
                for (offset in 0 until n step size) {
                    var twiddleReal = 1.0
                    var twiddleImaginary = 0.0
                    for (k in 0 until size / 2) {
                        val even = offset + k
                        val odd = even + size / 2
                        val tr = twiddleReal * real[odd] - twiddleImaginary * imaginary[odd]
                        val ti = twiddleReal * imaginary[odd] + twiddleImaginary * real[odd]
                        real[odd] = real[even] - tr; imaginary[odd] = imaginary[even] - ti
                        real[even] += tr; imaginary[even] += ti
                        val nextReal = twiddleReal * stepReal - twiddleImaginary * stepImaginary
                        twiddleImaginary = twiddleReal * stepImaginary + twiddleImaginary * stepReal
                        twiddleReal = nextReal
                    }
                }
                size = size shl 1
            }
        }
    }

    private class Biquad private constructor(
        private val b0: Float, private val b1: Float, private val b2: Float,
        private val a1: Float, private val a2: Float,
    ) {
        private var z1 = 0f
        private var z2 = 0f
        fun process(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
        fun reset() { z1 = 0f; z2 = 0f }

        companion object {
            fun shelf(rate: Int, frequency: Float, gainDb: Float, low: Boolean): Biquad {
                val a = 10.0.pow(gainDb / 40.0)
                val w = 2.0 * PI * frequency / rate
                val c = cos(w)
                val s = sin(w)
                val alpha = s / 2.0 * sqrt(2.0)
                val rootA = sqrt(a)
                val b0: Double; val b1: Double; val b2: Double
                val a0: Double; val a1: Double; val a2: Double
                if (low) {
                    b0 = a * ((a + 1) - (a - 1) * c + 2 * rootA * alpha)
                    b1 = 2 * a * ((a - 1) - (a + 1) * c)
                    b2 = a * ((a + 1) - (a - 1) * c - 2 * rootA * alpha)
                    a0 = (a + 1) + (a - 1) * c + 2 * rootA * alpha
                    a1 = -2 * ((a - 1) + (a + 1) * c)
                    a2 = (a + 1) + (a - 1) * c - 2 * rootA * alpha
                } else {
                    b0 = a * ((a + 1) + (a - 1) * c + 2 * rootA * alpha)
                    b1 = -2 * a * ((a - 1) + (a + 1) * c)
                    b2 = a * ((a + 1) + (a - 1) * c - 2 * rootA * alpha)
                    a0 = (a + 1) - (a - 1) * c + 2 * rootA * alpha
                    a1 = 2 * ((a - 1) - (a + 1) * c)
                    a2 = (a + 1) - (a - 1) * c - 2 * rootA * alpha
                }
                return Biquad((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(),
                    (a1 / a0).toFloat(), (a2 / a0).toFloat())
            }
        }
    }
}
