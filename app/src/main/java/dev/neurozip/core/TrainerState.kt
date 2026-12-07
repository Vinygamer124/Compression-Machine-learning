package dev.neurozip.core

import java.io.*
import kotlin.math.ln

/** Trạng thái huấn luyện bền vững: mixer (kèm moment Adam m,v), prior order-1, loss tốt nhất. */
class TrainerState(
    val mixer: Mixer,
    val prior: CharArray,
    val priorN: ByteArray,
    var bestLoss: Double,
    var round: Int,
    var baseVersion: Int,
) {
    fun toModel(version: Int) = Model(version, mixer.w1.copyOf(), mixer.w2.copyOf(), mixer.lr, prior.copyOf())

    /** Huấn luyện 1 khối; trả về tổng số bit (log-loss) khi mã hoá khối này. */
    fun trainChunk(data: ByteArray): Double {
        val pred = Predictor(data.size.toLong(), mixer, prior, Predictor.O1_N0)
        var bits = 0.0
        val inv = 1.0 / ln(2.0)
        for (b in data) {
            val c = b.toInt() and 255
            var k = 7
            while (k >= 0) {
                val bit = (c shr k) and 1
                val p = pred.predict() / 65536.0
                bits -= ln(if (bit == 1) p else 1.0 - p) * inv
                pred.update(bit)
                k--
            }
        }
        updatePrior(data)
        return bits
    }

    private fun updatePrior(data: ByteArray) {
        var c1 = 0
        for (b in data) {
            val c = b.toInt() and 255
            var c0 = 1
            var k = 7
            while (k >= 0) {
                val bit = (c shr k) and 1
                updCounter(prior, priorN, (c1 shl 8) or c0, bit, 255)
                c0 = (c0 shl 1) or bit
                k--
            }
            c1 = c
        }
    }

    fun save(f: File) {
        val tmp = File(f.path + ".tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { o ->
            o.writeInt(MAGIC); o.writeInt(baseVersion); o.writeInt(round)
            o.writeDouble(bestLoss); o.writeFloat(mixer.lr)
            for (a in listOf(mixer.w1, mixer.w2, mixer.m1, mixer.v1, mixer.m2, mixer.v2,
                mixer.b1a, mixer.b2a, mixer.b1b, mixer.b2b)) o.writeFloats(a)
            for (c in prior) o.writeChar(c.code)
            o.write(priorN)
        }
        tmp.renameTo(f)
    }

    companion object {
        const val MAGIC = 0x4E4E5431

        fun fromModel(m: Model) = TrainerState(
            m.newMixer(), m.prior.copyOf(), ByteArray(65536), Double.NaN, 0, m.version,
        )

        fun load(f: File): TrainerState? {
            if (!f.exists()) return null
            return try {
                DataInputStream(BufferedInputStream(FileInputStream(f))).use { i ->
                    require(i.readInt() == MAGIC)
                    val ver = i.readInt(); val round = i.readInt()
                    val best = i.readDouble(); val lr = i.readFloat()
                    val w1 = i.readFloats(); val w2 = i.readFloats()
                    val mx = Mixer(w1, w2, lr)
                    i.readFloats().copyInto(mx.m1); i.readFloats().copyInto(mx.v1)
                    i.readFloats().copyInto(mx.m2); i.readFloats().copyInto(mx.v2)
                    i.readFloats().copyInto(mx.b1a); i.readFloats().copyInto(mx.b2a)
                    i.readFloats().copyInto(mx.b1b); i.readFloats().copyInto(mx.b2b)
                    val pr = CharArray(65536) { i.readChar() }
                    val pn = ByteArray(65536); i.readFully(pn)
                    TrainerState(mx, pr, pn, best, round, ver)
                }
            } catch (e: Exception) { null }
        }
    }
}
