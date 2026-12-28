package com.healthmanager.app.update

/**
 * 应用内检查更新模块的共享契约（PRD v1.4）。
 *
 * 纯逻辑、网络层、ViewModel 与 Compose 页面均以此文件中的模型/状态为准；
 * 具体规则见 `docs/健康管理App_PRD_v1.4_增补_应用内检查更新.md`。
 */

/** 更新通道：Release 构建只下载 release APK，Debug 构建只下载 debug APK（两者包名不同，不能互相覆盖）。 */
enum class UpdateChannel(val assetSuffix: String) {
    RELEASE("-release.apk"),
    DEBUG("-debug.apk"),
}

/** GitHub Release 中的一个附件。 */
data class UpdateAsset(
    val name: String,
    val sizeBytes: Long,
    val downloadUrl: String,
    /** GitHub API `digest` 字段中的 SHA-256（小写十六进制）；缺失时为 null。 */
    val sha256Digest: String? = null,
)

/** 已通过版本/链接/资源/校验信息检查的最新正式版信息。 */
data class UpdateRelease(
    /** 原始 tag，例如 `v1.2.0`。 */
    val tagName: String,
    /** 去掉前缀 v 的版本号，例如 `1.2.0`。 */
    val versionName: String,
    val title: String,
    /** 已转换为纯文本并截断的更新说明摘要（最多 1200 字符）。 */
    val notesExcerpt: String,
    /** 通过白名单校验的发布页地址；非法时回退到仓库 releases/latest。 */
    val releasePageUrl: String,
    /** 本地时区格式化后的发布时间（yyyy-MM-dd HH:mm）；缺失/无法解析时为 null。 */
    val publishedAt: String?,
    val assets: List<UpdateAsset>,
)

/** 一次检查更新的纯逻辑结果。 */
sealed interface UpdateCheckOutcome {
    data class Available(
        val release: UpdateRelease,
        val asset: UpdateAsset,
        val expectedSha256: String,
    ) : UpdateCheckOutcome

    data class UpToDate(
        val currentVersion: String,
        val latestVersion: String,
        /** 当前版本高于 GitHub 最新正式版。 */
        val currentIsHigher: Boolean,
    ) : UpdateCheckOutcome

    data class Failed(val message: String) : UpdateCheckOutcome
}

/** 更新页状态；由 UpdateViewModel 统一驱动。 */
enum class UpdatePhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    AVAILABLE,
    DOWNLOADING,
    VERIFYING,
    READY,
    NEEDS_PERMISSION,
    ERROR,
}

/**
 * 更新页 UI 状态。
 *
 * - [currentVersion] 为 `BuildConfig.VERSION_NAME` 原值（Debug 含 `-debug` 后缀）；
 * - [statusMessage] 用于 UP_TO_DATE 的说明文本、AVAILABLE 的「已取消下载」等附加提示；
 * - [errorMessage] 仅在 [phase] 为 ERROR 时非空；
 * - [downloadedBytes]/[totalBytes] 在 DOWNLOADING/VERIFYING/READY 时有效；
 * - [htmlUrl] 仅包含通过白名单校验的 GitHub Release 页面地址，为空时不显示「查看发布页」。
 */
data class UpdateUiState(
    val currentVersion: String,
    val currentVersionCode: Int,
    val isDebugChannel: Boolean,
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val latestVersion: String? = null,
    val releaseTitle: String? = null,
    val publishedAt: String? = null,
    val notesExcerpt: String? = null,
    val htmlUrl: String? = null,
    val assetName: String? = null,
    val assetSizeBytes: Long? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val expectedSha256: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/** 更新模块常量（PRD v1.4 第 4 节）。 */
object UpdateConstants {
    const val REPO_OWNER = "ysheng777"
    const val REPO_NAME = "HealthRecorder"
    const val API_LATEST_URL = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val RELEASES_LATEST_URL = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val RELEASES_PAGE_PREFIX = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/"
    const val CHECKSUMS_ASSET_NAME = "SHA256SUMS.txt"

    const val MAX_APK_BYTES: Long = 100L * 1024 * 1024
    const val API_MAX_BYTES: Long = 1024L * 1024
    const val CHECKSUMS_MAX_BYTES: Long = 256L * 1024
    const val NOTES_MAX_CHARS: Int = 1200
    const val CONNECT_TIMEOUT_MS: Int = 10_000
    const val API_READ_TIMEOUT_MS: Int = 20_000
    const val DOWNLOAD_READ_TIMEOUT_MS: Int = 30_000
    const val MAX_REDIRECTS: Int = 5
    const val RESERVED_SPACE_BYTES: Long = 16L * 1024 * 1024

    val ALLOWED_HOSTS: Set<String> = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )
}
