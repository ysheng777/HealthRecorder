package com.healthmanager.app.update

import android.os.Build
import com.healthmanager.app.BuildConfig
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 更新流程中直接展示给用户的异常（PRD 4.6）。
 *
 * `message` 即界面错误文案；ViewModel 会原样放入 `UpdateUiState.errorMessage`。
 */
class UpdateException(message: String) : Exception(message)

/** 更新请求返回了非 2xx 状态码；由调用方按 [statusCode] 映射为 PRD 4.6 文案。 */
internal class UpdateHttpStatusException(val statusCode: Int) : IOException("HTTP $statusCode")

/** 响应体超过上限（API 1 MiB / 校验文件 256 KiB / 安装包 100 MiB）；超限立即中止读取。 */
internal class UpdateResponseTooLargeException(val limitBytes: Long) :
    IOException("response body exceeds $limitBytes bytes")

/** 初始地址或重定向目标不在 HTTPS + 域名白名单内；拒绝访问并取消。 */
internal class UntrustedUpdateUrlException : IOException("untrusted update url")

/** 重定向次数超过 PRD 2.1 的 5 次上限。 */
internal class TooManyRedirectsException : IOException("too many redirects")

/** 安装包大小与发布信息不一致（Content-Length 或实际字节数）；下载取消。 */
internal const val MSG_DOWNLOAD_SIZE_MISMATCH = "下载文件大小与发布信息不一致，已取消"

/** 已就绪的安装包文件丢失时提示重新检查更新。 */
internal const val MSG_APK_FILE_MISSING = "安装包不存在，请重新检查更新"

/** 无法拉起系统浏览器打开发布页时的兜底文案。 */
internal const val MSG_BROWSER_FAILED = "无法打开浏览器，请前往 GitHub 查看发布页"

/** 进度回报的最小字节间隔（PRD 6.1：每约 64 KiB 或至少每 200 ms 更新一次）。 */
internal const val PROGRESS_CHUNK_THRESHOLD_BYTES: Long = 64L * 1024L

/** 进度回报的最小时间间隔（纳秒）。 */
internal const val PROGRESS_TIME_THRESHOLD_NANOS: Long = 200_000_000L

/** 下载/校验/网络读取的缓冲大小。 */
internal const val UPDATE_IO_BUFFER_BYTES: Int = 16 * 1024

/** 重定向响应码集合（均为 HTTP 标准重定向；手动逐跳校验白名单）。 */
internal val REDIRECT_STATUS_CODES: Set<Int> = setOf(301, 302, 303, 307, 308)

/** 仅含应用版本与 Android API 级别的 User-Agent（PRD 2.1；不含设备标识或账号）。 */
internal fun updateUserAgent(versionName: String, sdkInt: Int): String =
    "HealthManager/$versionName (Android; SDK $sdkInt)"

/** 当前构建的默认 User-Agent；调用方可注入固定值以便测试。 */
internal fun currentUpdateUserAgent(): String =
    updateUserAgent(BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT)

/**
 * 更新相关请求的「HTTPS + 允许主机」基础校验（PRD 2.1）。
 *
 * 与 `UpdateLogic` 的 URL 校验叠加使用：这里只做协议、主机白名单、端口与 userInfo 的兜底，
 * 不对路径形态做判断。允许的端口为默认 443（不写端口）或显式 443。
 */
internal fun isAllowedHttpsUpdateUrl(url: String): Boolean = try {
    val parsed = URL(url)
    val host = parsed.host?.lowercase().orEmpty()
    parsed.protocol.equals("https", ignoreCase = true) &&
        parsed.userInfo == null &&
        (parsed.port == -1 || parsed.port == 443) &&
        host in UpdateConstants.ALLOWED_HOSTS
} catch (t: Throwable) {
    false
}

/** 校验下载/校验文件初始地址：必须同时通过域名白名单（含 HTTPS）与 `UpdateLogic.validateDownloadUrl`。 */
internal fun isTrustedDownloadUrl(url: String): Boolean =
    isAllowedHttpsUpdateUrl(url) && UpdateLogic.validateDownloadUrl(url)

/** 校验重定向目标：必须同时通过域名白名单（含 HTTPS）与 `UpdateLogic.validateRedirectUrl`。 */
internal fun isTrustedRedirectUrl(url: String): Boolean =
    isAllowedHttpsUpdateUrl(url) && UpdateLogic.validateRedirectUrl(url)

/** 由当前地址与 `Location` 解析绝对重定向目标；解析失败或缺失返回 null。 */
internal fun resolveRedirectTarget(currentUrl: String, location: String?): String? {
    if (location.isNullOrBlank()) return null
    return try {
        URL(URL(currentUrl), location.trim()).toString()
    } catch (t: Throwable) {
        null
    }
}

