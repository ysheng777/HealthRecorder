package com.healthmanager.app.domain

object Naming {
    private val fileIllegal = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val sheetIllegal = Regex("""[\\/?*\[\]:\u0000-\u001F]""")
    private val controlChars = Regex("""[\u0000-\u001F\u007F]""")

    fun sanitizeFileName(input: String): String {
        val cleaned = input.replace(fileIllegal, "_").trim().trim('.')
        val fallback = cleaned.ifBlank { "表单" }
        return fallback.take(80)
    }

    fun sanitizeSheetName(input: String): String {
        var s = input.replace(sheetIllegal, "_")
        s = s.trim().trim('\'')
        if (s.isBlank()) s = "表单"
        return s.take(31)
    }

    fun uniqueSheetNames(names: List<String>): List<String> {
        val used = mutableSetOf<String>()
        return names.map { raw ->
            val base = sanitizeSheetName(raw)
            var candidate = base
            var n = 2
            while (used.contains(candidate.lowercase())) {
                val suffix = " ($n)"
                val cut = base.take((31 - suffix.length).coerceAtLeast(1))
                candidate = cut + suffix
                n++
            }
            used.add(candidate.lowercase())
            candidate
        }
    }

    /**
     * Apply the "原名称 2 / 原名称 3 ..." algorithm for a single-form import.
     * Comparison trims whitespace and ignores Latin case.
     */
    fun uniqueFormName(baseRaw: String, existing: List<String>, maxLen: Int = 20): String {
        val base = baseRaw.trim().ifBlank { "表单" }.take(maxLen)
        val taken = existing.map { it.trim().lowercase() }.toSet()
        if (!taken.contains(base.lowercase())) return base
        var n = 2
        while (true) {
            val suffix = " $n"
            val cut = base.take((maxLen - suffix.length).coerceAtLeast(1))
            val candidate = (cut + suffix).take(maxLen)
            if (!taken.contains(candidate.lowercase())) return candidate
            n++
        }
    }

    /** Validation helper: names cannot contain newlines/control characters. */
    fun hasControlChars(input: String): Boolean = controlChars.containsMatchIn(input)

    fun normalizeNameKey(input: String): String = input.trim().lowercase()
}
