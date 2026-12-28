package com.healthmanager.app.ui.settings

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.healthmanager.app.BuildConfig
import com.healthmanager.app.HealthApp
import com.healthmanager.app.NavigationBus
import com.healthmanager.app.backup.BackupException
import com.healthmanager.app.backup.BackupManager
import com.healthmanager.app.backup.DataStats
import com.healthmanager.app.backup.ExportFile
import com.healthmanager.app.backup.ImportPreview
import com.healthmanager.app.backup.ImportSession
import com.healthmanager.app.data.HealthRepository
import com.healthmanager.app.data.RestorePresetResult
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.update.UpdateLogic
import com.healthmanager.app.ui.components.OnResume
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.DangerSoft
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

data class SettingsUiState(
    val stats: DataStats? = null,
    val busy: Boolean = false,
    val snackbar: String? = null,
    val restoreResult: RestorePresetResult? = null,
    val importPreview: ImportPreview? = null,
)

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val repo: HealthRepository = HealthApp.instance.repository
    private val backup = BackupManager(HealthApp.instance.database, BuildConfig.VERSION_NAME)
    private val _state = mutableStateOf(SettingsUiState())
    val state = _state
    var importSession: ImportSession? = null
        private set

    init { refreshStats() }

    fun refreshStats() {
        viewModelScope.launch {
            runCatching { backup.stats() }.onSuccess { _state.value = _state.value.copy(stats = it) }
        }
    }

    fun dismissSnackbar() { _state.value = _state.value.copy(snackbar = null) }

    fun dismissPreview() {
        if (!_state.value.busy) {
            importSession = null
            _state.value = _state.value.copy(importPreview = null)
        }
    }

    fun dismissRestoreResult() { _state.value = _state.value.copy(restoreResult = null) }

    suspend fun exportAllExcel(): ExportFile = backup.exportAllExcel()
    suspend fun exportAllJson(): ExportFile = backup.exportAllJson()

    fun restorePresets() {
        viewModelScope.launch {
            runCatching { repo.restorePresets() }
                .onSuccess { result ->
                    _state.value = _state.value.copy(restoreResult = result)
                    refreshStats()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message ?: "恢复预置模板失败") }
        }
    }

    fun parseImport(bytes: ByteArray) {
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            runCatching { backup.parseImport(bytes) }
                .onSuccess { session ->
                    importSession = session
                    _state.value = _state.value.copy(busy = false, importPreview = session.preview)
                }
                .onFailure { e ->
                    _state.value = _state.value.copy(busy = false, snackbar = e.message ?: "无法读取备份文件")
                }
        }
    }

    fun commitImport(onDone: (com.healthmanager.app.backup.ImportResult) -> Unit) {
        val session = importSession ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            val result = runCatching { backup.commitImport(session) }
                .getOrElse { com.healthmanager.app.backup.ImportResult(false, it.message ?: "导入失败，现有数据未修改，请重试") }
            importSession = null
            _state.value = _state.value.copy(
                busy = false,
                importPreview = null,
                snackbar = result.message,
            )
            runCatching { HealthApp.instance.scheduler.scheduleAll() }
            refreshStats()
            onDone(result)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onOpenForm: (String) -> Unit,
    onGoHome: () -> Unit,
    onPrivacy: () -> Unit,
    onOpenUpdate: () -> Unit,
    onOpenTypes: () -> Unit,
) {
    val context = LocalContext.current
    val vm: SettingsViewModel = viewModel()
    val state by vm.state
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var pendingExport by remember { mutableStateOf<ExportFile?>(null) }
    var exportPrompt by remember { mutableStateOf<String?>(null) }
    var notificationsEnabled by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    var exactEnabled by remember { mutableStateOf(HealthApp.instance.scheduler.canScheduleExact()) }
    val prefs = remember { context.getSharedPreferences("health_settings", Context.MODE_PRIVATE) }

    val xlsxLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) { uri ->
        writeExport(context, uri, pendingExport) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
        pendingExport = null
    }
    val jsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        writeExport(context, uri, pendingExport) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
        pendingExport = null
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { readBytesLimited(context, uri) } }
                    .onSuccess { bytes -> vm.parseImport(bytes) }
                    .onFailure { snackbar.showSnackbar(it.message ?: "读取文件失败") }
            }
        }
    }
    val notifPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        prefs.edit().putBoolean("notif_requested", true).apply()
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        scope.launch { HealthApp.instance.scheduler.scheduleAll() }
        if (!granted) {
            scope.launch { snackbar.showSnackbar("通知权限未开启，提醒可能不会显示") }
        }
    }

    OnResume {
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        exactEnabled = HealthApp.instance.scheduler.canScheduleExact()
        vm.refreshStats()
        scope.launch { runCatching { HealthApp.instance.scheduler.scheduleAll() } }
    }
    LaunchedEffect(state.snackbar) {
        state.snackbar?.let {
            snackbar.showSnackbar(it)
            vm.dismissSnackbar()
        }
    }

    Scaffold(
        containerColor = PageBg,
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFFF8FBFA), titleContentColor = MainText),
                title = { Text("设置", modifier = Modifier.statusBarsPadding()) },
                windowInsets = WindowInsets(0, 0, 0, 0),
                modifier = Modifier.statusBarsPadding(),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                val s = state.stats
                Text(
                    if (s == null) "本地数据" else "本地数据：${s.forms} 个表单 · ${s.records} 条记录 · ${s.reminders} 个提醒",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
            }
            item {
                SettingSection("数据与备份") {
                    SettingRow(
                        icon = Icons.Filled.Download,
                        title = "导出全部表单数据（Excel）",
                        subtitle = "仅包含有记录的表单；含药品明细的表单导出主表+明细表",
                        onClick = { exportPrompt = "excel" },
                    )
                    SettingDivider()
                    SettingRow(
                        icon = Icons.Filled.CloudUpload,
                        title = "导出全部备份（JSON）",
                        subtitle = "包含表单、药品字典、快捷组合、记录与提醒；单文件不超过 50 MB",
                        onClick = { exportPrompt = "json" },
                    )
                    SettingDivider()
                    SettingRow(
                        icon = Icons.Filled.UploadFile,
                        title = "从备份文件导入（JSON）",
                        subtitle = "完整备份覆盖当前数据；单表单备份作为新表单导入",
                        onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")) },
                    )
                }
            }
            item {
                SettingSection("模板") {
                    SettingRow(
                        icon = Icons.Filled.Restore,
                        title = "恢复预置模板",
                        subtitle = "仅补充缺失的「血压记录」「用药记录」，不覆盖已有表单",
                        onClick = vm::restorePresets,
                    )
                }
            }
            item {
                SettingSection("项目与类型") {
                    SettingRow(
                        icon = Icons.Filled.Category,
                        title = "扩展类型",
                        subtitle = "管理用户扩展类型：新建、编辑、复制、删除；内置药品明细只读",
                        onClick = onOpenTypes,
                    )
                }
            }
            item {
                SettingSection("权限与提醒") {
                    SettingRow(
                        icon = Icons.Filled.Notifications,
                        title = "通知权限",
                        subtitle = if (notificationsEnabled) "已开启" else "未开启 · 点击开启，否则提醒可能不会显示",
                        trailing = if (notificationsEnabled) "已开启" else "未开启",
                        onClick = {
                            if (notificationsEnabled) {
                                openNotificationSettings(context)
                            } else if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("notif_requested", false)) {
                                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                openNotificationSettings(context)
                            }
                        },
                    )
                    SettingDivider()
                    SettingRow(
                        icon = Icons.Filled.Schedule,
                        title = "精确提醒权限",
                        subtitle = if (exactEnabled) "已开启" else "未开启 · 点击前往系统「闹钟和提醒」授权，未开启时提醒可能延迟",
                        trailing = if (exactEnabled) "已开启" else "未开启",
                        onClick = { openExactAlarmSettings(context) },
                    )
                }
            }
            item {
                SettingSection("关于") {
                    SettingRow(
                        icon = Icons.Filled.SystemUpdate,
                        title = "检查更新",
                        subtitle = "当前版本 V${UpdateLogic.currentVersionFor(BuildConfig.VERSION_NAME)} · 手动检查 GitHub 最新正式版",
                        onClick = onOpenUpdate,
                    )
                    SettingDivider()
                    SettingRow(
                        icon = Icons.Filled.Lock,
                        title = "隐私与数据说明",
                        subtitle = "本地存储、权限、明文备份、无应用锁、免责声明",
                        onClick = onPrivacy,
                    )
                    SettingDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Info, contentDescription = null, tint = SecondaryText, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("版本", style = MaterialTheme.typography.titleSmall, color = MainText)
                            Text("健康管理 V${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall, color = SecondaryText)
                        }
                    }
                }
            }
            item {
                Text(
                    "健康数据仅保存在本机，仅手动检查更新时联网；卸载或清除数据前，请先导出备份。导出到云盘/同步目录或分享文件后，文件将由相应服务存储，可能离开本机。",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }
    }

    if (state.importPreview != null) {
        ImportPreviewDialog(
            preview = state.importPreview!!,
            stats = state.stats,
            busy = state.busy,
            onConfirm = {
                vm.commitImport { result ->
                    scope.launch {
                        if (result.success) {
                            if (result.fullReplace) onGoHome()
                            else result.newFormId?.let { onOpenForm(it) }
                        }
                    }
                }
            },
            onDismiss = vm::dismissPreview,
        )
    }
    exportPrompt?.let { kind ->
        AlertDialog(
            onDismissRequest = { exportPrompt = null },
            title = { Text(if (kind == "excel") "导出全部表单数据（Excel）" else "导出全部备份（JSON）") },
            text = {
                Text(
                    "导出文件为明文，包含健康数据，请妥善保管。\n\n" +
                        "保存到云盘/同步目录或分享后，文件可能离开本机，并由相应服务存储或同步。"
                )
            },
            confirmButton = {
                Button(onClick = {
                    exportPrompt = null
                    scope.launch {
                        runCatching { if (kind == "excel") vm.exportAllExcel() else vm.exportAllJson() }
                            .onSuccess { file ->
                                pendingExport = file
                                if (kind == "excel") xlsxLauncher.launch(file.fileName) else jsonLauncher.launch(file.fileName)
                            }
                            .onFailure { snackbar.showSnackbar(it.message ?: "导出失败") }
                    }
                }) { Text("继续导出") }
            },
            dismissButton = { TextButton(onClick = { exportPrompt = null }) { Text("取消") } },
        )
    }
    state.restoreResult?.let { result ->
        AlertDialog(
            onDismissRequest = vm::dismissRestoreResult,
            title = { Text("恢复预置模板") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (result.created.isNotEmpty()) Text("已创建：${result.created.joinToString("、")}")
                    if (result.skipped.isNotEmpty()) {
                        result.skipped.forEach { (name, reason) -> Text("$name：$reason", color = SecondaryText) }
                    }
                    if (result.created.isEmpty() && result.skipped.isEmpty()) Text("没有需要恢复的预置模板。")
                }
            },
            confirmButton = { TextButton(onClick = vm::dismissRestoreResult) { Text("知道了") } },
        )
    }
}

