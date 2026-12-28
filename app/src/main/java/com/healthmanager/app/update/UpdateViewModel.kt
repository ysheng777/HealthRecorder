package com.healthmanager.app.update

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.healthmanager.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * 「检查更新」页状态机（PRD v1.4 第 5 节）。
 *
 * - 只在用户主动调用 [checkForUpdate] / [downloadUpdate] 时联网；`init` 不发起任何请求；
 * - 检查、下载、校验各有唯一任务，进行中重复触发被忽略；旧任务取消并等待收尾后再开始新任务；
 * - 网络/文件/APK 校验切 `Dispatchers.IO`，状态更新经 [MutableStateFlow]/[AtomicLong] 保证线程安全；
 * - 下载取消/失败/校验失败/安装器启动失败均保留足够信息以重试，且清理半成品；
 * - 离开页面（[onCleared]）取消任务并删除 `.part`/未完成文件；已就绪安装包保留到下次检查。
 *
 * 公开方法与 [UpdateUiState] 字段语义见 `UpdateContract.kt` 与 PRD v1.4 5.1–5.3；
 * 所有公开方法应在主线程调用（UI 事件）。
 */
class UpdateViewModel(app: Application) : AndroidViewModel(app) {

    private val channel: UpdateChannel = UpdateLogic.channelFor(BuildConfig.DEBUG)

    private val service = GitHubUpdateService(
        channel = channel,
        currentVersionRaw = BuildConfig.VERSION_NAME,
        userAgent = updateUserAgent(BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT),
    )
    private val downloader = AppUpdateDownloader(app)
    private val verifier = ApkVerifier(app)
    private val installer = ApkInstaller(app)

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    /** 任务代际：取消/新任务时递增，用于丢弃旧任务迟到的进度与结果。 */
    private val workId = AtomicLong(0L)

    /** 最近一次启动的检查/下载任务；新任务会等待旧任务取消收尾后再动文件。 */
    private var taskJob: Job? = null

    /** 最近一次成功检查到的可更新信息；下载失败/取消后仍保留供重试与状态恢复。 */
    private var lastAvailable: UpdateCheckOutcome.Available? = null

    /** 已通过 APK 校验的安装包；仅 READY / NEEDS_PERMISSION / 安装失败重试期间保留。 */
    private var downloadedFile: File? = null

    private var lastAction: LastAction? = null

