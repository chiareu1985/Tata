package com.stemo.app

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.PI
import kotlin.math.sqrt

/**
 * On-device stem separation, pure Kotlin (no model, no network).
 *
 * Per channel, in the STFT domain:
 *   1. HPSS (median filtering) -> percussive part becomes drums.
 *   2. REPET on the harmonic part -> non-repeating residual becomes vocals,
 *      repeating template becomes the musical background.
 *   3. The background is split by frequency into bass (low) and other (mid/high).
 *
 * All masks are soft (Wiener-style). Memory-conscious: stems are emitted one at a
 * time through a callback so the caller can stream them to disk, and the inverse
 * STFT applies each mask on the fly instead of materialising a full mask array.
 */
class Dsp(
    private val sr: Int,
    private val nfft: Int = 2048,
    private val hop: Int = 1024,          // 50% overlap (Hann is COLA)
    private val medKernel: Int = 15,
) {
    val stemNames = listOf("vocals", "drums", "bass", "other")
    private val bins = nfft / 2 + 1
    private val eps = 1e-10f

    private val window = DoubleArray(nfft) { 0.5 - 0.5 * cos(2.0 * PI * it / (nfft - 1)) }

    fun interface Progress { fun update(frac: Float, msg: String) }

    /**
     * Separate one mono channel, emitting each stem as (name, FloatArray) through
     * [emit]. The emitted array may be reused/freed by the caller after the call.
     */
    fun separateChannel(
        x: FloatArray, base: Float, span: Float, p: Progress,
        emit: (String, FloatArray) -> Unit,
    ) {
        val len = x.size
        val pad = nfft
        val total = len + 2 * pad
        val xp = FloatArray(total)
        System.arraycopy(x, 0, xp, pad, len)

        val frames = (total - nfft) / hop + 1

        // --- forward STFT: half spectra + magnitude ---
        val reH = FloatArray(frames * bins)
        val imH = FloatArray(frames * bins)
        val mag = FloatArray(frames * bins)
        run {
            val re = DoubleArray(nfft)
            val im = DoubleArray(nfft)
            for (f in 0 until frames) {
                val start = f * hop
                for (i in 0 until nfft) {
                    re[i] = xp[start + i] * window[i]
                    im[i] = 0.0
                }
                Fft.transform(re, im, false)
                val off = f * bins
                for (k in 0 until bins) {
                    val rr = re[k].toFloat()
                    val ii = im[k].toFloat()
                    reH[off + k] = rr
                    imH[off + k] = ii
                    mag[off + k] = sqrt(rr * rr + ii * ii)
                }
                if (f % 64 == 0) p.update(base + span * 0.10f * f / frames, "Analysing")
            }
        }

        // --- HPSS soft masks ---
        p.update(base + span * 0.12f, "Separating drums")
        val harm = medianOverTime(mag, frames, bins, medKernel)
        val maskPerc = medianOverFreq(mag, frames, bins, medKernel)
        for (i in maskPerc.indices) {
            val pp = maskPerc[i] * maskPerc[i]
            val hh = harm[i] * harm[i]
            maskPerc[i] = pp / (pp + hh + eps)
        }

        // harmMag = mag * maskHarm (reuse mag array)
        for (i in mag.indices) mag[i] *= (1f - maskPerc[i])
        val harmMag = mag

        // --- REPET on the harmonic part ---
        p.update(base + span * 0.30f, "Extracting vocals")
        val template = FloatArray(bins)
        run {
            val col = FloatArray(frames)
            for (k in 0 until bins) {
                for (f in 0 until frames) col[f] = harmMag[f * bins + k]
                template[k] = medianOf(col, frames)
            }
        }
        val vocalMask = harm // reuse
        for (f in 0 until frames) {
            val off = f * bins
            for (k in 0 until bins) {
                val m = harmMag[off + k]
                val bg = if (template[k] < m) template[k] else m
                val fg = m - bg
                vocalMask[off + k] = fg / (fg + bg + eps)
            }
        }

        // --- frequency crossover for bass / other ---
        val lowCross = FloatArray(bins)
        run {
            val lowHz = 180.0
            val widthHz = 120.0
            for (k in 0 until bins) {
                val freq = k.toDouble() * sr / nfft
                var z = (freq - lowHz) / (widthHz / 4.0)
                if (z > 60.0) z = 60.0
                if (z < -60.0) z = -60.0
                lowCross[k] = (1.0 / (1.0 + exp(z))).toFloat()
            }
        }

        // harmMag no longer needed — drop the reference so GC can reclaim it.
        @Suppress("UNUSED_VALUE")
        var dropMag: FloatArray? = mag
        dropMag = null

        // --- reconstruct the four stems, one at a time ---
        p.update(base + span * 0.45f, "Rendering stems")
        emit("drums", istftStem(reH, imH, frames, pad, len) { i, _ -> maskPerc[i] })
        p.update(base + span * 0.60f, "Rendering stems")
        emit("vocals", istftStem(reH, imH, frames, pad, len) { i, _ ->
            (1f - maskPerc[i]) * vocalMask[i]
        })
        p.update(base + span * 0.75f, "Rendering stems")
        emit("bass", istftStem(reH, imH, frames, pad, len) { i, k ->
            (1f - maskPerc[i]) * (1f - vocalMask[i]) * lowCross[k]
        })
        p.update(base + span * 0.90f, "Rendering stems")
        emit("other", istftStem(reH, imH, frames, pad, len) { i, k ->
            (1f - maskPerc[i]) * (1f - vocalMask[i]) * (1f - lowCross[k])
        })
        p.update(base + span, "Channel done")
    }

    /**
     * Inverse STFT of (reH,imH) with a per-bin mask, Hann window, overlap-add.
     * [mask] receives (flatIndex, binIndex) and returns the gain for that bin.
     */
    private inline fun istftStem(
        reH: FloatArray, imH: FloatArray,
        frames: Int, pad: Int, outLen: Int,
        mask: (Int, Int) -> Float,
    ): FloatArray {
        val total = outLen + 2 * pad
        val acc = FloatArray(total)
        val wsum = FloatArray(total)
        val re = DoubleArray(nfft)
        val im = DoubleArray(nfft)
        for (f in 0 until frames) {
            val off = f * bins
            for (k in 0 until bins) {
                val mm = mask(off + k, k)
                re[k] = (reH[off + k] * mm).toDouble()
                im[k] = (imH[off + k] * mm).toDouble()
            }
            for (k in 1 until bins - 1) {
                re[nfft - k] = re[k]
                im[nfft - k] = -im[k]
            }
            Fft.transform(re, im, true)
            val start = f * hop
            for (i in 0 until nfft) {
                val w = window[i].toFloat()
                acc[start + i] += (re[i].toFloat()) * w
                wsum[start + i] += w * w
            }
        }
        val res = FloatArray(outLen)
        for (i in 0 until outLen) {
            val d = wsum[i + pad]
            res[i] = if (d > 1e-8f) acc[i + pad] / d else 0f
        }
        return res
    }

    // ---- median helpers ----
    private fun medianOverTime(mag: FloatArray, frames: Int, bins: Int, k: Int): FloatArray {
        val outp = FloatArray(frames * bins)
        val half = k / 2
        val col = FloatArray(frames)
        val win = FloatArray(k)
        for (b in 0 until bins) {
            for (f in 0 until frames) col[f] = mag[f * bins + b]
            for (f in 0 until frames) {
                var lo = f - half; var hi = f + half
                if (lo < 0) lo = 0
                if (hi > frames - 1) hi = frames - 1
                val n = hi - lo + 1
                for (j in 0 until n) win[j] = col[lo + j]
                outp[f * bins + b] = medianOf(win, n)
            }
        }
        return outp
    }

    private fun medianOverFreq(mag: FloatArray, frames: Int, bins: Int, k: Int): FloatArray {
        val outp = FloatArray(frames * bins)
        val half = k / 2
        val win = FloatArray(k)
        for (f in 0 until frames) {
            val off = f * bins
            for (b in 0 until bins) {
                var lo = b - half; var hi = b + half
                if (lo < 0) lo = 0
                if (hi > bins - 1) hi = bins - 1
                val n = hi - lo + 1
                for (j in 0 until n) win[j] = mag[off + lo + j]
                outp[off + b] = medianOf(win, n)
            }
        }
        return outp
    }

    /** Median of the first [count] elements of [arr] (sorts that prefix in place). */
    private fun medianOf(arr: FloatArray, count: Int): Float {
        for (i in 1 until count) {
            val v = arr[i]
            var j = i - 1
            while (j >= 0 && arr[j] > v) {
                arr[j + 1] = arr[j]; j--
            }
            arr[j + 1] = v
        }
        return arr[count / 2]
    }
}
