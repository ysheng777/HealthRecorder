package com.healthmanager.app.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 更新模块运行时辅助与下载器的 JVM 单元测试（PRD v1.4 9.1 第 5/7 项）。
 *
 * 覆盖：
 * - 纯运行时 helper：安全文件名/路径穿越、SHA-256、证书集合比较、受限读取、进度节流、URL 兜底校验、重定向解析；
 * - [AppUpdateDownloader]：在本地最小 HTTP 服务（`ServerSocket`，测试内实现）下验证成功 / 重定向 /
 *   不可信重定向 / Content-Length 不符 / 流式超长 / SHA 不符 / 取消清理 / 存储不足 / 超 100 MiB 上限 /
 *   `.part` 与旧安装包清理。
 *
 * 不覆盖（需 Android 设备验证）：`ApkVerifier`（PackageManager/签名）、`ApkInstaller`（FileProvider/系统安装器/设置）、
 * `GitHubUpdateService` 的真实 GitHub 请求、`UpdateViewModel` 的系统生命周期与进程重启。
 */
class UpdateRuntimeTest {

    private val tempDirs = mutableListOf<File>()
    private val servers = mutableListOf<LocalHttpServer>()

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.close() } }
        servers.clear()
        tempDirs.asReversed().forEach { dir -> runCatching { dir.deleteRecursively() } }
        tempDirs.clear()
    }

    // ---------------------------------------------------------------------
    // 纯 helper
    // ---------------------------------------------------------------------

    @Test
    fun updateApkFileName_eliminatesPathTraversalAndUnsafeCharacters() {
        assertEquals(
            "update-HealthRecorder-v1.2.0-release.apk",
            updateApkFileName("HealthRecorder-v1.2.0-release.apk"),
        )
        assertEquals(
            "update-HealthRecorder-v1.2.0-debug.apk",
            updateApkFileName("  HealthRecorder-v1.2.0-debug.apk  "),
        )
        // 路径穿越：取 basename，结果不含任何分隔符。
        val traversal = updateApkFileName("../../evil.apk")
        assertEquals("update-evil.apk", traversal)
        assertEquals("update-evil.apk", updateApkFileName("..\\..\\evil.apk"))
        assertEquals("update-evil.apk", updateApkFileName("dir/sub/evil.apk"))
        assertFalse(traversal!!.contains('/'))
        assertFalse(traversal.contains('\\'))
        // 其他非法字符替换为下划线，扩展名保留。
        assertEquals("update-bad_name_.apk", updateApkFileName("bad name?.apk"))
        assertEquals("update-a_b_c.apk", updateApkFileName("a:b:c.apk"))

        // 非法资产名一律返回 null（调用方会报「安装包信息异常」）。
        assertNull(updateApkFileName(""))
        assertNull(updateApkFileName("   "))
        assertNull(updateApkFileName(".."))
        assertNull(updateApkFileName(".apk"))
        assertNull(updateApkFileName("evil.txt"))
        assertNull(updateApkFileName("dir/"))
        assertNull(updateApkFileName("a".repeat(100) + ".apk"))
    }

    @Test
    fun sha256Hex_matchesKnownVector_andCertificateSetsRequireExactNonEmptyMatch() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            sha256Hex(ByteArray(0)),
        )

        val certA = "certificate-a".toByteArray()
        val certB = "certificate-b".toByteArray()
        val installSet = certificateSha256Set(listOf(certA, certB))
        val archiveSet = certificateSha256Set(listOf(certB, certA))
        assertEquals(2, installSet.size)
        assertEquals(installSet, archiveSet)
        assertTrue(certificateSetsMatch(installSet, archiveSet))
        // 顺序无关 + 重复证书去重后仍一致。
        assertTrue(certificateSetsMatch(installSet, certificateSha256Set(listOf(certA, certB, certB))))
        // 任一不同 / 空集合 / 证书数量不同都不得放行。
        assertFalse(certificateSetsMatch(installSet, certificateSha256Set(listOf(certA))))
        assertFalse(certificateSetsMatch(certificateSha256Set(listOf(certA)), installSet))
        assertFalse(certificateSetsMatch(emptySet(), emptySet()))
        assertFalse(certificateSetsMatch(installSet, emptySet()))
        assertFalse(certificateSetsMatch(emptySet(), installSet))
    }

    @Test
    fun readBytesLimited_allowsExactLimitAndRejectsOverflow() {
        val payload = ByteArray(64) { it.toByte() }
        val exact = readBytesLimited(ByteArrayInputStream(payload), payload.size.toLong())
        assertTrue(payload.contentEquals(exact))

        try {
            readBytesLimited(ByteArrayInputStream(payload), payload.size - 1L)
            fail("expected UpdateResponseTooLargeException")
        } catch (e: UpdateResponseTooLargeException) {
            assertEquals((payload.size - 1).toLong(), e.limitBytes)
        }
    }

    @Test
    fun progressReporter_throttlesByChunkAndTime_andAlwaysReportsFinal() {
        val emitted = mutableListOf<Pair<Long, Long>>()
        var now = 1_000_000L
        val reporter = DownloadProgressReporter(
            chunkThresholdBytes = 64L * 1024L,
            timeThresholdNanos = 200_000_000L,
            clock = { now },
            onProgress = { downloaded, total -> emitted += downloaded to total },
        )
        reporter.report(0L, 1_000_000L)
        assertEquals(listOf(0L to 1_000_000L), emitted)

        now += 10_000_000L // 10ms，未达 200ms 且增量不足 64KiB
        reporter.report(1024L, 1_000_000L)
        assertEquals(1, emitted.size)

        now += 250_000_000L // 250ms：按时间阈值上报
        reporter.report(2048L, 1_000_000L)
        assertEquals(listOf(0L, 2048L), emitted.map { it.first })

        now += 1L // 不推进时间：按 64KiB 字节阈值上报
        reporter.report(2048L + 64L * 1024L, 1_000_000L)
        assertEquals(listOf(0L, 2048L, 2048L + 64L * 1024L), emitted.map { it.first })

        reporter.report(1_000_000L, 1_000_000L, force = true)
        assertEquals(1_000_000L to 1_000_000L, emitted.last())
    }

    @Test
    fun isAllowedHttpsUpdateUrl_enforcesHttpsWhitelistPortAndUserInfo() {
        assertTrue(isAllowedHttpsUpdateUrl(UpdateConstants.API_LATEST_URL))
        assertTrue(isAllowedHttpsUpdateUrl("https://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/a.apk"))
        assertTrue(isAllowedHttpsUpdateUrl("https://objects.githubusercontent.com/x/y.apk"))
        assertTrue(isAllowedHttpsUpdateUrl("https://release-assets.githubusercontent.com/x/y.apk"))
        assertTrue(isAllowedHttpsUpdateUrl("https://github.com:443/x"))

        assertFalse(isAllowedHttpsUpdateUrl("http://github.com/x"))
        assertFalse(isAllowedHttpsUpdateUrl("http://api.github.com/repos/x"))
        assertFalse(isAllowedHttpsUpdateUrl("https://evil.example/x.apk"))
        assertFalse(isAllowedHttpsUpdateUrl("https://github.com.evil.example/x"))
        assertFalse(isAllowedHttpsUpdateUrl("https://user:pass@github.com/x"))
        assertFalse(isAllowedHttpsUpdateUrl("https://github.com:8443/x"))
        assertFalse(isAllowedHttpsUpdateUrl(""))
        assertFalse(isAllowedHttpsUpdateUrl("not a url"))

        // 生产校验器 = 运行时 HTTPS/主机兜底 + UpdateLogic 规则。
        assertTrue(isTrustedDownloadUrl("https://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/a.apk"))
        assertTrue(isTrustedRedirectUrl("https://objects.githubusercontent.com/x/y.apk"))
        assertFalse(isTrustedDownloadUrl("http://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/a.apk"))
        assertFalse(isTrustedRedirectUrl("https://evil.example/x"))
    }

    @Test
    fun resolveRedirectTarget_handlesAbsoluteRelativeAndMissingLocations() {
        assertEquals(
            "https://objects.githubusercontent.com/a/b.apk",
            resolveRedirectTarget("https://github.com/x/y/a.apk", "https://objects.githubusercontent.com/a/b.apk"),
        )
        assertEquals(
            "https://github.com/x/y/next",
            resolveRedirectTarget("https://github.com/x/y/current", "next"),
        )
        assertEquals(
            "https://github.com/root",
            resolveRedirectTarget("https://github.com/x/y/current", "/root"),
        )
        assertNull(resolveRedirectTarget("https://github.com/x", null))
        assertNull(resolveRedirectTarget("https://github.com/x", "  "))
    }

    // ---------------------------------------------------------------------
    // 下载器：本地 HTTP 测试服务
    // ---------------------------------------------------------------------

    @Test
    fun downloader_success_writesValidatedFileReportsProgressAndCleansPart() {
        val payload = ByteArray(150_000) { (it % 251).toByte() }
        val server = startServer(
            "/asset" to { _, out -> writeResponse(out, payload) },
        )
        val baseUrl = server.baseUrl
        val dir = tempDir("update-success")
        val downloader = newTestDownloader(dir, baseUrl, usableSpace = { Long.MAX_VALUE })
        // 预置旧产物，验证下载开始前清理。
        File(dir, "update-old.apk").writeText("old")
        File(dir, "old.apk.part").writeText("old-part")
        val asset = UpdateAsset(
            name = "HealthRecorder-v1.2.0-debug.apk",
            sizeBytes = payload.size.toLong(),
            downloadUrl = "$baseUrl/asset",
        )
        val progress = mutableListOf<Pair<Long, Long>>()

        val file = runBlocking {
            downloader.download(asset, sha256Hex(payload)) { downloaded, total ->
                progress += downloaded to total
            }
        }

        assertEquals("update-HealthRecorder-v1.2.0-debug.apk", file.name)
        assertEquals(dir.canonicalFile, file.parentFile?.canonicalFile)
        assertTrue(file.isFile)
        assertTrue(payload.contentEquals(file.readBytes()))
        assertFalse(File(dir, "${file.name}.part").exists())
        assertEquals(listOf(file.name), dir.listFiles()!!.map { it.name }.sorted())
        // 最终进度必须等于资产大小；进度单调不减；含至少一次中间进度（150KB > 64KiB）。
        assertEquals(payload.size.toLong(), progress.last().first)
        assertEquals(payload.size.toLong(), progress.last().second)
        assertTrue(progress.size >= 2)
        assertTrue(progress.zipWithNext().all { (a, b) -> b.first >= a.first })
    }

    @Test
    fun downloader_followsTrustedRelativeRedirect() {
        val payload = ByteArray(32_000) { 5 }
        val server = startServer(
            "/redirect" to { _, out -> writeRedirect(out, "/asset") },
            "/asset" to { _, out -> writeResponse(out, payload) },
        )
        val baseUrl = server.baseUrl
        val dir = tempDir("update-redirect-ok")
        val downloader = newTestDownloader(dir, baseUrl)
        val asset = UpdateAsset(
            name = "HealthRecorder-v1.2.0-release.apk",
            sizeBytes = payload.size.toLong(),
            downloadUrl = "$baseUrl/redirect",
        )

        val file = runBlocking { downloader.download(asset, sha256Hex(payload)) { _, _ -> } }

        assertEquals("update-HealthRecorder-v1.2.0-release.apk", file.name)
        assertTrue(payload.contentEquals(file.readBytes()))
    }

    @Test
    fun downloader_rejectsUntrustedRedirectWithoutLeavingFiles() {
        val server = startServer(
            "/redirect-bad" to { _, out -> writeRedirect(out, "https://evil.example/evil.apk") },
        )
        val baseUrl = server.baseUrl
        val dir = tempDir("update-redirect-bad")
        val downloader = newTestDownloader(dir, baseUrl)
        val asset = UpdateAsset(
            name = "HealthRecorder-v1.2.0-release.apk",
            sizeBytes = 1024L,
            downloadUrl = "$baseUrl/redirect-bad",
        )

        runBlocking {
            expectUpdateException(UpdateLogic.MSG_UNTRUSTED_URL) {
                downloader.download(asset, "a".repeat(64)) { _, _ -> }
            }
        }
        assertTrue(listArtifacts(dir).isEmpty())
    }

    @Test
    fun downloader_rejectsContentLengthMismatchAndCleansPart() {
        val payload = ByteArray(4096) { 1 }
        val server = startServer(
            "/asset" to { _, out -> writeResponse(out, payload) },
        )
        val baseUrl = server.baseUrl
        val dir = tempDir("update-length")
        val downloader = newTestDownloader(dir, baseUrl)
        val asset = UpdateAsset(
            name = "HealthRecorder-v1.2.0-release.apk",
            sizeBytes = payload.size + 1L, // 与 Content-Length 不一致
            downloadUrl = "$baseUrl/asset",
        )

        runBlocking {
            expectUpdateException(MSG_DOWNLOAD_SIZE_MISMATCH) {
                downloader.download(asset, sha256Hex(payload)) { _, _ -> }
            }
        }
        assertTrue(listArtifacts(dir).isEmpty())
    }

    @Test
    fun downloader_abortsStreamingBodyLargerThanDeclaredAssetSize() {
        val payload = ByteArray(100) { 3 }
        val server = startServer(
            // chunked 响应无 Content-Length，实际字节数超过声明大小。
            "/asset" to { _, out -> writeChunked(out, payload) },
        )
        val baseUrl = server.baseUrl
        val dir = tempDir("update-overflow")
        val downloader = newTestDownloader(dir, baseUrl)
        val asset = UpdateAsset(
            name = "HealthRecorder-v1.2.0-release.apk",
            sizeBytes = 50L,
            downloadUrl = "$baseUrl/asset",
        )

        runBlocking {
            expectUpdateException(MSG_DOWNLOAD_SIZE_MISMATCH) {
                downloader.download(asset, sha256Hex(payload)) { _, _ -> }
            }
        }
        assertTrue(listArtifacts(dir).isEmpty())
    }

    @Test
    fun downloader_shaMismatchDeletesFileAndReportsShaError() {
        val payload = ByteArray(20_000) { 9 }
        val server = startServer(
            "/asset" to { _, out -> writeResponse(out, payload) },
        )
        val baseUrl = server.baseUrl
        val dir = tempDir("update-sha")
        val downloader = newTestDownloader(dir, baseUrl)
        val asset = UpdateAsset(
            name = "HealthRecorder-v1.2.0-debug.apk",
            sizeBytes = payload.size.toLong(),
            downloadUrl = "$baseUrl/asset",
        )
        val wrongSha = sha256Hex("not-the-payload".toByteArray())

        runBlocking {
            expectUpdateException(UpdateLogic.MSG_SHA_MISMATCH) {
                downloader.download(asset, wrongSha) { _, _ -> }
            }
        }
        // 校验失败后不得留下 `.part` 或最终 `.apk`。
        assertTrue(listArtifacts(dir).isEmpty())
    }

    @Test
    fun downloader_cancelDisconnectsDeletesPartAndPropagatesCancellation() = runBlocking {
        val slowStarted = CountDownLatch(1)
        val totalBytes = 4L * 1024 * 1024
        val server = startServer(
            "/slow" to { _, out ->
                writeHeaders(
                    out,
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/octet-stream\r\n" +
                        "Content-Length: $totalBytes\r\n" +
                        "Connection: close\r\n\r\n",
                )
                val chunk = ByteArray(8 * 1024) { 7 }
                try {
                    for (i in 0 until 512) {
                        out.write(chunk)
                        out.flush()
                        if (i == 0) slowStarted.countDown()
                        Thread.sleep(15)
                    }
                } catch (e: IOException) {
                    // 客户端取消/断开：服务端写失败属预期。
                }
            },
        )
        val baseUrl = server.baseUrl
        val dir = tempDir("update-cancel")
        val downloader = newTestDownloader(dir, baseUrl)
        val asset = UpdateAsset(
            name = "HealthRecorder-v1.2.0-debug.apk",
            sizeBytes = totalBytes,
            downloadUrl = "$baseUrl/slow",
        )
        var sawCancellation = false
        val job = launch(Dispatchers.Default) {
            try {
                downloader.download(asset, "b".repeat(64)) { _, _ -> }
            } catch (e: CancellationException) {
                sawCancellation = true
                throw e
            }
        }

        assertTrue("server did not start streaming", slowStarted.await(5, TimeUnit.SECONDS))
        withTimeout(5_000) {
            while (job.isActive && listArtifacts(dir).isEmpty()) delay(10)
            delay(80) // 让客户端进入流式读取
        }
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertTrue("download should surface CancellationException", sawCancellation)
        assertTrue("no part/apk may remain after cancellation", listArtifacts(dir).isEmpty())
    }

    @Test
    fun downloader_reportsStorageInsufficientBeforeNetwork() {
        val dir = tempDir("update-space")
        val downloader = AppUpdateDownloader.createForTest(
            updatesDir = dir,
            usableSpaceBytes = { 1024L },
            validateDownloadUrl = { true },
            validateRedirectUrl = { true },
        )
        val asset = UpdateAsset(
            name = "HealthRecorder-v1.2.0-release.apk",
            sizeBytes = 10L * 1024 * 1024,
            downloadUrl = "https://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/x.apk",
        )
        runBlocking {
            expectUpdateException(UpdateLogic.MSG_STORAGE_INSUFFICIENT) {
                downloader.download(asset, "c".repeat(64)) { _, _ -> }
            }
        }
        assertTrue(listArtifacts(dir).isEmpty())
    }

    @Test
    fun downloader_rejectsOverSizeLimitAndUntrustedInitialUrl() {
        val dir = tempDir("update-guards")
        val downloader = AppUpdateDownloader.createForTest(
            updatesDir = dir,
            usableSpaceBytes = { Long.MAX_VALUE },
            validateDownloadUrl = { it.startsWith("https://github.com/") },
            validateRedirectUrl = { it.startsWith("https://github.com/") },
        )
        val tooLarge = UpdateAsset(
            name = "HealthRecorder-v1.2.0-release.apk",
            sizeBytes = UpdateConstants.MAX_APK_BYTES + 1L,
            downloadUrl = "https://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/x.apk",
        )
        val untrusted = UpdateAsset(
            name = "HealthRecorder-v1.2.0-release.apk",
            sizeBytes = 1024L,
            downloadUrl = "http://evil.example/x.apk",
        )
        runBlocking {
            expectUpdateException(UpdateLogic.MSG_APK_TOO_LARGE) {
                downloader.download(tooLarge, "d".repeat(64)) { _, _ -> }
            }
            expectUpdateException(UpdateLogic.MSG_UNTRUSTED_URL) {
                downloader.download(untrusted, "d".repeat(64)) { _, _ -> }
            }
            expectUpdateException(UpdateLogic.MSG_CHECKSUM_MISSING) {
                downloader.download(untrusted.copy(downloadUrl = tooLarge.downloadUrl, sizeBytes = 1024L), "not-a-sha") { _, _ -> }
            }
        }
        assertTrue(listArtifacts(dir).isEmpty())
    }

    @Test
    fun cleanupStaleFiles_removesOnlyUpdateArtifacts() {
        val dir = tempDir("update-cleanup")
        val staleApk = File(dir, "update-HealthRecorder-v1.1.2-release.apk").apply { writeText("old-apk") }
        val stalePart = File(dir, "update-HealthRecorder-v1.2.0-debug.apk.part").apply { writeText("old-part") }
        val otherPart = File(dir, "unrelated.part").apply { writeText("other-part") }
        val keep = File(dir, "keep.txt").apply { writeText("keep") }
        val downloader = newTestDownloader(dir, "http://127.0.0.1:1")

        // 仅清理未完成文件：保留已完成安装包（PRD 7：READY 文件保留至下次检查）。
        downloader.cleanupIncompleteFiles()
        assertTrue(staleApk.exists())
        assertFalse(stalePart.exists())
        assertFalse(otherPart.exists())
        assertTrue(keep.exists())

        // 重新检查/下载前的完整清理：旧 update-* 与 .part 一并删除，其他文件保留。
        downloader.cleanupStaleFiles()

        assertFalse(staleApk.exists())
        assertFalse(stalePart.exists())
        assertFalse(otherPart.exists())
        assertTrue(keep.exists())
    }

    // ---------------------------------------------------------------------
    // 测试基础设施
    // ---------------------------------------------------------------------

    private fun tempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile().also { tempDirs += it }

    private fun newTestDownloader(
        dir: File,
        baseUrl: String,
        usableSpace: () -> Long = { Long.MAX_VALUE },
    ): AppUpdateDownloader = AppUpdateDownloader.createForTest(
        updatesDir = dir,
        usableSpaceBytes = usableSpace,
        validateDownloadUrl = { url -> url.startsWith(baseUrl) },
        validateRedirectUrl = { url -> url.startsWith(baseUrl) },
    )

    private fun listArtifacts(dir: File): List<String> =
        dir.listFiles()?.filter { it.isFile }?.map { it.name }?.sorted() ?: emptyList()

    private fun startServer(vararg routes: Pair<String, (Socket, OutputStream) -> Unit>): LocalHttpServer {
        val server = LocalHttpServer()
        for ((path, handler) in routes) server.route(path, handler)
        server.start()
        servers += server
        return server
    }

    private fun writeHeaders(out: OutputStream, headers: String) {
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun writeResponse(out: OutputStream, payload: ByteArray) {
        writeHeaders(
            out,
            "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/octet-stream\r\n" +
                "Content-Length: ${payload.size}\r\n" +
                "Connection: close\r\n\r\n",
        )
        out.write(payload)
        out.flush()
    }

    private fun writeRedirect(out: OutputStream, location: String) {
        writeHeaders(
            out,
            "HTTP/1.1 302 Found\r\n" +
                "Location: $location\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n",
        )
    }

    private fun writeChunked(out: OutputStream, payload: ByteArray) {
        writeHeaders(
            out,
            "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/octet-stream\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "Connection: close\r\n\r\n",
        )
        out.write("${payload.size.toString(16)}\r\n".toByteArray(Charsets.US_ASCII))
        out.write(payload)
        out.write("\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    /**
     * 测试用最小 HTTP/1.1 服务（仅支持 GET、按路径匹配、`Connection: close`）。
     * 不依赖 `com.sun.net.httpserver`（Android 单元测试编译类路径不含该模块）。
     */
    private class LocalHttpServer : AutoCloseable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newCachedThreadPool()
        private val routes = ConcurrentHashMap<String, (Socket, OutputStream) -> Unit>()
        private val clients = ConcurrentHashMap.newKeySet<Socket>()

        @Volatile
        private var running = true

        val baseUrl: String get() = "http://127.0.0.1:${serverSocket.localPort}"

        fun route(path: String, handler: (Socket, OutputStream) -> Unit) {
            routes[path] = handler
        }

        fun start() {
            executor.execute {
                while (running) {
                    val socket = try {
                        serverSocket.accept()
                    } catch (e: IOException) {
                        break
                    }
                    clients += socket
                    executor.execute {
                        try {
                            val input = BufferedInputStream(socket.getInputStream())
                            val requestLine = readLine(input) ?: return@execute
                            val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"
                            // 丢弃请求头（GET 无请求体）。
                            while (true) {
                                val line = readLine(input) ?: break
                                if (line.isEmpty()) break
                            }
                            val output = socket.getOutputStream()
                            val handler = routes[path]
                            if (handler != null) {
                                handler(socket, output)
                            } else {
                                output.write(
                                    "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                        .toByteArray(Charsets.US_ASCII),
                                )
                                output.flush()
                            }
                        } catch (t: Throwable) {
                            // 客户端提前断开/测试收尾关闭套接字均属预期。
                        } finally {
                            clients -= socket
                            runCatching { socket.close() }
                        }
                    }
                }
            }
        }

        override fun close() {
            running = false
            runCatching { serverSocket.close() }
            clients.toList().forEach { runCatching { it.close() } }
            executor.shutdownNow()
        }

        private fun readLine(input: InputStream): String? {
            val bytes = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (bytes.size() == 0) null else bytes.toString(Charsets.US_ASCII.name())
                if (b == '\n'.code) break
                if (b != '\r'.code) bytes.write(b)
            }
            return bytes.toString(Charsets.US_ASCII.name())
        }
    }

    private suspend fun expectUpdateException(expectedMessage: String, block: suspend () -> Unit) {
        try {
            block()
            fail("expected UpdateException: $expectedMessage")
        } catch (e: UpdateException) {
            assertEquals(expectedMessage, e.message)
        }
    }
}
