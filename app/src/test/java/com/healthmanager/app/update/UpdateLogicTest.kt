package com.healthmanager.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * [UpdateLogic] 纯逻辑 JVM 单元测试（PRD v1.4 第 4、9.1 节）。
 *
 * 覆盖：版本清理/解析/数值比较、Release JSON 结构解析与完整检查结果、draft/prerelease、
 * 安装包通道选择（精确名/唯一回退/多命中/跨通道）、SHA256SUMS 与 digest 校验和、
 * URL 白名单（下载、重定向、发布页回退）、Markdown 纯文本摘要与 1200 字符截断、
 * 字节/时间格式化、HTTP 状态码映射与用户文案核对。
 *
 * 测试不依赖 Android 框架，也不访问网络；发布时间的断言使用显式时区或与
 * [UpdateLogic.formatPublishedAt] 的默认时区结果对照，避免运行机器时区影响。
 */
class UpdateLogicTest {

    // ---------------------------------------------------------------------
    // 版本清理与比较
    // ---------------------------------------------------------------------

    @Test
    fun channelFor_mapsBuildTypes() {
        assertEquals(UpdateChannel.RELEASE, UpdateLogic.channelFor(isDebug = false))
        assertEquals(UpdateChannel.DEBUG, UpdateLogic.channelFor(isDebug = true))
    }

    @Test
    fun currentVersionFor_stripsDebugSuffixAndTrims() {
        assertEquals("1.2.0", UpdateLogic.currentVersionFor("1.2.0-debug"))
        assertEquals("1.1.2", UpdateLogic.currentVersionFor(" 1.1.2-debug "))
        assertEquals("1.1.2", UpdateLogic.currentVersionFor("1.1.2"))
        assertEquals("1.2.0-debug", UpdateLogic.currentVersionFor("1.2.0-debug-debug"))
    }

    @Test
    fun cleanVersion_stripsOptionalLeadingV() {
        assertEquals("1.2.0", UpdateLogic.cleanVersion("v1.2.0"))
        assertEquals("1.2.0", UpdateLogic.cleanVersion("V1.2.0"))
        assertEquals("1.2.0", UpdateLogic.cleanVersion("  v1.2.0  "))
        assertEquals("1.2.0", UpdateLogic.cleanVersion("1.2.0"))
        assertEquals("v1.2.0", UpdateLogic.cleanVersion("vv1.2.0"))
    }

    @Test
    fun parseVersion_acceptsThreeNumericSegments() {
        assertEquals(Triple(1, 2, 0), UpdateLogic.parseVersion("1.2.0"))
        assertEquals(Triple(1, 2, 0), UpdateLogic.parseVersion("v1.2.0"))
        assertEquals(Triple(2, 10, 3), UpdateLogic.parseVersion("V2.10.3"))
        assertEquals(Triple(0, 0, 0), UpdateLogic.parseVersion("0.0.0"))
        assertEquals(Triple(12, 0, 5), UpdateLogic.parseVersion(" 12.0.5 "))
    }

    @Test
    fun parseVersion_rejectsUnsupportedFormats() {
        assertNull(UpdateLogic.parseVersion("1.2"))
        assertNull(UpdateLogic.parseVersion("1.2.0-beta"))
        assertNull(UpdateLogic.parseVersion("1.2.0-debug"))
        assertNull(UpdateLogic.parseVersion("1.2.0.1"))
        assertNull(UpdateLogic.parseVersion("v1.2"))
        assertNull(UpdateLogic.parseVersion("abc"))
        assertNull(UpdateLogic.parseVersion(""))
        assertNull(UpdateLogic.parseVersion("v"))
        assertNull(UpdateLogic.parseVersion("1.2.x"))
        assertNull(UpdateLogic.parseVersion("2026-12-28"))
        assertNull(UpdateLogic.parseVersion("VV1.2.0"))
        assertNull(UpdateLogic.parseVersion("99999999999.0.0"))
    }

    @Test
    fun compareVersions_latestNewer_returnsNewer() {
        assertEquals(
            VersionComparison.Newer(current = "1.1.2", latest = "1.2.0"),
            UpdateLogic.compareVersions("1.1.2", "v1.2.0"),
        )
    }

    @Test
    fun compareVersions_equal_isUpToDate() {
        assertEquals(
            VersionComparison.UpToDate(current = "1.2.0", latest = "1.2.0", currentIsHigher = false),
            UpdateLogic.compareVersions("1.2.0", "v1.2.0"),
        )
        assertEquals(
            VersionComparison.UpToDate(current = "1.2.0", latest = "1.2.0", currentIsHigher = false),
            UpdateLogic.compareVersions("1.2.0", "1.2.0"),
        )
    }

    @Test
    fun compareVersions_currentHigher_isUpToDateWithHigherFlag() {
        assertEquals(
            VersionComparison.UpToDate(current = "1.3.0", latest = "1.2.0", currentIsHigher = true),
            UpdateLogic.compareVersions("1.3.0", "v1.2.0"),
        )
    }

    @Test
    fun compareVersions_comparesNumericallyNotAsText() {
        assertEquals(
            VersionComparison.Newer("1.2.9", "1.2.10"),
            UpdateLogic.compareVersions("1.2.9", "v1.2.10"),
        )
        assertEquals(
            VersionComparison.UpToDate("1.2.10", "1.2.9", currentIsHigher = true),
            UpdateLogic.compareVersions("1.2.10", "v1.2.9"),
        )
        assertEquals(
            VersionComparison.Newer("1.9.9", "1.10.0"),
            UpdateLogic.compareVersions("1.9.9", "v1.10.0"),
        )
    }

    @Test
    fun compareVersions_debugCurrentVersionIsCleaned() {
        assertEquals(
            VersionComparison.UpToDate("1.2.0", "1.2.0", currentIsHigher = false),
            UpdateLogic.compareVersions("1.2.0-debug", "v1.2.0"),
        )
        assertEquals(
            VersionComparison.Newer("1.1.2", "1.2.0"),
            UpdateLogic.compareVersions(" 1.1.2-debug ", "v1.2.0"),
        )
    }

    @Test
    fun compareVersions_invalidVersion_returnsInvalidWithMessage() {
        val expected = VersionComparison.Invalid("无法识别最新版本号，请前往发布页查看")
        assertEquals(expected, UpdateLogic.compareVersions("1.1.2", "v1.2"))
        assertEquals(expected, UpdateLogic.compareVersions("1.1.2", "1.2.0-beta"))
        assertEquals(expected, UpdateLogic.compareVersions("1.1.2", "abc"))
        assertEquals(expected, UpdateLogic.compareVersions("1.1.2", "v1.2.0.1"))
        assertEquals(expected, UpdateLogic.compareVersions("abc", "v1.2.0"))
        assertEquals(expected, UpdateLogic.compareVersions("1.1", "v1.2.0"))
        assertEquals(expected, UpdateLogic.compareVersions("", "v1.2.0"))
    }

    // ---------------------------------------------------------------------
    // Release JSON 结构解析
    // ---------------------------------------------------------------------

    @Test
    fun parseReleaseEnvelope_parsesRealisticFixture() {
        val env = UpdateLogic.parseReleaseEnvelope(releaseJson(), UpdateChannel.RELEASE)
        assertNotNull(env)
        env!!
        assertEquals("v1.2.0", env.tagName)
        assertEquals("1.2.0", env.versionName)
        assertFalse(env.draftOrPrerelease)
        assertEquals(3, env.assets.size)
        assertEquals(listOf(RELEASE_ASSET, DEBUG_ASSET, CHECKSUMS_ASSET), env.assets.map { it.name })
        assertEquals(CHECKSUMS_ASSET, env.checksumsAsset?.name)
        assertEquals(CHECKSUMS_SIZE, env.checksumsAsset?.sizeBytes)
        assertTrue(UpdateLogic.isUsableChecksumsAsset(env.checksumsAsset))
        assertEquals(RELEASE_ASSET, env.selectedAsset?.name)
        assertEquals(RELEASE_URL, env.selectedAsset?.downloadUrl)
        assertEquals(ASSET_SIZE, env.selectedAsset?.sizeBytes)
        assertEquals(RELEASE_SHA, env.selectedAsset?.sha256Digest)

        val debugEnv = UpdateLogic.parseReleaseEnvelope(releaseJson(), UpdateChannel.DEBUG)
        assertNotNull(debugEnv)
        assertEquals(DEBUG_ASSET, debugEnv?.selectedAsset?.name)
        assertEquals(DEBUG_URL, debugEnv?.selectedAsset?.downloadUrl)
        assertEquals(DEBUG_SIZE, debugEnv?.selectedAsset?.sizeBytes)
        assertEquals(DEBUG_SHA, debugEnv?.selectedAsset?.sha256Digest)
    }

