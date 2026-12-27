package com.healthmanager.app.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * JSON 备份校验入口（PRD v1.3 11.1 / 11.7.2 / 11.9）。
 *
 * 统一完成：大小上限（50 MB）→ UTF-8/JSON 语法 → format/formatVersion → 按版本分派：
 * - `formatVersion=1` → [BackupV1Validator]（1.0.0/1.0.1 旧备份；映射为内部 v2 模型，`addMode=save`）；
 * - `formatVersion=2` → [BackupV2Validator]（本版导出；类型库/快照/仅本次值/扩展行）；
 * - 大于 2 → 「备份文件版本过新，请升级应用后再导入」；缺失/非整数/小于 1/其他 → 格式错误。
 *
 * 校验失败抛出带中文定位信息的 [BackupException]，不写入任何数据。
 */
internal object BackupValidator {
    private val INTEGER_LITERAL = Regex("""-?(0|[1-9]\d*)""")

    /** 解析并校验备份字节；按 `formatVersion` 分派到对应校验器。 */
    fun parseAndValidate(bytes: ByteArray): BackupData {
        if (bytes.size.toLong() > MAX_BACKUP_BYTES) throw BackupException(ERR_FILE_TOO_LARGE)
        val text = decodeUtf8(bytes)
        val src = if (text.isNotEmpty() && text[0] == '\uFEFF') text.substring(1) else text
        if (src.isBlank()) throw BackupException("$ERR_NOT_BACKUP：文件内容为空")
        val rootEl = parseJsonTree(src)
        val root = rootEl as? JsonObject ?: throw BackupException("$ERR_NOT_BACKUP：顶层必须为 JSON 对象")

        // format 先行检查：非本应用备份直接拒绝，避免后续大量无意义报错。
        if (!root.containsKey("format")) throw BackupException("$ERR_NOT_BACKUP：缺少 format 字段")
        val format = root["format"].stringLiteral()
            ?: throw BackupException("$ERR_NOT_BACKUP：format 必须为字符串")
        if (format != BACKUP_FORMAT) {
            throw BackupException("$ERR_NOT_BACKUP：format 必须为 $BACKUP_FORMAT")
        }

        // formatVersion：必须是整数 1 或 2；大于 2 提示升级；其余按格式错误。
        if (!root.containsKey("formatVersion")) {
            throw BackupException("备份文件不完整：缺少 formatVersion 字段")
        }
        val fvRaw = root["formatVersion"].numberLiteral()
            ?: throw BackupException(ERR_FORMAT_VERSION_INVALID)
        if (!INTEGER_LITERAL.matches(fvRaw)) throw BackupException(ERR_FORMAT_VERSION_INVALID)
        val fv = runCatching { BigDecimal(fvRaw) }.getOrNull()
            ?: throw BackupException(ERR_FORMAT_VERSION_INVALID)
        if (fv > BigDecimal.valueOf(BACKUP_FORMAT_VERSION_MAX.toLong())) {
            throw BackupException(ERR_VERSION_TOO_NEW)
        }
        if (fv < BigDecimal.ONE) throw BackupException(ERR_FORMAT_VERSION_INVALID)
        return when (fv.toInt()) {
            BACKUP_FORMAT_VERSION_V1 -> BackupV1Validator.validateRoot(root)
            BACKUP_FORMAT_VERSION -> BackupV2Validator.validateRoot(root)
            else -> throw BackupException(ERR_FORMAT_VERSION_INVALID)
        }
    }

    // ------------------------------------------------------------------ bytes / syntax

    private fun decodeUtf8(bytes: ByteArray): String {
        if (bytes.isEmpty()) throw BackupException("$ERR_NOT_BACKUP：文件内容为空")
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw BackupException("$ERR_NOT_BACKUP：文件编码不是有效的 UTF-8")
        }
    }

    private fun parseJsonTree(src: String): JsonElement = try {
        Json.parseToJsonElement(src)
    } catch (e: StackOverflowError) {
        throw BackupException("$ERR_NOT_BACKUP：JSON 结构嵌套过深")
    } catch (e: Exception) {
        throw BackupException("$ERR_NOT_BACKUP：JSON 语法错误")
    }

    private fun JsonElement?.numberLiteral(): String? {
        val p = this as? JsonPrimitive ?: return null
        if (p is kotlinx.serialization.json.JsonNull || p.isString) return null
        return p.content.takeIf { Regex("""-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?""").matches(it) }
    }

    private fun JsonElement?.stringLiteral(): String? {
        val p = this as? JsonPrimitive ?: return null
        if (p is kotlinx.serialization.json.JsonNull || !p.isString) return null
        return p.content
    }
}
