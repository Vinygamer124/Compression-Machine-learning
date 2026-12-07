package dev.neurozip.core

import java.io.InputStream
import java.io.OutputStream

class ArithEncoder(private val out: OutputStream) {
    private var x1 = 0L
    private var x2 = 0xFFFFFFFFL

    fun encode(bit: Int, p1: Int) {
        val range = x2 - x1
        val xmid = x1 + (range ushr 16) * p1 + (((range and 0xFFFF) * p1) ushr 16)
        if (bit == 1) x2 = xmid else x1 = xmid + 1
        while (((x1 xor x2) and 0xFF000000L) == 0L) {
            out.write((x2 ushr 24).toInt())
            x1 = (x1 shl 8) and 0xFFFFFFFFL
            x2 = ((x2 shl 8) and 0xFFFFFFFFL) or 0xFF
        }
    }

    fun flush() {
        for (i in 0 until 4) out.write((x1 ushr (24 - 8 * i)).toInt())
    }
}

class ArithDecoder(private val inp: InputStream) {
    private var x1 = 0L
    private var x2 = 0xFFFFFFFFL
    private var x = 0L

    init { repeat(4) { x = (x shl 8) or next().toLong() } }

    private fun next(): Int {
        val c = inp.read()
        return if (c < 0) 0 else c
    }

    fun decode(p1: Int): Int {
        val range = x2 - x1
        val xmid = x1 + (range ushr 16) * p1 + (((range and 0xFFFF) * p1) ushr 16)
        val bit = if (x <= xmid) 1 else 0
        if (bit == 1) x2 = xmid else x1 = xmid + 1
        while (((x1 xor x2) and 0xFF000000L) == 0L) {
            x1 = (x1 shl 8) and 0xFFFFFFFFL
            x2 = ((x2 shl 8) and 0xFFFFFFFFL) or 0xFF
            x = ((x shl 8) and 0xFFFFFFFFL) or next().toLong()
        }
        return bit
    }
}

class CountingOutputStream : OutputStream() {
    var count = 0L
    override fun write(b: Int) { count++ }
    override fun write(b: ByteArray, off: Int, len: Int) { count += len }
}