    @Test
    fun parseReleaseEnvelope_parsesAssetsAndDigestFormats() {
        val rawAssets = listOf(
            assetJson(name = RELEASE_ASSET, size = 100L, url = RELEASE_URL, digest = "sha256:$RELEASE_SHA"),
            assetJson(name = DEBUG_ASSET, size = 100L, url = DEBUG_URL, digest = "sha256:${RELEASE_SHA.uppercase()}"),
            assetJson(name = "other.apk", size = 100L, url = RELEASE_URL, digest = "sha512:$RELEASE_SHA"),
            assetJson(name = "bad-digest.apk", size = 100L, url = RELEASE_URL, digest = "sha256:abc"),
            assetJson(name = "no-digest.apk", size = 100L, url = RELEASE_URL, digest = null),
            """{"name":"   ","size":10,"browser_download_url":"$RELEASE_URL"}""",
            assetJson(name = "str-size.apk", size = 100L, url = RELEASE_URL, digest = null, rawSize = "\"100\""),
            assetJson(name = "no-url.apk", size = 100L, url = RELEASE_URL, digest = null, urlFieldPresent = false),
            """{"name":"missing-size.apk","browser_download_url":"$RELEASE_URL"}""",
            "\"not-an-object\"",
            "null",
            """{"size":1}""",
        )
        val env = UpdateLogic.parseReleaseEnvelope(
            releaseJson(assetsJson = "[" + rawAssets.joinToString(",") + "]"),
            UpdateChannel.RELEASE,
        )
        assertNotNull(env)
        env!!
        assertEquals(
            listOf(
                RELEASE_ASSET,
                DEBUG_ASSET,
                "other.apk",
                "bad-digest.apk",
                "no-digest.apk",
                "str-size.apk",
                "no-url.apk",
                "missing-size.apk",
            ),
            env.assets.map { it.name },
        )
        // 大写十六进制 digest 统一为小写。
        assertEquals(RELEASE_SHA, env.assets[0].sha256Digest)
        assertEquals(RELEASE_SHA, env.assets[1].sha256Digest)
        // 非 sha256、长度不符或格式不符的 digest 一律忽略。
        assertNull(env.assets[2].sha256Digest)
        assertNull(env.assets[3].sha256Digest)
        assertNull(env.assets[4].sha256Digest)
        // 字符串形式的 size 按非数字处理为 0；缺失 size 同样为 0；缺失 URL 为空串。
        assertEquals(0L, env.assets[5].sizeBytes)
        assertEquals("", env.assets[6].downloadUrl)
        assertEquals(0L, env.assets[7].sizeBytes)
        // 名称空白的条目被跳过；全部合法资产均保留（即使 URL/size 非法）。
        assertNull(env.checksumsAsset)
        assertFalse(UpdateLogic.isUsableChecksumsAsset(null))
        assertEquals(RELEASE_ASSET, env.selectedAsset?.name)
    }

    @Test
    fun parseReleaseEnvelope_ignoresUnknownFieldsAndRejectsMalformedPayloads() {
        val assetWithExtras =
            """{"name":"$RELEASE_ASSET","size":$ASSET_SIZE,"browser_download_url":"$RELEASE_URL","digest":"sha256:$RELEASE_SHA","uploader":{"login":"x"},"extra":true}"""
        val env = UpdateLogic.parseReleaseEnvelope(
            releaseJson(
                assetsJson = "[$assetWithExtras]",
                extraFields = "\"id\":123,\"author\":{\"login\":\"ysheng777\"},\"target_commitish\":\"main\"",
            ),
            UpdateChannel.RELEASE,
        )
        assertNotNull(env)
        assertEquals(RELEASE_ASSET, env?.selectedAsset?.name)

        val malformed = listOf(
            "",
            "not json",
            "[]",
            "null",
            "{}",
            """{"tag_name":"v1.2.0"}""",
            """{"tag_name":"v1.2.0","assets":{}}""",
            """{"tag_name":"v1.2.0","assets":null}""",
            """{"tag_name":"v1.2.0","assets":"oops"}""",
            """{"assets":[]}""",
            """{"tag_name":123,"assets":[]}""",
            """{"tag_name":"   ","assets":[]}""",
        )
        for (payload in malformed) {
            assertNull("payload should be rejected: $payload", UpdateLogic.parseReleaseEnvelope(payload, UpdateChannel.RELEASE))
        }

        // 结构合法但 assets 为空：返回 envelope，selectedAsset 为 null。
        val empty = UpdateLogic.parseReleaseEnvelope("""{"tag_name":"v1.2.0","assets":[]}""", UpdateChannel.RELEASE)
        assertNotNull(empty)
        empty!!
        assertTrue(empty.assets.isEmpty())
        assertNull(empty.selectedAsset)
        assertNull(empty.checksumsAsset)

        // 版本号非法不属于结构错误：envelope 仍返回，由 parseLatestRelease 统一报错。
        val invalidVersion = UpdateLogic.parseReleaseEnvelope(releaseJson(tag = "v1.2"), UpdateChannel.RELEASE)
        assertNotNull(invalidVersion)
        assertEquals("v1.2", invalidVersion!!.tagName)
        assertEquals("1.2", invalidVersion.versionName)
    }

    // ---------------------------------------------------------------------
    // 完整检查结果（parseLatestRelease）
    // ---------------------------------------------------------------------

    @Test
    fun parseLatestRelease_availableWithBothChecksumSources() {
        val outcome = UpdateLogic.parseLatestRelease(releaseJson(), checksumsText(), "1.1.2", UpdateChannel.RELEASE)
        val available = asAvailable(outcome)
        assertEquals(RELEASE_ASSET, available.asset.name)
        assertEquals(ASSET_SIZE, available.asset.sizeBytes)
        assertEquals(RELEASE_URL, available.asset.downloadUrl)
        assertEquals("sha256:$RELEASE_SHA", "sha256:${available.asset.sha256Digest}")
        assertEquals(RELEASE_SHA, available.expectedSha256)
        // SHA256SUMS.txt 与 digest 一致时采用小写期望值。
        assertEquals(RELEASE_SHA, available.release.assets.first().sha256Digest)

        assertEquals("v1.2.0", available.release.tagName)
        assertEquals("1.2.0", available.release.versionName)
        assertEquals("健康管理 V1.2.0", available.release.title)
        assertEquals(EXPECTED_EXCERPT, available.release.notesExcerpt)
        assertEquals(RELEASE_PAGE_URL, available.release.releasePageUrl)
        assertEquals(
            UpdateLogic.formatPublishedAt("2026-12-28T02:00:00Z"),
            available.release.publishedAt,
        )
        assertEquals(
            listOf(RELEASE_ASSET, DEBUG_ASSET, CHECKSUMS_ASSET),
            available.release.assets.map { it.name },
        )
        assertEquals(3, available.release.assets.size)
    }

    @Test
    fun parseLatestRelease_availableForDebugChannel() {
        val available = asAvailable(
            UpdateLogic.parseLatestRelease(releaseJson(), checksumsText(), "1.1.2-debug", UpdateChannel.DEBUG),
        )
        assertEquals(DEBUG_ASSET, available.asset.name)
        assertEquals(DEBUG_URL, available.asset.downloadUrl)
        assertEquals(DEBUG_SIZE, available.asset.sizeBytes)
        assertEquals(DEBUG_SHA, available.expectedSha256)
        assertEquals("1.2.0", available.release.versionName)
    }

    @Test
    fun parseLatestRelease_usesDigestWhenChecksumsTextIsNull() {
        // SHA256SUMS.txt 不存在或下载失败时传 null：只要 digest 可用即可继续（PRD 4.4 第 5 条）。
        val release = asAvailable(
            UpdateLogic.parseLatestRelease(releaseJson(), null, "1.1.2", UpdateChannel.RELEASE),
        )
        assertEquals(RELEASE_SHA, release.expectedSha256)
        assertEquals(RELEASE_ASSET, release.asset.name)

        val debug = asAvailable(
            UpdateLogic.parseLatestRelease(releaseJson(), null, "1.1.2", UpdateChannel.DEBUG),
        )
        assertEquals(DEBUG_SHA, debug.expectedSha256)
        assertEquals(DEBUG_ASSET, debug.asset.name)
    }

