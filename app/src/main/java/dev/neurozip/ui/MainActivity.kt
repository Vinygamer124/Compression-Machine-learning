package dev.neurozip.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.neurozip.Env
import dev.neurozip.TrainBus
import dev.neurozip.TrainScheduler
import dev.neurozip.core.CompressResult
import dev.neurozip.core.ExtractResult
import dev.neurozip.core.HistoryEntry
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { NeuroZipTheme { App() } }
    }
}

fun fmt(b: Long): String = when {
    b < 1024 -> "$b B"
    b < (1L shl 20) -> "%.1f KB".format(b / 1024.0)
    b < (1L shl 30) -> "%.1f MB".format(b / 1048576.0)
    else -> "%.2f GB".format(b / 1073741824.0)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(vm: MainVM = viewModel()) {
    var tab by rememberSaveable { mutableStateOf(0) }
    Scaffold(
        topBar = { TopAppBar(title = { Text("NeuroZip") }) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Default.Psychology, null) }, label = { Text("Huấn luyện") })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Default.Compress, null) }, label = { Text("Nén") })
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Default.Unarchive, null) }, label = { Text("Giải nén") })
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> TrainScreen(vm)
                1 -> CompressScreen(vm)
                else -> ExtractScreen(vm)
            }
        }
    }
}

// ---------------------------------------------------------------- Huấn luyện

@Composable
fun TrainScreen(vm: MainVM) {
    val ctx = LocalContext.current
    val running by TrainBus.running.collectAsState()
    val st by TrainBus.status.collectAsState()
    var hasPerm by remember { mutableStateOf(Env.hasAllFiles(ctx)) }
    var auto by remember { mutableStateOf(Env.prefs(ctx).getBoolean("auto", false)) }
    var charging by remember { mutableStateOf(Env.prefs(ctx).getBoolean("charging", true)) }
    var confirmPrune by remember { mutableStateOf(false) }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) { hasPerm = Env.hasAllFiles(ctx); vm.refreshTrain() }
        }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    LaunchedEffect(st, running) { vm.refreshTrain() }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPerm = Env.hasAllFiles(ctx)
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    val h = vm.history
    val best = h.lastOrNull { it.ok }
    val zip = h.lastOrNull()?.zip

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!hasPerm) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Cần quyền truy cập tất cả file", style = MaterialTheme.typography.titleMedium)
                    Text("NeuroZip lấy mẫu file trên máy để huấn luyện và nén/giải nén thư mục. Dữ liệu không rời khỏi thiết bị.")
                    Button(onClick = {
                        if (Build.VERSION.SDK_INT >= 30) {
                            ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                        } else permLauncher.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
                    }) { Text("Cấp quyền") }
                }
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Model v${vm.version}", style = MaterialTheme.typography.titleLarge)
                if (best != null && zip != null && zip > 0) {
                    val gain = (1 - best.value / zip) * 100
                    Text("Loss kiểm định: %.3f bit/byte  ·  ZIP: %.3f".format(best.value, zip))
                    Text("Nhỏ hơn ZIP khoảng %.1f%%".format(gain), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleMedium)
                    Text("Vòng huấn luyện: ${h.lastOrNull()?.round ?: 0}  ·  lr Adam: %.5f".format(h.last().lr),
                        style = MaterialTheme.typography.bodySmall)
                } else Text("Chưa huấn luyện. Model mặc định (v0) vẫn nén được; huấn luyện sẽ cải thiện dần.")
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Đường cong loss", style = MaterialTheme.typography.titleMedium)
                LossChart(h, Modifier.fillMaxWidth().height(150.dp))
                Text("Xanh: loss kiểm định (NNC)  ·  Tím: loss huấn luyện  ·  Nét đứt: ZIP", style = MaterialTheme.typography.labelSmall)
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Tự huấn luyện chạy ngầm")
                        Text("Mỗi ~15 phút, chạy tối đa 8 phút", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(auto, { v ->
                        auto = v
                        Env.prefs(ctx).edit().putBoolean("auto", v).apply()
                        TrainScheduler.setAuto(ctx, v, charging)
                    }, enabled = hasPerm)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Chỉ khi đang sạc", Modifier.weight(1f))
                    Switch(charging, { v ->
                        charging = v
                        Env.prefs(ctx).edit().putBoolean("charging", v).apply()
                        if (auto) TrainScheduler.setAuto(ctx, true, v)
                    })
                }
                if (running && st != null) {
                    Text(st!!.message, style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Button(
                    onClick = {
                        if (running) TrainScheduler.stop(ctx)
                        else {
                            if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            TrainScheduler.trainNow(ctx)
                        }
                    },
                    enabled = hasPerm,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (running) "Dừng huấn luyện" else "Huấn luyện ngay (tối đa 30 phút)") }
            }
        }

        if (h.isNotEmpty()) {
            Card {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Nhật ký gần đây", style = MaterialTheme.typography.titleMedium)
                    h.takeLast(8).reversed().forEach { e ->
                        Text(
                            "${if (e.ok) "✓" else "✗"} vòng ${e.round} · v${e.version} · val %.3f · train %.3f · lr %.4f".format(e.value, e.train, e.lr),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        TextButton(onClick = { confirmPrune = true }) { Text("Xoá các phiên bản model cũ") }
    }

    if (confirmPrune) {
        AlertDialog(
            onDismissRequest = { confirmPrune = false },
            title = { Text("Xoá model cũ?") },
            text = { Text("Chỉ giữ phiên bản mới nhất. File .nnc đã nén bằng phiên bản bị xoá sẽ KHÔNG giải nén được nữa.") },
            confirmButton = { TextButton({ vm.pruneModels(); confirmPrune = false }) { Text("Xoá") } },
            dismissButton = { TextButton({ confirmPrune = false }) { Text("Huỷ") } },
        )
    }
}

@Composable
fun LossChart(h: List<HistoryEntry>, modifier: Modifier) {
    val c1 = MaterialTheme.colorScheme.primary
    val c2 = MaterialTheme.colorScheme.tertiary
    val c3 = MaterialTheme.colorScheme.outline
    Canvas(modifier) {
        if (h.size < 2) return@Canvas
        val zip = h.last().zip
        val all = h.map { it.value } + h.map { it.train } + zip
        val lo = all.min() * 0.97
        val hi = all.max() * 1.03
        val span = (hi - lo).coerceAtLeast(1e-6)
        fun y(v: Double) = (size.height * (1 - (v - lo) / span)).toFloat()
        fun x(i: Int) = size.width * i / (h.size - 1)
        fun line(sel: (HistoryEntry) -> Double): Path = Path().apply {
            h.forEachIndexed { i, e -> if (i == 0) moveTo(x(i), y(sel(e))) else lineTo(x(i), y(sel(e))) }
        }
        drawPath(line { it.train }, c2, style = Stroke(width = 2f))
        drawPath(line { it.value }, c1, style = Stroke(width = 5f))
        drawLine(c3, Offset(0f, y(zip)), Offset(size.width, y(zip)), strokeWidth = 4f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)))
    }
}

