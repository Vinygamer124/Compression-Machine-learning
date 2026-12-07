package dev.neurozip.core

import java.io.*
import java.nio.file.Files
import java.util.zip.*
import kotlin.coroutines.cancellation.CancellationException

class Entry(val path: String, val isDir: Boolean, val size: Long, val mtime: Long, var crc: Int, val file: File?)

class CompressResult(val original: Long, val zip: Long, val nnc: Long, val millis: Long, val version: Int, val files: Int, val out: File)
class ExtractResult(val files: Int, val bytes: Long, val badCrc: Int, val millis: Long, val dest: File)

/**
 * Định dạng .nnc (solid, hỗ trợ thư mục):
 * magic | model-version | model-fingerprint | tổng-byte | header nén deflate | luồng số học (toàn bộ dữ liệu nối liền).
 */
object Archive {
    const val MAGIC = 0x4E4E4331

    fun collect(roots: List<File>, skip: File?): List<Entry> {
        val map = LinkedHashMap<String, Entry>()
        val skipPath = skip?.canonicalPath
        for (root in roots) {
            val base = root.parentFile ?: root
            if (root.isFile) {
                if (root.canRead() && root.canonicalPath != skipPath)
                    map[root.name] = Entry(root.name, false, root.length(), root.lastModified(), 0, root)
                continue
            }
            root.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }.forEach { f ->
                val rel = f.relativeTo(base).invariantSeparatorsPath
                if (rel.isEmpty()) return@forEach
                if (f.isDirectory) map[rel] = Entry(rel, true, 0, f.lastModified(), 0, null)
                else if (f.isFile && f.canRead() && f.canonicalPath != skipPath && !Files.isSymbolicLink(f.toPath()))
                    map[rel] = Entry(rel, false, f.length(), f.lastModified(), 0, f)
            }
        }
        return map.values.toList()
    }

    fun compress(
        roots: List<File>, out: File, model: Model,
        cancelled: () -> Boolean, progress: (String, Long, Long) -> Unit,
    ): CompressResult {
        val t0 = System.currentTimeMillis()
        val entries = collect(roots, out)
        val total = entries.filter { !it.isDir }.sumOf { it.size }
        require(total < Int.MAX_VALUE) { "Dữ liệu quá lớn (tối đa 2GB mỗi archive)" }
        val buf = ByteArray(1 shl 16)

        // Bước 1: đo ZIP (deflate 9) thật + tính CRC từng file
        val counter = CountingOutputStream()
        val zos = ZipOutputStream(counter).apply { setLevel(9) }
        var done = 0L
        for (e in entries) {
            if (e.isDir) { zos.putNextEntry(ZipEntry(e.path + "/")); zos.closeEntry(); continue }
            zos.putNextEntry(ZipEntry(e.path))
            val crc = CRC32()
            var left = e.size
            try {
                FileInputStream(e.file).use { ins ->
                    while (left > 0) {
                        val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) break
                        zos.write(buf, 0, n); crc.update(buf, 0, n)
                        left -= n; done += n
                        if (cancelled()) throw CancellationException()
                        progress("Đo ZIP", done, total)
                    }
                }
            } catch (ex: IOException) { /* file biến mất giữa chừng: đệm 0 */ }
            buf.fill(0)
            while (left > 0) {
                val n = minOf(buf.size.toLong(), left).toInt()
                zos.write(buf, 0, n); crc.update(buf, 0, n); left -= n
            }
            e.crc = crc.value.toInt()
            zos.closeEntry()
        }
        zos.close()
        val zipSize = counter.count

        // Header
        val hb = ByteArrayOutputStream()
        DataOutputStream(hb).use { d ->
            d.writeInt(entries.size)
            for (e in entries) {
                d.writeByte(if (e.isDir) 1 else 0); d.writeUTF(e.path)
                d.writeLong(e.size); d.writeLong(e.mtime); d.writeInt(e.crc)
            }
        }
        val raw = hb.toByteArray()
        val cb = ByteArrayOutputStream()
        DeflaterOutputStream(cb, Deflater(9)).use { it.write(raw) }
        val comp = cb.toByteArray()

        // Bước 2: nén NNC
        out.parentFile?.mkdirs()
        DataOutputStream(BufferedOutputStream(FileOutputStream(out), 1 shl 16)).use { o ->
            o.writeInt(MAGIC); o.writeInt(model.version); o.writeInt(model.fingerprint())
            o.writeLong(total); o.writeInt(raw.size); o.writeInt(comp.size); o.write(comp)
            val enc = ArithEncoder(o)
            val pred = Predictor(total, model.newMixer(), model.prior, Predictor.O1_N0)
            done = 0
            for (e in entries) {
                if (e.isDir) continue
                var left = e.size
                try {
                    FileInputStream(e.file).use { ins ->
                        while (left > 0) {
                            val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) break
                            encodeBlock(buf, n, enc, pred)
                            left -= n; done += n
                            if (cancelled()) throw CancellationException()
                            progress("Nén NNC", done, total)
                        }
                    }
                } catch (ex: IOException) { }
                buf.fill(0)
                while (left > 0) {
                    val n = minOf(buf.size.toLong(), left).toInt()
                    encodeBlock(buf, n, enc, pred); left -= n
                }
            }
            enc.flush()
        }
        return CompressResult(total, zipSize, out.length(), System.currentTimeMillis() - t0,
            model.version, entries.count { !it.isDir }, out)
    }

    private fun encodeBlock(buf: ByteArray, n: Int, enc: ArithEncoder, pred: Predictor) {
        for (j in 0 until n) {
            val c = buf[j].toInt() and 255
            var k = 7
            while (k >= 0) {
                val bit = (c shr k) and 1
                enc.encode(bit, pred.predict())
                pred.update(bit)
                k--
            }
        }
    }

    fun extract(
        archive: File, destDir: File, store: ModelStore,
        cancelled: () -> Boolean, progress: (String, Long, Long) -> Unit,
    ): ExtractResult {
        val t0 = System.currentTimeMillis()
        destDir.mkdirs()
        val destCanon = destDir.canonicalFile
        DataInputStream(BufferedInputStream(FileInputStream(archive), 1 shl 16)).use { i ->
            require(i.readInt() == MAGIC) { "Không phải file .nnc" }
            val ver = i.readInt(); val fp = i.readInt(); val total = i.readLong()
            val rawLen = i.readInt(); val compLen = i.readInt()
            val comp = ByteArray(compLen); i.readFully(comp)
            val model = store.load(ver) ?: error("Thiếu model phiên bản $ver (đã bị xoá?)")
            require(model.fingerprint() == fp) { "Model v$ver không khớp với archive" }
            val raw = ByteArray(rawLen)
            DataInputStream(InflaterInputStream(ByteArrayInputStream(comp))).readFully(raw)
            val d = DataInputStream(ByteArrayInputStream(raw))
            val entries = List(d.readInt()) {
                val dir = d.readByte().toInt() == 1
                val p = d.readUTF(); val sz = d.readLong(); val mt = d.readLong(); val crc = d.readInt()
                Entry(p, dir, sz, mt, crc, null)
            }
            val dec = ArithDecoder(i)
            val pred = Predictor(total, model.newMixer(), model.prior, Predictor.O1_N0)
            val ob = ByteArray(1 shl 16)
            var done = 0L; var files = 0; var bad = 0
            for (e in entries) {
                val target = File(destCanon, e.path).canonicalFile
                require(target.path.startsWith(destCanon.path + File.separator)) { "Đường dẫn không an toàn: ${e.path}" }
                if (e.isDir) { target.mkdirs(); continue }
                target.parentFile?.mkdirs()
                val crc = CRC32()
                var left = e.size
                BufferedOutputStream(FileOutputStream(target), 1 shl 16).use { fo ->
                    while (left > 0) {
                        val n = minOf(ob.size.toLong(), left).toInt()
                        for (j in 0 until n) {
                            var c = 0
                            repeat(8) {
                                val bit = dec.decode(pred.predict())
                                pred.update(bit)
                                c = (c shl 1) or bit
                            }
                            ob[j] = c.toByte()
                        }
                        fo.write(ob, 0, n); crc.update(ob, 0, n)
                        left -= n; done += n
                        if (cancelled()) throw CancellationException()
                        progress("Giải nén", done, total)
                    }
                }
                if (crc.value.toInt() != e.crc) bad++
                target.setLastModified(e.mtime)
                files++
            }
            return ExtractResult(files, done, bad, System.currentTimeMillis() - t0, destCanon)
        }
    }
}