    @Test
    fun parseLatestRelease_draftOrPrerelease_failsAsNoRelease() {
        val draftEnv = UpdateLogic.parseReleaseEnvelope(releaseJson(draft = true), UpdateChannel.RELEASE)
        assertNotNull(draftEnv)
        assertTrue(draftEnv?.draftOrPrerelease == true)
        val preEnv = UpdateLogic.parseReleaseEnvelope(releaseJson(prerelease = true), UpdateChannel.RELEASE)
        assertNotNull(preEnv)
        assertTrue(preEnv?.draftOrPrerelease == true)

        val draft = asFailed(
            UpdateLogic.parseLatestRelease(releaseJson(draft = true), checksumsText(), "1.1.2", UpdateChannel.RELEASE),
        )
        assertEquals("未找到正式发布版本", draft.message)
        assertEquals(UpdateLogic.MSG_NO_RELEASE, draft.message)

        val prerelease = asFailed(
            UpdateLogic.parseLatestRelease(releaseJson(prerelease = true), checksumsText(), "1.1.2", UpdateChannel.RELEASE),
        )
        assertEquals(UpdateLogic.MSG_NO_RELEASE, prerelease.message)

        // 预发布 / draft 不要求校验和文本。
        val noChecksums = asFailed(
            UpdateLogic.parseLatestRelease(releaseJson(draft = true), null, "1.1.2", UpdateChannel.RELEASE),
        )
        assertEquals(UpdateLogic.MSG_NO_RELEASE, noChecksums.message)

        // 即使 draft / prerelease 响应缺失 assets 或 assets 不是数组，也按「未找到正式发布版本」处理。
        val minimalDraft = asFailed(
            UpdateLogic.parseLatestRelease("""{"tag_name":"v1.2.0","draft":true}""", null, "1.1.2", UpdateChannel.RELEASE),
        )
        assertEquals(UpdateLogic.MSG_NO_RELEASE, minimalDraft.message)
        val minimalPrerelease = asFailed(
            UpdateLogic.parseLatestRelease(
                """{"tag_name":"v1.2.0","prerelease":true,"assets":{}}""",
                null,
                "1.1.2",
                UpdateChannel.RELEASE,
            ),
        )
        assertEquals(UpdateLogic.MSG_NO_RELEASE, minimalPrerelease.message)
        val minimalDraftEnv = UpdateLogic.parseReleaseEnvelope("""{"tag_name":"v1.2.0","draft":true}""", UpdateChannel.RELEASE)
        assertNotNull(minimalDraftEnv)
        assertTrue(minimalDraftEnv!!.draftOrPrerelease)
        assertTrue(minimalDraftEnv.assets.isEmpty())
    }

    @Test
    fun parseLatestRelease_malformedPayload_failsWithGenericMessage() {
        val malformed = listOf(
            "",
            "not json",
            "[]",
            "null",
            """{"assets":[]}""",
            """{"tag_name":123,"assets":[]}""",
            """{"tag_name":"   ","assets":[]}""",
            """{"tag_name":"v1.2.0"}""",
            """{"tag_name":"v1.2.0","assets":{}}""",
            """{"tag_name":"v1.2.0","assets":null}""",
        )
        for (payload in malformed) {
            val failed = asFailed(
                UpdateLogic.parseLatestRelease(payload, checksumsText(), "1.1.2", UpdateChannel.RELEASE),
            )
            assertEquals("payload: $payload", "检查更新失败，请稍后重试或前往发布页查看", failed.message)
            assertEquals("payload: $payload", UpdateLogic.MSG_UPDATE_FAILED, failed.message)
        }
    }

    @Test
    fun parseLatestRelease_invalidCurrentOrLatestVersion_failsWithVersionMessage() {
        val expected = "无法识别最新版本号，请前往发布页查看"
        val invalidLatestTags = listOf("v1.2", "1.2.0-beta", "abc", "v1.2.0.1", "2026-12-28", "v")
        for (tag in invalidLatestTags) {
            val failed = asFailed(
                UpdateLogic.parseLatestRelease(releaseJson(tag = tag), checksumsText(), "1.1.2", UpdateChannel.RELEASE),
            )
            assertEquals("tag: $tag", expected, failed.message)
        }
        val invalidCurrentVersions = listOf("abc", "1.1", "1.1.2-beta", "1.1.2.0", "")
        for (current in invalidCurrentVersions) {
            val failed = asFailed(
                UpdateLogic.parseLatestRelease(releaseJson(), checksumsText(), current, UpdateChannel.RELEASE),
            )
            assertEquals("current: $current", expected, failed.message)
            assertEquals(UpdateLogic.MSG_INVALID_VERSION, failed.message)
        }
    }

    @Test
    fun parseLatestRelease_upToDateAndCurrentHigher() {
        val same = UpdateLogic.parseLatestRelease(releaseJson(), checksumsText(), "1.2.0", UpdateChannel.RELEASE)
        assertEquals(UpdateCheckOutcome.UpToDate("1.2.0", "1.2.0", currentIsHigher = false), same)

        // Debug 1.2.0 与 Latest v1.2.0 视为已是最新。
        val sameDebug = UpdateLogic.parseLatestRelease(releaseJson(), null, "1.2.0-debug", UpdateChannel.DEBUG)
        assertEquals(UpdateCheckOutcome.UpToDate("1.2.0", "1.2.0", currentIsHigher = false), sameDebug)

        val higher = UpdateLogic.parseLatestRelease(releaseJson(), checksumsText(), "1.3.0", UpdateChannel.RELEASE)
        assertEquals(UpdateCheckOutcome.UpToDate("1.3.0", "1.2.0", currentIsHigher = true), higher)

        // 数值比较：当前 1.2.10 高于最新 1.2.9。
        val numeric = UpdateLogic.parseLatestRelease(releaseJson(tag = "v1.2.9"), checksumsText(), "1.2.10", UpdateChannel.RELEASE)
        assertEquals(UpdateCheckOutcome.UpToDate("1.2.10", "1.2.9", currentIsHigher = true), numeric)

        // 已是最新时，即使没有匹配当前通道的安装包或没有任何资产，也不报资产错误。
        val missingAsset = UpdateLogic.parseLatestRelease(
            releaseJson(assetsJson = defaultAssetsJson(includeRelease = false, includeChecksums = false)),
            null,
            "1.2.0",
            UpdateChannel.RELEASE,
        )
        assertEquals(UpdateCheckOutcome.UpToDate("1.2.0", "1.2.0", currentIsHigher = false), missingAsset)

        val emptyAssets = UpdateLogic.parseLatestRelease(releaseJson(assetsJson = "[]"), null, "1.2.0", UpdateChannel.RELEASE)
        assertEquals(UpdateCheckOutcome.UpToDate("1.2.0", "1.2.0", currentIsHigher = false), emptyAssets)
    }

    @Test
    fun parseLatestRelease_noMatchingAsset_fails() {
        // Release 通道只有 debug 包。
        val onlyDebug = defaultAssetsJson(includeRelease = false, includeChecksums = false)
        assertEquals(
            UpdateLogic.MSG_NO_MATCHING_ASSET,
            asFailed(UpdateLogic.parseLatestRelease(releaseJson(assetsJson = onlyDebug), checksumsText(), "1.1.2", UpdateChannel.RELEASE)).message,
        )
        // Debug 通道只有 release 包。
        val onlyRelease = defaultAssetsJson(includeDebug = false, includeChecksums = false)
        assertEquals(
            UpdateLogic.MSG_NO_MATCHING_ASSET,
            asFailed(UpdateLogic.parseLatestRelease(releaseJson(assetsJson = onlyRelease), checksumsText(), "1.1.2", UpdateChannel.DEBUG)).message,
        )
        // 没有任何资产。
        assertEquals(
            "发布中未找到与当前安装包匹配的安装包",
            asFailed(UpdateLogic.parseLatestRelease(releaseJson(assetsJson = "[]"), checksumsText(), "1.1.2", UpdateChannel.RELEASE)).message,
        )
        // 回退候选有多个：无法确定选哪个。
        val multiFallback = "[" +
            assetJson(name = "HealthRecorder-v1.3.0-release.apk", size = ASSET_SIZE, url = RELEASE_URL, digest = "sha256:$RELEASE_SHA") + "," +
            assetJson(name = "HealthRecorder-v1.4.0-release.apk", size = ASSET_SIZE, url = RELEASE_URL, digest = "sha256:$RELEASE_SHA") +
            "]"
        assertEquals(
            UpdateLogic.MSG_NO_MATCHING_ASSET,
            asFailed(UpdateLogic.parseLatestRelease(releaseJson(assetsJson = multiFallback), checksumsText(), "1.1.2", UpdateChannel.RELEASE)).message,
        )
        // 名称不含 HealthRecorder- 前缀或缺少通道后缀的资产不被选中。
        val nonMatching = "[" +
            assetJson(name = "Other-v1.2.0-release.apk", size = ASSET_SIZE, url = RELEASE_URL, digest = "sha256:$RELEASE_SHA") + "," +
            assetJson(name = "HealthRecorder-v1.2.0.apk", size = ASSET_SIZE, url = RELEASE_URL, digest = "sha256:$RELEASE_SHA") +
            "]"
        assertEquals(
            UpdateLogic.MSG_NO_MATCHING_ASSET,
            asFailed(UpdateLogic.parseLatestRelease(releaseJson(assetsJson = nonMatching), checksumsText(), "1.1.2", UpdateChannel.RELEASE)).message,
        )
    }