/**
 * 打开一个 GET 连接并手动跟随最多 [UpdateConstants.MAX_REDIRECTS] 次重定向。
 *
 * - 不缓存、不发送 Cookie/Authorization；请求头仅 User-Agent 与可选的 Accept / GitHub API 版本；
 * - 每次重定向目标都重新通过 [validateRedirectUrl] 校验，禁止 HTTPS 降级；
 * - 所有阻塞点都包在 [runCancellable] 中，协程取消时立刻 `disconnect()`，由调用方负责最终 `disconnect()`。
 */
internal class UpdateHttpClient(
    private val userAgent: String,
    private val connectTimeoutMs: Int,
    private val readTimeoutMs: Int,
    private val validateInitialUrl: (String) -> Boolean,
    private val validateRedirectUrl: (String) -> Boolean,
    private val accept: String? = null,
    private val gitHubApiVersion: String? = null,
) {
    suspend fun open(url: String): HttpURLConnection {
        if (!validateInitialUrl(url)) throw UntrustedUpdateUrlException()
        var currentUrl = url
        var redirects = 0
        while (true) {
            val connection = openUpdateGetConnection(
                url = currentUrl,
                userAgent = userAgent,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                accept = accept,
                gitHubApiVersion = gitHubApiVersion,
            )
            var handedOff = false
            try {
                val code = connection.runCancellable { it.responseCode }
                if (code in REDIRECT_STATUS_CODES) {
                    val location = connection.getHeaderField("Location")
                    if (redirects >= UpdateConstants.MAX_REDIRECTS) {
                        throw TooManyRedirectsException()
                    }
                    val target = resolveRedirectTarget(currentUrl, location)
                        ?: throw UpdateHttpStatusException(code)
                    if (!validateRedirectUrl(target)) throw UntrustedUpdateUrlException()
                    runCatching { connection.disconnect() }
                    currentUrl = target
                    redirects += 1
                    continue
                }
                handedOff = true
                return connection
            } finally {
                if (!handedOff) runCatching { connection.disconnect() }
            }
        }
    }
}

/** 创建不自动跟随重定向、不缓存的 GET 连接；不设置 Cookie 或认证头。 */
internal fun openUpdateGetConnection(
    url: String,
    userAgent: String,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
    accept: String? = null,
    gitHubApiVersion: String? = null,
): HttpURLConnection {
    val connection = URL(url).openConnection() as? HttpURLConnection
        ?: throw IOException("unsupported update url scheme")
    connection.requestMethod = "GET"
    connection.instanceFollowRedirects = false
    connection.useCaches = false
    connection.connectTimeout = connectTimeoutMs
    connection.readTimeout = readTimeoutMs
    connection.setRequestProperty("User-Agent", userAgent)
    if (!accept.isNullOrBlank()) connection.setRequestProperty("Accept", accept)
    if (!gitHubApiVersion.isNullOrBlank()) {
        connection.setRequestProperty("X-GitHub-Api-Version", gitHubApiVersion)
    }
    return connection
}

/**
 * 在可取消的阻塞块中执行网络操作。
 *
 * 协程取消时对当前连接调用 `disconnect()`，让阻塞中的 `connect/responseCode/read` 尽快抛错返回；
 * 已取消的 continuation 不再恢复，最终由 `suspendCancellableCoroutine` 抛出 `CancellationException`。
 */
internal suspend fun <T> HttpURLConnection.runCancellable(block: (HttpURLConnection) -> T): T =
    suspendCancellableCoroutine { continuation: CancellableContinuation<T> ->
        continuation.invokeOnCancellation { runCatching { disconnect() } }
        try {
            val result = block(this)
            if (continuation.isActive) continuation.resume(result)
        } catch (t: Throwable) {
            if (continuation.isActive) continuation.resumeWithException(t)
        }
    }

/** 读取受限字节数（≤ [maxBytes]）；超出立即抛 [UpdateResponseTooLargeException]，不继续读取。 */
internal fun readBytesLimited(input: InputStream, maxBytes: Long): ByteArray {
    require(maxBytes > 0L) { "maxBytes must be positive" }
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(UPDATE_IO_BUFFER_BYTES)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) continue
        total += read
        if (total > maxBytes) throw UpdateResponseTooLargeException(maxBytes)
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

/**
 * 读取文本响应体并限制大小：先检查 `Content-Length`（若存在且超限立即中止），
 * 读取过程中再按实际字节数兜底（防 chunked/错误 Content-Length）。UTF-8 解码，关闭输入流。
 */
internal suspend fun readResponseTextLimited(connection: HttpURLConnection, maxBytes: Long): String {
    val declaredLength = connection.contentLengthLong
    if (declaredLength > maxBytes) throw UpdateResponseTooLargeException(maxBytes)
    return connection.runCancellable { conn ->
        val input = conn.inputStream
        try {
            readBytesLimited(input, maxBytes).toString(Charsets.UTF_8)
        } finally {
            runCatching { input.close() }
        }
    }
}

