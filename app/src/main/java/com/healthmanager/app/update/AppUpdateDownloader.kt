package com.healthmanager.app.update

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

/**
 * 更新安装包下载器（PRD v1.4 2.1 / 4.4 / 6.1）。
 *
 * 职责：
 * - 只从通过 HTTPS + 域名白名单校验的地址下载（手动逐跳校验重定向，最多 5 次）；
 * - 下载到 `cacheDir/updates/update-<asset.name>.part`，流式写入并同步计算 SHA-256；
 * - 强制校验 Content-Length（若存在）、实际字节数（== 资产 size，≤ 100 MiB）与 SHA-256；
 * - 完成后原子重命名为 `update-<asset.name>`；任何失败/取消都删除 `.part` 与未通过校验的文件；
 * - 进度按 64 KiB / 200 ms 节流，最终必定回报 `(total, total)`；
 * - 协程取消时断开连接、关闭句柄、删除 `.part`，并重新抛出 `CancellationException`。
 *
 * 不发送 Cookie、认证头或缓存；不写日志、不上传任何数据。
 */
class AppUpdateDownloader private constructor(
    private val updatesDir: File,
    private val usableSpaceBytes: () -> Long,
    private val connectTimeoutMs: Int,
    private val readTimeoutMs: Int,
    private val userAgent: String,
    private val validateDownloadUrl: (String) -> Boolean,
    private val validateRedirectUrl: (String) -> Boolean,
    private val nowNanos: () -> Long,
) {
    constructor(context: Context) : this(
        updatesDir = File(cacheDirOf(context), UPDATES_DIR_NAME),
        usableSpaceBytes = { cacheDirOf(context).usableSpace },
        connectTimeoutMs = UpdateConstants.CONNECT_TIMEOUT_MS,
        readTimeoutMs = UpdateConstants.DOWNLOAD_READ_TIMEOUT_MS,
        userAgent = currentUpdateUserAgent(),
        validateDownloadUrl = { url -> isTrustedDownloadUrl(url) },
        validateRedirectUrl = { url -> isTrustedRedirectUrl(url) },
        nowNanos = { System.nanoTime() },
    )

    /**
     * 清理更新目录下的历史下载产物：所有 `.part` 与 `update-*` 文件（含上次遗留的 READY 安装包）。
     * 最佳努力，不抛异常；不删除目录下的其他文件。
     */
    fun cleanupStaleFiles() {
        try {
            val files = updatesDir.listFiles() ?: return
            for (file in files) {
                if (file.isFile && isUpdateArtifactName(file.name)) {
                    runCatching { file.delete() }
                }
            }
        } catch (t: Throwable) {
            // 清理失败不影响后续下载/检查；残留文件由下一次清理或系统缓存回收处理。
        }
    }

    /**
     * 仅清理未完成的 `.part` 文件，保留已完成的 `update-*.apk`。
     *
     * 供进入更新页时（进程曾被杀）做本地清理：按 PRD 7，`.part` 不跨进程保留，
     * 而已通过校验的安装包保留到下次检查/重新下载或系统回收缓存。
     */
    fun cleanupIncompleteFiles() {
        try {
            val files = updatesDir.listFiles() ?: return
            for (file in files) {
                if (file.isFile && file.name.endsWith(UPDATE_PART_SUFFIX)) {
                    runCatching { file.delete() }
                }
            }
        } catch (t: Throwable) {
            // 最佳努力；残留 .part 会在下一次检查/下载开始时被 cleanupStaleFiles 清理。
        }
    }

    /**
     * 下载安装包并在成功时返回已通过大小与 SHA-256 校验的最终文件。
     *
     * @throws UpdateException 用户可见失败（文案见 PRD 4.6）
     * @throws CancellationException 协程被取消；`.part` 已清理
     */
    suspend fun download(
        asset: UpdateAsset,
        expectedSha256: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val expectedSha = expectedSha256.trim().lowercase(Locale.ROOT)
        if (!SHA256_HEX_REGEX.matches(expectedSha)) {
            throw UpdateException(UpdateLogic.MSG_CHECKSUM_MISSING)
        }
        val totalBytes = asset.sizeBytes
        if (totalBytes <= 0L) throw UpdateException(UpdateLogic.MSG_BAD_ASSET)
        if (totalBytes > UpdateConstants.MAX_APK_BYTES) {
            throw UpdateException(UpdateLogic.MSG_APK_TOO_LARGE)
        }
        val fileName = updateApkFileName(asset.name)
            ?: throw UpdateException(UpdateLogic.MSG_BAD_ASSET)
        val targetFile = File(updatesDir, fileName)
        val partFile = partFileFor(targetFile)
        try {
            val updatesCanonical = updatesDir.canonicalFile
            if (targetFile.canonicalFile.parentFile != updatesCanonical) {
                throw UpdateException(UpdateLogic.MSG_BAD_ASSET)
            }
        } catch (e: UpdateException) {
            throw e
        } catch (t: Throwable) {
            // 路径无法规范化时同样拒绝写入，避免任何路径穿越可能。
            throw UpdateException(UpdateLogic.MSG_BAD_ASSET)
        }

        // 1) 创建目录；2) 清理旧产物；3) 检查可用空间。
        if (!ensureUpdatesDir()) throw UpdateException(UpdateLogic.MSG_DOWNLOAD_FAILED)
        cleanupStaleFiles()
        val usable = runCatching { usableSpaceBytes() }.getOrDefault(0L)
        val required = totalBytes + UpdateConstants.RESERVED_SPACE_BYTES
        if (usable < required) throw UpdateException(UpdateLogic.MSG_STORAGE_INSUFFICIENT)

        // 4) 初始地址必须通过 HTTPS + 域名白名单校验。
        if (!validateDownloadUrl(asset.downloadUrl)) {
            throw UpdateException(UpdateLogic.MSG_UNTRUSTED_URL)
        }

        val reporter = DownloadProgressReporter(clock = nowNanos, onProgress = onProgress)
        var connection: HttpURLConnection? = null
        var input: InputStream? = null
        var output: FileOutputStream? = null
        var completed = false
        try {
            val client = UpdateHttpClient(
                userAgent = userAgent,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                validateInitialUrl = validateDownloadUrl,
                validateRedirectUrl = validateRedirectUrl,
            )
            val conn = try {
                client.open(asset.downloadUrl)
            } catch (e: UntrustedUpdateUrlException) {
                throw UpdateException(UpdateLogic.MSG_UNTRUSTED_URL)
            } catch (e: TooManyRedirectsException) {
                throw UpdateException(UpdateLogic.MSG_UNTRUSTED_URL)
            }
            connection = conn

            val status = conn.responseCode
            if (status !in 200..299) {
                if (status == 403 || status == 429) {
                    throw UpdateException(UpdateLogic.errorMessageForHttpStatus(status))
                }
                throw UpdateException(UpdateLogic.MSG_DOWNLOAD_FAILED)
            }

            val declaredLength = conn.contentLengthLong
            if (declaredLength >= 0L && declaredLength != totalBytes) {
                throw UpdateException(MSG_DOWNLOAD_SIZE_MISMATCH)
            }

            reporter.report(0L, totalBytes)
            val inputStream = conn.runCancellable { it.inputStream }
            input = inputStream
            val fileOutput = FileOutputStream(partFile)
            output = fileOutput

            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(UPDATE_IO_BUFFER_BYTES)
            var downloaded = 0L
            while (true) {
                val read = conn.runCancellable { inputStream.read(buffer) }
                if (read < 0) break
                if (read == 0) continue
                downloaded += read
                // 总字节不得超过 100 MiB，也不得超过发布声明的大小；超限立即中止。
                if (downloaded > UpdateConstants.MAX_APK_BYTES) {
                    throw UpdateException(UpdateLogic.MSG_APK_TOO_LARGE)
                }
                if (downloaded > totalBytes) {
                    throw UpdateException(MSG_DOWNLOAD_SIZE_MISMATCH)
                }
                fileOutput.write(buffer, 0, read)
                digest.update(buffer, 0, read)
                reporter.report(downloaded, totalBytes)
            }
            fileOutput.flush()
            fileOutput.close()
            output = null
            inputStream.close()
            input = null

            // 校验前再次检查取消：已取消时不创建最终文件。
            currentCoroutineContext().ensureActive()
            if (downloaded != totalBytes) throw UpdateException(MSG_DOWNLOAD_SIZE_MISMATCH)
            val actualSha = digest.digest().toHexLowercase()
            if (actualSha != expectedSha) throw UpdateException(UpdateLogic.MSG_SHA_MISMATCH)
            currentCoroutineContext().ensureActive()

            moveIntoPlace(partFile, targetFile)
            reporter.report(totalBytes, totalBytes, force = true)
            completed = true
            targetFile
        } catch (e: CancellationException) {
            throw e
        } catch (e: UpdateException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw UpdateException(UpdateLogic.MSG_TIMEOUT)
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("download cancelled")
            }
            throw UpdateException(UpdateLogic.MSG_DOWNLOAD_FAILED)
        } finally {
            // 清理必须在取消后仍能完成：关闭句柄 → 断开连接 → 删除半成品/未通过校验的文件。
            withContext(NonCancellable) {
                runCatching { output?.close() }
                runCatching { input?.close() }
                runCatching { connection?.disconnect() }
                if (!completed) {
                    runCatching { partFile.delete() }
                    runCatching { targetFile.delete() }
                }
            }
        }
    }

    private fun ensureUpdatesDir(): Boolean = try {
        updatesDir.isDirectory || updatesDir.mkdirs() || updatesDir.isDirectory
    } catch (t: Throwable) {
        false
    }

    private fun moveIntoPlace(partFile: File, targetFile: File) {
        try {
            Files.move(
                partFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(
                partFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    internal companion object {
        const val UPDATES_DIR_NAME = "updates"

        val SHA256_HEX_REGEX: Regex = Regex("^[0-9a-f]{64}$")

        private fun cacheDirOf(context: Context): File {
            val appContext = context.applicationContext ?: context
            return appContext.cacheDir
        }

        /**
         * JVM 测试入口：允许注入临时目录、可用空间、较短的超时与本地 HTTP 校验器，
         * 从而在不依赖 Android/`Context` 的情况下验证成功、大小不符、SHA 不符、取消、重定向与存储不足。
         */
        internal fun createForTest(
            updatesDir: File,
            usableSpaceBytes: () -> Long = { Long.MAX_VALUE },
            connectTimeoutMs: Int = 2_000,
            readTimeoutMs: Int = 2_000,
            validateDownloadUrl: (String) -> Boolean,
            validateRedirectUrl: (String) -> Boolean,
            nowNanos: () -> Long = { System.nanoTime() },
        ): AppUpdateDownloader = AppUpdateDownloader(
            updatesDir = updatesDir,
            usableSpaceBytes = usableSpaceBytes,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            userAgent = "HealthManager/test (Android; SDK 35)",
            validateDownloadUrl = validateDownloadUrl,
            validateRedirectUrl = validateRedirectUrl,
            nowNanos = nowNanos,
        )
    }
}
