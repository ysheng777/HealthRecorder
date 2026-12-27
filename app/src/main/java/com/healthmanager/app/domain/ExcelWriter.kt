package com.healthmanager.app.domain

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 单元格数据模型（纯 JVM，不依赖 Android）。
 *
 * - [Text] 写入内联字符串单元格（保留换行、转义 XML、过滤非法 XML 控制字符）；
 * - [Number] 写入数值单元格（`<v>`），保持数值类型，不附加单位/文本；
 * - [Empty] 不写入单元格（留空），但仍保留行/列位置。
 */
sealed interface Cell {
    data class Text(val value: String) : Cell
    data class Number(val value: Double) : Cell
    data object Empty : Cell
}

/**
 * 工作表描述。
 *
 * @param name 原始工作表名；写出时统一经 [Naming.uniqueSheetNames] 清洗（非法字符替换、去首尾空格/单引号、
 *   空名回退「表单」、截断 31 字符、英文大小写不敏感去重并追加 ` (2)`、` (3)` 等）。调用方传原始名。
 * @param headers 首行表头（按列顺序）。
 * @param rows 数据行；每行按列顺序给出 [Cell]，缺列按 [Cell.Empty] 处理，多出的列也会写出（表头留空）。
 * @param columnWidths 可选的显式列宽（字符数，1–255），按列下标一一对应；未提供（或该列未给出）的列按内容估算，
 *   估算值限制在 8–40 字符之间。
 */
data class SheetSpec(
    val name: String,
    val headers: List<String>,
    val rows: List<List<Cell>> = emptyList(),
    val columnWidths: List<Int>? = null,
)

/** 一个工作簿：按列表顺序输出工作表。 */
data class WorkbookSpec(val sheets: List<SheetSpec>)

/**
 * 轻量 OOXML（.xlsx）写入器。
 *
 * 仅实现本应用所需的子集：多工作表、内联字符串、数值单元格、表头样式（加粗 + 浅色底纹）、
 * 首行冻结、自动筛选、列宽、自动换行；不写公式、批注、合并单元格、宏、外部链接。
 *
 * 生成的 ZIP 包包含：
 * `[Content_Types].xml`、`_rels/.rels`、`xl/workbook.xml`、`xl/_rels/workbook.xml.rels`、
 * `xl/styles.xml`、`xl/worksheets/sheetN.xml`。
 *
 * 线程安全：无共享可变状态，可并发调用。
 */
object ExcelWriter {
    private const val XML_DECL = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
    private const val NS_MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val NS_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val NS_PKG_REL = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val NS_CONTENT_TYPES = "http://schemas.openxmlformats.org/package/2006/content-types"

    private const val STYLE_DEFAULT = 0
    private const val STYLE_HEADER = 1
    private const val STYLE_TEXT = 2
    private const val STYLE_NUMBER = 3

    /**
     * 生成 .xlsx 字节（UTF-8 ZIP 包）。不修改任何入参。
     *
     * @throws IllegalArgumentException 工作簿没有任何工作表，或数值单元格为 NaN/Infinity。
     */
    fun write(spec: WorkbookSpec): ByteArray {
        val out = ByteArrayOutputStream(16 * 1024)
        writeTo(spec, out)
        return out.toByteArray()
    }

    /** [write] 的别名，便于调用方语义化命名。 */
    fun build(spec: WorkbookSpec): ByteArray = write(spec)

    /**
     * 写出 .xlsx 到 [output]（不关闭调用方传入的流，仅 finish + flush）。
     */
    fun writeTo(spec: WorkbookSpec, output: OutputStream) {
        require(spec.sheets.isNotEmpty()) { "工作簿至少需要一个工作表" }
        val sheetNames = Naming.uniqueSheetNames(spec.sheets.map { it.name })
        val layouts = spec.sheets.mapIndexed { index, sheet -> buildLayout(sheet, sheetNames[index]) }

        // 先整体校验数值，避免 ZIP 写一半才发现非法输入。
        for (layout in layouts) {
            for (row in layout.rows) {
                for (cell in row) {
                    if (cell is Cell.Number) numberText(cell.value)
                }
            }
        }

        val zip = ZipOutputStream(output, StandardCharsets.UTF_8)
        putEntry(zip, "[Content_Types].xml", contentTypesXml(layouts.size))
        putEntry(zip, "_rels/.rels", rootRelsXml())
        putEntry(zip, "xl/workbook.xml", workbookXml(sheetNames))
        putEntry(zip, "xl/_rels/workbook.xml.rels", workbookRelsXml(layouts.size))
        putEntry(zip, "xl/styles.xml", stylesXml())
        layouts.forEachIndexed { index, layout ->
            putEntry(zip, "xl/worksheets/sheet${index + 1}.xml", worksheetXml(layout, index == 0))
        }
        zip.finish()
        zip.flush()
    }

