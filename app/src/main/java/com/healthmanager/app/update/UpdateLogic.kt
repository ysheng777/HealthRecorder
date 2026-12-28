package com.healthmanager.app.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI
import java.net.URISyntaxException
import java.time.DateTimeException
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 版本比较结果（PRD v1.4 4.2）。
 *
 * `current` / `latest` 均为清理后的版本号（去空白、去可选 `v` 前缀、当前版本先去尾部 `-debug`），
 * 例如 `1.1.2` 与 `1.2.0`，不包含 `v` 前缀。
 */
sealed interface VersionComparison {
    /** 最新正式版高于当前版本，可更新。 */
    data class Newer(val current: String, val latest: String) : VersionComparison

    /** 已是最新版本；[currentIsHigher] 为 true 表示当前版本高于 GitHub 最新正式版。 */
    data class UpToDate(val current: String, val latest: String, val currentIsHigher: Boolean) : VersionComparison

    /** 当前版本或最新版本号无法解析；[message] 为可直接展示的用户文案。 */
    data class Invalid(val message: String) : VersionComparison
}

/**
 * 校验和解析结果（PRD v1.4 4.4）。
 *
 * 比较对象为 `SHA256SUMS.txt` 中该文件的条目与 Release API 的 `digest` 字段（均为小写十六进制）。
 */
sealed interface ChecksumResolution {
    /** 至少一方存在且（若两方都存在）一致；[sha256] 为小写期望值。 */
    data class Ok(val sha256: String) : ChecksumResolution

    /** `SHA256SUMS.txt` 条目与 `digest` 均不存在。 */
    data object Missing : ChecksumResolution

    /** 两方均存在但值不同，必须取消下载。 */
    data object Mismatch : ChecksumResolution
}

/**
 * Release JSON 的结构化解析结果（[UpdateLogic.parseReleaseEnvelope]）。
 *
 * 仅做结构解析，供运行时在调用 [UpdateLogic.parseLatestRelease] 之前判断是否需要拉取校验和文件：
 * - 版本号非法时本对象仍会返回（`versionName` 只是清理后的 tag），由 [UpdateLogic.parseLatestRelease] 报错；
 * - `draftOrPrerelease` 为 true 时同样仍返回，由 [UpdateLogic.parseLatestRelease] 报「未找到正式发布版本」；
 * - [checksumsAsset] 只要存在名称精确等于 `SHA256SUMS.txt` 的资产就会返回（不校验大小与 URL），
 *   运行时需用 [UpdateLogic.isUsableChecksumsAsset] 判断后再拉取；不存在时为 null；
 * - [selectedAsset] 为按当前通道选择出的安装包（可为 null），与 [UpdateLogic.parseLatestRelease] 的最终选择一致。
 */
data class ReleaseEnvelope(
    val tagName: String,
    val versionName: String,
    val draftOrPrerelease: Boolean,
    val assets: List<UpdateAsset>,
    val checksumsAsset: UpdateAsset?,
    val selectedAsset: UpdateAsset?,
)

/**
 * 检查更新的纯 Kotlin 逻辑（PRD v1.4 第 4、6.3、9.1 节）。
 *
 * 不依赖 Android 框架，可由 JVM 单元测试直接调用，也被网络层、ViewModel 与 UI 复用。
 * 所有公开函数都不会抛出异常：非法输入返回 null、false、错误分支或回退值。
 * 用户可见文案与 PRD 4.6 / 5.3 逐字一致，并通过 `MSG_*` 常量暴露，供运行时统一引用。
 */
object UpdateLogic {

    // ---------------------------------------------------------------------
    // 用户可见文案（PRD v1.4 4.6 / 5.3）
    // ---------------------------------------------------------------------