    @Test
    fun parseLatestRelease_invalidAssetUrlOrSize_failsAsBadAsset() {
        val badUrls = listOf(
            "http://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/HealthRecorder-v1.2.0-release.apk",
            "https://evil.example/HealthRecorder-v1.2.0-release.apk",
            "https://github.com.evil.example/HealthRecorder-v1.2.0-release.apk",
            "https://user:pass@github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/HealthRecorder-v1.2.0-release.apk",
            "https://github.com:8443/ysheng777/HealthRecorder/releases/download/v1.2.0/HealthRecorder-v1.2.0-release.apk",
            "",
        )
        for (url in badUrls) {
            val assets = "[" + assetJson(name = RELEASE_ASSET, size = ASSET_SIZE, url = url, digest = null) + "]"
            val failed = asFailed(
                UpdateLogic.parseLatestRelease(releaseJson(assetsJson = assets), null, "1.1.2", UpdateChannel.RELEASE),
            )
            assertEquals("url: $url", "发布中的安装包信息异常，无法下载", failed.message)
            assertEquals("url: $url", UpdateLogic.MSG_BAD_ASSET, failed.message)
        }

        // 缺少 browser_download_url 字段。
        val missingUrlAssets = "[" + assetJson(name = RELEASE_ASSET, size = ASSET_SIZE, url = RELEASE_URL, digest = null, urlFieldPresent = false) + "]"
        assertEquals(
            UpdateLogic.MSG_BAD_ASSET,
            asFailed(UpdateLogic.parseLatestRelease(releaseJson(assetsJson = missingUrlAssets), null, "1.1.2", UpdateChannel.RELEASE)).message,
        )

        // size 为 0、负数或超过 100 MiB。
        for (size in listOf(0L, -1L, UpdateConstants.MAX_APK_BYTES + 1)) {
            val assets = "[" + assetJson(name = RELEASE_ASSET, size = size, url = RELEASE_URL, digest = null) + "]"
            val failed = asFailed(
                UpdateLogic.parseLatestRelease(releaseJson(assetsJson = assets), null, "1.1.2", UpdateChannel.RELEASE),
            )
            assertEquals("size: $size", UpdateLogic.MSG_BAD_ASSET, failed.message)
        }
    }

    @Test
    fun parseLatestRelease_assetSizeBoundaries() {
        // 100 MiB 整与 1 字节均合法；100 MiB + 1、0 非法。
        val validSizes = listOf(1L, UpdateConstants.MAX_APK_BYTES - 1, UpdateConstants.MAX_APK_BYTES)
        for (size in validSizes) {
            val assets = "[" + assetJson(name = RELEASE_ASSET, size = size, url = RELEASE_URL, digest = "sha256:$RELEASE_SHA") + "]"
            val available = asAvailable(
                UpdateLogic.parseLatestRelease(releaseJson(assetsJson = assets), null, "1.1.2", UpdateChannel.RELEASE),
            )
            assertEquals(size, available.asset.sizeBytes)
        }
        val invalidSizes = listOf(0L, UpdateConstants.MAX_APK_BYTES + 1)
        for (size in invalidSizes) {
            val assets = "[" + assetJson(name = RELEASE_ASSET, size = size, url = RELEASE_URL, digest = "sha256:$RELEASE_SHA") + "]"
            assertEquals(
                "size: $size",
                UpdateLogic.MSG_BAD_ASSET,
                asFailed(UpdateLogic.parseLatestRelease(releaseJson(assetsJson = assets), null, "1.1.2", UpdateChannel.RELEASE)).message,
            )
        }
    }

    @Test
    fun parseLatestRelease_shaFileOnlyChecksumIsUsed() {
        // 资产无 digest，SHA256SUMS.txt 有条目：使用 SHA 文件哈希。
        val assets = defaultAssetsJson(releaseDigest = null)
        val available = asAvailable(
            UpdateLogic.parseLatestRelease(releaseJson(assetsJson = assets), checksumsText(), "1.1.2", UpdateChannel.RELEASE),
        )
        assertEquals(RELEASE_SHA, available.expectedSha256)
    }

    @Test
    fun parseLatestRelease_digestOnlyWhenShaFileLacksEntry() {
        // SHA256SUMS.txt 中无当前资产条目（或文件内容不完整）：回退到 digest。
        val available = asAvailable(
            UpdateLogic.parseLatestRelease(
                releaseJson(),
                checksumsText(includeRelease = false),
                "1.1.2",
                UpdateChannel.RELEASE,
            ),
        )
        assertEquals(RELEASE_SHA, available.expectedSha256)
    }

    @Test
    fun parseLatestRelease_emptyChecksumsTextFallsBackToDigest() {
        val available = asAvailable(
            UpdateLogic.parseLatestRelease(releaseJson(), "", "1.1.2", UpdateChannel.RELEASE),
        )
        assertEquals(RELEASE_SHA, available.expectedSha256)
    }

    @Test
    fun parseLatestRelease_checksumsMismatch_fails() {
        // SHA 文件条目（OTHER_SHA）与 digest（RELEASE_SHA）都存在但不同 → 取消下载。
        val failed = asFailed(
            UpdateLogic.parseLatestRelease(
                releaseJson(),
                checksumsText(releaseHash = OTHER_SHA),
                "1.1.2",
                UpdateChannel.RELEASE,
            ),
        )
        assertEquals("发布校验信息不一致，已取消下载", failed.message)
        assertEquals(UpdateLogic.MSG_CHECKSUM_MISMATCH, failed.message)
    }

    @Test
    fun parseLatestRelease_checksumsMissing_fails() {
        val noDigestAssets = defaultAssetsJson(releaseDigest = null)

        // 既无 SHA 文件文本，也无 digest。
        assertEquals(
            UpdateLogic.MSG_CHECKSUM_MISSING,
            asFailed(UpdateLogic.parseLatestRelease(releaseJson(assetsJson = noDigestAssets), null, "1.1.2", UpdateChannel.RELEASE)).message,
        )
        // 有 SHA 文件文本但没有当前资产条目，且无 digest。
        assertEquals(
            UpdateLogic.MSG_CHECKSUM_MISSING,
            asFailed(
                UpdateLogic.parseLatestRelease(
                    releaseJson(assetsJson = noDigestAssets),
                    checksumsText(includeRelease = false),
                    "1.1.2",
                    UpdateChannel.RELEASE,
                ),
            ).message,
        )
        // 空文本且无 digest。
        assertEquals(
            "发布缺少校验信息，无法安全安装",
            asFailed(UpdateLogic.parseLatestRelease(releaseJson(assetsJson = noDigestAssets), "", "1.1.2", UpdateChannel.RELEASE)).message,
        )
    }

    @Test
    fun parseLatestRelease_uppercaseShaLineAndDigestMatch() {
        // 十六进制大小写不同但值相同：视为一致，输出小写。
        val assets = defaultAssetsJson(releaseDigest = "sha256:${RELEASE_SHA.uppercase()}")
        val text = checksumsText(releaseHash = RELEASE_SHA.uppercase())
        val available = asAvailable(
            UpdateLogic.parseLatestRelease(releaseJson(assetsJson = assets), text, "1.1.2", UpdateChannel.RELEASE),
        )
        assertEquals(RELEASE_SHA, available.expectedSha256)
        assertEquals(RELEASE_SHA, available.asset.sha256Digest)
    }

    @Test
    fun parseLatestRelease_usesFallbackChannelAsset() {
        // 精确名称不存在时，唯一命中当前通道的 HealthRecorder-*.apk 回退可用。
        val fallbackName = "HealthRecorder-latest-release.apk"
        val fallbackUrl = "https://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/HealthRecorder-latest-release.apk"
        val assets = "[" + assetJson(name = fallbackName, size = ASSET_SIZE, url = fallbackUrl, digest = "sha256:$RELEASE_SHA") + "]"
        val available = asAvailable(
            UpdateLogic.parseLatestRelease(releaseJson(assetsJson = assets), null, "1.1.2", UpdateChannel.RELEASE),
        )
        assertEquals(fallbackName, available.asset.name)
        assertEquals(fallbackUrl, available.asset.downloadUrl)
        assertEquals(RELEASE_SHA, available.expectedSha256)
    }

    @Test
    fun parseLatestRelease_buildsReleaseMetadataWithFallbacks() {
        // 标题：name 为空白时回退 tag_name；非法 html_url 回退 releases/latest；发布时间解析失败保留原串。
        val fallback = asAvailable(
            UpdateLogic.parseLatestRelease(
                releaseJson(
                    name = "   ",
                    htmlUrl = "https://evil.example/ysheng777/HealthRecorder/releases/tag/v1.2.0",
                    publishedAt = "not-a-date",
                ),
                checksumsText(),
                "1.1.2",
                UpdateChannel.RELEASE,
            ),
        )
        assertEquals("v1.2.0", fallback.release.title)
        assertEquals(UpdateConstants.RELEASES_LATEST_URL, fallback.release.releasePageUrl)
        assertEquals("not-a-date", fallback.release.publishedAt)
        assertEquals(EXPECTED_EXCERPT, fallback.release.notesExcerpt)

        // 其他仓库的 html_url 同样回退；缺失 name / html_url / published_at 时分别回退 tag / 默认地址 / null。
        val otherRepo = asAvailable(
            UpdateLogic.parseLatestRelease(
                releaseJson(htmlUrl = "https://github.com/other/HealthRecorder/releases/tag/v1.2.0"),
                checksumsText(),
                "1.1.2",
                UpdateChannel.RELEASE,
            ),
        )
        assertEquals(UpdateConstants.RELEASES_LATEST_URL, otherRepo.release.releasePageUrl)

        val missing = asAvailable(
            UpdateLogic.parseLatestRelease(
                releaseJson(name = "  健康管理 V1.2.0  ", htmlUrl = null, publishedAt = null),
                checksumsText(),
                "1.1.2",
                UpdateChannel.RELEASE,
            ),
        )
        assertEquals("健康管理 V1.2.0", missing.release.title)
        assertNull(missing.release.publishedAt)
        assertEquals(UpdateConstants.RELEASES_LATEST_URL, missing.release.releasePageUrl)
    }