    // ---------------------------------------------------------------- layouts

    private class SheetLayout(
        val name: String,
        val colCount: Int,
        val rowCount: Int,
        val headers: List<String>,
        val rows: List<List<Cell>>,
        val widths: List<Int>,
    )

    private fun buildLayout(sheet: SheetSpec, sanitizedAndUniqueName: String): SheetLayout {
        val colCount = maxOf(sheet.headers.size, sheet.rows.maxOfOrNull { it.size } ?: 0)
        val rowCount = 1 + sheet.rows.size
        val widths = computeWidths(sheet, colCount)
        return SheetLayout(
            name = sanitizedAndUniqueName,
            colCount = colCount,
            rowCount = rowCount,
            headers = sheet.headers,
            rows = sheet.rows,
            widths = widths,
        )
    }

    private fun computeWidths(sheet: SheetSpec, colCount: Int): List<Int> {
        val widths = IntArray(colCount)
        for (c in 0 until colCount) {
            val explicit = sheet.columnWidths?.getOrNull(c)
            if (explicit != null) {
                widths[c] = explicit.coerceIn(1, 255)
                continue
            }
            var content = 0
            sheet.headers.getOrNull(c)?.let { content = maxOf(content, displayWidth(it)) }
            for (row in sheet.rows) {
                when (val cell = row.getOrNull(c)) {
                    is Cell.Text -> content = maxOf(content, displayWidth(cell.value))
                    is Cell.Number -> content = maxOf(content, displayWidth(numberText(cell.value)))
                    else -> Unit
                }
            }
            // 左右留白 + 合理上下限；长文本/多行文本靠自动换行，不无限拉宽。
            widths[c] = (content + 2).coerceIn(8, 40)
        }
        return widths.toList()
    }