    const val MSG_UPDATE_FAILED = "检查更新失败，请稍后重试或前往发布页查看"
    const val MSG_NO_RELEASE = "未找到正式发布版本"
    const val MSG_INVALID_VERSION = "无法识别最新版本号，请前往发布页查看"
    const val MSG_NO_MATCHING_ASSET = "发布中未找到与当前安装包匹配的安装包"
    const val MSG_BAD_ASSET = "发布中的安装包信息异常，无法下载"
    const val MSG_CHECKSUM_MISMATCH = "发布校验信息不一致，已取消下载"
    const val MSG_CHECKSUM_MISSING = "发布缺少校验信息，无法安全安装"
    const val MSG_RATE_LIMITED = "GitHub 请求过于频繁，请稍后再试"
    const val MSG_NETWORK_UNAVAILABLE = "无法连接网络，请检查网络后重试"
    const val MSG_TIMEOUT = "连接 GitHub 超时，请稍后重试"
    const val MSG_UNTRUSTED_URL = "更新下载地址不受信任，已取消"
    const val MSG_APK_TOO_LARGE = "安装包超过 100 MB 安全上限，已取消下载"
    const val MSG_DOWNLOAD_FAILED = "下载失败，请检查网络或存储空间后重试"
    const val MSG_SHA_MISMATCH = "安装包校验失败，已删除下载文件，请重试"
    const val MSG_STORAGE_INSUFFICIENT = "存储空间不足，无法下载安装包"
    const val MSG_APK_INVALID = "安装包无效或已损坏，已取消安装"
    const val MSG_APK_PACKAGE_MISMATCH = "该安装包与本应用不匹配，已取消安装"
    const val MSG_APK_VERSION_NOT_HIGHER = "该安装包版本不高于当前版本，已取消安装"
    const val MSG_APK_SIGNATURE_MISMATCH = "新版本签名与本机应用不一致，无法覆盖安装；请查看发布页说明"
    const val MSG_INSTALLER_FAILED = "无法打开系统安装器，请前往发布页手动下载"
    const val MSG_SETTINGS_FAILED = "无法打开系统设置，请在系统设置中允许本应用安装未知应用"

    // ---------------------------------------------------------------------
    // 内部常量
    // ---------------------------------------------------------------------

    private val VERSION_REGEX = Regex("""^([0-9]+)\.([0-9]+)\.([0-9]+)$""")
    private val CHECKSUM_LINE_REGEX = Regex("""^([0-9a-fA-F]{64})[ \t]+\*?(.+?)\s*$""")
    private val DIGEST_REGEX = Regex("""^sha256:([0-9a-fA-F]{64})$""")
    private val ASSET_NAME_REGEX = Regex("""^HealthRecorder-.*\.apk$""")
    private val HEADING_REGEX = Regex("""^\s*#+[ \t]+""")
    private val LIST_MARKER_REGEX = Regex("""^(\s*)[-*] """)

    private val RELEASES_PATH_PREFIX =
        "/${UpdateConstants.REPO_OWNER}/${UpdateConstants.REPO_NAME}/releases/"

    private val PUBLISHED_AT_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

    private val jsonParser: Json = Json { ignoreUnknownKeys = true }

    // ---------------------------------------------------------------------
    // 通道与版本（PRD v1.4 4.2 / 4.3）
    // ---------------------------------------------------------------------

    /** 构建类型到更新通道的映射：Debug 构建只下载 debug 安装包，Release 构建只下载 release 安装包。 */
    fun channelFor(isDebug: Boolean): UpdateChannel =
        if (isDebug) UpdateChannel.DEBUG else UpdateChannel.RELEASE

    /**
     * 当前版本号清理：去首尾空白，再去掉尾部 `-debug` 后缀。
     *
     * Debug 构建的 `BuildConfig.VERSION_NAME` 形如 `1.2.0-debug`，比较与显示时使用 `1.2.0`。
     */
    fun currentVersionFor(rawVersionName: String): String =
        rawVersionName.trim().removeSuffix("-debug").trim()

    /**
     * 版本号清理：去首尾空白，并去掉一个可选的前导 `v` / `V`。
     *
     * 只去一个前导字母，`vv1.2.0`、`v 1.2.0` 等仍视为非法版本号。
     */
    fun cleanVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V")

