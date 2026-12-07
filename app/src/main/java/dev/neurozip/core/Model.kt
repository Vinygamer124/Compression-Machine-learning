package dev.neurozip.core

import java.io.*
import java.nio.ByteBuffer
import java.util.zip.CRC32

/** Model đã huấn luyện: trọng số mixer + bảng prior order-1 + learning rate. */
class Model(
    val version: Int,
    val w1: FloatArray,
    val w2: FloatArray,
    val lr: Float,
    val prior: CharArray,
) {
    fun newMixer() = Mixer(w1.copyOf(), w2.copyOf(), lr)

    fun fingerprint(): Int {
        val bb = ByteBuffer.allocate((w1.size + w2.size) * 4 + 4 + prior.size * 2)
        for (f in w1) bb.putFloat(f)
        for (f in w2) bb.putFloat(f)
        bb.putFloat(lr)
        for (c in prior) bb.putChar(c)
        val crc = CRC32()
        crc.update(bb.array())
        return crc.value.toInt()
    }

    fun write(f: File) {
        DataOutputStream(BufferedOutputStream(FileOutputStream(f))).use { o ->
            o.writeInt(MAGIC); o.writeInt(version); o.writeFloat(lr)
            o.writeFloats(w1); o.writeFloats(w2)
            for (c in prior) o.writeChar(c.code)
        }
    }

    companion object {
        const val MAGIC = 0x4E4E4D31
        const val DEFAULT_LR = 0.003f

        private fun initW(sets: Int) = FloatArray(sets * Mixer.N) { i -> if (i % Mixer.N == Mixer.N - 1) 0f else 0.3f }

        fun default() = Model(
            0, initW(Mixer.S1), initW(Mixer.S2), DEFAULT_LR,
            CharArray(65536).also { it.fill(32768.toChar()) },
        )

        fun read(f: File): Model = DataInputStream(BufferedInputStream(FileInputStream(f))).use { i ->
            require(i.readInt() == MAGIC) { "Model không hợp lệ" }
            val v = i.readInt(); val lr = i.readFloat()
            val w1 = i.readFloats(); val w2 = i.readFloats()
            val pr = CharArray(65536) { i.readChar() }
            Model(v, w1, w2, lr, pr)
        }
    }
}

fun DataOutputStream.writeFloats(a: FloatArray) { writeInt(a.size); for (f in a) writeFloat(f) }
fun DataInputStream.readFloats(): FloatArray { val n = readInt(); return FloatArray(n) { readFloat() } }

class ModelStore(private val dir: File) {
    init { dir.mkdirs() }

    private fun file(v: Int) = File(dir, "model_v$v.bin")

    fun versions(): List<Int> = (dir.listFiles() ?: emptyArray()).mapNotNull {
        Regex("model_v(\\d+)\\.bin").matchEntire(it.name)?.groupValues?.get(1)?.toInt()
    }.sorted()

    fun latestVersion(): Int = versions().lastOrNull() ?: 0

    fun load(v: Int): Model? = if (v == 0) Model.default() else file(v).takeIf { it.exists() }?.let { Model.read(it) }

    fun save(m: Model) { Model.read(file(m.version).also { m.write(it) }) }

    /** Xoá mọi phiên bản trừ bản mới nhất. Archive cũ dùng bản đã xoá sẽ không giải nén được. */
    fun pruneOld(): Int {
        val vs = versions()
        vs.dropLast(1).forEach { file(it).delete() }
        return maxOf(0, vs.size - 1)
    }
}
