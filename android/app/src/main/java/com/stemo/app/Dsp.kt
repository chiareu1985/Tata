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
 * All masks are soft (Wiener-style). Mirrors the Python/numpy reference engine.
 */
class Dsp(
    private val sr: Int,
    private val nfft: Int = 2048,
    private val hop: Int = 512,
    private val medKernel: Int = 15,
) {
    val stemNames = listOf("vocals", "drums", "bass", "other")
    private val bins = nfft / 2 + 1
    private val eps = 1e-10f

    private val window = DoubleArray(nfft) { 0.5 - 0.5 * cos(2.0 * PI * it / (nfft - 1)) }

    fun interface Progress { fun update(frac: Float, msg: String) }

    /** Separate one mono channel. Returns {stem -> FloatArray(length)}. */
    fun separateChannel(x: FloatArray, base: Float, span: Float, p: Progress): Map<String, FloatArray> {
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
        val perc = medianOverFreq(mag, frames, bins, medKernel)
        // maskPerc stored in perc; maskHarm = 1 - maskPerc
        for (i in perc.indices) {
            val pp = perc[i] * perc[i]
            val hh = harm[i] * harm[i]
            perc[i] = pp / (pp + hh + eps)
        }
        val maskPerc = perc // alias

        // harmMag = mag * maskHarm (reuse mag)
        for (i in mag.indices) mag[i] *= (1f - maskPerc[i])
        val harmMag = mag

        // --- REPET on the harmonic part ---
        p.update(base + span * 0.30f, "Extracting vocals")
        val template = FloatArray(bins)
        run {
            val col = FloatArray(frames)
            for (k in 0 until bins) {
                for (f in 0 until frames) col[f] = harmMag[f * bins + k]
                template[k] = medianOf(col, 0, frames)
            }
        }
        // vocalMask stored in harm (reuse): foreground/(foreground+background)
        val vocalMask = harm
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

        // --- reconstruct the four stems ---
        p.update(base + span * 0.45f, "Rendering stems")
        val out = HashMap<String, FloatArray>()
        val stemMask = FloatArray(frames * bins)

        // drums = maskPerc
        buildStemMask(stemMask, frames, bins) { f, k -> maskPerc[f * bins + k] }
        out["drums"] = istft(reH, imH, stemMask, frames, pad, len)
        p.update(base + span * 0.58f, "Rendering stems")

        // vocals = maskHarm * vocalMask
        buildStemMask(stemMask, frames, bins) { f, k ->
            val i = f * bins + k; (1f - maskPerc[i]) * vocalMask[i]
        }
        out["vocals"] = istft(reH, imH, stemMask, frames, pad, len)
        p.update(base + span * 0.72f, "Rendering stems")

        // bass = maskHarm * (1-vocalMask) * lowCross
        buildStemMask(stemMask, frames, bins) { f, k ->
            val i = f * bins + k; (1f - maskPerc[i]) * (1f - vocalMask[i]) * lowCross[k]
        }
        out["bass"] = istft(reH, imH, stemMask, frames, pad, len)
        p.update(base + span * 0.86f, "Rendering stems")

        // other = maskHarm * (1-vocalMask) * (1-lowCross)
        buildStemMask(stemMask, frames, bins) { f, k ->
            val i = f * bins + k; (1f - maskPerc[i]) * (1f - vocalMask[i]) * (1f - lowCross[k])
        }
        out["other"] = istft(reH, imH, stemMask, frames, pad, len)
        p.update(base + span, "Channel done")

        return out
    }

    private inline fun buildStemMask(
        dst: FloatArray, frames: Int, bins: Int, m: (Int, Int) -> Float,
    ) {
        for (f in 0 until frames) {
            val off = f * bins
            for (k in 0 until bins) dst[off + k] = m(f, k)
        }
    }

    /** Inverse STFT of (reH,imH)*mask with Hann window and overlap-add normalisation. */
    private fun istft(
        reH: FloatArray, imH: FloatArray, mask: FloatArray,
        frames: Int, pad: Int, outLen: Int,
    ): FloatArray {
        val total = outLen + 2 * pad
        val acc = DoubleArray(total)
        val wsum = DoubleArray(total)
        val re = DoubleArray(nfft)
        val im = DoubleArray(nfft)
        for (f in 0 until frames) {
            val off = f * bins
            // rebuild full Hermitian spectrum
            for (k in 0 until bins) {
                val mm = mask[off + k]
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
                val w = window[i]
                acc[start + i] += re[i] * w
                wsum[start + i] += w * w
            }
        }
        val res = FloatArray(outLen)
        for (i in 0 until outLen) {
            val d = wsum[i + pad]
            res[i] = if (d > 1e-8) (acc[i + pad] / d).toFloat() else 0f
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
                outp[f * bins + b] = medianOf(win, 0, n)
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
                outp[off + b] = medianOf(win, 0, n)
            }
        }
        return outp
    }

    /** Median of arr[from, from+count) via a small in-place partial sort of a copy. */
    private fun medianOf(arr: FloatArray, from: Int, count: Int): Float {
        // insertion sort is fine for the small kernels used here
        for (i in from + 1 until from + count) {
            val v = arr[i]
            var j = i - 1
            while (j >= from && arr[j] > v) {
                arr[j + 1] = arr[j]; j--
            }
            arr[j + 1] = v
        }
        return arr[from + count / 2]
    }
}
