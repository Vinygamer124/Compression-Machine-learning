package dev.neurozip

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import dev.neurozip.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

object Env {
    fun root(): File = Environment.getExternalStorageDirectory()
    fun outDir(): File = File(root(), "NeuroZip").also { it.mkdirs() }
    fun store(ctx: Context) = ModelStore(File(ctx.filesDir, "models"))
    fun history(ctx: Context) = History(File(ctx.filesDir, "history.tsv"))
    fun engine(ctx: Context) = TrainingEngine(
        store(ctx), Corpus(root(), File(ctx.filesDir, "corpus_index.txt")),
        File(ctx.filesDir, "val"), File(ctx.filesDir, "trainer_state.bin"), history(ctx),
    )

    fun hasAllFiles(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun prefs(ctx: Context) = ctx.getSharedPreferences("nz", Context.MODE_PRIVATE)
}

/** Kênh trạng thái huấn luyện dùng chung giữa Worker (chạy ngầm) và giao diện. */
object TrainBus {
    val running = MutableStateFlow(false)
    val status = MutableStateFlow<TrainStatus?>(null)
}

class TrainingWorker(private val ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private fun info(text: String): ForegroundInfo {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel("train", "Huấn luyện", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(ctx, "train")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("NeuroZip đang huấn luyện")
            .setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(1, n)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        if (!Env.hasAllFiles(ctx)) return@withContext Result.success()
        try { setForeground(info("Đang chuẩn bị…")) } catch (e: Exception) { /* chạy ngầm không foreground */ }
        val budget = inputData.getLong("budget", 8 * 60_000L)
        TrainBus.running.value = true
        try {
            var last = 0L
            Env.engine(ctx).runSession(budget, { !isActive }) { st ->
                TrainBus.status.value = st
                val now = System.currentTimeMillis()
                if (now - last > 3000) {
                    last = now
                    val txt = "${st.message} · val ${"%.3f".format(st.valBpb)} bpb"
                    try {
                        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(1, info(txt).notification)
                    } catch (e: Exception) { }
                }
            }
        } finally {
            TrainBus.running.value = false
        }
        Result.success()
    }
}

object TrainScheduler {
    private const val NOW = "train_now"
    private const val AUTO = "train_auto"

    fun trainNow(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<TrainingWorker>()
            .setInputData(workDataOf("budget" to 30 * 60_000L)).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, req)
    }

    fun stop(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(NOW)
        WorkManager.getInstance(ctx).cancelUniqueWork(AUTO)
        // giữ lịch tự động nếu đang bật
        if (Env.prefs(ctx).getBoolean("auto", false)) setAuto(ctx, true, Env.prefs(ctx).getBoolean("charging", true))
    }

    fun setAuto(ctx: Context, on: Boolean, onlyCharging: Boolean) {
        val wm = WorkManager.getInstance(ctx)
        if (!on) { wm.cancelUniqueWork(AUTO); return }
        val c = Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresCharging(onlyCharging).build()
        val req = PeriodicWorkRequestBuilder<TrainingWorker>(15, TimeUnit.MINUTES)
            .setConstraints(c).setInputData(workDataOf("budget" to 8 * 60_000L)).build()
        wm.enqueueUniquePeriodicWork(AUTO, ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}
