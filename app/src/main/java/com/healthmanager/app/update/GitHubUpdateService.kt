package com.healthmanager.app.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * GitHub 最新正式版检查服务（PRD v1.4 2.1 / 4.1 / 4.4 / 4.6）。
 *
 * 仅执行一次用户触发的检查：
 * 1. `GET https://api.github.com/repos/ysheng777/HealthRecorder/releases/latest`（HTTPS、手动重定向、
 *    最多 5 跳、逐跳白名单校验、响应体 ≤ 1 MiB、连接 10s / 读取 20s、`useCaches=false`、无 Cookie/认证头）；
 * 2. 若 Release 有可用的 `SHA256SUMS.txt` 资产、存在新版且当前通道有候选安装包，则再 `GET` 该资产
 *    （≤ 256 KiB、连接 10s / 读取 20s、同样手动重定向校验）；失败时按「无校验和文件」处理，回退 API digest；
 * 3. 交给 [UpdateLogic.parseLatestRelease] 生成最终结果（版本比较、资产选择、校验和一致性、文案）。
 *
 * 不发送健康数据、Cookie、Token 或设备标识；任何 HTTP/IO/解析异常都转为
 * [UpdateCheckOutcome.Failed]（文案见 PRD 4.6），不崩溃；协程取消时断开连接并重新抛出。
 */
class GitHubUpdateService(
    private val channel: UpdateChannel,
    private val currentVersionRaw: String,
    private val userAgent: String = currentUpdateUserAgent(),
    private val connectTimeoutMs: Int = UpdateConstants.CONNECT_TIMEOUT_MS,
    private val apiReadTimeoutMs: Int = UpdateConstants.API_READ_TIMEOUT_MS,
    private val checksumsReadTimeoutMs: Int = UpdateConstants.API_READ_TIMEOUT_MS,
) {
    /**
     * 检查最新正式版。不抛异常（协程取消除外）；失败一律映射为用户可见文案。
     */
    suspend fun checkForUpdate(): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        try {
            checkInternal()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            UpdateCheckOutcome.Failed(UpdateLogic.MSG_TIMEOUT)
        } catch (e: SocketException) {
            // ConnectException / NoRouteToHostException 等连接失败。
            UpdateCheckOutcome.Failed(UpdateLogic.MSG_NETWORK_UNAVAILABLE)
        } catch (e: UnknownHostException) {
            UpdateCheckOutcome.Failed(UpdateLogic.MSG_NETWORK_UNAVAILABLE)
        } catch (e: SSLException) {
            UpdateCheckOutcome.Failed(UpdateLogic.MSG_NETWORK_UNAVAILABLE)
        } catch (e: UpdateHttpStatusException) {
            UpdateCheckOutcome.Failed(UpdateLogic.errorMessageForHttpStatus(e.statusCode))
        } catch (e: UntrustedUpdateUrlException) {
            UpdateCheckOutcome.Failed(UpdateLogic.MSG_UNTRUSTED_URL)
        } catch (e: IOException) {
            // 重定向上限、响应超限、读取中断等：检查失败，可前往发布页。
            UpdateCheckOutcome.Failed(UpdateLogic.MSG_UPDATE_FAILED)
        } catch (e: Exception) {
            UpdateCheckOutcome.Failed(UpdateLogic.MSG_UPDATE_FAILED)
        }
    }

    private suspend fun checkInternal(): UpdateCheckOutcome {
        val json = fetchLatestReleaseJson()
        val envelope = UpdateLogic.parseReleaseEnvelope(json, channel)
            ?: return UpdateCheckOutcome.Failed(UpdateLogic.MSG_UPDATE_FAILED)
        val checksumsText = if (shouldFetchChecksums(envelope)) {
            fetchChecksumsOrNull(envelope.checksumsAsset)
        } else {
            null
        }
        return UpdateLogic.parseLatestRelease(json, checksumsText, currentVersionRaw, channel)
    }

    /**
     * 是否需要拉取 `SHA256SUMS.txt`：非 draft/prerelease、当前通道有候选安装包、
     * 校验和资产可用（名称/size/URL，由 [UpdateLogic.isUsableChecksumsAsset] 判断）、且最新版高于当前版本。
     * 已是最新/当前更高或版本非法时不发校验和请求。
     */
    private fun shouldFetchChecksums(envelope: ReleaseEnvelope): Boolean {
        if (envelope.draftOrPrerelease) return false
        if (envelope.selectedAsset == null) return false
        if (!UpdateLogic.isUsableChecksumsAsset(envelope.checksumsAsset)) return false
        return UpdateLogic.compareVersions(currentVersionRaw, envelope.tagName) is VersionComparison.Newer
    }

    /** 拉取 API JSON（≤ 1 MiB）；非 2xx 抛 [UpdateHttpStatusException] 由外层映射文案。 */
    private suspend fun fetchLatestReleaseJson(): String {
        val client = UpdateHttpClient(
            userAgent = userAgent,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = apiReadTimeoutMs,
            validateInitialUrl = { url -> isAllowedHttpsUpdateUrl(url) },
            validateRedirectUrl = { url -> isTrustedRedirectUrl(url) },
            accept = GITHUB_API_ACCEPT,
            gitHubApiVersion = GITHUB_API_VERSION,
        )
        val connection = client.open(UpdateConstants.API_LATEST_URL)
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw UpdateHttpStatusException(status)
            return readResponseTextLimited(connection, UpdateConstants.API_MAX_BYTES)
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    /**
     * 拉取 `SHA256SUMS.txt`；任何失败（网络/超时/HTTP 非 2xx/超 256 KiB/非法重定向/解析）都返回 null，
     * 由 [UpdateLogic.parseLatestRelease] 回退 API `digest`，无 digest 时报「发布缺少校验信息，无法安全安装」
     * （PRD 4.4 第 5 条）。协程取消仍向上传播。
     */
    private suspend fun fetchChecksumsOrNull(asset: UpdateAsset?): String? {
        if (asset == null) return null
        return try {
            val client = UpdateHttpClient(
                userAgent = userAgent,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = checksumsReadTimeoutMs,
                validateInitialUrl = { url -> isTrustedDownloadUrl(url) },
                validateRedirectUrl = { url -> isTrustedRedirectUrl(url) },
            )
            val connection = client.open(asset.downloadUrl)
            try {
                val status = connection.responseCode
                if (status !in 200..299) throw UpdateHttpStatusException(status)
                readResponseTextLimited(connection, UpdateConstants.CHECKSUMS_MAX_BYTES)
            } finally {
                runCatching { connection.disconnect() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        /** GitHub API 媒体类型（PRD 2.1）。 */
        const val GITHUB_API_ACCEPT = "application/vnd.github+json"

        /** GitHub REST API 版本（PRD 2.1）。 */
        const val GITHUB_API_VERSION = "2022-11-28"
    }
}
