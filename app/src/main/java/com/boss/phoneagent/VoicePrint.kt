package com.boss.phoneagent

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.*

/**
 * On-device voiceprint: MFCC-lite embedding (pure Kotlin DSP).
 * Record 16kHz mono PCM16 -> pre-emphasis -> 25ms frames / 10ms hop ->
 * Hamming -> 512 FFT -> 26 mel filters -> log -> DCT 13 MFCC ->
 * mean+std over voiced frames (drop C0) -> L2-normalized 24-dim embedding.
 * Cosine similarity vs enrolled embeddings decides the match.
 * No phrase key: the voice itself is the key.
 */
object VoicePrint {
    const val SAMPLE_RATE = 16000
    private const val FRAME = 400        // 25ms
    private const val HOP = 160          // 10ms
    private const val FFT_N = 512
    private const val MEL = 26
    private const val MFCC = 13

    /** Blocking record; call from a background thread. Returns null on failure. */
    @SuppressLint("MissingPermission")
    fun record(seconds: Double): ShortArray? {
        val total = (SAMPLE_RATE * seconds).toInt()
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        var rec: AudioRecord? = null
        return try {
            rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf, total * 2))
            if (rec.state != AudioRecord.STATE_INITIALIZED) return null
            val out = ShortArray(total)
            rec.startRecording()
            var read = 0
            while (read < total) {
                val n = rec.read(out, read, total - read)
                if (n <= 0) break
                read += n
            }
            if (read < SAMPLE_RATE / 2) null else out.copyOf(read)
        } catch (e: Exception) {
            null
        } finally {
            try { rec?.stop() } catch (_: Exception) {}
            try { rec?.release() } catch (_: Exception) {}
        }
    }

    fun embedding(pcm: ShortArray): FloatArray? {
        if (pcm.size < FRAME * 4) return null
        // Normalize + pre-emphasis
        var peak = 1f
        for (s in pcm) peak = max(peak, abs(s.toFloat()))
        val x = DoubleArray(pcm.size)
        var prev = 0.0
        for (i in pcm.indices) {
            val v = pcm[i] / peak
            x[i] = v - 0.97 * prev
            prev = v.toDouble()
        }
        val filters = melFilters()
        val frames = mutableListOf<DoubleArray>()
        val energies = mutableListOf<Double>()
        var start = 0
        while (start + FRAME <= x.size) {
            var energy = 0.0
            val re = DoubleArray(FFT_N); val im = DoubleArray(FFT_N)
            for (i in 0 until FRAME) {
                val w = 0.54 - 0.46 * cos(2 * PI * i / (FRAME - 1))
                re[i] = x[start + i] * w
                energy += x[start + i] * x[start + i]
            }
            fft(re, im)
            val power = DoubleArray(FFT_N / 2 + 1) { (re[it] * re[it] + im[it] * im[it]) / FFT_N }
            val melE = DoubleArray(MEL) { m ->
                var sum = 0.0
                for (k in power.indices) sum += power[k] * filters[m][k]
                ln(max(sum, 1e-10))
            }
            val mfcc = DoubleArray(MFCC) { c ->
                var sum = 0.0
                for (m in 0 until MEL) sum += melE[m] * cos(PI * c * (m + 0.5) / MEL)
                sum
            }
            frames.add(mfcc); energies.add(energy / FRAME)
            start += HOP
        }
        if (frames.size < 10) return null
        // Voiced frames only: energy above 20% of max frame energy.
        val maxE = energies.max()
        if (maxE <= 1e-8) return null
        val voiced = frames.filterIndexed { i, _ -> energies[i] > maxE * 0.2 }
        if (voiced.size < 8) return null
        // Mean + std of MFCC 1..12 (drop C0 energy coefficient).
        val dim = (MFCC - 1) * 2
        val emb = FloatArray(dim)
        for (c in 1 until MFCC) {
            val mean = voiced.sumOf { it[c] } / voiced.size
            val variance = voiced.sumOf { (it[c] - mean) * (it[c] - mean) } / voiced.size
            emb[c - 1] = mean.toFloat()
            emb[MFCC - 1 + c - 1] = sqrt(variance).toFloat()
        }
        return normalize(emb)
    }

    fun average(list: List<FloatArray>): FloatArray? {
        if (list.isEmpty()) return null
        val out = FloatArray(list[0].size)
        for (e in list) for (i in out.indices) out[i] += e[i]
        for (i in out.indices) out[i] /= list.size
        return normalize(out)
    }

    fun normalize(v: FloatArray): FloatArray {
        var norm = 0.0
        for (f in v) norm += f * f
        norm = sqrt(norm)
        if (norm <= 1e-9) return v
        return FloatArray(v.size) { (v[it] / norm).toFloat() }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var dot = 0.0
        for (i in a.indices) dot += a[i] * b[i]
        return dot.toFloat().coerceIn(-1f, 1f)
    }

    /**
     * Record a short sample on a background thread, match against enrolled
     * voiceprints. Callback on main thread: (matchedName or null, bestScore).
     * If voice lock is off, matches immediately with score 1.
     */
    fun verify(ctx: Context, seconds: Double = 2.0,
               callback: (String?, Float) -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        if (!Prefs.run { ctx.voiceLock }) { callback("lock-off", 1f); return }
        val enrolled = Prefs.voicePrints(ctx)
        if (enrolled.isEmpty()) { callback(null, 0f); return }
        Thread {
            val pcm = record(seconds)
            val emb = pcm?.let { embedding(it) }
            var bestName: String? = null
            var best = -1f
            if (emb != null) {
                for ((name, ref) in enrolled) {
                    val score = cosine(emb, ref)
                    if (score > best) { best = score; bestName = name }
                }
            }
            val threshold = Prefs.run { ctx.voiceThreshold }
            Prefs.log(ctx, "Voice match: ${bestName ?: "none"} score=" +
                "${"%.2f".format(best)} threshold=${"%.2f".format(threshold)}")
            main.post {
                callback(if (best >= threshold) bestName else null, best)
            }
        }.start()
    }

    private fun melFilters(): Array<DoubleArray> {
        fun hzToMel(hz: Double) = 2595 * log10(1 + hz / 700)
        fun melToHz(mel: Double) = 700 * (10.0.pow(mel / 2595) - 1)
        val low = hzToMel(80.0); val high = hzToMel(7600.0)
        val points = DoubleArray(MEL + 2) { melToHz(low + (high - low) * it / (MEL + 1)) }
        val bins = IntArray(MEL + 2) { floor((FFT_N + 1) * points[it] / SAMPLE_RATE).toInt() }
        return Array(MEL) { m ->
            val f = DoubleArray(FFT_N / 2 + 1)
            for (k in bins[m] until bins[m + 1]) {
                if (bins[m + 1] > bins[m]) f[k] = (k - bins[m]).toDouble() / (bins[m + 1] - bins[m])
            }
            for (k in bins[m + 1] until bins[m + 2]) {
                if (bins[m + 2] > bins[m + 1]) f[k] = (bins[m + 2] - k).toDouble() / (bins[m + 2] - bins[m + 1])
            }
            f
        }
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cwr = 1.0; var cwi = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cwr - im[i + k + len / 2] * cwi
                    val vi = re[i + k + len / 2] * cwi + im[i + k + len / 2] * cwr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nwr = cwr * wr - cwi * wi
                    cwi = cwr * wi + cwi * wr; cwr = nwr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
