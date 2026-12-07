package dev.neurozip.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.neurozip.Env
import dev.neurozip.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

class MainVM(app: Application) : AndroidViewModel(app) {
    private val ctx = app

    var history by mutableStateOf<List<HistoryEntry>>(emptyList())
    var version by mutableIntStateOf(0)

    var selected by mutableStateOf<List<File>>(emptyList())
    var archiveSel by mutableStateOf<File?>(null)
    var busy by mutableStateOf(false)
    var phase by mutableStateOf("")
    var frac by mutableFloatStateOf(0f)
    var result by mutableStateOf<CompressResult?>(null)
    var extractResult by mutableStateOf<ExtractResult?>(null)
    var error by mutableStateOf<String?>(null)
    private val cancelFlag = AtomicBoolean(false)

    fun refreshTrain() {
        history = Env.history(ctx).read()
        version = Env.store(ctx).latestVersion()
    }

    fun cancel() { cancelFlag.set(true) }

    fun pruneModels(): Int = Env.store(ctx).pruneOld().also { refreshTrain() }

    private fun unique(dir: File, base: String, ext: String): File {
        var f = File(dir, base + ext)
        var i = 1
        while (f.exists()) { f = File(dir, "$base ($i)$ext"); i++ }
        return f
    }

    fun compress() {
        val roots = selected
        if (roots.isEmpty() || busy) return
        busy = true; error = null; result = null; extractResult = null; cancelFlag.set(false); frac = 0f
        viewModelScope.launch(Dispatchers.Default) {
            val store = Env.store(ctx)
            val model = store.load(store.latestVersion())!!
            val base = if (roots.size == 1) roots[0].let { if (it.isDirectory) it.name else it.nameWithoutExtension }
            else "NeuroZip_${System.currentTimeMillis() / 1000}"
            val out = unique(Env.outDir(), base, ".nnc")
            var last = 0L
            try {
                result = Archive.compress(roots, out, model, { cancelFlag.get() }) { ph, d, t ->
                    val now = System.currentTimeMillis()
                    if (now - last > 200) { last = now; phase = ph; frac = if (t > 0) d.toFloat() / t else 0f }
                }
            } catch (e: CancellationException) {
                out.delete(); error = "Đã huỷ"
            } catch (e: Throwable) {
                out.delete(); error = e.message ?: e.toString()
            } finally { busy = false }
        }
    }

    fun extract() {
        val a = archiveSel ?: return
        if (busy) return
        busy = true; error = null; result = null; extractResult = null; cancelFlag.set(false); frac = 0f
        viewModelScope.launch(Dispatchers.Default) {
            val dest = unique(File(Env.outDir(), "extracted"), a.nameWithoutExtension, "")
            var last = 0L
            try {
                extractResult = Archive.extract(a, dest, Env.store(ctx), { cancelFlag.get() }) { ph, d, t ->
                    val now = System.currentTimeMillis()
                    if (now - last > 200) { last = now; phase = ph; frac = if (t > 0) d.toFloat() / t else 0f }
                }
            } catch (e: CancellationException) {
                error = "Đã huỷ"
            } catch (e: Throwable) {
                error = e.message ?: e.toString()
            } finally { busy = false }
        }
    }
}
