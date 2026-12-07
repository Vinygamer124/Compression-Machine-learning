package dev.neurozip.core

import java.io.File
import java.util.Random

data class TrainStatus(
    val message: String,
    val round: Int = 0,
    val version: Int = 0,
    val trainBpb: Double = 0.0,
    val valBpb: Double = 0.0,
    val zipBpb: Double = 0.0,
    val lr: Float = 0f,
    val accepted: Boolean? = null,
)

class HistoryEntry(
    val time: Long, val round: Int, val version: Int,
    val train: Double, val value: Double, val zip: Double, val lr: Float, val ok: Boolean,
)

class History(private val file: File) {
    fun append(e: HistoryEntry) {
        file.parentFile?.mkdirs()
        file.appendText("${e.time}\t${e.round}\t${e.version}\t${e.train}\t${e.value}\t${e.zip}\t${e.lr}\t${if (e.ok) 1 else 0}\n")
    }

    fun read(max: Int = 400): List<HistoryEntry> {
        if (!file.exists()) return emptyList()
        return file.readLines().takeLast(max).mapNotNull {
            val p = it.split('\t')
            if (p.size < 8) null else try {
                HistoryEntry(p[0].toLong(), p[1].toInt(), p[2].toInt(), p[3].toDouble(), p[4].toDouble(),
                    p[5].toDouble(), p[6].toFloat(), p[7] == "1")
            } catch (e: Exception) { null }
        }
    }

    fun clear() { file.delete() }
}

/**
 * Vòng huấn luyện: mỗi round huấn luyện Adam trên ~1MB mẫu mới, rồi đo loss trên tập kiểm định cố định
 * (nén thật). Tốt hơn → lưu thành phiên bản model mới và tăng lr; tệ hơn → quay về bản tốt nhất và giảm lr.
 */
class TrainingEngine(
    private val store: ModelStore,
    private val corpus: Corpus,
    private val valDir: File,
    private val stateFile: File,
    private val history: History,
) {
    private fun loadVal(rnd: Random, stop: () -> Boolean): List<ByteArray> {
        valDir.mkdirs()
        if (valDir.listFiles().isNullOrEmpty()) {
            corpus.sample(6, 48 * 1024, rnd, stop).forEachIndexed { i, d -> File(valDir, "val_$i.bin").writeBytes(d) }
        }
        return (valDir.listFiles() ?: emptyArray()).sortedBy { it.name }.map { it.readBytes() }
    }

    private fun evalVal(m: Model, vals: List<ByteArray>): Double {
        var enc = 0L; var n = 0L
        for (v in vals) { enc += Codec.encodedSize(v, m); n += v.size }
        return enc * 8.0 / n
    }

    fun runSession(budgetMs: Long, stop: () -> Boolean, onStatus: (TrainStatus) -> Unit) {
        val t0 = System.currentTimeMillis()
        val rnd = Random(System.nanoTime())
        onStatus(TrainStatus("Đang quét bộ nhớ để lấy mẫu…"))
        val n = corpus.refreshIfNeeded(12L * 3600_000, stop)
        if (stop()) return
        if (n == 0) { onStatus(TrainStatus("Không tìm thấy file phù hợp (cần cấp quyền truy cập tất cả file).")); return }
        val vals = loadVal(rnd, stop)
        if (vals.isEmpty()) { onStatus(TrainStatus("Không lấy được dữ liệu kiểm định.")); return }
        val valBytes = vals.sumOf { it.size }.toDouble()
        val zipBpb = vals.sumOf { Codec.deflateSize(it) } * 8.0 / valBytes

        var state = TrainerState.load(stateFile)?.takeIf { it.baseVersion == store.latestVersion() }
            ?: TrainerState.fromModel(store.load(store.latestVersion())!!)
        var rounds = state.round
        if (state.bestLoss.isNaN()) {
            state.bestLoss = evalVal(state.toModel(state.baseVersion), vals)
            history.append(HistoryEntry(System.currentTimeMillis(), 0, state.baseVersion, state.bestLoss, state.bestLoss, zipBpb, state.mixer.lr, true))
        }
        state.save(stateFile)
        onStatus(TrainStatus("Bắt đầu huấn luyện", rounds, state.baseVersion, 0.0, state.bestLoss, zipBpb, state.mixer.lr))

        while (!stop() && System.currentTimeMillis() - t0 < budgetMs) {
            val chunks = corpus.sample(10, 96 * 1024, rnd, stop)
            if (chunks.isEmpty()) break
            rounds++
            var bits = 0.0; var bytes = 0L
            for ((i, c) in chunks.withIndex()) {
                if (stop()) return
                bits += state.trainChunk(c); bytes += c.size
                onStatus(TrainStatus("Vòng $rounds: huấn luyện ${i + 1}/${chunks.size}", rounds, state.baseVersion,
                    bits / bytes, state.bestLoss, zipBpb, state.mixer.lr))
            }
            if (stop()) return
            onStatus(TrainStatus("Vòng $rounds: đo loss kiểm định…", rounds, state.baseVersion, bits / bytes, state.bestLoss, zipBpb, state.mixer.lr))
            val cand = state.toModel(store.latestVersion() + 1)
            val v = evalVal(cand, vals)
            val ok = v < state.bestLoss
            val trainBpb = bits / bytes
            val lrUsed = state.mixer.lr
            if (ok) {
                store.save(cand)
                state.baseVersion = cand.version
                state.bestLoss = v
                state.mixer.lr = minOf(0.01f, state.mixer.lr * 1.08f)
            } else {
                state = TrainerState.load(stateFile) ?: TrainerState.fromModel(store.load(store.latestVersion())!!)
                state.mixer.lr = maxOf(2e-4f, state.mixer.lr * 0.7f)
            }
            state.round = rounds
            state.save(stateFile)
            val shownVal = if (ok) v else state.bestLoss
            history.append(HistoryEntry(System.currentTimeMillis(), rounds, state.baseVersion, trainBpb, shownVal, zipBpb, lrUsed, ok))
            onStatus(TrainStatus(if (ok) "Vòng $rounds: model tốt hơn → lưu v${state.baseVersion}" else "Vòng $rounds: không tốt hơn → hoàn tác, giảm lr",
                rounds, state.baseVersion, trainBpb, state.bestLoss, zipBpb, state.mixer.lr, ok))
        }
    }
}
