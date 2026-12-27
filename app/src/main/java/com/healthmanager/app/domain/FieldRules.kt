package com.healthmanager.app.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalTime
import java.time.format.DateTimeFormatter

object FieldRules {
    private val numberRegex = Regex("""^-?\d+(\.\d{1,2})?$""")
    private val quantityRegex = Regex("""^\d+(\.\d{1,2})?$""")
    private val timeRegex = Regex("""^([01]\d|2[0-3]):[0-5]\d$""")
    /** 文本字段中允许的换行符（\n、\r）之外的控制字符：\t、0x00–0x09、0x0B、0x0C、0x0E–0x1F、0x7F。 */
    private val illegalTextControl = Regex("""[\u0000-\u0009\u000B\u000C\u000E-\u001F\u007F]""")
    val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun parseNumber(text: String): Double? {
        val s = text.trim()
        if (!numberRegex.matches(s)) return null
        val d = s.toDoubleOrNull() ?: return null
        if (!d.isFinite()) return null
        return d
    }

    fun parseQuantity(text: String): Double? {
        val s = text.trim()
        if (!quantityRegex.matches(s)) return null
        val d = s.toDoubleOrNull() ?: return null
        if (!d.isFinite()) return null
        if (d < 0.01 || d > 9999.0) return null
        return d
    }

    fun formatNumber(value: Double): String {
        if (!value.isFinite()) return ""
        val bd = BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros()
        val s = if (bd.compareTo(BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
        return if (s == "-0") "0" else s
    }

    fun formatQuantity(value: Double): String = formatNumber(value)

    fun inGlobalNumberRange(value: Double): Boolean = value >= -999999.0 && value <= 999999.0

    fun isValidTimeHHmm(value: String): Boolean {
        if (!timeRegex.matches(value)) return false
        return runCatching { LocalTime.parse(value, TIME_FORMAT) }.isSuccess
    }

    fun parseTimeMinutes(value: String): Int {
        val parts = value.split(":")
        return (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (parts.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    fun defaultTimeAfterNow(now: LocalTime): String {
        val minutes = now.hour * 60 + now.minute
        if (minutes >= 23 * 60) return "23:00"
        val next = now.plusHours(1).withMinute(0)
        return next.format(TIME_FORMAT)
    }

    /** Returns an error message or null. */
    fun validateUniqueName(
        raw: String,
        existing: List<String>,
        maxLen: Int = 20,
        label: String = "名称",
    ): String? {
        val name = raw.trim()
        if (name.isEmpty()) return "请输入$label"
        if (name.length > maxLen) return "${label}最多 $maxLen 个字符"
        if (Naming.hasControlChars(raw) || raw.contains('\n') || raw.contains('\r')) {
            return "${label}不能包含换行或控制字符"
        }
        if (existing.any { it.trim().lowercase() == name.lowercase() }) return "已有同名$label"
        return null
    }

    /**
     * 文本字段内容错误（不含空值/必填判断）：返回错误后缀（如「不能换行」）或 null。
     * - 多行文本保留 \n、\r 换行；单行文本含换行时报「不能换行」；
     * - 两类文本都拒绝其他控制字符（如 \t、0x7F），报「不能包含控制字符」；
     * - 长度按去除首尾空白后计算（单行 200 / 多行 500 由调用方传入）。
     * 名称类校验仍使用 [Naming.hasControlChars]（名称不允许任何换行/控制字符）。
     */
    fun textContentError(raw: String, maxLen: Int, multiline: Boolean): String? {
        val hasLineBreak = raw.contains('\n') || raw.contains('\r')
        return when {
            !multiline && hasLineBreak -> "不能换行"
            illegalTextControl.containsMatchIn(raw) -> "不能包含控制字符"
            raw.trim().length > maxLen -> "最多 $maxLen 个字符"
            else -> null
        }
    }

    fun validateRequiredText(raw: String, maxLen: Int, multiline: Boolean, label: String): String? {
        textContentError(raw, maxLen, multiline)?.let { return "$label$it" }
        if (raw.trim().isEmpty()) return "请填写$label"
        return null
    }
}
