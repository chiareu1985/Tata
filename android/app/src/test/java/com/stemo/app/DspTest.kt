package com.stemo.app

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** Validates the pure-Kotlin DSP engine on a synthetic mix (runs on the JVM). */
class DspTest {

    private fun rms(x: FloatArray): Float {
        var s = 0.0
        for (v in x) s += v.toDouble() * v
        return sqrt(s / x.size).toFloat()
    }

    @Test
    fun separatesIntoDistinctStems() {
        val sr = 22050
        val dur = 5.0
        val n = (sr * dur).toInt()
        val mix = FloatArray(n)

        val rnd = java.util.Random(42)
        for (i in 0 until n) {
            val t = i.toDouble() / sr
            // bass ~70 Hz
            val bass = 0.35 * sin(2 * PI * 70 * t)
            // sustained harmonic chord (repeating background -> "other")
            val mel = 0.15 * (sin(2 * PI * 330 * t) + sin(2 * PI * 440 * t))
            // "vocal": swept, non-repeating foreground
            val f = 300 + 180 * sin(2 * PI * 0.3 * t) + 40 * sin(2 * PI * 5 * t)
            val voc = 0.25 * sin(2 * PI * f * t)
            // drums: periodic broadband bursts
            var drum = 0.0
            val phase = (i % (sr / 2))
            if (phase < sr / 20) drum = (rnd.nextDouble() * 2 - 1) * 0.5 *
                    Math.exp(-phase.toDouble() / (sr / 60.0))
            mix[i] = (bass + mel + voc + drum).toFloat()
        }
        // normalise
        var peak = 0f
        for (v in mix) if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v)
        for (i in mix.indices) mix[i] /= (peak * 1.05f)

        val dsp = Dsp(sr)
        val stems = HashMap<String, FloatArray>()
        dsp.separateChannel(mix, 0f, 1f, { _, _ -> }) { name, data -> stems[name] = data }

        val mixRms = rms(mix)
        println("mix rms=$mixRms")
        for (name in dsp.stemNames) {
            val r = rms(stems[name]!!)
            println("  $name rms=$r")
            assertTrue("$name should be non-silent", r > 1e-4f)
            assertTrue("$name should be same length", stems[name]!!.size == mix.size)
        }

        // stems should approximately reconstruct the mix (soft masks sum to 1)
        val recon = FloatArray(mix.size)
        for (name in dsp.stemNames) {
            val s = stems[name]!!
            for (i in recon.indices) recon[i] += s[i]
        }
        val err = FloatArray(mix.size) { recon[it] - mix[it] }
        val relErr = rms(err) / mixRms
        println("reconstruction relative error=$relErr")
        assertTrue("reconstruction error should be small, was $relErr", relErr < 0.15f)
    }
}