@Composable
private fun SettingSection(title: String, content: @Composable () -> Unit) {
    Column {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = SecondaryText,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = CardBg),
            border = BorderStroke(1.dp, DividerColor),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column { content() }
        }
    }
}

@Composable
private fun SettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailing: String? = null,
) {
    Surface(onClick = onClick, color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = PrimaryDark, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MainText)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = SecondaryText)
            }
            trailing?.let {
                Spacer(Modifier.width(8.dp))
                Text(it, style = MaterialTheme.typography.labelSmall, color = Primary)
            }
        }
    }
}

@Composable
private fun SettingDivider() {
    androidx.compose.material3.HorizontalDivider(
        color = DividerColor,
        modifier = Modifier.padding(start = 46.dp),
    )
}

@Composable
private fun ImportPreviewDialog(
    preview: ImportPreview,
    stats: DataStats?,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val full = preview.scope == "all"
    val exported = TimeUtils.parseIsoMillis(preview.exportedAt)?.let { TimeUtils.formatDisplay(it) } ?: preview.exportedAt
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (full) "导入完整备份" else "导入单表单备份") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("导出时间：$exported", style = MaterialTheme.typography.bodySmall, color = SecondaryText)
                Text("应用版本：${preview.appVersion}", style = MaterialTheme.typography.bodySmall, color = SecondaryText)
                Text("备份格式：v${preview.backupFormatVersion}", style = MaterialTheme.typography.bodySmall, color = SecondaryText)
                val extensionSummary = buildString {
                    if (preview.extensionTypeCount > 0) append("、${preview.extensionTypeCount} 个扩展类型")
                    if (preview.extensionProjectCount > 0) append("、${preview.extensionProjectCount} 个扩展项目")
                }
                Text(
                    "包含：${preview.formCount} 个表单、${preview.recordCount} 条记录、${preview.reminderCount} 个提醒、${preview.drugCount} 种药品、${preview.comboCount} 个快捷组合$extensionSummary",
                    style = MaterialTheme.typography.bodySmall,
                    color = MainText,
                )
                if (preview.singleFormOriginalName != null) {
                    Text("原表单名：${preview.singleFormOriginalName}", style = MaterialTheme.typography.bodySmall, color = SecondaryText)
                    preview.singleFormFinalName?.let {
                        Text("导入后名称：$it", style = MaterialTheme.typography.bodySmall, color = PrimaryDark)
                    }
                }
                preview.warnings.forEach { w ->
                    Text("• $w", style = MaterialTheme.typography.bodySmall, color = PrimaryDark)
                }
                if (full) {
                    Spacer(Modifier.height(4.dp))
                    Surface(color = DangerSoft, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Text("导入将覆盖当前全部数据，且不可恢复。建议先导出当前备份。", color = Danger, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            stats?.let {
                                val currentExtensionText = buildString {
                                    if (it.extensionTypes > 0) append("、${it.extensionTypes} 个扩展类型")
                                    if (it.extensionProjects > 0) append("、${it.extensionProjects} 个扩展项目")
                                }
                                Text(
                                    "当前数据：${it.forms} 个表单、${it.records} 条记录、${it.reminders} 个提醒$currentExtensionText",
                                    color = Danger,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                } else {
                    Text("将作为新表单导入，不修改现有表单与记录。", style = MaterialTheme.typography.bodySmall, color = SecondaryText)
                }
                Text(
                    "备份文件为明文，请仅导入可信来源；导入后数据保存在本机。",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = if (full) Danger else Primary),
            ) { Text(if (busy) "导入中…" else if (full) "覆盖并导入" else "导入") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
    )
}

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        openAppDetails(context)
    }
}

private fun openExactAlarmSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.onFailure { openAppDetails(context) }
    } else {
        openAppDetails(context)
    }
}

private fun openAppDetails(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

private fun readBytesLimited(context: Context, uri: Uri, maxBytes: Int = 50 * 1024 * 1024 + 1): ByteArray {
    val input = context.contentResolver.openInputStream(uri) ?: error("无法打开文件")
    input.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw BackupException("备份文件过大（超过 50 MB），无法导入")
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }
}

private fun writeExport(
    context: Context,
    uri: Uri?,
    file: ExportFile?,
    onMessage: (String) -> Unit,
) {
    if (uri == null || file == null) {
        onMessage("已取消导出")
        return
    }
    try {
        context.contentResolver.openOutputStream(uri)?.use { out -> out.write(file.bytes) }
            ?: error("无法打开保存位置")
        onMessage("已导出：${file.fileName}")
    } catch (e: Exception) {
        onMessage("导出失败：${e.message ?: "请重试"}")
    }
}