    init {
        // 进入更新页仅做本地清理（不联网）：清理上次进程被终止时遗留的 .part（PRD 7）；
        // 已完成安装包保留到下次检查/重新下载或系统回收缓存。任务纳入 taskJob，后续任务会先等待其收尾。
        taskJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching { downloader.cleanupIncompleteFiles() }
        }
    }

    // ---------------------------------------------------------------------
    // 公开操作（主线程）
    // ---------------------------------------------------------------------

    /**
     * 检查 GitHub 最新正式版。
     * CHECKING / DOWNLOADING / VERIFYING 期间忽略；其余状态（含 READY）会取消旧任务、清理旧下载后重新检查。
     */
    fun checkForUpdate() {
        if (_state.value.phase.isActiveWork()) return
        val previous = taskJob
        val myId = workId.incrementAndGet()
        lastAction = LastAction.CHECK
        lastAvailable = null
        downloadedFile = null
        _state.value = baseState(UpdatePhase.CHECKING)

        val job = viewModelScope.launch {
            try {
                previous?.cancelAndJoin()
                // 重新检查时清理旧 READY 安装包与 .part（PRD 4.4 / 6.1）。
                withContext(Dispatchers.IO) { downloader.cleanupStaleFiles() }
                val outcome = withContext(Dispatchers.IO) { service.checkForUpdate() }
                if (workId.get() != myId || !isActive) return@launch
                applyCheckOutcome(outcome)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (workId.get() == myId && isActive) {
                    applyCheckOutcome(UpdateCheckOutcome.Failed(UpdateLogic.MSG_UPDATE_FAILED))
                }
            }
        }
        taskJob = job
    }

    /**
     * 下载安装包并校验（仅 AVAILABLE 可调用；ERROR 由 [retry] 处理）。
     * 下载完成 → VERIFYING → 通过则 READY，失败则 ERROR 并删除文件。
     */
    fun downloadUpdate() {
        if (_state.value.phase != UpdatePhase.AVAILABLE) return
        val available = lastAvailable ?: return
        startDownload(available)
    }

    /**
     * 取消进行中的下载/校验：回到 AVAILABLE 并提示「已取消下载」，保留发布信息；清理 `.part`/半成品。
     * 不在 DOWNLOADING / VERIFYING 时忽略。
     */
    fun cancelDownload() {
        val current = _state.value
        if (current.phase != UpdatePhase.DOWNLOADING && current.phase != UpdatePhase.VERIFYING) return
        val previous = taskJob
        workId.incrementAndGet()
        lastAction = LastAction.DOWNLOAD
        downloadedFile = null
        val available = lastAvailable
        val total = available?.asset?.sizeBytes ?: current.assetSizeBytes ?: current.totalBytes
        previous?.cancel()
        // 取消后立即清理半成品；旧任务收尾时还会再清理一次，新任务会先 join 旧任务再动文件。
        runCatching { downloader.cleanupStaleFiles() }
        val base = available?.let { stateWithAvailable(it) } ?: current
        _state.value = base.copy(
            phase = UpdatePhase.AVAILABLE,
            downloadedBytes = 0L,
            totalBytes = total,
            statusMessage = STATUS_DOWNLOAD_CANCELLED,
            errorMessage = null,
        )
        // 保留 taskJob 指向旧任务：下一次检查/下载会先 cancelAndJoin，避免旧任务清理误删新文件。
    }

    /**
     * 打开系统安装器：READY / NEEDS_PERMISSION 可调用。
     * 未授权「安装未知应用」→ NEEDS_PERMISSION（保留 READY 字段）；已授权 → 启动系统安装器。
     * 成功保持 READY 并置 `statusMessage = "已打开系统安装器"`；失败 → ERROR；文件不存在 → ERROR。
     */
    fun installDownloaded() {
        val phase = _state.value.phase
        if (phase != UpdatePhase.READY && phase != UpdatePhase.NEEDS_PERMISSION) return
        performInstall()
    }

    /**
     * 打开发布安装包的「安装未知应用」设置页（NEEDS_PERMISSION 可调用）。
     * 成功保持 NEEDS_PERMISSION，等待 [onResume] 刷新；失败 → ERROR。
     */
    fun openInstallPermissionSettings() {
        if (_state.value.phase != UpdatePhase.NEEDS_PERMISSION) return
        lastAction = LastAction.INSTALL
        val opened = installer.openInstallPermissionSettings()
        if (opened) return
        applyInstallError(UpdateLogic.MSG_SETTINGS_FAILED)
    }

    /** 关闭「需要允许安装未知应用」弹窗：NEEDS_PERMISSION → READY，保留安装包与授权状态。 */
    fun dismissInstallPermissionPrompt() {
        if (_state.value.phase != UpdatePhase.NEEDS_PERMISSION) return
        restoreReadyState()
    }

    /** 从系统设置/系统安装器返回时调用：仅刷新权限；NEEDS_PERMISSION 且已授权 → READY。不自动安装、不自动检查。 */
    fun onResume() {
        if (_state.value.phase != UpdatePhase.NEEDS_PERMISSION) return
        if (!installer.canRequestPackageInstalls()) return
        restoreReadyState()
    }

    /**
     * 用系统浏览器打开发布页：使用状态中已校验的 `htmlUrl`，缺失时回退仓库 releases/latest。
     * 进行中（CHECKING/DOWNLOADING/VERIFYING）忽略；打开失败 → ERROR（保留发布信息与文件）。
     */
    fun openReleasePage() {
        val current = _state.value
        if (current.phase.isActiveWork()) return
        val url = current.htmlUrl?.takeIf { it.isNotBlank() } ?: UpdateConstants.RELEASES_LATEST_URL
        val opened = installer.openReleasePage(url)
        if (opened) return
        val available = lastAvailable
        val base = available?.let { stateWithAvailable(it) } ?: current
        val file = downloadedFile
        val total = available?.asset?.sizeBytes ?: current.totalBytes ?: current.assetSizeBytes
        val hasFile = file != null && file.isFile
        _state.value = base.copy(
            phase = UpdatePhase.ERROR,
            downloadedBytes = if (hasFile) (total ?: 0L) else 0L,
            totalBytes = total,
            htmlUrl = base.htmlUrl?.takeIf { it.isNotBlank() } ?: UpdateConstants.RELEASES_LATEST_URL,
            statusMessage = null,
            errorMessage = MSG_BROWSER_FAILED,
        )
    }

    /**
     * 重试 ERROR 状态下的失败操作：DOWNLOAD → 重新下载（保留 release/asset）；
     * INSTALL 且文件仍在 → 重新走安装/授权流程；否则（CHECK 或信息不足）重新检查更新。
     * 非 ERROR 状态忽略。
     */
    fun retry() {
        if (_state.value.phase != UpdatePhase.ERROR) return
        when (lastAction) {
            LastAction.DOWNLOAD -> {
                val available = lastAvailable
                if (available != null) startDownload(available) else checkForUpdate()
            }
            LastAction.INSTALL -> {
                val file = downloadedFile
                if (file != null && file.isFile) performInstall() else checkForUpdate()
            }
            LastAction.CHECK, null -> checkForUpdate()
        }
    }

    /** 清除错误：仅 ERROR → IDLE，清空错误/状态与结果字段（当前版本信息保留）。 */
    fun clearError() {
        if (_state.value.phase != UpdatePhase.ERROR) return
        workId.incrementAndGet()
        lastAvailable = null
        downloadedFile = null
        lastAction = null
        _state.value = baseState(UpdatePhase.IDLE)
    }

    override fun onCleared() {
        val phase = _state.value.phase
        workId.incrementAndGet()
        val job = taskJob
        taskJob = null
        job?.cancel()
        // 下载/校验中离开：立即清理 .part 与未完成文件（旧任务收尾时还会再清理一次）。
        // READY 已完成安装包保留到下次检查或系统缓存回收（PRD 7）。
        if (phase == UpdatePhase.DOWNLOADING || phase == UpdatePhase.VERIFYING) {
            runCatching { downloader.cleanupStaleFiles() }
        }
        super.onCleared()
    }

    // ---------------------------------------------------------------------
    // 下载与校验任务
    // ---------------------------------------------------------------------

    private fun startDownload(available: UpdateCheckOutcome.Available) {
        if (_state.value.phase.isActiveWork()) return
        val previous = taskJob
        val myId = workId.incrementAndGet()
        val asset = available.asset
        lastAction = LastAction.DOWNLOAD
        lastAvailable = available
        downloadedFile = null
        _state.value = stateWithAvailable(available).copy(
            phase = UpdatePhase.DOWNLOADING,
            downloadedBytes = 0L,
            totalBytes = asset.sizeBytes,
            statusMessage = null,
            errorMessage = null,
        )

        val job = viewModelScope.launch {
            try {
                // 先等待上一次下载/检查的取消收尾，避免它的清理删除本次文件。
                previous?.cancelAndJoin()
                val file = withContext(Dispatchers.IO) {
                    downloader.download(asset, available.expectedSha256) { downloaded, total ->
                        if (workId.get() == myId) {
                            _state.update { state ->
                                if (state.phase == UpdatePhase.DOWNLOADING) {
                                    state.copy(downloadedBytes = downloaded, totalBytes = total)
                                } else {
                                    state
                                }
                            }
                        }
                    }
                }
                if (workId.get() != myId || !isActive) {
                    deleteFileQuietly(file)
                    return@launch
                }

                _state.value = stateWithAvailable(available).copy(
                    phase = UpdatePhase.VERIFYING,
                    downloadedBytes = asset.sizeBytes,
                    totalBytes = asset.sizeBytes,
                    statusMessage = null,
                    errorMessage = null,
                )
                val verifyError = withContext(Dispatchers.IO) {
                    try {
                        verifier.verify(file)
                    } catch (t: Throwable) {
                        UpdateLogic.MSG_APK_INVALID
                    }
                }
                if (workId.get() != myId || !isActive) {
                    deleteFileQuietly(file)
                    return@launch
                }
                if (verifyError != null) {
                    // APK 校验失败：删除文件，不进入 READY / 安装器。
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { file.delete() }
                        runCatching { downloader.cleanupStaleFiles() }
                    }
                    downloadedFile = null
                    _state.value = stateWithAvailable(available).copy(
                        phase = UpdatePhase.ERROR,
                        downloadedBytes = 0L,
                        totalBytes = asset.sizeBytes,
                        statusMessage = null,
                        errorMessage = verifyError,
                    )
                    return@launch
                }
                downloadedFile = file
                _state.value = stateWithAvailable(available).copy(
                    phase = UpdatePhase.READY,
                    downloadedBytes = asset.sizeBytes,
                    totalBytes = asset.sizeBytes,
                    statusMessage = null,
                    errorMessage = null,
                )
            } catch (e: CancellationException) {
                // 取消下载（cancelDownload）或离开页面（onCleared）：清理后重新抛出，不误报 ERROR。
                cleanupArtifactsNonCancellable()
                throw e
            } catch (e: UpdateException) {
                handleDownloadFailure(
                    available = available,
                    myId = myId,
                    message = e.message?.takeIf { it.isNotBlank() } ?: UpdateLogic.MSG_DOWNLOAD_FAILED,
                )
            } catch (e: Exception) {
                handleDownloadFailure(available, myId, UpdateLogic.MSG_DOWNLOAD_FAILED)
            }
        }
        taskJob = job
    }

    private suspend fun handleDownloadFailure(
        available: UpdateCheckOutcome.Available,
        myId: Long,
        message: String,
    ) {
        cleanupArtifactsNonCancellable()
        if (workId.get() != myId) return
        downloadedFile = null
        _state.value = stateWithAvailable(available).copy(
            phase = UpdatePhase.ERROR,
            downloadedBytes = 0L,
            totalBytes = available.asset.sizeBytes,
            statusMessage = null,
            errorMessage = message,
        )
    }

    private suspend fun cleanupArtifactsNonCancellable() {
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching { downloader.cleanupStaleFiles() }
        }
    }

    private suspend fun deleteFileQuietly(file: File) {
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching { file.delete() }
            runCatching { downloader.cleanupStaleFiles() }
        }
    }

    // ---------------------------------------------------------------------
    // 安装与权限内部流程
    // ---------------------------------------------------------------------

    /** 实际安装流程；由 installDownloaded / retry(INSTALL) 调用（不重复做 phase 门禁）。 */
    private fun performInstall() {
        val current = _state.value
        lastAction = LastAction.INSTALL
        val file = downloadedFile
        if (file == null || !file.isFile) {
            downloadedFile = null
            applyInstallError(MSG_APK_FILE_MISSING)
            return
        }
        val normalized = lastAvailable?.let { stateWithAvailable(it) } ?: current
        val total = totalBytesFor(current, file)
        if (!installer.canRequestPackageInstalls()) {
            // 保留 READY 展示字段（含已下载/总字节数），仅切换 phase 触发 UI 弹窗。
            _state.value = normalized.copy(
                phase = UpdatePhase.NEEDS_PERMISSION,
                downloadedBytes = total,
                totalBytes = total,
                statusMessage = null,
                errorMessage = null,
            )
            return
        }
        val error = installer.launchInstaller(file)
        if (error == null) {
            _state.value = normalized.copy(
                phase = UpdatePhase.READY,
                downloadedBytes = total,
                totalBytes = total,
                statusMessage = STATUS_INSTALLER_OPENED,
                errorMessage = null,
            )
        } else {
            applyInstallError(error)
        }
    }

    /** 进入 NEEDS_PERMISSION 失败或安装器启动失败：ERROR 保留发布信息与文件（若文件仍在）供重试。 */
    private fun applyInstallError(message: String) {
        val current = _state.value
        val available = lastAvailable
        val base = available?.let { stateWithAvailable(it) } ?: current
        val file = downloadedFile
        val total = available?.asset?.sizeBytes ?: current.totalBytes ?: current.assetSizeBytes
            ?: file?.length()
        val hasFile = file != null && file.isFile
        _state.value = base.copy(
            phase = UpdatePhase.ERROR,
            downloadedBytes = if (hasFile) (total ?: 0L) else 0L,
            totalBytes = total,
            htmlUrl = base.htmlUrl?.takeIf { it.isNotBlank() } ?: UpdateConstants.RELEASES_LATEST_URL,
            statusMessage = null,
            errorMessage = message,
        )
    }

    /** NEEDS_PERMISSION → READY（取消弹窗 / 授权后返回），保留安装包与发布信息，不自动启动安装器。 */
    private fun restoreReadyState() {
        val current = _state.value
        val available = lastAvailable
        val base = available?.let { stateWithAvailable(it) } ?: current
        val file = downloadedFile
        val total = totalBytesFor(current, file)
        _state.value = base.copy(
            phase = UpdatePhase.READY,
            downloadedBytes = total,
            totalBytes = total,
            statusMessage = null,
            errorMessage = null,
        )
    }

    private fun totalBytesFor(state: UpdateUiState, file: File?): Long =
        lastAvailable?.asset?.sizeBytes ?: state.assetSizeBytes ?: state.totalBytes ?: file?.length() ?: 0L

    // ---------------------------------------------------------------------
    // 状态映射
    // ---------------------------------------------------------------------

    private fun applyCheckOutcome(outcome: UpdateCheckOutcome) {
        when (outcome) {
            is UpdateCheckOutcome.Available -> {
                lastAvailable = outcome
                downloadedFile = null
                _state.value = stateWithAvailable(outcome).copy(
                    phase = UpdatePhase.AVAILABLE,
                    downloadedBytes = 0L,
                    totalBytes = outcome.asset.sizeBytes,
                    statusMessage = null,
                    errorMessage = null,
                )
            }
            is UpdateCheckOutcome.UpToDate -> {
                lastAvailable = null
                downloadedFile = null
                val message = if (outcome.currentIsHigher) {
                    "当前版本 V${outcome.currentVersion} 高于 GitHub 最新正式版 V${outcome.latestVersion}，无需更新。"
                } else {
                    "当前版本 V${outcome.currentVersion} 与 GitHub 最新正式版一致。"
                }
                _state.value = baseState(UpdatePhase.UP_TO_DATE).copy(
                    latestVersion = outcome.latestVersion,
                    htmlUrl = UpdateConstants.RELEASES_LATEST_URL,
                    statusMessage = message,
                    errorMessage = null,
                )
            }
            is UpdateCheckOutcome.Failed -> {
                lastAvailable = null
                downloadedFile = null
                _state.value = baseState(UpdatePhase.ERROR).copy(
                    errorMessage = outcome.message,
                    htmlUrl = UpdateConstants.RELEASES_LATEST_URL,
                )
            }
        }
    }

    private fun initialState(): UpdateUiState = baseState(UpdatePhase.IDLE)

    /** 仅含当前版本信息的基础状态（结果字段全部清空）。 */
    private fun baseState(phase: UpdatePhase): UpdateUiState = UpdateUiState(
        currentVersion = BuildConfig.VERSION_NAME,
        currentVersionCode = BuildConfig.VERSION_CODE,
        isDebugChannel = BuildConfig.DEBUG,
        phase = phase,
    )

    /** 用最近一次可更新结果填满 AVAILABLE/READY/ERROR 所需的全部展示字段。 */
    private fun stateWithAvailable(available: UpdateCheckOutcome.Available): UpdateUiState =
        baseState(UpdatePhase.AVAILABLE).copy(
            latestVersion = available.release.versionName,
            releaseTitle = available.release.title,
            publishedAt = available.release.publishedAt,
            notesExcerpt = available.release.notesExcerpt,
            htmlUrl = available.release.releasePageUrl,
            assetName = available.asset.name,
            assetSizeBytes = available.asset.sizeBytes,
            downloadedBytes = 0L,
            totalBytes = available.asset.sizeBytes,
            expectedSha256 = available.expectedSha256,
            statusMessage = null,
            errorMessage = null,
        )

    private fun UpdatePhase.isActiveWork(): Boolean =
        this == UpdatePhase.CHECKING ||
            this == UpdatePhase.DOWNLOADING ||
            this == UpdatePhase.VERIFYING

    private enum class LastAction { CHECK, DOWNLOAD, INSTALL }

    private companion object {
        const val STATUS_DOWNLOAD_CANCELLED = "已取消下载"
        const val STATUS_INSTALLER_OPENED = "已打开系统安装器"
    }
}