/** SHA-256 小写十六进制。 */
internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).toHexLowercase()

internal fun ByteArray.toHexLowercase(): String {
    val digits = "0123456789abcdef"
    val builder = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt() and 0xFF
        builder.append(digits[value ushr 4])
        builder.append(digits[value and 0x0F])
    }
    return builder.toString()
}

/**
 * 把签名证书原始字节列表转换为 SHA-256 小写十六进制集合。
 * 集合比较语义：顺序无关、去重；空集合由调用方视为校验失败。
 */
internal fun certificateSha256Set(certificates: List<ByteArray>): Set<String> =
    certificates.mapTo(LinkedHashSet()) { sha256Hex(it) }

/**
 * 签名证书集合是否完全一致：两侧都必须非空且集合相等（顺序无关）。
 * 任意一侧为空（读取失败/无签名/签名方案不匹配）一律判定不一致，不放行安装。
 */
internal fun certificateSetsMatch(installed: Set<String>, candidateApk: Set<String>): Boolean =
    installed.isNotEmpty() && candidateApk.isNotEmpty() && installed == candidateApk

/** 更新目录中安装包文件名前缀；最终文件名为 `update-<asset.name>`。 */
internal const val UPDATE_FILE_PREFIX = "update-"

/** 进行中文件后缀；完成后原子重命名为最终文件。 */
internal const val UPDATE_PART_SUFFIX = ".part"

/**
 * 由资产名推导本地安全文件名：取 basename（同时处理 `/` 与 `\`），只保留
 * `[A-Za-z0-9._-]`，要求以 `.apk` 结尾且不以 `.` 开头；不合法返回 null。
 *
 * 该函数消除路径穿越（`../`、绝对路径、盘符等）并避免 Windows/Android 上的非法字符。
 */
internal fun safeUpdateAssetBaseName(assetName: String): String? {
    val trimmed = assetName.trim()
    if (trimmed.isEmpty()) return null
    val base = trimmed.substringAfterLast('/').substringAfterLast('\\')
    if (base.isEmpty() || base == "." || base == "..") return null
    if (!base.endsWith(".apk", ignoreCase = true)) return null
    val sanitized = buildString(base.length) {
        for (ch in base) {
            val allowed = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
                ch == '.' || ch == '_' || ch == '-'
            append(if (allowed) ch else '_')
        }
    }
    if (sanitized.isEmpty() || sanitized.startsWith(".") || sanitized == "..") return null
    if (!sanitized.endsWith(".apk", ignoreCase = true)) return null
    if (sanitized.length > 100) return null
    return sanitized
}

/**
 * 下载目标文件名：`update-<安全 basename>`；不合法（空、非 `.apk`、过长、路径穿越源名等）返回 null。
 * 返回值不含任何路径分隔符，可直接作为 `updates/` 下的文件名。
 */
internal fun updateApkFileName(assetName: String): String? =
    safeUpdateAssetBaseName(assetName)?.let { UPDATE_FILE_PREFIX + it }

/** 进行中的 `.part` 文件。 */
internal fun partFileFor(finalFile: java.io.File): java.io.File =
    java.io.File(finalFile.parentFile, finalFile.name + UPDATE_PART_SUFFIX)

/** 是否属于更新目录的下载产物（`.part` 或 `update-*`），用于清理。 */
internal fun isUpdateArtifactName(name: String): Boolean =
    name.endsWith(UPDATE_PART_SUFFIX) || name.startsWith(UPDATE_FILE_PREFIX)

/**
 * 下载进度节流器：首次、完成时强制回报；否则按 64 KiB 或 200 ms 阈值回报（PRD 6.1）。
 * [clock] 可注入以便 JVM 测试；时间单调递增。
 */
internal class DownloadProgressReporter(
    private val chunkThresholdBytes: Long = PROGRESS_CHUNK_THRESHOLD_BYTES,
    private val timeThresholdNanos: Long = PROGRESS_TIME_THRESHOLD_NANOS,
    private val clock: () -> Long = { System.nanoTime() },
    private val onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
) {
    private var lastReportedBytes: Long = -1L
    private var lastReportedAtNanos: Long = 0L

    fun report(downloadedBytes: Long, totalBytes: Long, force: Boolean = false) {
        val now = clock()
        val first = lastReportedBytes < 0L
        val shouldReport = force || first ||
            downloadedBytes - lastReportedBytes >= chunkThresholdBytes ||
            now - lastReportedAtNanos >= timeThresholdNanos
        if (!shouldReport) return
        lastReportedBytes = downloadedBytes
        lastReportedAtNanos = now
        onProgress(downloadedBytes, totalBytes)
    }
}