// ---------------------------------------------------------------- Nén

@Composable
fun KeepAwake(on: Boolean) {
    val view = LocalView.current
    SideEffect { view.keepScreenOn = on }
}

@Composable
fun ProgressBlock(vm: MainVM) {
    if (vm.busy) {
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${vm.phase}… ${(vm.frac * 100).toInt()}%")
                LinearProgressIndicator(progress = { vm.frac }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = { vm.cancel() }) { Text("Huỷ") }
            }
        }
    }
    vm.error?.let {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Text(it, Modifier.padding(16.dp))
        }
    }
}

@Composable
fun CompressScreen(vm: MainVM) {
    var picker by remember { mutableStateOf(false) }
    KeepAwake(vm.busy)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("File / thư mục cần nén", style = MaterialTheme.typography.titleMedium)
                if (vm.selected.isEmpty()) Text("Chưa chọn gì.")
                vm.selected.forEach {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (it.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null)
                        Spacer(Modifier.width(8.dp))
                        Text(it.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                OutlinedButton(onClick = { picker = true }, enabled = !vm.busy) { Text("Chọn file / thư mục") }
            }
        }
        Button(onClick = { vm.compress() }, enabled = !vm.busy && vm.selected.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text("Nén bằng model v${vm.version} và so sánh với ZIP")
        }
        ProgressBlock(vm)
        vm.result?.let { ResultCard(it) }
        Text("Kết quả lưu ở bộ nhớ trong/NeuroZip/. Nén và giải nén đối xứng nên cùng tốc độ; hãy để màn hình sáng khi chạy file lớn.",
            style = MaterialTheme.typography.bodySmall)
    }
    if (picker) FilePicker("Chọn để nén", multi = true, onlyNnc = false, onDismiss = { picker = false }) {
        vm.selected = it; picker = false
    }
}