    /** 估算显示宽度：CJK 等全角字符按 2 列，其余按 1 列；多行取最长行。 */
    private fun displayWidth(text: String): Int {
        var widest = 0
        var current = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\n' || c == '\r' -> {
                    widest = maxOf(widest, current)
                    current = 0
                }
                c == '\t' -> current += 4
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                    current += 2
                    i++
                }
                c.code < 0x20 || c.code == 0x7F -> Unit
                isWideChar(c) -> current += 2
                else -> current += 1
            }
            if (current > 200) current = 200
            i++
        }
        return maxOf(widest, current)
    }

    private fun isWideChar(c: Char): Boolean {
        val code = c.code
        return code in 0x1100..0x115F ||
            code in 0x2E80..0x303E ||
            code in 0x3041..0x33FF ||
            code in 0x3400..0x4DBF ||
            code in 0x4E00..0x9FFF ||
            code in 0xA000..0xA4CF ||
            code in 0xAC00..0xD7A3 ||
            code in 0xF900..0xFAFF ||
            code in 0xFE30..0xFE4F ||
            code in 0xFF00..0xFF60 ||
            code in 0xFFE0..0xFFE6
    }

    // ---------------------------------------------------------------- XML parts

    private fun contentTypesXml(sheetCount: Int): String = buildString {
        append(XML_DECL)
        append("<Types xmlns=\"$NS_CONTENT_TYPES\">")
        append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
        append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
        append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>")
        append("<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>")
        for (i in 1..sheetCount) {
            append("<Override PartName=\"/xl/worksheets/sheet$i.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>")
        }
        append("</Types>")
    }

    private fun rootRelsXml(): String = buildString {
        append(XML_DECL)
        append("<Relationships xmlns=\"$NS_PKG_REL\">")
        append("<Relationship Id=\"rId1\" Type=\"$NS_REL/officeDocument\" Target=\"xl/workbook.xml\"/>")
        append("</Relationships>")
    }

    private fun workbookXml(sheetNames: List<String>): String = buildString {
        append(XML_DECL)
        append("<workbook xmlns=\"$NS_MAIN\" xmlns:r=\"$NS_REL\">")
        append("<bookViews><workbookView xWindow=\"0\" yWindow=\"0\" windowWidth=\"24000\" windowHeight=\"12000\"/></bookViews>")
        append("<sheets>")
        sheetNames.forEachIndexed { index, name ->
            append("<sheet name=\"")
            append(xmlEscapeText(name))
            append("\" sheetId=\"")
            append(index + 1)
            append("\" r:id=\"rId")
            append(index + 1)
            append("\"/>")
        }
        append("</sheets></workbook>")
    }

    private fun workbookRelsXml(sheetCount: Int): String = buildString {
        append(XML_DECL)
        append("<Relationships xmlns=\"$NS_PKG_REL\">")
        for (i in 1..sheetCount) {
            append("<Relationship Id=\"rId$i\" Type=\"$NS_REL/worksheet\" Target=\"worksheets/sheet$i.xml\"/>")
        }
        append("<Relationship Id=\"rId${sheetCount + 1}\" Type=\"$NS_REL/styles\" Target=\"styles.xml\"/>")
        append("</Relationships>")
    }

    private fun stylesXml(): String = buildString {
        append(XML_DECL)
        append("<styleSheet xmlns=\"$NS_MAIN\">")
        // 0: 默认字体；1: 加粗（表头）。
        append("<fonts count=\"2\">")
        append("<font><sz val=\"11\"/><color rgb=\"FF000000\"/><name val=\"Calibri\"/><family val=\"2\"/></font>")
        append("<font><b/><sz val=\"11\"/><color rgb=\"FF000000\"/><name val=\"Calibri\"/><family val=\"2\"/></font>")
        append("</fonts>")
        // 0/1 为规范要求的占位填充；2 为表头浅色底纹。
        append("<fills count=\"3\">")
        append("<fill><patternFill patternType=\"none\"/></fill>")
        append("<fill><patternFill patternType=\"gray125\"/></fill>")
        append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFDDEBF7\"/><bgColor indexed=\"64\"/></patternFill></fill>")
        append("</fills>")
        append("<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>")
        append("<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>")
        append("<cellXfs count=\"4\">")
        // 0 默认
        append("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>")
        // 1 表头：加粗 + 底纹 + 居中 + 自动换行
        append("<xf numFmtId=\"0\" fontId=\"1\" fillId=\"2\" borderId=\"0\" xfId=\"0\" applyFont=\"1\" applyFill=\"1\" applyAlignment=\"1\">")
        append("<alignment horizontal=\"center\" vertical=\"center\" wrapText=\"1\"/></xf>")
        // 2 正文文本：顶端对齐 + 自动换行
        append("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyAlignment=\"1\">")
        append("<alignment vertical=\"top\" wrapText=\"1\"/></xf>")
        // 3 正文数值：顶端对齐，不换行（保持数值）
        append("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyAlignment=\"1\">")
        append("<alignment vertical=\"top\"/></xf>")
        append("</cellXfs>")
        append("<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>")
        append("<dxfs count=\"0\"/>")
        append("<tableStyles count=\"0\" defaultTableStyle=\"TableStyleMedium2\" defaultPivotStyle=\"PivotStyleLight16\"/>")
        append("</styleSheet>")
    }

    private fun worksheetXml(layout: SheetLayout, firstSheet: Boolean): String = buildString {
        append(XML_DECL)
        append("<worksheet xmlns=\"$NS_MAIN\">")
        if (layout.colCount == 0) {
            // 空工作表（仅防御性支持；本应用导出的表至少有一列表头）。
            append("<sheetData/></worksheet>")
            return@buildString
        }
        val lastCol = columnName(layout.colCount - 1)
        append("<dimension ref=\"A1:$lastCol${layout.rowCount}\"/>")
        append("<sheetViews><sheetView")
        if (firstSheet) append(" tabSelected=\"1\"")
        append(" workbookViewId=\"0\">")
        append("<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>")
        append("</sheetView></sheetViews>")
        append("<sheetFormatPr defaultRowHeight=\"15\"/>")
        append("<cols>")
        layout.widths.forEachIndexed { index, width ->
            append("<col min=\"${index + 1}\" max=\"${index + 1}\" width=\"$width\" customWidth=\"1\"/>")
        }
        append("</cols>")
        append("<sheetData>")
        // 表头行（第 1 行）
        append("<row r=\"1\">")
        for (c in 0 until layout.colCount) {
            val header = layout.headers.getOrNull(c).orEmpty()
            val ref = columnName(c) + "1"
            if (header.isEmpty()) {
                append("<c r=\"$ref\" s=\"$STYLE_HEADER\"/>")
            } else {
                append("<c r=\"$ref\" s=\"$STYLE_HEADER\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                append(xmlText(header))
                append("</t></is></c>")
            }
        }
        append("</row>")
        // 数据行
        layout.rows.forEachIndexed { rowIndex, row ->
            val rowNumber = rowIndex + 2
            append("<row r=\"$rowNumber\">")
            for (c in 0 until layout.colCount) {
                val ref = columnName(c) + rowNumber
                when (val cell = row.getOrNull(c) ?: Cell.Empty) {
                    is Cell.Text -> {
                        if (cell.value.isNotEmpty()) {
                            append("<c r=\"$ref\" s=\"$STYLE_TEXT\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                            append(xmlText(cell.value))
                            append("</t></is></c>")
                        }
                    }
                    is Cell.Number -> {
                        append("<c r=\"$ref\" s=\"$STYLE_NUMBER\"><v>")
                        append(numberText(cell.value))
                        append("</v></c>")
                    }
                    Cell.Empty -> Unit
                }
            }
            append("</row>")
        }
        append("</sheetData>")
        append("<autoFilter ref=\"A1:$lastCol${layout.rowCount}\"/>")
        append("</worksheet>")
    }

    // ---------------------------------------------------------------- helpers

    private fun putEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(StandardCharsets.UTF_8))
        zip.closeEntry()
    }

    /** 0 -> A, 25 -> Z, 26 -> AA ... */
    internal fun columnName(index: Int): String {
        require(index >= 0) { "列下标不能为负：$index" }
        var n = index
        val sb = StringBuilder()
        while (n >= 0) {
            sb.append(('A' + (n % 26)))
            n = n / 26 - 1
        }
        return sb.reverse().toString()
    }

    /**
     * 数值单元格文本：使用普通十进制（不使用科学计数法），去掉无意义的尾随 0；
     * 0 与 -0 均写为 `0`。不修改有效数字（业务层负责四舍五入到最多 2 位小数）。
     */
    internal fun numberText(value: Double): String {
        require(value.isFinite()) { "数值单元格必须为有限数字：$value" }
        val bd = BigDecimal.valueOf(value).stripTrailingZeros()
        return if (bd.compareTo(BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
    }

    /**
     * XML 文本/属性转义 + 非法字符过滤：
     * - 过滤 XML 1.0 非法控制字符（保留 `\t`、`\n`；`\r\n`/`\r` 归一为 `\n`）；
     * - 过滤孤立代理项、U+FFFE/U+FFFF；
     * - 转义 `& < > " '`。
     *
     * 结果可直接用于元素文本与双引号属性值（[xml:space="preserve"] 保留首尾空白与换行）。
     */
    internal fun xmlText(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                c == '\r' -> {
                    sb.append('\n')
                    if (i + 1 < raw.length && raw[i + 1] == '\n') i++
                }
                c == '\n' || c == '\t' -> sb.append(c)
                c == '&' -> sb.append("&amp;")
                c == '<' -> sb.append("&lt;")
                c == '>' -> sb.append("&gt;")
                c == '"' -> sb.append("&quot;")
                c == '\'' -> sb.append("&apos;")
                c.code < 0x20 || c.code == 0x7F -> Unit
                Character.isHighSurrogate(c) -> {
                    if (i + 1 < raw.length && Character.isLowSurrogate(raw[i + 1])) {
                        sb.append(c).append(raw[i + 1])
                        i++
                    }
                    // 孤立高代理项：丢弃
                }
                Character.isLowSurrogate(c) -> Unit // 孤立低代理项：丢弃
                c == '\uFFFE' || c == '\uFFFF' -> Unit
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    /** 属性值转义（与 [xmlText] 相同的过滤与转义规则）。 */
    private fun xmlEscapeText(raw: String): String = xmlText(raw)
}
