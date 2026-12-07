package dev.neurozip.core

import kotlin.math.sqrt

/**
 * Mạng nơ-ron 1 lớp (logistic mixing), 2 bộ trọng số chọn theo ngữ cảnh, huấn luyện bằng Adam
 * trên loss cross-entropy (log-loss). Dùng chung cho nén (online) và huấn luyện (offline).
 */
class Mixer(val w1: FloatArray, val w2: FloatArray, var lr: Float) {
    companion object {
        const val N = Predictor.NIN
        const val S1 = 256
        const val S2 = 32
        private const val B1 = 0.9f
        private const val B2 = 0.999f
        private const val EPS = 1e-6f
    }

    val m1 = FloatArray(w1.size)
    val v1 = FloatArray(w1.size)
    val m2 = FloatArray(w2.size)
    val v2 = FloatArray(w2.size)
    val b1a = FloatArray(S1) { 1f }
    val b2a = FloatArray(S1) { 1f }
    val b1b = FloatArray(S2) { 1f }
    val b2b = FloatArray(S2) { 1f }

    private var xs = FloatArray(N)
    private var s1 = 0
    private var s2 = 0
    private var p1 = 0f
    private var p2 = 0f

    fun mix(x: FloatArray, set1: Int, set2: Int): Float {
        xs = x; s1 = set1; s2 = set2
        val o1 = set1 * N
        val o2 = set2 * N
        var d1 = 0f
        var d2 = 0f
        for (i in 0 until N) {
            d1 += w1[o1 + i] * x[i]
            d2 += w2[o2 + i] * x[i]
        }
        p1 = T.squash(d1)
        p2 = T.squash(d2)
        return T.squash((d1 + d2) * 0.5f)
    }

    fun update(bit: Int) {
        adam(w1, m1, v1, b1a, b2a, s1, p1 - bit)
        adam(w2, m2, v2, b1b, b2b, s2, p2 - bit)
    }

    private fun adam(w: FloatArray, m: FloatArray, v: FloatArray, tb: FloatArray, tc: FloatArray, set: Int, e: Float) {
        val b = tb[set] * B1; tb[set] = b
        val c = tc[set] * B2; tc[set] = c
        val ic1 = 1f / (1f - b)
        val ic2 = 1f / (1f - c)
        val o = set * N
        for (i in 0 until N) {
            val g = e * xs[i]
            val mm = B1 * m[o + i] + (1f - B1) * g
            val vv = B2 * v[o + i] + (1f - B2) * g * g
            m[o + i] = mm; v[o + i] = vv
            w[o + i] -= lr * (mm * ic1) / (sqrt(vv * ic2) + EPS)
        }
    }
}