    // ---------------------------------------------------------------------
    // 安装包选择（selectUpdateAsset）
    // ---------------------------------------------------------------------

    @Test
    fun selectUpdateAsset_prefersExactNameOverFallback() {
        val tag = "v1.2.0"
        val exact = updateAsset("HealthRecorder-v1.2.0-release.apk")
        val fallback = updateAsset("HealthRecorder-v1.3.0-release.apk")
        val debug = updateAsset("HealthRecorder-v1.2.0-debug.apk")
        val assets = listOf(fallback, exact, debug)
        assertEquals(exact, UpdateLogic.selectUpdateAsset(tag, assets, UpdateChannel.RELEASE))
        assertEquals(debug, UpdateLogic.selectUpdateAsset(tag, assets, UpdateChannel.DEBUG))
    }

    @Test
    fun selectUpdateAsset_fallsBackToUniqueChannelAsset() {
        val releaseFallback = updateAsset("HealthRecorder-v1.3.0-release.apk")
        val debugFallback = updateAsset("HealthRecorder-v1.3.0-debug.apk")
        val assets = listOf(releaseFallback, debugFallback)
        assertEquals(releaseFallback, UpdateLogic.selectUpdateAsset("v1.2.0", assets, UpdateChannel.RELEASE))
        assertEquals(debugFallback, UpdateLogic.selectUpdateAsset("v1.2.0", assets, UpdateChannel.DEBUG))

        // 回退时也严格按通道隔离：只有 debug 资产时 Release 通道不选，反之亦然。
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(debugFallback), UpdateChannel.RELEASE))
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(releaseFallback), UpdateChannel.DEBUG))
    }

    @Test
    fun selectUpdateAsset_multipleFallbackCandidates_returnNull() {
        val releaseA = updateAsset("HealthRecorder-v1.3.0-release.apk")
        val releaseB = updateAsset("HealthRecorder-v1.4.0-release.apk")
        val debug = updateAsset("HealthRecorder-v1.3.0-debug.apk")
        // Release 通道回退命中两个 → null；Debug 通道只有唯一 debug 命中，不受影响。
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(releaseA, releaseB, debug), UpdateChannel.RELEASE))
        assertEquals(debug, UpdateLogic.selectUpdateAsset("v1.2.0", listOf(releaseA, releaseB, debug), UpdateChannel.DEBUG))
    }

    @Test
    fun selectUpdateAsset_noMatchOrCrossChannel_returnsNull() {
        val release = updateAsset("HealthRecorder-v1.2.0-release.apk")
        val debug = updateAsset("HealthRecorder-v1.2.0-debug.apk")
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", emptyList(), UpdateChannel.RELEASE))
        // 严禁跨通道：Release 不选 debug，Debug 不选 release。
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(debug), UpdateChannel.RELEASE))
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(release), UpdateChannel.DEBUG))
        // 非 HealthRecorder- 前缀、大小写不符、扩展名/后缀不符、缺少通道后缀均不选。
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(updateAsset("Other-v1.2.0-release.apk")), UpdateChannel.RELEASE))
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(updateAsset("healthrecorder-v1.2.0-release.apk")), UpdateChannel.RELEASE))
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(updateAsset("HealthRecorder-v1.2.0-release.apk.bak")), UpdateChannel.RELEASE))
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(updateAsset("HealthRecorder-v1.2.0-release.zip")), UpdateChannel.RELEASE))
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(updateAsset("HealthRecorder-v1.2.0.apk")), UpdateChannel.RELEASE))
        assertNull(UpdateLogic.selectUpdateAsset("v1.2.0", listOf(updateAsset("HealthRecorder-v1.2.0.apk")), UpdateChannel.DEBUG))
    }

    // ---------------------------------------------------------------------
    // 校验和解析与合并
    // ---------------------------------------------------------------------

    @Test
    fun parseChecksums_parsesStandardAndBinaryModeLines() {
        val text = listOf(
            "$RELEASE_SHA  $RELEASE_ASSET",
            "$DEBUG_SHA *$DEBUG_ASSET",
            "$OTHER_SHA\tHealthRecorder-v1.1.2-release.apk",
            "${RELEASE_SHA.uppercase()}  HealthRecorder-带 空格 的名称.apk   ",
            "$OTHER_SHA  HealthRecorder-v1.0.1-release.apk",
            "",
            "# comment",
            "$OTHER_SHA  HealthRecorder-v1.1.0-release.apk\r",
        ).joinToString("\n")
        val map = UpdateLogic.parseChecksums(text)
        assertEquals(6, map.size)
        assertEquals(RELEASE_SHA, map[RELEASE_ASSET])
        assertEquals(DEBUG_SHA, map[DEBUG_ASSET])
        assertEquals(OTHER_SHA, map["HealthRecorder-v1.1.2-release.apk"])
        // 文件名保留内部空格、去掉尾部空白；哈希统一小写。
        assertEquals(RELEASE_SHA, map["HealthRecorder-带 空格 的名称.apk"])
        assertEquals(OTHER_SHA, map["HealthRecorder-v1.0.1-release.apk"])
        assertEquals(OTHER_SHA, map["HealthRecorder-v1.1.0-release.apk"])
    }

    @Test
    fun parseChecksums_ignoresInvalidLines() {
        val hash = RELEASE_SHA
        val text = listOf(
            "",
            "   ",
            "# comment line",
            "${hash.take(63)}  short.apk",
            "${hash}00  too-long.apk",
            "${"g".repeat(64)}  non-hex.apk",
            "sha256:$hash  prefixed.apk",
            " $hash  leading-space.apk",
            hash,
            "$hash   ",
            "$hash  *",
            "$hash * ",
            "not a hash  file.apk",
            "SHA256SUMS.txt",
        ).joinToString("\n") + "\r\n"
        val map = UpdateLogic.parseChecksums(text)
        assertTrue("invalid lines should be ignored: $map", map.isEmpty())
        assertTrue(UpdateLogic.parseChecksums("").isEmpty())
    }

    @Test
    fun resolveChecksum_bothSourcesMatch_returnsOk() {
        val asset = updateAsset("app-release.apk", digest = RELEASE_SHA)
        assertEquals(
            ChecksumResolution.Ok(RELEASE_SHA),
            UpdateLogic.resolveChecksum(asset, mapOf("app-release.apk" to RELEASE_SHA)),
        )
    }

    @Test
    fun resolveChecksum_bothSourcesDiffer_returnsMismatch() {
        val asset = updateAsset("app-release.apk", digest = RELEASE_SHA)
        assertEquals(
            ChecksumResolution.Mismatch,
            UpdateLogic.resolveChecksum(asset, mapOf("app-release.apk" to OTHER_SHA)),
        )
    }

    @Test
    fun resolveChecksum_singleSourceOrNone() {
        val withDigest = updateAsset("app-release.apk", digest = RELEASE_SHA)
        val withoutDigest = updateAsset("app-release.apk", digest = null)
        val fileOnly = mapOf("app-release.apk" to DEBUG_SHA)

        // 仅 SHA 文件条目：使用该值。
        assertEquals(ChecksumResolution.Ok(DEBUG_SHA), UpdateLogic.resolveChecksum(withoutDigest, fileOnly))
        // 仅 digest：映射为 null、空映射、无该文件名条目时均使用 digest。
        assertEquals(ChecksumResolution.Ok(RELEASE_SHA), UpdateLogic.resolveChecksum(withDigest, null))
        assertEquals(ChecksumResolution.Ok(RELEASE_SHA), UpdateLogic.resolveChecksum(withDigest, emptyMap()))
        assertEquals(
            ChecksumResolution.Ok(RELEASE_SHA),
            UpdateLogic.resolveChecksum(withDigest, mapOf("other.apk" to DEBUG_SHA)),
        )
        // 两者都没有：映射为 null、空映射、或映射中无该文件名条目。
        assertEquals(ChecksumResolution.Missing, UpdateLogic.resolveChecksum(withoutDigest, null))
        assertEquals(ChecksumResolution.Missing, UpdateLogic.resolveChecksum(withoutDigest, emptyMap()))
        assertEquals(
            ChecksumResolution.Missing,
            UpdateLogic.resolveChecksum(withoutDigest, mapOf("other.apk" to DEBUG_SHA)),
        )
    }

    @Test
    fun resolveChecksum_isCaseInsensitiveAndTreatsBlankAsAbsent() {
        val upperDigest = updateAsset("app-release.apk", digest = RELEASE_SHA.uppercase())
        assertEquals(
            ChecksumResolution.Ok(RELEASE_SHA),
            UpdateLogic.resolveChecksum(upperDigest, mapOf("app-release.apk" to RELEASE_SHA)),
        )
        val lowerDigest = updateAsset("app-release.apk", digest = RELEASE_SHA)
        assertEquals(
            ChecksumResolution.Ok(RELEASE_SHA),
            UpdateLogic.resolveChecksum(lowerDigest, mapOf("app-release.apk" to RELEASE_SHA.uppercase())),
        )
        val blankDigest = updateAsset("app-release.apk", digest = "  ")
        assertEquals(ChecksumResolution.Missing, UpdateLogic.resolveChecksum(blankDigest, null))
    }

    // ---------------------------------------------------------------------
    // URL 白名单
    // ---------------------------------------------------------------------

    @Test
    fun validateDownloadUrl_allowsWhitelistedHttpsHosts() {
        assertTrue(UpdateLogic.validateDownloadUrl(RELEASE_URL))
        assertTrue(UpdateLogic.validateDownloadUrl(DEBUG_URL))
        assertTrue(UpdateLogic.validateDownloadUrl(CHECKSUMS_URL))
        assertTrue(UpdateLogic.validateDownloadUrl("https://api.github.com/repos/ysheng777/HealthRecorder/releases/latest"))
        assertTrue(
            UpdateLogic.validateDownloadUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-2e65be/123?X-Amz-Signature=abc",
            ),
        )
        assertTrue(UpdateLogic.validateDownloadUrl("https://release-assets.githubusercontent.com/foo/bar?x=1"))
        assertTrue(
            UpdateLogic.validateDownloadUrl(
                "https://github.com:443/ysheng777/HealthRecorder/releases/download/v1.2.0/file.apk",
            ),
        )
        // 主机名大小写不敏感。
        assertTrue(UpdateLogic.validateDownloadUrl("https://GITHUB.COM/ysheng777/HealthRecorder/releases/download/v1.2.0/file.apk"))
        assertTrue(UpdateLogic.validateDownloadUrl("https://github.com/path%20with%20space"))
    }

    @Test
    fun validateDownloadUrl_rejectsUntrustedOrMalformedUrls() {
        val rejected = listOf(
            "",
            "   ",
            "not a url",
            "http://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/file.apk",
            "http://api.github.com/repos/ysheng777/HealthRecorder/releases/latest",
            "ftp://github.com/file.apk",
            "//github.com/file.apk",
            "https://evil.example/file.apk",
            "https://github.com.evil.example/file.apk",
            "https://evilgithub.com/file.apk",
            "https://raw.githubusercontent.com/ysheng777/HealthRecorder/main/x.apk",
            "https://user:pass@github.com/file.apk",
            "https://user@github.com/file.apk",
            "https://@github.com/file.apk",
            "https://github.com@evil.example/file.apk",
            "https://github.com:8443/file.apk",
            " https://github.com/file.apk",
            "https://github.com/file.apk ",
            "https://github.com/file name.apk",
            "https://github.com:abc/file.apk",
            "https:///file.apk",
            "https:github.com/file.apk",
            "javascript:alert(1)",
            "https://github.com\\@evil.example/file.apk",
        )
        for (url in rejected) {
            assertFalse("should reject: $url", UpdateLogic.validateDownloadUrl(url))
        }
    }

    @Test
    fun validateRedirectUrl_usesSameWhitelist() {
        assertTrue(UpdateLogic.validateRedirectUrl("https://objects.githubusercontent.com/abc?sig=1"))
        assertTrue(UpdateLogic.validateRedirectUrl("https://release-assets.githubusercontent.com/abc"))
        assertTrue(
            UpdateLogic.validateRedirectUrl(
                "https://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/HealthRecorder-v1.2.0-release.apk",
            ),
        )
        assertFalse(UpdateLogic.validateRedirectUrl("https://evil.example/abc"))
        assertFalse(UpdateLogic.validateRedirectUrl("http://objects.githubusercontent.com/abc"))
        assertFalse(UpdateLogic.validateRedirectUrl("https://user@objects.githubusercontent.com/abc"))
        assertFalse(UpdateLogic.validateRedirectUrl(""))
        assertFalse(UpdateLogic.validateRedirectUrl("https://github.com:8080/abc"))
    }

    @Test
    fun validateReleasePageUrl_acceptsRepositoryReleasePages() {
        assertEquals(RELEASE_PAGE_URL, UpdateLogic.validateReleasePageUrl(RELEASE_PAGE_URL))
        assertEquals(
            "https://github.com/ysheng777/HealthRecorder/releases/latest",
            UpdateLogic.validateReleasePageUrl("https://github.com/ysheng777/HealthRecorder/releases/latest"),
        )
        assertEquals(
            "https://github.com/ysheng777/HealthRecorder/releases/",
            UpdateLogic.validateReleasePageUrl("https://github.com/ysheng777/HealthRecorder/releases/"),
        )
        assertEquals(
            "https://github.com:443/ysheng777/HealthRecorder/releases/tag/v1.2.0",
            UpdateLogic.validateReleasePageUrl("https://github.com:443/ysheng777/HealthRecorder/releases/tag/v1.2.0"),
        )
        // 主机名大小写不敏感。
        assertEquals(
            "https://GITHUB.COM/ysheng777/HealthRecorder/releases/tag/v1.2.0",
            UpdateLogic.validateReleasePageUrl("https://GITHUB.COM/ysheng777/HealthRecorder/releases/tag/v1.2.0"),
        )
        assertEquals(
            "https://github.com/ysheng777/HealthRecorder/releases/tag/v1.2.0?x=1#notes",
            UpdateLogic.validateReleasePageUrl("https://github.com/ysheng777/HealthRecorder/releases/tag/v1.2.0?x=1#notes"),
        )
        // 下载路径也在 releases/ 前缀下，按规则接受。
        val download = "https://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/HealthRecorder-v1.2.0-release.apk"
        assertEquals(download, UpdateLogic.validateReleasePageUrl(download))
    }

    @Test
    fun validateReleasePageUrl_fallsBackForInvalidUrls() {
        val fallback = UpdateConstants.RELEASES_LATEST_URL
        val invalid = listOf(
            null,
            "",
            "   ",
            "not a url",
            "https://github.com/ysheng777/HealthRecorder/releases",
            "https://github.com/ysheng777/HealthRecorder/releasesX/tag/v1.2.0",
            "https://github.com/ysheng777/HealthRecorder/tags/v1.2.0",
            "https://github.com/other/HealthRecorder/releases/tag/v1.2.0",
            "https://github.com/ysheng777/OtherRepo/releases/tag/v1.2.0",
            "https://evil.example/ysheng777/HealthRecorder/releases/tag/v1.2.0",
            "http://github.com/ysheng777/HealthRecorder/releases/tag/v1.2.0",
            "https://user@github.com/ysheng777/HealthRecorder/releases/tag/v1.2.0",
            "https://github.com:8443/ysheng777/HealthRecorder/releases/tag/v1.2.0",
            "https://github.com/ysheng777/HealthRecorder/releases/tag/v1.2.0 extra",
            " https://github.com/ysheng777/HealthRecorder/releases/tag/v1.2.0 ",
        )
        for (url in invalid) {
            assertEquals("for: $url", fallback, UpdateLogic.validateReleasePageUrl(url))
        }
    }

    // ---------------------------------------------------------------------
    // 更新说明摘要
    // ---------------------------------------------------------------------

    @Test
    fun plainNotesExcerpt_cleansMarkdownIntoPlainText() {
        val body = "## 更新内容\n\n- 新增**应用内检查更新**\n- 修复 `趋势` 显示\n\n\n### 其他\n\n* 子项一\n* 子项二\n\n\n\n结束"
        val expected = "更新内容\n\n• 新增应用内检查更新\n• 修复 趋势 显示\n\n其他\n\n• 子项一\n• 子项二\n\n结束"
        assertEquals(expected, UpdateLogic.plainNotesExcerpt(body))
    }

    @Test
    fun plainNotesExcerpt_handlesIndentedListsCrlfAndBlankRuns() {
        val body = "  ## 标题  \r\n\r\n  - 子项 A\r\n\t* 子项 B\r\n\r\n\r\n正文  \r\n\r\n"
        val expected = "标题\n\n  • 子项 A\n\t• 子项 B\n\n正文"
        assertEquals(expected, UpdateLogic.plainNotesExcerpt(body))
    }

    @Test
    fun plainNotesExcerpt_emptyOrBlank_returnsEmpty() {
        assertEquals("", UpdateLogic.plainNotesExcerpt(""))
        assertEquals("", UpdateLogic.plainNotesExcerpt("   "))
        assertEquals("", UpdateLogic.plainNotesExcerpt("\n\n\n"))
        assertEquals("", UpdateLogic.plainNotesExcerpt("  \n\t\n  "))
        assertEquals("", UpdateLogic.plainNotesExcerpt("## 标题\n\n", maxChars = 0))
    }

    @Test
    fun plainNotesExcerpt_truncatesToMaxCharsWithEllipsis() {
        val longText = "a".repeat(1300)
        val excerpt = UpdateLogic.plainNotesExcerpt(longText)
        assertEquals(UpdateConstants.NOTES_MAX_CHARS, excerpt.length)
        assertEquals("a".repeat(UpdateConstants.NOTES_MAX_CHARS - 1) + "…", excerpt)

        // 恰好 1200 字符不截断。
        val exact = "b".repeat(UpdateConstants.NOTES_MAX_CHARS)
        assertEquals(exact, UpdateLogic.plainNotesExcerpt(exact))

        // 自定义上限；maxChars = 1 时结果为单个省略号。
        assertEquals("abcd…", UpdateLogic.plainNotesExcerpt("abcdefghij", maxChars = 5))
        assertEquals("…", UpdateLogic.plainNotesExcerpt("abc", maxChars = 1))
        assertEquals("", UpdateLogic.plainNotesExcerpt("abc", maxChars = 0))

        // 中文（BMP 字符）同样按字符截断：1199 个汉字 + … = 1200。
        val chineseExcerpt = UpdateLogic.plainNotesExcerpt("中".repeat(1300))
        assertEquals(UpdateConstants.NOTES_MAX_CHARS, chineseExcerpt.length)
        assertTrue(chineseExcerpt.endsWith("…"))
        assertEquals("中".repeat(1199) + "…", chineseExcerpt)
    }

    @Test
    fun plainNotesExcerpt_doesNotSplitSurrogatePairs() {
        // 第 1200 个 UTF-16 单元落在 emoji 代理对中间时，回退一个单元，避免产生半个字符。
        val body = "a".repeat(1198) + "😀" + "b".repeat(10)
        val excerpt = UpdateLogic.plainNotesExcerpt(body)
        assertTrue(excerpt.length <= UpdateConstants.NOTES_MAX_CHARS)
        assertTrue(excerpt.endsWith("…"))
        assertEquals("a".repeat(1198) + "…", excerpt)
    }

    @Test
    fun plainNotesExcerpt_doesNotRenderLinksOrHtml() {
        // 纯文本摘要不执行 HTML / Markdown 链接渲染：原始语法按普通文本保留。
        val body = "[发布说明](https://example.com/releases) 与 <b>加粗</b>\n<script>alert(1)</script>\n<img src=x onerror=alert(1)>"
        assertEquals(body, UpdateLogic.plainNotesExcerpt(body))
    }

    // ---------------------------------------------------------------------
    // 格式化
    // ---------------------------------------------------------------------

    @Test
    fun formatBytes_formatsMegabytesWithOneDecimal() {
        assertEquals("12.3 MB", UpdateLogic.formatBytes(12_847_654L))
        assertEquals("0.0 MB", UpdateLogic.formatBytes(0L))
        assertEquals("1.0 MB", UpdateLogic.formatBytes(1_048_576L))
        assertEquals("1.0 MB", UpdateLogic.formatBytes(1_048_575L))
        assertEquals("0.5 MB", UpdateLogic.formatBytes(524_288L))
        assertEquals("1.5 MB", UpdateLogic.formatBytes(1_572_864L))
        assertEquals("12.3 MB", UpdateLogic.formatBytes(12_900_000L))
        assertEquals("100.0 MB", UpdateLogic.formatBytes(UpdateConstants.MAX_APK_BYTES))
        assertEquals("0.0 MB", UpdateLogic.formatBytes(1L))
        assertEquals("0.0 MB", UpdateLogic.formatBytes(-5L))
    }

    @Test
    fun formatPublishedAt_convertsToRequestedZone() {
        val shanghai = ZoneId.of("Asia/Shanghai")
        val utc = ZoneId.of("UTC")
        assertEquals("2026-12-28 10:00", UpdateLogic.formatPublishedAt("2026-12-28T02:00:00Z", shanghai))
        assertEquals("2026-12-28 02:00", UpdateLogic.formatPublishedAt("2026-12-28T02:00:00Z", utc))
        assertEquals("2026-12-28 10:30", UpdateLogic.formatPublishedAt("2026-12-28T10:30:00+08:00", shanghai))
        assertEquals("2026-12-28 02:30", UpdateLogic.formatPublishedAt("2026-12-28T10:30:00+08:00", utc))
        assertEquals("2026-12-28 10:00", UpdateLogic.formatPublishedAt("2026-12-28T02:00:00.987Z", shanghai))
        assertEquals("2027-01-01 04:30", UpdateLogic.formatPublishedAt("2026-12-31T20:30:00Z", shanghai))
        assertEquals("2026-12-28 10:00", UpdateLogic.formatPublishedAt("  2026-12-28T02:00:00Z  ", shanghai))
        assertEquals("2026-12-28 07:30", UpdateLogic.formatPublishedAt("2026-12-28T02:00:00Z", ZoneId.of("Asia/Kolkata")))
        assertEquals("2026-12-27 18:00", UpdateLogic.formatPublishedAt("2026-12-28T02:00:00+08:00", utc))
    }

    @Test
    fun formatPublishedAt_handlesInvalidOrBlankInput() {
        assertNull(UpdateLogic.formatPublishedAt(null))
        assertNull(UpdateLogic.formatPublishedAt(""))
        assertNull(UpdateLogic.formatPublishedAt("   "))
        assertNull(UpdateLogic.formatPublishedAt("\n\t"))
        // 解析失败：返回 trim 后的原字符串。
        assertEquals("not-a-date", UpdateLogic.formatPublishedAt("not-a-date"))
        assertEquals("not-a-date", UpdateLogic.formatPublishedAt("  not-a-date  "))
        assertEquals("2026-12-28", UpdateLogic.formatPublishedAt("2026-12-28"))
        assertEquals("2026-12-28T02:00:00", UpdateLogic.formatPublishedAt("2026-12-28T02:00:00"))
        assertEquals("2026-12-28T02:00:00+0800", UpdateLogic.formatPublishedAt("2026-12-28T02:00:00+0800"))
    }

    // ---------------------------------------------------------------------
    // 错误映射与文案
    // ---------------------------------------------------------------------

    @Test
    fun errorMessageForHttpStatus_mapsStatusesToPrdMessages() {
        assertEquals("GitHub 请求过于频繁，请稍后再试", UpdateLogic.errorMessageForHttpStatus(403))
        assertEquals("GitHub 请求过于频繁，请稍后再试", UpdateLogic.errorMessageForHttpStatus(429))
        assertEquals("未找到正式发布版本", UpdateLogic.errorMessageForHttpStatus(404))
        assertEquals("检查更新失败，请稍后重试或前往发布页查看", UpdateLogic.errorMessageForHttpStatus(500))
        assertEquals("检查更新失败，请稍后重试或前往发布页查看", UpdateLogic.errorMessageForHttpStatus(502))
        assertEquals("检查更新失败，请稍后重试或前往发布页查看", UpdateLogic.errorMessageForHttpStatus(401))
        assertEquals("检查更新失败，请稍后重试或前往发布页查看", UpdateLogic.errorMessageForHttpStatus(200))
        assertEquals(UpdateLogic.MSG_RATE_LIMITED, UpdateLogic.errorMessageForHttpStatus(403))
        assertEquals(UpdateLogic.MSG_NO_RELEASE, UpdateLogic.errorMessageForHttpStatus(404))
        assertEquals(UpdateLogic.MSG_UPDATE_FAILED, UpdateLogic.errorMessageForHttpStatus(500))
    }

    @Test
    fun userFacingMessages_matchPrdWordingAndAvoidLegacyTerms() {
        assertEquals("检查更新失败，请稍后重试或前往发布页查看", UpdateLogic.MSG_UPDATE_FAILED)
        assertEquals("未找到正式发布版本", UpdateLogic.MSG_NO_RELEASE)
        assertEquals("无法识别最新版本号，请前往发布页查看", UpdateLogic.MSG_INVALID_VERSION)
        assertEquals("发布中未找到与当前安装包匹配的安装包", UpdateLogic.MSG_NO_MATCHING_ASSET)
        assertEquals("发布中的安装包信息异常，无法下载", UpdateLogic.MSG_BAD_ASSET)
        assertEquals("发布校验信息不一致，已取消下载", UpdateLogic.MSG_CHECKSUM_MISMATCH)
        assertEquals("发布缺少校验信息，无法安全安装", UpdateLogic.MSG_CHECKSUM_MISSING)
        assertEquals("GitHub 请求过于频繁，请稍后再试", UpdateLogic.MSG_RATE_LIMITED)
        assertEquals("无法连接网络，请检查网络后重试", UpdateLogic.MSG_NETWORK_UNAVAILABLE)
        assertEquals("连接 GitHub 超时，请稍后重试", UpdateLogic.MSG_TIMEOUT)
        assertEquals("更新下载地址不受信任，已取消", UpdateLogic.MSG_UNTRUSTED_URL)
        assertEquals("安装包超过 100 MB 安全上限，已取消下载", UpdateLogic.MSG_APK_TOO_LARGE)
        assertEquals("下载失败，请检查网络或存储空间后重试", UpdateLogic.MSG_DOWNLOAD_FAILED)
        assertEquals("安装包校验失败，已删除下载文件，请重试", UpdateLogic.MSG_SHA_MISMATCH)
        assertEquals("存储空间不足，无法下载安装包", UpdateLogic.MSG_STORAGE_INSUFFICIENT)
        assertEquals("安装包无效或已损坏，已取消安装", UpdateLogic.MSG_APK_INVALID)
        assertEquals("该安装包与本应用不匹配，已取消安装", UpdateLogic.MSG_APK_PACKAGE_MISMATCH)
        assertEquals("该安装包版本不高于当前版本，已取消安装", UpdateLogic.MSG_APK_VERSION_NOT_HIGHER)
        assertEquals("新版本签名与本机应用不一致，无法覆盖安装；请查看发布页说明", UpdateLogic.MSG_APK_SIGNATURE_MISMATCH)
        assertEquals("无法打开系统安装器，请前往发布页手动下载", UpdateLogic.MSG_INSTALLER_FAILED)
        assertEquals("无法打开系统设置，请在系统设置中允许本应用安装未知应用", UpdateLogic.MSG_SETTINGS_FAILED)

        val allMessages = listOf(
            UpdateLogic.MSG_UPDATE_FAILED,
            UpdateLogic.MSG_NO_RELEASE,
            UpdateLogic.MSG_INVALID_VERSION,
            UpdateLogic.MSG_NO_MATCHING_ASSET,
            UpdateLogic.MSG_BAD_ASSET,
            UpdateLogic.MSG_CHECKSUM_MISMATCH,
            UpdateLogic.MSG_CHECKSUM_MISSING,
            UpdateLogic.MSG_RATE_LIMITED,
            UpdateLogic.MSG_NETWORK_UNAVAILABLE,
            UpdateLogic.MSG_TIMEOUT,
            UpdateLogic.MSG_UNTRUSTED_URL,
            UpdateLogic.MSG_APK_TOO_LARGE,
            UpdateLogic.MSG_DOWNLOAD_FAILED,
            UpdateLogic.MSG_SHA_MISMATCH,
            UpdateLogic.MSG_STORAGE_INSUFFICIENT,
            UpdateLogic.MSG_APK_INVALID,
            UpdateLogic.MSG_APK_PACKAGE_MISMATCH,
            UpdateLogic.MSG_APK_VERSION_NOT_HIGHER,
            UpdateLogic.MSG_APK_SIGNATURE_MISMATCH,
            UpdateLogic.MSG_INSTALLER_FAILED,
            UpdateLogic.MSG_SETTINGS_FAILED,
        )
        // 被检查的旧词用 Unicode 转义书写，避免源码检索把「断言不含」误判为实际出现。
        val legacyFieldTerm = "\u952e"
        val legacyOfflinePhrases = listOf(
            "\u4e0d\u7533\u8bf7\u8054\u7f51",
            "\u65e0\u7f51\u7edc\u6743\u9650",
            "\u5b8c\u5168\u79bb\u7ebf",
        )
        for (message in allMessages) {
            assertFalse("不得使用历史表单字段旧称：$message", message.contains(legacyFieldTerm))
            for (phrase in legacyOfflinePhrases) {
                assertFalse("不得出现旧离线表述（$phrase）：$message", message.contains(phrase))
            }
        }
    }
}