    /**
     * 解析 `x.y.z` 三段数字版本号；可带可选前导 `v` / `V`，首尾空白忽略。
     *
     * 支持预发布后缀、四段版本、日期版本或其他格式，均返回 null。
     * 不处理 `-debug` 后缀，请先用 [currentVersionFor] 清理当前版本。
     */
    fun parseVersion(raw: String): Triple<Int, Int, Int>? {
        val cleaned = cleanVersion(raw)
        val match = VERSION_REGEX.matchEntire(cleaned) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: return null
        return Triple(major, minor, patch)
    }

    /**
     * 比较当前版本与 GitHub 最新正式版 tag（PRD v1.4 4.2）。
     *
     * - 当前版本先经 [currentVersionFor] 去 `-debug`，两者再经 [cleanVersion] / [parseVersion] 校验；
     * - 按 `(major, minor, patch)` 数值比较（`1.2.10 > 1.2.9`），不按字符串比较；
     * - `latest > current` 返回 [VersionComparison.Newer]；
     * - `latest == current` 或 `latest < current` 返回 [VersionComparison.UpToDate]；
     * - 任一版本无法解析返回 [VersionComparison.Invalid]，文案统一为 [MSG_INVALID_VERSION]。
     */
    fun compareVersions(currentRaw: String, latestTag: String): VersionComparison {
        val current = cleanVersion(currentVersionFor(currentRaw))
        val latest = cleanVersion(latestTag)
        val currentParsed = parseVersion(current)
        val latestParsed = parseVersion(latest)
        if (currentParsed == null || latestParsed == null) {
            return VersionComparison.Invalid(MSG_INVALID_VERSION)
        }
        val latestVsCurrent = compareParsed(latestParsed, currentParsed)
        return when {
            latestVsCurrent > 0 -> VersionComparison.Newer(current = current, latest = latest)
            latestVsCurrent < 0 -> VersionComparison.UpToDate(
                current = current,
                latest = latest,
                currentIsHigher = true,
            )
            else -> VersionComparison.UpToDate(
                current = current,
                latest = latest,
                currentIsHigher = false,
            )
        }
    }

    // ---------------------------------------------------------------------
    // 安装包选择（PRD v1.4 4.3）
    // ---------------------------------------------------------------------

    /**
     * 按通道选择安装包（PRD v1.4 4.3）。
     *
     * 1. 精确名称优先：`HealthRecorder-${tagName}${channel.assetSuffix}`（`tagName` 原样，如 `v1.2.0`）；
     * 2. 精确名称不存在时，回退匹配名称以 `HealthRecorder-` 开头、以 `channel.assetSuffix` 结尾的
     *    `HealthRecorder-*.apk` 资产，唯一命中才采用，多个或无命中返回 null；
     * 3. 严格按通道隔离：Release 构建永不选 `-debug.apk`，Debug 构建永不选 `-release.apk`。
     *
     * 本函数只按名称选择，不校验 URL / 大小 / 校验和；这些由 [parseLatestRelease] 完成。
     */
    fun selectUpdateAsset(
        tagName: String,
        assets: List<UpdateAsset>,
        channel: UpdateChannel,
    ): UpdateAsset? {
        val exactName = "HealthRecorder-$tagName${channel.assetSuffix}"
        assets.firstOrNull { it.name == exactName }?.let { return it }

        val fallbackCandidates = assets.filter { asset ->
            asset.name.startsWith("HealthRecorder-") &&
                asset.name.endsWith(channel.assetSuffix) &&
                ASSET_NAME_REGEX.matches(asset.name)
        }
        return fallbackCandidates.singleOrNull()
    }

    // ---------------------------------------------------------------------
    // 校验和（PRD v1.4 4.4）
    // ---------------------------------------------------------------------

