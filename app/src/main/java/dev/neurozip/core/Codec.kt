package dev.neurozip.core

import java.util.zip.Deflater

object Codec {
    /** Kích thước nén thật (byte) của một khối dữ liệu bằng model cho trước. */
    fun encodedSize(data: ByteArray, model: Model): Int {
        val cnt = CountingOutputStream()
        val enc = ArithEncoder(cnt)
        val pred = Predictor(data.size.toLong(), model.newMixer(), model.prior, Predictor.O1_N0)
        for (b in data) {
            val c = b.toInt() and 255
            var k = 7
            while (k >= 0) {
                val bit = (c shr k) and 1
                enc.encode(bit, pred.predict())
                pred.update(bit)
                k--
            }
        }
        enc.flush()
        return cnt.count.toInt()
    }

    /** Kích thước deflate (mức 9, không header) — mốc so sánh với ZIP. */
    fun deflateSize(data: ByteArray): Int {
        val d = Deflater(9, true)
        d.setInput(data); d.finish()
        val buf = ByteArray(1 shl 16)
        var t = 0
        while (!d.finished()) t += d.deflate(buf)
        d.end()
        return t
    }
}
