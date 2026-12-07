package dev.neurozip.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Random
import kotlin.math.ln

/** Quét bộ nhớ, lập chỉ mục mẫu file và bốc ngẫu nhiên các khối dữ liệu để huấn luyện. */
class Corpus(private val root: File, private val indexFile: File) {
    companion object {
        const val RESERVOIR = 3000
        val SKIP_EXT = setOf(
            "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif", "mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v",
            "mp3", "aac", "m4a", "ogg", "opus", "flac", "wma", "zip", "rar", "7z", "gz", "tgz", "xz", "bz2", "zst", "lz4",
            "apk", "apks", "xapk", "aab", "jar", "obb", "pdf", "docx", "xlsx", "pptx", "odt", "epub", "nnc", "mcpack",
            "mcaddon", "mcworld", "woff2", "tmp", "crdownload", "part",
        )
    }

    private fun okDir(d: File) = d == root || (!d.name.startsWith(".") && d.name != "cache" &&
        !(d.parentFile == root && d.name == "Android") && !Files.isSymbolicLink(d.toPath()))

    fun indexAge(): Long = if (indexFile.exists()) System.currentTimeMillis() - indexFile.lastModified() else Long.MAX_VALUE

    /** Quét lại nếu chỉ mục cũ hơn maxAgeMs. Trả về số file trong chỉ mục. */
    fun refreshIfNeeded(maxAgeMs: Long, stop: () -> Boolean): Int {
        if (indexAge() < maxAgeMs && indexFile.length() > 0) return indexFile.readLines().size
        val rnd = Random()
        val picked = ArrayList<String>(RESERVOIR)
        var seen = 0
        for (f in root.walkTopDown().onEnter { okDir(it) }) {
            if (stop()) break
            if (!f.isFile) continue
            val ext = f.extension.lowercase()
            if (ext in SKIP_EXT) continue
            val len = f.length()
            if (len < 512) continue
            seen++
            val line = "$len\t${f.path}"
            if (picked.size < RESERVOIR) picked.add(line)
            else { val j = rnd.nextInt(seen); if (j < RESERVOIR) picked[j] = line }
        }
        if (picked.isNotEmpty()) {
            indexFile.parentFile?.mkdirs()
            indexFile.writeText(picked.joinToString("\n"))
        }
        return picked.size
    }

    fun entropy0(d: ByteArray): Double {
        val c = IntArray(256)
        for (b in d) c[b.toInt() and 255]++
        var h = 0.0
        for (n in c) if (n > 0) { val p = n.toDouble() / d.size; h -= p * ln(p) / ln(2.0) }
        return h
    }

    /** Bốc tối đa k khối (<= chunkMax byte), bỏ qua khối đã nén sẵn (entropy cao). */
    fun sample(k: Int, chunkMax: Int, rnd: Random, stop: () -> Boolean): List<ByteArray> {
        if (!indexFile.exists()) return emptyList()
        val lines = indexFile.readLines()
        if (lines.isEmpty()) return emptyList()
        val out = ArrayList<ByteArray>()
        var tries = 0
        while (out.size < k && tries < k * 6 && !stop()) {
            tries++
            val line = lines[rnd.nextInt(lines.size)]
            val tab = line.indexOf('\t')
            val f = File(line.substring(tab + 1))
            try {
                val len = f.length()
                if (len < 512) continue
                val n = minOf(len, chunkMax.toLong()).toInt()
                val off = if (len > n) (rnd.nextDouble() * (len - n)).toLong() else 0L
                val data = ByteArray(n)
                RandomAccessFile(f, "r").use { it.seek(off); it.readFully(data) }
                if (entropy0(data) > 7.7) continue
                out.add(data)
            } catch (e: Exception) { }
        }
        return out
    }
}
