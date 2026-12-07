package dev.neurozip.core

/**
 * Bộ dự đoán bit kiểu context-mixing: order-0/1 (order-1 khởi tạo từ "prior" đã huấn luyện),
 * order-2/3/4/6 băm, match model, rồi trộn bằng [Mixer] (Adam). Mã hoá và giải mã dùng đúng
 * cùng một lớp này nên luôn đối xứng.
 */
class Predictor(totalLen: Long, private val mixer: Mixer, prior: CharArray, o1n0: Int) {
    companion object {
        const val NIN = 8
        const val O1_N0 = 10
        private val LIM = intArrayOf(250, 120, 60, 40, 30, 30)
        private const val K1 = 0x2F0B4A27
        private const val K2 = 0x6A09E667
        private const val K3 = 0x3C6EF372
        private const val K4 = 0x510E527F
        private const val K5 = 0x2545F491
    }

    private val hb: Int
    private val hp: Array<CharArray>
    private val hn: Array<ByteArray>
    private val o0p = CharArray(256).also { it.fill(32768.toChar()) }
    private val o0n = ByteArray(256)
    private val o1p = prior.copyOf()
    private val o1n = ByteArray(65536).also { it.fill(o1n0.toByte()) }
    private val buf: ByteArray
    private val mask: Int
    private val mmBits: Int
    private val mmTab: IntArray
    private val mmp = CharArray(32).also { it.fill(49152.toChar()) }
    private val mmn = ByteArray(32)
    private val x = FloatArray(NIN)
    private val idx = IntArray(4)
    private val hh = IntArray(4)

    private var c0 = 1
    private var c4 = 0
    private var c8 = 0
    private var bitPos = 0
    private var pos = 0
    private var matchLen = 0
    private var matchPtr = 0
    private var expBit = 0
    private var mmIdx = -1

    init {
        var h = 16
        while (h < 22 && (1L shl h) < totalLen * 4) h++
        hb = h
        hp = Array(4) { CharArray(1 shl hb).also { a -> a.fill(32768.toChar()) } }
        hn = Array(4) { ByteArray(1 shl hb) }
        var bb = 12
        while (bb < 24 && (1L shl bb) < totalLen) bb++
        buf = ByteArray(1 shl bb)
        mask = buf.size - 1
        mmBits = maxOf(14, minOf(20, hb - 1))
        mmTab = IntArray(1 shl mmBits)
        hashes()
    }

    private fun hashes() {
        hh[0] = ((c4 and 0xFFFF) + 1) * K1
        hh[1] = ((c4 and 0xFFFFFF) + 2) * K2
        hh[2] = (c4 + 3) * K3
        hh[3] = ((c4 + 5) * K4) xor (((c8 and 0xFFFF) * K1 + 7) * K2)
    }

    /** Xác suất bit=1, thang 16-bit (24..65512). */
    fun predict(): Int {
        var bucket = 0
        var used = false
        if (matchLen > 0) {
            val pb = buf[matchPtr and mask].toInt() and 255
            if (((pb or 256) shr (8 - bitPos)) == c0) {
                expBit = (pb shr (7 - bitPos)) and 1
                mmIdx = if (matchLen > 31) 31 else matchLen
                val s = T.st(mmp[mmIdx].code)
                x[6] = if (expBit == 1) s else -s
                used = true
                bucket = if (matchLen < 16) 1 else if (matchLen < 32) 2 else 3
            } else {
                matchLen = 0
            }
        }
        if (!used) { x[6] = 0f; mmIdx = -1 }
        x[0] = T.st(o0p[c0].code)
        x[1] = T.st(o1p[((c4 and 255) shl 8) or c0].code)
        for (i in 0 until 4) {
            idx[i] = (((hh[i] + c0 * K3) * K5) ushr (32 - hb))
            x[2 + i] = T.st(hp[i][idx[i]].code)
        }
        x[7] = 0.5f
        val pf = mixer.mix(x, c0, bucket * 8 + bitPos)
        var q = (pf * 65536f).toInt()
        if (q < 24) q = 24 else if (q > 65512) q = 65512
        return q
    }

    fun update(bit: Int) {
        mixer.update(bit)
        updCounter(o0p, o0n, c0, bit, LIM[0])
        updCounter(o1p, o1n, ((c4 and 255) shl 8) or c0, bit, LIM[1])
        for (i in 0 until 4) updCounter(hp[i], hn[i], idx[i], bit, LIM[2 + i])
        if (mmIdx >= 0) updCounter(mmp, mmn, mmIdx, if (bit == expBit) 1 else 0, 255)
        c0 = (c0 shl 1) or bit
        bitPos++
        if (bitPos == 8) byteDone(c0 and 255)
    }

    private fun byteDone(b: Int) {
        buf[pos and mask] = b.toByte()
        pos++
        c8 = (c8 shl 8) or (c4 ushr 24)
        c4 = (c4 shl 8) or b
        c0 = 1
        bitPos = 0
        if (matchLen > 0) {
            if ((buf[matchPtr and mask].toInt() and 255) == b) {
                if (matchLen < 65535) matchLen++
                matchPtr++
            } else matchLen = 0
        }
        if (pos >= 5) {
            val h = ((((c4 * K1) xor ((c8 and 0xFF) * K2)) * K5)) ushr (32 - mmBits)
            if (matchLen == 0) {
                val cand = mmTab[h]
                if (cand > 0 && pos - cand < buf.size) {
                    var l = 0
                    while (l < 32 && cand - 1 - l >= 0 && buf[(cand - 1 - l) and mask] == buf[(pos - 1 - l) and mask]) l++
                    if (l >= 5) { matchLen = l; matchPtr = cand }
                }
            }
            mmTab[h] = pos
        }
        hashes()
    }
}
