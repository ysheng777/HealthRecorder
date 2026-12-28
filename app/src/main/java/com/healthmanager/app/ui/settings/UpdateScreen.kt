package com.healthmanager.app.ui.settings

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.healthmanager.app.ui.components.BackIconButton
import com.healthmanager.app.ui.components.OnResume
import com.healthmanager.app.ui.theme.AmberSoft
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
import com.healthmanager.app.ui.theme.Success
import com.healthmanager.app.update.UpdateLogic
import com.healthmanager.app.update.UpdatePhase
import com.healthmanager.app.update.UpdateUiState
import com.healthmanager.app.update.UpdateViewModel

/**
 * 应用内检查更新页（PRD v1.4 第 5 节）。
 *
 * 进入页面不自动检查；仅在用户点击按钮时由 [UpdateViewModel] 发起联网。
 * 状态切换全部由 ViewModel 驱动，本页只负责按 [UpdatePhase] 展示与转发操作。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateScreen(onBack: () -> Unit) {
    val vm: UpdateViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()

    // 从系统「安装未知应用」设置或系统安装器返回时刷新状态；不自动检查、不自动打开安装器。
    OnResume { vm.onResume() }

    Scaffold(
        containerColor = PageBg,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFFF8FBFA),
                    titleContentColor = MainText,
                ),
                navigationIcon = { BackIconButton(onBack) },
                title = { Text("检查更新") },
                windowInsets = WindowInsets(0, 0, 0, 0),
                modifier = Modifier.statusBarsPadding(),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            UpdateIntroCard()
            CurrentVersionCard(state)
            UpdateResultCard(
                state = state,
                onCheck = vm::checkForUpdate,
                onDownload = vm::downloadUpdate,
                onCancelDownload = vm::cancelDownload,
                onInstall = vm::installDownloaded,
                onRetry = vm::retry,
                onOpenRelease = vm::openReleasePage,
            )
            UpdateSafetyNote()
        }
    }

    if (state.phase == UpdatePhase.NEEDS_PERMISSION) {
        AlertDialog(
            onDismissRequest = vm::dismissInstallPermissionPrompt,
            title = { Text("需要允许安装未知应用") },
            text = {
                Text(
                    text = "系统要求允许本应用安装未知应用，才能打开安装器安装更新包。本应用不会静默安装，最终是否安装仍由系统确认。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = vm::openInstallPermissionSettings,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = Color.White),
                ) { Text("去设置") }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissInstallPermissionPrompt) { Text("取消") }
            },
        )
    }
}

@Composable
private fun UpdateIntroCard() {
    Surface(
        color = PrimarySoft,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                tint = PrimaryDark,
                modifier = Modifier.padding(top = 2.dp).size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "检查更新仅在你点击时访问 GitHub，获取最新正式版信息和安装包；不会上传健康数据。",
                style = MaterialTheme.typography.bodyMedium,
                color = PrimaryDark,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun CurrentVersionCard(state: UpdateUiState) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg),
        border = BorderStroke(1.dp, DividerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "当前版本：健康管理 V${UpdateLogic.currentVersionFor(state.currentVersion)}" +
                    if (state.isDebugChannel) "（调试版）" else "",
                style = MaterialTheme.typography.titleMedium,
                color = MainText,
            )
            Text(
                text = "versionCode ${state.currentVersionCode}",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
            if (state.isDebugChannel) {
                Spacer(Modifier.height(2.dp))
                NoticeBox(
                    text = "当前为调试包，将下载对应的调试版安装包；调试版与正式版包名不同，不能互相覆盖。",
                    containerColor = AmberSoft,
                    contentColor = MainText,
                )
            }
        }
    }
}

@Composable
private fun UpdateResultCard(
    state: UpdateUiState,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onRetry: () -> Unit,
    onOpenRelease: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg),
        border = BorderStroke(1.dp, DividerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (state.phase) {
                UpdatePhase.IDLE -> IdleContent(onCheck = onCheck)
                UpdatePhase.CHECKING -> CheckingContent(onCheck = onCheck)
                UpdatePhase.UP_TO_DATE -> UpToDateContent(
                    state = state,
                    onCheck = onCheck,
                    onOpenRelease = onOpenRelease,
                )
                UpdatePhase.AVAILABLE -> AvailableContent(
                    state = state,
                    onDownload = onDownload,
                    onOpenRelease = onOpenRelease,
                    onCheck = onCheck,
                )
                UpdatePhase.DOWNLOADING -> DownloadingContent(
                    state = state,
                    onCancelDownload = onCancelDownload,
                )
                UpdatePhase.VERIFYING -> VerifyingContent()
                UpdatePhase.READY, UpdatePhase.NEEDS_PERMISSION -> ReadyContent(
                    state = state,
                    onInstall = onInstall,
                    onOpenRelease = onOpenRelease,
                )
                UpdatePhase.ERROR -> ErrorContent(
                    state = state,
                    onRetry = onRetry,
                    onOpenRelease = onOpenRelease,
                )
            }
        }
    }
}

@Composable
private fun IdleContent(onCheck: () -> Unit) {
    StatusTitle(
        icon = Icons.Filled.SystemUpdate,
        iconTint = Primary,
        title = "尚未检查更新",
    )
    Text(
        text = "点击下方「检查更新」后，才会访问 GitHub 获取最新正式版信息；不会自动检查。",
        style = MaterialTheme.typography.bodyMedium,
        color = SecondaryText,
    )
    PrimaryActionButton(text = "检查更新", onClick = onCheck)
}

@Composable
private fun CheckingContent(onCheck: () -> Unit) {
    StatusTitleWithSpinner(title = "正在检查更新…")
    PrimaryActionButton(text = "检查中…", onClick = onCheck, enabled = false)
}

@Composable
private fun UpToDateContent(
    state: UpdateUiState,
    onCheck: () -> Unit,
    onOpenRelease: () -> Unit,
) {
    val latest = state.latestVersion
    val currentVersion = UpdateLogic.currentVersionFor(state.currentVersion)
    val fallbackMessage = if (latest != null && latest != currentVersion) {
        "当前版本 V$currentVersion 高于 GitHub 最新正式版 V$latest，无需更新。"
    } else {
        "当前版本 V${latest ?: state.currentVersion} 与 GitHub 最新正式版一致。"
    }
    val message = state.statusMessage?.takeIf { it.isNotBlank() } ?: fallbackMessage

    StatusTitle(
        icon = Icons.Filled.CheckCircle,
        iconTint = Success,
        title = "已是最新版本",
    )
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MainText,
    )
    PrimaryActionButton(text = "重新检查", onClick = onCheck)
    if (!state.htmlUrl.isNullOrBlank()) {
        SecondaryActionButton(text = "查看发布页", onClick = onOpenRelease)
    }
}

@Composable
private fun AvailableContent(
    state: UpdateUiState,
    onDownload: () -> Unit,
    onOpenRelease: () -> Unit,
    onCheck: () -> Unit,
) {
    val title = "发现新版本 V${state.latestVersion.orEmpty()}"
    StatusTitle(
        icon = Icons.Filled.SystemUpdate,
        iconTint = Primary,
        title = title,
    )
    state.statusMessage?.takeIf { it.isNotBlank() }?.let { message ->
        NoticeBox(text = message, containerColor = PrimarySoft, contentColor = PrimaryDark)
    }
    val releaseTitle = state.releaseTitle?.trim().orEmpty()
    if (releaseTitle.isNotEmpty() && releaseTitle != title) {
        LabeledValue(label = "发布标题", value = releaseTitle)
    }
    state.publishedAt?.takeIf { it.isNotBlank() }?.let { publishedAt ->
        LabeledValue(label = "发布时间", value = publishedAt)
    }
    val assetName = state.assetName?.takeIf { it.isNotBlank() }
    if (assetName != null) {
        LabeledValue(
            label = "安装包",
            value = "$assetName（约 ${UpdateLogic.formatBytes(state.assetSizeBytes ?: 0L)}）",
        )
    }
    val notes = state.notesExcerpt?.trim().orEmpty()
    LabeledValue(
        label = "更新内容",
        value = notes.ifEmpty { "发布方未填写更新说明，可前往发布页查看。" },
    )
    PrimaryActionButton(text = "下载并安装", onClick = onDownload)
    if (!state.htmlUrl.isNullOrBlank()) {
        SecondaryActionButton(text = "查看发布页", onClick = onOpenRelease)
    }
    TextActionButton(text = "重新检查", onClick = onCheck)
}

@Composable
private fun DownloadingContent(
    state: UpdateUiState,
    onCancelDownload: () -> Unit,
) {
    StatusTitle(
        icon = Icons.Filled.Download,
        iconTint = Primary,
        title = "正在下载安装包…",
    )
    val totalBytes = state.totalBytes?.takeIf { it > 0L }
        ?: state.assetSizeBytes?.takeIf { it > 0L }
        ?: 0L
    val downloadedBytes = state.downloadedBytes.coerceAtLeast(0L)
    val progress = if (totalBytes > 0L) {
        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val percent = (progress * 100f).toInt().coerceIn(0, 100)

    LinearProgressIndicator(
        progress = { progress },
        modifier = Modifier.fillMaxWidth(),
        color = Primary,
        trackColor = PrimarySoft,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
    Text(
        text = "$percent%（${UpdateLogic.formatBytes(downloadedBytes)} / ${UpdateLogic.formatBytes(totalBytes)}）",
        style = MaterialTheme.typography.bodyMedium,
        color = MainText,
        fontWeight = FontWeight.Medium,
    )
    state.assetName?.takeIf { it.isNotBlank() }?.let { assetName ->
        Text(
            text = "安装包：$assetName",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
    }
    SecondaryActionButton(text = "取消下载", onClick = onCancelDownload)
    Text(
        text = "取消或返回后会停止下载，并清理未完成的文件。",
        style = MaterialTheme.typography.bodySmall,
        color = SecondaryText,
    )
}

@Composable
private fun VerifyingContent() {
    StatusTitleWithSpinner(title = "正在校验安装包…")
    Text(
        text = "校验通过后才会允许打开系统安装器，请稍候。",
        style = MaterialTheme.typography.bodyMedium,
        color = SecondaryText,
    )
}

@Composable
private fun ReadyContent(
    state: UpdateUiState,
    onInstall: () -> Unit,
    onOpenRelease: () -> Unit,
) {
    StatusTitle(
        icon = Icons.Filled.CheckCircle,
        iconTint = Success,
        title = "安装包已下载并通过校验",
    )
    state.statusMessage?.takeIf { it.isNotBlank() }?.let { message ->
        NoticeBox(text = message, containerColor = PrimarySoft, contentColor = PrimaryDark)
    }
    val assetName = state.assetName?.takeIf { it.isNotBlank() }
    if (assetName != null) {
        Text(
            text = "安装包：$assetName（约 ${UpdateLogic.formatBytes(state.assetSizeBytes ?: 0L)}）",
            style = MaterialTheme.typography.bodyMedium,
            color = MainText,
        )
    }
    Text(
        text = "点击「打开安装器」后，由系统确认安装；安装成功会替换当前版本并保留数据。",
        style = MaterialTheme.typography.bodyMedium,
        color = MainText,
    )
    PrimaryActionButton(text = "打开安装器", onClick = onInstall)
    if (!state.htmlUrl.isNullOrBlank()) {
        SecondaryActionButton(text = "查看发布页", onClick = onOpenRelease)
    }
}

@Composable
private fun ErrorContent(
    state: UpdateUiState,
    onRetry: () -> Unit,
    onOpenRelease: () -> Unit,
) {
    StatusTitle(
        icon = Icons.Filled.ErrorOutline,
        iconTint = Danger,
        title = "更新失败",
    )
    NoticeBox(
        text = state.errorMessage?.takeIf { it.isNotBlank() }
            ?: UpdateLogic.MSG_UPDATE_FAILED,
        containerColor = DangerSoft,
        contentColor = Danger,
    )
    PrimaryActionButton(text = "重试", onClick = onRetry)
    if (!state.htmlUrl.isNullOrBlank()) {
        SecondaryActionButton(text = "查看发布页", onClick = onOpenRelease)
    }
}

@Composable
private fun UpdateSafetyNote() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Filled.Lock,
            contentDescription = null,
            tint = SecondaryText,
            modifier = Modifier.padding(top = 2.dp).size(14.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "下载完成后会校验安装包大小、SHA-256 与签名；最终由系统安装器确认安装，本应用不会静默安装。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StatusTitle(
    icon: ImageVector,
    iconTint: Color,
    title: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MainText,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StatusTitleWithSpinner(title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(
            color = Primary,
            strokeWidth = 2.5.dp,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MainText,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun LabeledValue(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = SecondaryText,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MainText,
        )
    }
}

@Composable
private fun NoticeBox(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun PrimaryActionButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Primary,
            contentColor = Color.White,
            disabledContainerColor = PrimarySoft,
            disabledContentColor = PrimaryDark,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SecondaryActionButton(
    text: String,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Primary.copy(alpha = 0.55f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = CardBg,
            contentColor = PrimaryDark,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun TextActionButton(
    text: String,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(contentColor = PrimaryDark),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}