// -------------------------------------------------------------------------
// 测试夹具与辅助函数
// -------------------------------------------------------------------------

private const val RELEASE_SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
private const val DEBUG_SHA = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
private const val OTHER_SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

private const val RELEASE_TAG = "v1.2.0"
private const val RELEASE_ASSET = "HealthRecorder-v1.2.0-release.apk"
private const val DEBUG_ASSET = "HealthRecorder-v1.2.0-debug.apk"
private const val CHECKSUMS_ASSET = "SHA256SUMS.txt"

private const val ASSET_SIZE = 12_847_654L
private const val DEBUG_SIZE = 12_900_000L
private const val CHECKSUMS_SIZE = 1_024L

private const val RELEASE_URL =
    "https://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/HealthRecorder-v1.2.0-release.apk"
private const val DEBUG_URL =
    "https://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/HealthRecorder-v1.2.0-debug.apk"
private const val CHECKSUMS_URL =
    "https://github.com/ysheng777/HealthRecorder/releases/download/v1.2.0/SHA256SUMS.txt"
private const val RELEASE_PAGE_URL =
    "https://github.com/ysheng777/HealthRecorder/releases/tag/v1.2.0"

private const val DEFAULT_BODY =
    "## 更新内容\n\n" +
        "- 新增**应用内检查更新**，可手动检查 GitHub 最新正式版\n" +
        "- 修复 `趋势` 页面显示问题\n\n\n" +
        "### 其他\n\n" +
        "`SHA256SUMS.txt` 覆盖 10 个安装包\n"

