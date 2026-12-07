package dev.neurozip.core

/** Bảng tra xác định (deterministic) cho stretch/squash và tốc độ học bộ đếm. */
object T {
    @JvmField val stretch = FloatArray(4096)
    private val sq = FloatArray(4098)
    @JvmField val recip = IntArray(256)

    init {
        for (i in 0 until 4096) {
            val p = (i + 0.5) / 4096.0
            stretch[i] = StrictMath.log(p / (1.0 - p)).toFloat()
        }
        for (i in 0..4097) {
            val x = -12.0 + 24.0 * i / 4096.0
            sq[i] = (1.0 / (1.0 + StrictMath.exp(-x))).toFloat()
        }
        for (n in 0 until 256) recip[n] = (32768.0 / (n + 1.6)).toInt()
    }

    fun squash(x: Float): Float {
        if (x >= 11.99f) return sq[4096]
        if (x <= -11.99f) return sq[0]
        val t = (x + 12f) * (4096f / 24f)
        val i = t.toInt()
        val f = t - i
        return sq[i] + (sq[i + 1] - sq[i]) * f
    }

    fun st(p16: Int): Float = stretch[p16 ushr 4]
}

/** Cập nhật bộ đếm xác suất 16-bit với tốc độ học giảm dần theo số lần thấy. */
internal fun updCounter(p: CharArray, n: ByteArray, i: Int, bit: Int, lim: Int) {
    val pv = p[i].code
    val c = n[i].toInt() and 255
    var np = pv + ((((bit shl 16) - pv) * T.recip[c]) shr 15)
    if (np < 32) np = 32 else if (np > 65503) np = 65503
    p[i] = np.toChar()
    if (c < lim) n[i] = (c + 1).toByte()
}
