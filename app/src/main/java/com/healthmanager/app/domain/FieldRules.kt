package com.healthmanager.app.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalTime
import java.time.format.DateTimeFormatter

object FieldRules {
    private val numberRegex = Regex("""^-?\d+(\.\d{1,2})?$""")
    private val quantityRegex = Regex("""^\d+(\.\d{1,2})?$""")
    private val timeRegex = Regex("""^([01]\d|2[0-3]):[0-5]\d$""")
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

    fun validateRequiredText(raw: String, maxLen: Int, multiline: Boolean, label: String): String? {
        if (Naming.hasControlChars(raw)) return "${label}不能包含控制字符"
        if (!multiline && (raw.contains('\n') || raw.contains('\r'))) return "${label}不能换行"
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "请填写$label"
        if (trimmed.length > maxLen) return "${label}最多 $maxLen 个字符"
        return null
    }
}