    /**
     * 解析 `SHA256SUMS.txt` 文本为「文件名 → 小写 SHA-256」映射（PRD v1.4 4.4）。
     *
     * 每行格式：`^([0-9a-fA-F]{64})[ \t]+\*?(.+?)\s*$`。
     * - 支持 sha256sum 的文本/二进制模式（`*` 前缀）、空格或制表符分隔、CRLF/LF 换行；
     * - 文件名保留内部空格，仅去掉尾部空白；哈希统一转小写；
     * - 非法行（哈希长度/字符不符、缺少文件名、只有二进制模式标记 `*` 而无文件名、注释、空行等）
     *   静默忽略，不抛异常；
     * - 同一文件名重复出现时后出现的条目生效。
     */
    fun parseChecksums(text: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (line in text.lineSequence()) {
            val match = CHECKSUM_LINE_REGEX.matchEntire(line) ?: continue
            val sha256 = match.groupValues[1].lowercase(Locale.ROOT)
            val fileName = match.groupValues[2].trimEnd()
            // 只有 `*`（二进制模式标记）而没有文件名时，正则可能把 `*` 当成文件名；按缺少文件名忽略。
            if (fileName.isEmpty() || fileName == "*") continue
            result[fileName] = sha256
        }
        return result
    }

    /**
     * 合并 `SHA256SUMS.txt` 条目与 Release API `digest`，得到期望 SHA-256（PRD v1.4 4.4）。
     *
     * - 两者都存在且不同 → [ChecksumResolution.Mismatch]（必须取消下载）；
     * - 至少一方存在 → [ChecksumResolution.Ok]，值为小写哈希；
     * - 两者都不存在 → [ChecksumResolution.Missing]（无法安全安装）。
     *
     * [checksums] 为 null 表示未取得校验和文件（或 Release 未提供），此时仅使用 `asset.sha256Digest`。
     */
    fun resolveChecksum(
        asset: UpdateAsset,
        checksums: Map<String, String>?,
    ): ChecksumResolution {
        val fileSha256 = checksums?.get(asset.name)
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }
        val digestSha256 = asset.sha256Digest
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }

        return when {
            fileSha256 != null && digestSha256 != null ->
                if (fileSha256 == digestSha256) {
                    ChecksumResolution.Ok(fileSha256)
                } else {
                    ChecksumResolution.Mismatch
                }
            fileSha256 != null -> ChecksumResolution.Ok(fileSha256)
            digestSha256 != null -> ChecksumResolution.Ok(digestSha256)
            else -> ChecksumResolution.Missing
        }
    }

    /**
     * 判断 `SHA256SUMS.txt` 资产是否可用于拉取校验和（PRD v1.4 2.1 / 4.4）。
     *
     * 要求名称精确等于 `SHA256SUMS.txt`、大小在 `(0, 256 KiB]`、下载地址通过白名单校验。
     * 不满足时运行时不应发起校验和请求：若所选安装包有 `digest` 则继续，否则按缺少校验信息处理。
     */
    fun isUsableChecksumsAsset(asset: UpdateAsset?): Boolean {
        if (asset == null) return false
        if (asset.name != UpdateConstants.CHECKSUMS_ASSET_NAME) return false
        if (asset.sizeBytes <= 0L || asset.sizeBytes > UpdateConstants.CHECKSUMS_MAX_BYTES) return false
        return validateDownloadUrl(asset.downloadUrl)
    }

    // ---------------------------------------------------------------------
    // URL 白名单（PRD v1.4 2.1 / 4.5）
    // ---------------------------------------------------------------------

    /**
     * 校验下载地址（初始地址、校验和文件地址与每次重定向目标均适用）。
     *
     * 仅允许 `https`、无 userinfo、主机在 [UpdateConstants.ALLOWED_HOSTS] 白名单内（小写比较）、
     * 端口仅默认 443（省略或显式 443）；空白、控制字符、非法 URI 及其他协议一律拒绝。
     */
    fun validateDownloadUrl(url: String): Boolean {
        val uri = parseHttpsUri(url) ?: return false
        val host = uri.host ?: return false
        return host.lowercase(Locale.ROOT) in UpdateConstants.ALLOWED_HOSTS
    }

    /**
     * 校验重定向目标地址；规则与 [validateDownloadUrl] 完全一致，供运行时手动跟随 302 时逐跳校验。
     */
    fun validateRedirectUrl(url: String): Boolean = validateDownloadUrl(url)

    /**
     * 校验并返回安全的 GitHub Release 页面地址（PRD v1.4 4.5）。
     *
     * 仅接受 `https://github.com/ysheng777/HealthRecorder/releases/...`
     * （即 `https://github.com` 且 path 以 `/${owner}/${repo}/releases/` 开头，无 userinfo、仅默认端口）。
     * null、空白、非法 URI、其他主机/仓库或其他路径一律回退为 [UpdateConstants.RELEASES_LATEST_URL]。
     * 返回的地址恒为非空的安全地址，可直接交给外部浏览器打开。
     */
    fun validateReleasePageUrl(url: String?): String {
        val fallback = UpdateConstants.RELEASES_LATEST_URL
        if (url == null) return fallback
        val uri = parseHttpsUri(url) ?: return fallback
        val host = uri.host ?: return fallback
        if (!host.equals("github.com", ignoreCase = true)) return fallback
        val path = uri.rawPath ?: return fallback
        if (!path.startsWith(RELEASES_PATH_PREFIX)) return fallback
        return url
    }

    // ---------------------------------------------------------------------
    // 发布说明摘要（PRD v1.4 4.5）
    // ---------------------------------------------------------------------

    /**
     * 把 Release `body` 转为纯文本更新说明摘要（PRD v1.4 4.5）。
     *
     * - 去掉行首 Markdown 标题标记（`#+ `，允许前导空白），如 `## 更新内容` → `更新内容`；
     * - 去掉加粗标记 `**` 与反引号 `` ` ``；
     * - 列表行 `- ` / `* `（可带缩进）转为 `• `，保留缩进；
     * - 保留换行，连续空行压缩为单空行，去掉首尾空白与首尾空行；
     * - 不执行 HTML / Markdown 链接渲染，链接语法与标签按普通文本保留；
     * - 超过 [maxChars] 时取前 `maxChars - 1` 个字符并追加 `…`，总长不超过 [maxChars]；
     *   恰为 [maxChars] 时不截断。不拆分代理对（emoji 等）。
     */
    fun plainNotesExcerpt(
        body: String,
        maxChars: Int = UpdateConstants.NOTES_MAX_CHARS,
    ): String {
        if (maxChars <= 0) return ""
        val cleaned = cleanNotesMarkdown(body)
        if (cleaned.isEmpty() || cleaned.length <= maxChars) return cleaned

        var cut = maxChars - 1
        if (cut > 0 && cut < cleaned.length &&
            cleaned[cut - 1].isHighSurrogate() && cleaned[cut].isLowSurrogate()
        ) {
            cut -= 1
        }
        return cleaned.substring(0, cut) + "…"
    }

    // ---------------------------------------------------------------------
    // 格式化（PRD v1.4 4.3 / 4.5）
    // ---------------------------------------------------------------------

    /**
     * 把字节数格式化为 MB（保留 1 位小数，1 MB = 1024 × 1024 字节，始终使用 `.` 作为小数点）。
     *
     * 例：`12847654 -> "12.3 MB"`、`0 -> "0.0 MB"`、`1048576 -> "1.0 MB"`。负数按 0 处理。
     */
    fun formatBytes(bytes: Long): String {
        val safeBytes = if (bytes < 0L) 0L else bytes
        val megabytes = safeBytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MB", megabytes)
    }

    /**
     * 把 ISO 8601 发布时间转换为指定时区的 `yyyy-MM-dd HH:mm`（PRD v1.4 4.5）。
     *
     * - 支持 `2026-12-28T02:00:00Z`、`2026-12-28T10:00:00+08:00` 及带小数秒的偏移时间；
     * - 默认使用设备本地时区（[ZoneId.systemDefault]）；
     * - `null` 或纯空白返回 null（界面不显示发布时间行）；
     * - 解析失败时返回 trim 后的原字符串（非空时），不抛异常。
     */
    fun formatPublishedAt(
        iso: String?,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String? {
        val raw = iso?.trim() ?: return null
        if (raw.isEmpty()) return null
        return try {
            val parsed = OffsetDateTime.parse(raw)
            parsed.atZoneSameInstant(zone).format(PUBLISHED_AT_FORMATTER)
        } catch (_: DateTimeException) {
            raw
        }
    }

    // ---------------------------------------------------------------------
    // Release JSON 解析（PRD v1.4 4.1 / 4.3 / 4.5）
    // ---------------------------------------------------------------------

    /**
     * 解析 GitHub Release JSON 的结构化信息，供运行时判断是否需要拉取 `SHA256SUMS.txt`。
     *
     * 仅做结构解析：非法 JSON、根不是对象、`tag_name` 缺失/非字符串/为空白、或（非 draft/prerelease 时）
     * `assets` 缺失/不是数组时返回 null。未知字段忽略。
     * `draft` / `prerelease` 为 true 时即使 `assets` 缺失或不是数组也返回（`assets` 视为空列表），
     * 以便统一按「未找到正式发布版本」处理。
     *
     * 注意：版本号非法（如 `v1.2`、`1.2.0-beta`）与 `draft` / `prerelease` 为 true 时本函数仍返回非 null：
     * - 版本合法性由 [compareVersions] / [parseLatestRelease] 判定；
     * - [ReleaseEnvelope.draftOrPrerelease] 供运行时提前跳过校验和拉取；
     * - [ReleaseEnvelope.checksumsAsset] 只要存在 `SHA256SUMS.txt` 就返回，需再用
     *   [isUsableChecksumsAsset] 判断大小与地址；
     * - `name` / `body` / `html_url` / `published_at` 等字段的清理与回退规则见 [parseLatestRelease]。
     */
    fun parseReleaseEnvelope(json: String, channel: UpdateChannel): ReleaseEnvelope? {
        val parsed = parseRelease(json, channel) ?: return null
        return ReleaseEnvelope(
            tagName = parsed.tagName,
            versionName = parsed.versionName,
            draftOrPrerelease = parsed.draftOrPrerelease,
            assets = parsed.assets,
            checksumsAsset = parsed.checksumsAsset,
            selectedAsset = parsed.selectedAsset,
        )
    }

    /**
     * 解析 Release JSON 并结合当前版本、通道与校验信息，得到一次检查更新的最终结果（PRD v1.4 4.1–4.6）。
     *
     * 判定顺序（与 PRD 4.4 / 4.6 一致）：
     * 1. JSON 结构非法（非法 JSON、缺 `tag_name`、非 draft/prerelease 的 `assets` 缺失/非数组等）→
     *    [UpdateCheckOutcome.Failed]，文案 [MSG_UPDATE_FAILED]；
     * 2. `draft=true` 或 `prerelease=true` → Failed([MSG_NO_RELEASE])（此时 assets 缺失也按本条处理）；
     * 3. 当前版本（先经 [currentVersionFor] 清理）或最新 tag 无法解析 →
     *    Failed([MSG_INVALID_VERSION])；
     * 4. `latest <= current` → [UpdateCheckOutcome.UpToDate]（先于资产检查，无新版时不要求资产可用）；
     * 5. 当前通道无匹配安装包 → Failed([MSG_NO_MATCHING_ASSET])；
     * 6. 所选资产下载地址不在白名单，或大小不在 `(0, 100 MiB]` → Failed([MSG_BAD_ASSET])；
     * 7. 校验和：
     *    - [checksumsText] 为 null 时仅使用所选资产的 `digest`；非 null 时先按 [parseChecksums] 解析；
     *    - 两方不一致 → Failed([MSG_CHECKSUM_MISMATCH])；
     *    - 两方均缺失 → Failed([MSG_CHECKSUM_MISSING])；
     *    - 至少一方存在且一致 → [UpdateCheckOutcome.Available]，`expectedSha256` 为小写哈希；
     * 8. [UpdateRelease] 使用清理后的标题、摘要、发布页回退地址、本地时间与全部解析出的资产。
     *
     * 运行时若 `SHA256SUMS.txt` 下载失败，应传 `checksumsText = null`：有 `digest` 时继续，
     * 否则返回「发布缺少校验信息，无法安全安装」，与 PRD 4.4 第 5 条一致。
     * 本函数不抛出异常，所有失败均映射为用户可见文案。
     */
    fun parseLatestRelease(
        json: String,
        checksumsText: String?,
        currentVersionRaw: String,
        channel: UpdateChannel,
    ): UpdateCheckOutcome {
        val parsed = parseRelease(json, channel)
            ?: return UpdateCheckOutcome.Failed(MSG_UPDATE_FAILED)
        if (parsed.draftOrPrerelease) {
            return UpdateCheckOutcome.Failed(MSG_NO_RELEASE)
        }

        val currentVersion = cleanVersion(currentVersionFor(currentVersionRaw))
        val latestVersion = parsed.versionName
        val currentParsed = parseVersion(currentVersion)
        val latestParsed = parseVersion(latestVersion)
        if (currentParsed == null || latestParsed == null) {
            return UpdateCheckOutcome.Failed(MSG_INVALID_VERSION)
        }

        val latestVsCurrent = compareParsed(latestParsed, currentParsed)
        if (latestVsCurrent <= 0) {
            return UpdateCheckOutcome.UpToDate(
                currentVersion = currentVersion,
                latestVersion = latestVersion,
                currentIsHigher = latestVsCurrent < 0,
            )
        }

        val asset = parsed.selectedAsset
            ?: return UpdateCheckOutcome.Failed(MSG_NO_MATCHING_ASSET)
        if (!isValidApkAsset(asset)) {
            return UpdateCheckOutcome.Failed(MSG_BAD_ASSET)
        }

        val checksums = checksumsText?.let(::parseChecksums)
        val expectedSha256 = when (val resolution = resolveChecksum(asset, checksums)) {
            is ChecksumResolution.Ok -> resolution.sha256
            ChecksumResolution.Mismatch -> return UpdateCheckOutcome.Failed(MSG_CHECKSUM_MISMATCH)
            ChecksumResolution.Missing -> return UpdateCheckOutcome.Failed(MSG_CHECKSUM_MISSING)
        }

        val release = UpdateRelease(
            tagName = parsed.tagName,
            versionName = parsed.versionName,
            title = parsed.title,
            notesExcerpt = parsed.notesExcerpt,
            releasePageUrl = parsed.releasePageUrl,
            publishedAt = parsed.publishedAt,
            assets = parsed.assets,
        )
        return UpdateCheckOutcome.Available(
            release = release,
            asset = asset,
            expectedSha256 = expectedSha256,
        )
    }

    // ---------------------------------------------------------------------
    // HTTP 状态码文案（PRD v1.4 4.6）
    // ---------------------------------------------------------------------

    /**
     * 把 GitHub API 的非 2xx 状态码映射为用户可见文案（PRD v1.4 4.6）。
     *
     * - 403 / 429（限流或拒绝）→ [MSG_RATE_LIMITED]；
     * - 404（无正式版）→ [MSG_NO_RELEASE]；
     * - 其他 → [MSG_UPDATE_FAILED]。
     */
    fun errorMessageForHttpStatus(status: Int): String = when (status) {
        403, 429 -> MSG_RATE_LIMITED
        404 -> MSG_NO_RELEASE
        else -> MSG_UPDATE_FAILED
    }

    // ---------------------------------------------------------------------
    // 私有实现
    // ---------------------------------------------------------------------

    private data class ParsedRelease(
        val tagName: String,
        val versionName: String,
        val title: String,
        val notesExcerpt: String,
        val releasePageUrl: String,
        val publishedAt: String?,
        val draftOrPrerelease: Boolean,
        val assets: List<UpdateAsset>,
        val checksumsAsset: UpdateAsset?,
        val selectedAsset: UpdateAsset?,
    )

    private fun parseRelease(json: String, channel: UpdateChannel): ParsedRelease? {
        val root: JsonObject = try {
            jsonParser.parseToJsonElement(json) as? JsonObject ?: return null
        } catch (_: Exception) {
            return null
        }

        val tagName = root.stringOrNull("tag_name")?.takeIf { it.isNotBlank() } ?: return null
        val draft = root.boolOrFalse("draft")
        val prerelease = root.boolOrFalse("prerelease")
        val draftOrPrerelease = draft || prerelease
        val assetsElement = root["assets"]
        val assets: List<UpdateAsset> = when {
            assetsElement is JsonArray -> assetsElement.mapNotNull(::parseAsset)
            // draft / prerelease 一律按「未找到正式发布版本」处理，不要求 assets 完整。
            draftOrPrerelease -> emptyList()
            else -> return null
        }

        val title = root.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: tagName
        val body = root.stringOrNull("body") ?: ""

        return ParsedRelease(
            tagName = tagName,
            versionName = cleanVersion(tagName),
            title = title,
            notesExcerpt = plainNotesExcerpt(body),
            releasePageUrl = validateReleasePageUrl(root.stringOrNull("html_url")),
            publishedAt = formatPublishedAt(root.stringOrNull("published_at")),
            draftOrPrerelease = draftOrPrerelease,
            assets = assets,
            checksumsAsset = assets.firstOrNull { it.name == UpdateConstants.CHECKSUMS_ASSET_NAME },
            selectedAsset = selectUpdateAsset(tagName, assets, channel),
        )
    }

    private fun parseAsset(element: JsonElement): UpdateAsset? {
        val obj = element as? JsonObject ?: return null
        val name = obj.stringOrNull("name")?.takeIf { it.isNotBlank() } ?: return null
        val sizeBytes = obj.numericLongOrZero("size")
        val downloadUrl = obj.stringOrNull("browser_download_url") ?: ""
        val sha256Digest = obj.stringOrNull("digest")?.let(::parseDigest)
        return UpdateAsset(
            name = name,
            sizeBytes = sizeBytes,
            downloadUrl = downloadUrl,
            sha256Digest = sha256Digest,
        )
    }

    /** 解析 `sha256:<64hex>`；其他算法、长度或格式返回 null（大小写十六进制均可，输出小写）。 */
    private fun parseDigest(raw: String): String? {
        val match = DIGEST_REGEX.matchEntire(raw) ?: return null
        return match.groupValues[1].lowercase(Locale.ROOT)
    }

    private fun isValidApkAsset(asset: UpdateAsset): Boolean =
        asset.name.isNotBlank() &&
            validateDownloadUrl(asset.downloadUrl) &&
            asset.sizeBytes > 0L &&
            asset.sizeBytes <= UpdateConstants.MAX_APK_BYTES

    private fun compareParsed(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>): Int =
        compareValuesBy(a, b, { it.first }, { it.second }, { it.third })

    /** 校验 https 基础约束：非空、无空白/控制字符、合法 URI、https 协议、无 userinfo、仅默认 443 端口。 */
    private fun parseHttpsUri(url: String): URI? {
        if (url.isEmpty() || url.any { it.isWhitespace() || it.isISOControl() }) return null
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return null
        }
        if (!uri.isAbsolute || uri.isOpaque) return null
        if (!"https".equals(uri.scheme, ignoreCase = true)) return null
        if (uri.rawUserInfo != null || uri.userInfo != null) return null
        if (uri.rawAuthority?.contains('@') == true) return null
        if (uri.port != -1 && uri.port != 443) return null
        return uri
    }

    private fun cleanNotesMarkdown(body: String): String {
        val output = ArrayList<String>()
        for (rawLine in body.lineSequence()) {
            var line = rawLine.trimEnd()
            line = HEADING_REGEX.replaceFirst(line, "")
            line = LIST_MARKER_REGEX.replace(line) { match ->
                match.groupValues[1] + "• "
            }
            line = line.replace("**", "").replace("`", "")
            if (line.isBlank()) {
                if (output.isNotEmpty() && output.last().isNotEmpty()) {
                    output.add("")
                }
            } else {
                output.add(line)
            }
        }
        while (output.isNotEmpty() && output.last().isEmpty()) {
            output.removeAt(output.lastIndex)
        }
        return output.joinToString(separator = "\n").trim()
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val element = this[key] ?: return null
        val primitive = element as? JsonPrimitive ?: return null
        return if (primitive.isString) primitive.content else null
    }

    private fun JsonObject.boolOrFalse(key: String): Boolean {
        val primitive = this[key] as? JsonPrimitive ?: return false
        if (primitive.isString) return false
        return primitive.booleanOrNull == true
    }

    private fun JsonObject.numericLongOrZero(key: String): Long {
        val primitive = this[key] as? JsonPrimitive ?: return 0L
        if (primitive.isString) return 0L
        return primitive.longOrNull ?: 0L
    }
}
