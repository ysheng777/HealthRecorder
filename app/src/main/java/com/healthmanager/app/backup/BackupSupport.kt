package com.healthmanager.app.backup

import com.healthmanager.app.domain.TimeUtils
import java.math.BigDecimal
import java.math.RoundingMode

/** 备份文件大小上限（导出与导入共用）：50 MB。 */
internal const val MAX_BACKUP_BYTES: Long = 50L * 1024 * 1024

internal const val MIME_JSON = "application/json"
internal const val MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

internal const val BACKUP_FORMAT = "health-manager-backup"
/** 当前导出格式版本（1.1.0 起所有导出均为 v2）。 */
internal const val BACKUP_FORMAT_VERSION = 2
/** 旧版（1.0.0/1.0.1）备份格式版本；仅用于导入兼容与 v1 校验器。 */
internal const val BACKUP_FORMAT_VERSION_V1 = 1
/** 导入可接受的最大格式版本；大于该值提示「版本过新」。 */
internal const val BACKUP_FORMAT_VERSION_MAX = 2

internal const val SCOPE_ALL = "all"
internal const val SCOPE_FORM = "form"

internal const val ERR_FILE_TOO_LARGE =
    "备份文件过大（超过 50 MB），无法导入"

internal const val ERR_EXPORT_TOO_LARGE =
    "备份超过 50 MB，无法生成可恢复的单文件备份；请减少数据，或改为按单表单分别导出"

internal const val ERR_NOT_BACKUP = "文件不是有效的健康管理备份"
internal const val ERR_VERSION_TOO_NEW = "备份文件版本过新，请升级应用后再导入"
internal const val ERR_FORMAT_VERSION_INVALID = "备份文件格式错误：formatVersion 必须为整数 1 或 2"

internal const val ERR_FORM_NOT_FOUND = "表单不存在或已被删除，无法导出"
internal const val ERR_NO_RECORD_SINGLE = "该表单暂无记录可导出；可导出 JSON 表单结构备用"
internal const val ERR_NO_RECORD_ALL = "暂无可导出的记录：所有表单均无记录；可使用 JSON 备份保存表单结构与药品字典"

internal val GLOBAL_MIN: BigDecimal = BigDecimal("-999999")
internal val GLOBAL_MAX: BigDecimal = BigDecimal("999999")
internal val QUANTITY_MIN: BigDecimal = BigDecimal("0.01")
internal val QUANTITY_MAX: BigDecimal = BigDecimal("9999")

internal const val NUMBER_RANGE_TEXT = "-999999–999999"
internal const val QUANTITY_RANGE_TEXT = "0.01–9999"

/**
 * 四舍五入到最多 2 位小数（HALF_UP），非有限值返回 null。
 * 业务数值（数字键、数量、默认数量、min/max）统一使用该规则规范化。
 */
internal fun round2(value: Double): Double? {
    if (!value.isFinite()) return null
    return runCatching {
        BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).toDouble()
    }.getOrNull()
}

/**
 * 规范化十进制文本（最多 2 位小数、去掉尾随 0、无科学计数法、-0 -> 0）。
 * 用于 JSON 数值字面量与 Excel 数值/摘要文本。非有限或超出 [min]..[max] 返回 null。
 */
internal fun canonicalNumber(value: Double, min: Double = -999999.0, max: Double = 999999.0): String? {
    if (!value.isFinite()) return null
    val rounded = round2(value) ?: return null
    if (rounded < min || rounded > max) return null
    val bd = BigDecimal.valueOf(rounded).stripTrailingZeros()
    return if (bd.compareTo(BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
}

/** 数量（0.01–9999）的规范文本；非法返回 null。 */
internal fun canonicalQuantity(value: Double): String? = canonicalNumber(value, 0.01, 9999.0)

/** 严格解析带时区偏移的 ISO 8601 时间为毫秒时间戳；首尾空白、无偏移、非法均返回 null。 */
internal fun parseIsoStrict(raw: String): Long? {
    if (raw.isEmpty() || raw != raw.trim()) return null
    val odt = TimeUtils.parseIso(raw) ?: return null
    return runCatching { odt.toInstant().toEpochMilli() }.getOrNull()
}

/**
 * 导出时间戳：带本地时区偏移的 ISO 8601，恒带毫秒（如 `2026-12-26T08:30:00.000+08:00`）。
 * 复用 [TimeUtils.isoMillis]；对 1970 年以前的负毫秒做安全格式化（避免取模为负的边界问题）。
 */
internal fun isoMillisAt(ms: Long): String {
    if (ms >= 0L) return TimeUtils.isoMillis(ms)
    return TimeUtils.offsetAtMillis(ms).format(TimeUtils.ISO_MS)
}

/** 文件名时间戳：本地时间 `yyyyMMdd_HHmm`。 */
internal fun fileStampAt(nowMs: Long): String =
    TimeUtils.offsetAtMillis(nowMs).format(TimeUtils.FILE_STAMP)

/**
 * 导出用名称清理：去掉控制字符、去首尾空格、截断至 [maxLen]、空值回退 [fallback]。
 * 合法且规范的数据库数据不会被改变；该清理仅用于保证异常数据不会导出为自身无法导入的备份。
 */
internal fun exportSafeName(raw: String, fallback: String, maxLen: Int = 20): String {
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        val code = ch.code
        if (code < 0x20 || code == 0x7F) continue
        sb.append(ch)
    }
    val trimmed = sb.toString().trim().take(maxLen)
    return trimmed.ifEmpty { fallback }
}

/**
 * 导出用可选文本清理：去控制字符、去首尾空格、截断至 [maxLen]；空值/全空白返回空串。
 * 用于项目 unit（0–16）、hint（0–40）等可选字段（空串在导出时省略）。
 */
internal fun exportSafeText(raw: String?, maxLen: Int): String {
    if (raw == null) return ""
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        val code = ch.code
        if (code < 0x20 || code == 0x7F) continue
        sb.append(ch)
    }
    return sb.toString().trim().take(maxLen)
}

internal const val NAME_FALLBACK_FORM = "表单"
internal const val NAME_FALLBACK_KEY = "项目"
internal const val NAME_FALLBACK_PROJECT = "项目"
internal const val NAME_FALLBACK_OPTION = "选项"
internal const val NAME_FALLBACK_DRUG = "药品"
internal const val NAME_FALLBACK_COMBO = "组合"
internal const val NAME_FALLBACK_REMINDER = "提醒"
internal const val NAME_FALLBACK_TYPE = "扩展类型"
internal const val NAME_FALLBACK_FIELD = "字段"
internal const val NAME_FALLBACK_ITEM = "条目"
internal const val NAME_FALLBACK_TEMP = "临时值"