@Composable
fun BarRow(label: String, value: Long, base: Long) {
    Column {
        Row { Text(label, Modifier.weight(1f)); Text(fmt(value)) }
        LinearProgressIndicator(progress = { if (base > 0) (value.toFloat() / base).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun ResultCard(r: CompressResult) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Kết quả (model v${r.version})", style = MaterialTheme.typography.titleMedium)
            BarRow("Gốc", r.original, r.original)
            BarRow("ZIP (deflate 9)", r.zip, r.original)
            BarRow("NNC", r.nnc, r.original)
            val diff = if (r.zip > 0) (1 - r.nnc.toDouble() / r.zip) * 100 else 0.0
            Text(
                if (diff >= 0) "NNC nhỏ hơn ZIP %.1f%%".format(diff) else "NNC lớn hơn ZIP %.1f%% (dữ liệu có thể đã được nén sẵn)".format(-diff),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
            )
            Text("${r.files} file · %.1f giây".format(r.millis / 1000.0) + "\n" + r.out.path, style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ---------------------------------------------------------------- Giải nén

@Composable
fun ExtractScreen(vm: MainVM) {
    var picker by remember { mutableStateOf(false) }
    KeepAwake(vm.busy)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("File .nnc", style = MaterialTheme.typography.titleMedium)
                Text(vm.archiveSel?.path ?: "Chưa chọn.")
                OutlinedButton(onClick = { picker = true }, enabled = !vm.busy) { Text("Chọn file .nnc") }
            }
        }
        Button(onClick = { vm.extract() }, enabled = !vm.busy && vm.archiveSel != null, modifier = Modifier.fillMaxWidth()) { Text("Giải nén") }
        ProgressBlock(vm)
        vm.extractResult?.let { r -> ExtractCard(r) }
    }
    if (picker) FilePicker("Chọn file .nnc", multi = false, onlyNnc = true, onDismiss = { picker = false }) {
        vm.archiveSel = it.firstOrNull(); picker = false
    }
}

@Composable
fun ExtractCard(r: ExtractResult) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Xong: ${r.files} file · ${fmt(r.bytes)} · %.1f giây".format(r.millis / 1000.0), style = MaterialTheme.typography.titleMedium)
            Text(if (r.badCrc == 0) "Toàn bộ CRC32 khớp ✓" else "${r.badCrc} file sai CRC!",
                color = if (r.badCrc == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            Text(r.dest.path, style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ---------------------------------------------------------------- Trình chọn file

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilePicker(title: String, multi: Boolean, onlyNnc: Boolean, onDismiss: () -> Unit, onPick: (List<File>) -> Unit) {
    val rootDir = remember { Env.root() }
    var cur by remember { mutableStateOf(rootDir) }
    val sel = remember { mutableStateListOf<File>() }
    val entries = remember(cur) {
        (cur.listFiles() ?: emptyArray()).filter {
            !it.name.startsWith(".") && (!onlyNnc || it.isDirectory || it.extension.equals("nnc", true))
        }.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }
    fun toggle(f: File) {
        if (multi) { if (f in sel) sel.remove(f) else sel.add(f) }
        else { sel.clear(); sel.add(f) }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Column { Text(title); Text(cur.path, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                        navigationIcon = {
                            IconButton(onClick = { if (cur != rootDir) cur.parentFile?.let { cur = it } else onDismiss() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                            }
                        },
                    )
                },
                bottomBar = {
                    Button(
                        onClick = { onPick(sel.toList()) }, enabled = sel.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(),
                    ) { Text("Chọn (${sel.size})") }
                },
            ) { pad ->
                LazyColumn(Modifier.padding(pad)) {
                    items(entries, key = { it.path }) { f ->
                        ListItem(
                            headlineContent = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { if (f.isFile) Text(fmt(f.length())) },
                            leadingContent = { Icon(if (f.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                            trailingContent = {
                                if (multi || f.isFile) Checkbox(checked = f in sel, onCheckedChange = { toggle(f) })
                            },
                            modifier = Modifier.clickable { if (f.isDirectory) cur = f else toggle(f) },
                        )
                    }
                }
            }
        }
    }
}