private const val EXPECTED_EXCERPT =
    "更新内容\n\n" +
        "• 新增应用内检查更新，可手动检查 GitHub 最新正式版\n" +
        "• 修复 趋势 页面显示问题\n\n" +
        "其他\n\n" +
        "SHA256SUMS.txt 覆盖 10 个安装包"

private fun asAvailable(outcome: UpdateCheckOutcome): UpdateCheckOutcome.Available {
    assertTrue("expected Available but was $outcome", outcome is UpdateCheckOutcome.Available)
    return outcome as UpdateCheckOutcome.Available
}

private fun asFailed(outcome: UpdateCheckOutcome): UpdateCheckOutcome.Failed {
    assertTrue("expected Failed but was $outcome", outcome is UpdateCheckOutcome.Failed)
    return outcome as UpdateCheckOutcome.Failed
}

private fun updateAsset(
    name: String,
    size: Long = 100L,
    url: String = RELEASE_URL,
    digest: String? = null,
): UpdateAsset = UpdateAsset(name = name, sizeBytes = size, downloadUrl = url, sha256Digest = digest)

private fun jsonString(value: String): String = buildString {
    append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(ch)
        }
    }
    append('"')
}

private fun assetJson(
    name: String = RELEASE_ASSET,
    size: Long = ASSET_SIZE,
    url: String = RELEASE_URL,
    digest: String? = "sha256:$RELEASE_SHA",
    rawSize: String? = null,
    urlFieldPresent: Boolean = true,
): String {
    val parts = mutableListOf(
        "\"name\":${jsonString(name)}",
        "\"size\":${rawSize ?: size.toString()}",
    )
    if (urlFieldPresent) parts += "\"browser_download_url\":${jsonString(url)}"
    if (digest != null) parts += "\"digest\":${jsonString(digest)}"
    return parts.joinToString(separator = ",", prefix = "{", postfix = "}")
}

