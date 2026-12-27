package com.healthmanager.app.backup

import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 50 MB 上限测试（5.7.3 / B.9）：导入超限直接拒绝；导出生成后检查字节数超限则拒绝；
 * 恰好 50 MB 可导入；仅结构导出不受大记录影响。
 */
class BackupLimitsTest {
    private val limit = 50L * 1024 * 1024

    @Test
    fun importRejectsFilesLargerThan50MbBeforeParsing() = runBlocking {
        val manager = Fixtures.sampleManager()
        val before = manager.stats()
        val tooBig = ByteArray((limit + 1).toInt()) // 50 MB + 1，全 0
        val err = expectBackupError { manager.parseImport(tooBig) }
        assertTrue("应提示文件过大：${err.message}", err.message!!.contains("50 MB"))
        assertTrue(err.message!!.contains("过大"))
        // 校验器直接调用同样拒绝；不读取/解析内容，不修改数据
        val direct = expectBackupError { BackupValidator.parseAndValidate(tooBig) }
        assertTrue(direct.message!!.contains("50 MB"))
        assertEquals(before, manager.stats())
    }

    @Test
    fun importAcceptsFileOfExactly50Mb() = runBlocking {
        val base = Fixtures.sampleManager().exportAllJson().bytes
        val padded = ByteArray(limit.toInt())
        System.arraycopy(base, 0, padded, 0, base.size)
        for (i in base.size until padded.size) padded[i] = ' '.code.toByte() // 合法 JSON 尾随空白
        assertEquals(limit, padded.size.toLong())

        val target = FakeBackupStore()
        val manager = BackupManager.forStore(target, "1.0.0") { Fixtures.FIXED_NOW }
        val session = manager.parseImport(padded)
        assertEquals("all", session.preview.scope)
        assertEquals(3, session.preview.formCount)
        assertEquals(9, session.preview.recordCount)
        val result = manager.commitImport(session)
        assertTrue(result.message, result.success)
        assertEquals(3, target.snapshot().forms.size)
        assertEquals(9, target.snapshot().records.size)
    }

    @Test
    fun exportRejectsJsonBackupLargerThan50MbWithoutWritingContent() = runBlocking {
        // 单条文本记录：17,500,000 个汉字 → UTF-8 约 52.5 MB > 50 MB（表单/键/记录本身均合法）
        val hugeText = "测".repeat(17_500_000)
        assertTrue("测试数据 UTF-8 必须超过 50 MB", hugeText.toByteArray(Charsets.UTF_8).size.toLong() > limit)
        val created = Fixtures.ms("2026-12-20T09:00:00+08:00")
        val snapshot = StoreSnapshot(
            forms = listOf(
                Fixtures.form("f-huge", "大表单", icon = "form", timeKeyId = "k-huge-time", position = 0, createdAt = created),
            ),
            keys = listOf(
                Fixtures.key("k-huge-time", "f-huge", "记录时间", KeyTypes.DATETIME, required = true, position = 0, createdAt = created),
                Fixtures.key("k-huge-note", "f-huge", "内容", KeyTypes.TEXT, multiline = true, position = 1, createdAt = created),
            ),
            records = listOf(
                Fixtures.rec(
                    "r-huge", "f-huge", Fixtures.ms("2026-12-26T09:00:00+08:00"),
                    values = linkedMapOf(
                        "k-huge-time" to FieldValue.DateTime("2026-12-26T09:00:00+08:00"),
                        "k-huge-note" to FieldValue.Text(hugeText),
                    ),
                ),
            ),
        )
        val store = FakeBackupStore(snapshot)
        val manager = BackupManager.forStore(store, "1.0.0") { Fixtures.FIXED_NOW }

        val allErr = expectBackupError { manager.exportAllJson() }
        assertTrue("应提示 50 MB：${allErr.message}", allErr.message!!.contains("50 MB"))
        assertTrue("应提示不生成单文件备份/减少数据：${allErr.message}", allErr.message!!.contains("单文件备份"))
        assertTrue(allErr.message!!.contains("减少数据"))

        val formErr = expectBackupError { manager.exportFormJson("f-huge", true) }
        assertTrue(formErr.message!!.contains("50 MB"))
        assertTrue(formErr.message!!.contains("单文件备份"))

        // 导出失败不改动数据
        assertEquals(snapshot, store.snapshot())

        // 仅结构导出不包含大文本 → 小于 50 MB，正常生成且可被校验解析
        val structure = manager.exportFormJson("f-huge", false)
        assertTrue(structure.bytes.size < 50 * 1024 * 1024)
        val parsed = BackupValidator.parseAndValidate(structure.bytes)
        assertEquals("form", parsed.scope)
        assertFalse(parsed.includesData)
        assertTrue(parsed.records.isEmpty())
        assertEquals(1, parsed.forms.size)
        assertEquals(2, parsed.forms.single().keys.size)
    }
}