private fun defaultAssetsJson(
    releaseDigest: String? = "sha256:$RELEASE_SHA",
    debugDigest: String? = "sha256:$DEBUG_SHA",
    includeRelease: Boolean = true,
    includeDebug: Boolean = true,
    includeChecksums: Boolean = true,
    releaseSize: Long = ASSET_SIZE,
    releaseUrl: String = RELEASE_URL,
): String {
    val entries = mutableListOf<String>()
    if (includeRelease) {
        entries += assetJson(name = RELEASE_ASSET, size = releaseSize, url = releaseUrl, digest = releaseDigest)
    }
    if (includeDebug) {
        entries += assetJson(name = DEBUG_ASSET, size = DEBUG_SIZE, url = DEBUG_URL, digest = debugDigest)
    }
    if (includeChecksums) {
        entries += assetJson(name = CHECKSUMS_ASSET, size = CHECKSUMS_SIZE, url = CHECKSUMS_URL, digest = null)
    }
    return entries.joinToString(separator = ",", prefix = "[", postfix = "]")
}

private fun releaseJson(
    tag: String? = RELEASE_TAG,
    name: String? = "健康管理 V1.2.0",
    body: String? = DEFAULT_BODY,
    htmlUrl: String? = RELEASE_PAGE_URL,
    publishedAt: String? = "2026-12-28T02:00:00Z",
    prerelease: Boolean = false,
    draft: Boolean = false,
    assetsJson: String = defaultAssetsJson(),
    extraFields: String = "",
): String {
    val parts = mutableListOf<String>()
    if (tag != null) parts += "\"tag_name\":${jsonString(tag)}"
    if (name != null) parts += "\"name\":${jsonString(name)}"
    if (body != null) parts += "\"body\":${jsonString(body)}"
    if (htmlUrl != null) parts += "\"html_url\":${jsonString(htmlUrl)}"
    if (publishedAt != null) parts += "\"published_at\":${jsonString(publishedAt)}"
    parts += "\"prerelease\":$prerelease"
    parts += "\"draft\":$draft"
    parts += "\"assets\":$assetsJson"
    if (extraFields.isNotEmpty()) parts += extraFields
    return parts.joinToString(separator = ",", prefix = "{", postfix = "}")
}

private fun checksumsText(
    releaseHash: String = RELEASE_SHA,
    debugHash: String = DEBUG_SHA,
    includeRelease: Boolean = true,
    includeDebug: Boolean = true,
): String {
    val lines = mutableListOf<String>()
    if (includeRelease) lines += "$releaseHash  $RELEASE_ASSET"
    if (includeDebug) lines += "$debugHash *$DEBUG_ASSET"
    lines += "$OTHER_SHA  HealthRecorder-v1.1.2-release.apk"
    return lines.joinToString(separator = "\n", postfix = "\n")
}
