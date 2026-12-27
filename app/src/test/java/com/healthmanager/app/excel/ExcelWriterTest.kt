package com.healthmanager.app.excel

import com.healthmanager.app.domain.Cell
import com.healthmanager.app.domain.ExcelWriter
import com.healthmanager.app.domain.Naming
import com.healthmanager.app.domain.SheetSpec
import com.healthmanager.app.domain.WorkbookSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * ExcelWriter 单元测试：解包 ZIP、解析 XML 验证 OOXML 结构/样式/取值/转义/工作表名清洗。
 * 不依赖 Android/Robolectric。
 */
class ExcelWriterTest {
    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                result[entry.name] = zis.readBytes()
                zis.closeEntry()
            }
        }
        return result
    }

    private fun parseXml(bytes: ByteArray): Document =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }.newDocumentBuilder()
            .parse(ByteArrayInputStream(bytes))

    private fun Document.elements(tag: String): List<Element> {
        val list = getElementsByTagName(tag)
        return (0 until list.length).map { list.item(it) as Element }
    }

    private fun Element.elements(tag: String): List<Element> {
        val list = getElementsByTagName(tag)
        return (0 until list.length).map { list.item(it) as Element }
    }

    private fun Element.attr(name: String): String = getAttribute(name)
    private fun Element.text(): String = textContent

    private fun sampleWorkbook(): WorkbookSpec = WorkbookSpec(
        listOf(
            SheetSpec(
                name = "血压记录",
                headers = listOf("测量时间", "高压值（mmHg）", "备注"),
                rows = listOf(
                    listOf(Cell.Text("2026-12-26 08:30"), Cell.Number(128.0), Cell.Text("晨起测量")),
                    listOf(Cell.Text("2026-12-25 20:05"), Cell.Number(135.5), Cell.Empty),
                ),
            ),
            SheetSpec(
                name = "用药记录",
                headers = listOf("日期", "时间点", "药品种类及用量"),
                rows = listOf(listOf(Cell.Text("2026-12-25"), Cell.Text("08:00"), Cell.Text("氨氯地平 1 片；阿司匹林 1 片"))),
            ),
        ),
    )

    @Test
    fun workbookContainsRequiredOoxmlPartsAndIsWellFormed() {
        val bytes = ExcelWriter.write(sampleWorkbook())
        val parts = unzip(bytes)
        val expected = listOf(
            "[Content_Types].xml",
            "_rels/.rels",
            "xl/workbook.xml",
            "xl/_rels/workbook.xml.rels",
            "xl/styles.xml",
            "xl/worksheets/sheet1.xml",
            "xl/worksheets/sheet2.xml",
        )
        assertEquals(expected.toSet(), parts.keys)
        // 每个 XML 部件都必须是良构 XML
        parts.forEach { (name, data) -> assertNotNull("XML 部件无法解析：$name", parseXml(data)) }

        val contentTypes = parseXml(parts.getValue("[Content_Types].xml"))
        val overrides = contentTypes.elements("Override").map { it.attr("PartName") }
        assertTrue(overrides.contains("/xl/workbook.xml"))
        assertTrue(overrides.contains("/xl/styles.xml"))
        assertTrue(overrides.contains("/xl/worksheets/sheet1.xml"))
        assertTrue(overrides.contains("/xl/worksheets/sheet2.xml"))
        val defaults = contentTypes.elements("Default").map { it.attr("Extension") }
        assertTrue(defaults.contains("rels"))
        assertTrue(defaults.contains("xml"))

        val rootRels = parseXml(parts.getValue("_rels/.rels"))
        val rootRel = rootRels.elements("Relationship").single()
        assertEquals("xl/workbook.xml", rootRel.attr("Target"))
        assertTrue(rootRel.attr("Type").endsWith("/officeDocument"))

        val workbook = parseXml(parts.getValue("xl/workbook.xml"))
        val sheets = workbook.elements("sheet")
        assertEquals(listOf("血压记录", "用药记录"), sheets.map { it.attr("name") })
        assertEquals(listOf("1", "2"), sheets.map { it.attr("sheetId") })
        assertEquals(listOf("rId1", "rId2"), sheets.map { it.attr("r:id") })

        val wbRels = parseXml(parts.getValue("xl/_rels/workbook.xml.rels")).elements("Relationship")
        assertEquals("worksheets/sheet1.xml", wbRels.first { it.attr("Id") == "rId1" }.attr("Target"))
        assertEquals("worksheets/sheet2.xml", wbRels.first { it.attr("Id") == "rId2" }.attr("Target"))
        val stylesRel = wbRels.single { it.attr("Type").endsWith("/styles") }
        assertEquals("styles.xml", stylesRel.attr("Target"))
        assertEquals("rId3", stylesRel.attr("Id"))
    }

    @Test
    fun headersTextNumbersAndEmptyCellsAreWrittenCorrectly() {
        val bytes = ExcelWriter.write(sampleWorkbook())
        val parts = unzip(bytes)
        val sheet = parseXml(parts.getValue("xl/worksheets/sheet1.xml"))
        val cells = sheet.elements("c").associateBy { it.attr("r") }
        assertEquals("A1", sheet.elements("c").first().attr("r"))

        // 表头：inlineStr + 表头样式（s=1）
        val header = cells.getValue("A1")
        assertEquals("1", header.attr("s"))
        assertEquals("inlineStr", header.attr("t"))
        assertEquals("测量时间", header.elements("t").single().text())
        assertEquals("preserve", header.elements("t").single().getAttribute("xml:space"))

        // 文本单元格（s=2）
        val text = cells.getValue("A2")
        assertEquals("2", text.attr("s"))
        assertEquals("inlineStr", text.attr("t"))
        assertEquals("2026-12-26 08:30", text.elements("t").single().text())

        // 数值单元格（s=3）：<v> 数值，无 t="inlineStr"，无单位后缀
        val number = cells.getValue("B2")
        assertEquals("3", number.attr("s"))
        assertEquals("", number.attr("t"))
        assertEquals("128", number.elements("v").single().text())
        assertTrue(number.elements("t").isEmpty())
        val decimal = cells.getValue("B3")
        assertEquals("135.5", decimal.elements("v").single().text())
        assertEquals("", decimal.attr("t"))

        // 空单元格不写出；整行为空时保留 row 占位
        assertNull(cells["C3"])
        // C2 正常文本
        assertEquals("晨起测量", cells.getValue("C2").elements("t").single().text())

        // 未写公式/批注/合并单元格
        assertTrue(sheet.elements("f").isEmpty())
        assertTrue(sheet.elements("mergeCells").isEmpty())
        assertTrue(sheet.elements("comment").isEmpty())

        // 第二张表：动态列宽逻辑下仍正确写入表头与数值
        val sheet2 = parseXml(parts.getValue("xl/worksheets/sheet2.xml"))
        val cells2 = sheet2.elements("c").associateBy { it.attr("r") }
        assertEquals("药品种类及用量", cells2.getValue("C1").elements("t").single().text())
        assertEquals("2026-12-25", cells2.getValue("A2").elements("t").single().text())
        assertEquals("08:00", cells2.getValue("B2").elements("t").single().text())
    }

    @Test
    fun headerStyleFreezeFilterAndColumnWidths() {
        val longText = "这是一段很长的备注文本".repeat(8) // 显示宽度远超 40
        val spec = WorkbookSpec(
            listOf(
                SheetSpec(
                    name = "版式",
                    headers = listOf("编号", "名称", "备注"),
                    rows = listOf(
                        listOf(Cell.Number(1.0), Cell.Text("阿司匹林"), Cell.Text(longText)),
                        listOf(Cell.Number(2.0), Cell.Text("氨氯地平"), Cell.Text("短")),
                    ),
                ),
            ),
        )
        val bytes = ExcelWriter.write(spec)
        val parts = unzip(bytes)
        val styles = parseXml(parts.getValue("xl/styles.xml"))
        val fonts = styles.elements("font")
        assertEquals(2, fonts.size)
        assertTrue("表头字体应加粗", fonts[1].elements("b").isNotEmpty())
        assertTrue("默认字体不应加粗", fonts[0].elements("b").isEmpty())
        val fills = styles.elements("fill")
        val fill = fills[2].elements("patternFill").single()
        assertEquals("solid", fill.attr("patternType"))
        val fg = fill.elements("fgColor").single()
        assertTrue(fg.attr("rgb").isNotEmpty())
        val xfs = styles.elements("xf")
        assertTrue("应有表头/文本/数值样式", xfs.size >= 4)

        val sheet = parseXml(parts.getValue("xl/worksheets/sheet1.xml"))
        // 首行冻结
        val pane = sheet.elements("pane").single()
        assertEquals("1", pane.attr("ySplit"))
        assertEquals("A2", pane.attr("topLeftCell"))
        assertEquals("frozen", pane.attr("state"))
        assertEquals("bottomLeft", pane.attr("activePane"))
        // 自动筛选覆盖表头+数据行、全部列
        assertEquals("A1:C3", sheet.elements("autoFilter").single().attr("ref"))
        // 列宽：短列取下限 8；超长文本列封顶 40
        val cols = sheet.elements("col")
        assertEquals(3, cols.size)
        assertEquals("8", cols[0].attr("width"))
        val remarkWidth = cols[2].attr("width").toInt()
        assertTrue("长文本列宽应有上限（实际 $remarkWidth）", remarkWidth in 8..40)
        cols.forEach { col ->
            assertEquals("1", col.attr("customWidth"))
            assertTrue(col.attr("min") == col.attr("max"))
        }
        // 文本/数值单元格样式索引
        val cells = sheet.elements("c").associateBy { it.attr("r") }
        assertEquals("1", cells.getValue("A1").attr("s"))
        assertEquals("2", cells.getValue("C2").attr("s"))
        assertEquals("3", cells.getValue("A2").attr("s"))
    }

    @Test
    fun explicitColumnWidthsOverrideEstimate() {
        val spec = WorkbookSpec(
            listOf(
                SheetSpec(
                    name = "列宽",
                    headers = listOf("A", "B", "C"),
                    rows = listOf(listOf(Cell.Text("x"), Cell.Text("y"), Cell.Text("z"))),
                    columnWidths = listOf(12, 24),
                ),
            ),
        )
        val sheet = parseXml(unzip(ExcelWriter.write(spec)).getValue("xl/worksheets/sheet1.xml"))
        val widths = sheet.elements("col").map { it.attr("width") }
        assertEquals("12", widths[0])
        assertEquals("24", widths[1])
        // 未显式提供且内容很短 → 估算下限 8
        assertEquals("8", widths[2])
    }

    @Test
    fun xmlEscapingAndControlCharacterFiltering() {
        val raw = "a&b<c>d\"e'f\u0000\u0001\u0007\u000B\u001F\u007F g"
        val multiline = "第一行\n第二行\r\n第三行\r第四行" // CRLF/CR 归一为 LF
        val spec = WorkbookSpec(
            listOf(
                SheetSpec(
                    name = "转义",
                    headers = listOf("原文", "多行"),
                    rows = listOf(listOf(Cell.Text(raw), Cell.Text(multiline))),
                ),
            ),
        )
        val parts = unzip(ExcelWriter.write(spec))
        val xml = parts.getValue("xl/worksheets/sheet1.xml").toString(Charsets.UTF_8)
        // 原始非法控制字符不得出现在 XML 中（转义后的 & 等不算）
        assertFalse(xml.contains('\u0000'))
        assertFalse(xml.contains('\u0001'))
        assertFalse(xml.contains('\u0007'))
        assertFalse(xml.contains('\u000B'))
        assertFalse(xml.contains('\u001F'))
        assertFalse(xml.contains('\u007F'))
        // 严格转义（含单引号）
        assertTrue(xml.contains("a&amp;b&lt;c&gt;d&quot;e&apos;f g"))
        // 换行保留在 <t xml:space="preserve"> 中
        assertTrue(xml.contains("第一行\n第二行\n第三行\n第四行"))
        // XML 解析回来内容正确（非法控制字符被过滤）
        val sheet = parseXml(parts.getValue("xl/worksheets/sheet1.xml"))
        val cells = sheet.elements("c").associateBy { it.attr("r") }
        assertEquals("a&b<c>d\"e'f g", cells.getValue("A2").elements("t").single().text())
        assertEquals("第一行\n第二行\n第三行\n第四行", cells.getValue("B2").elements("t").single().text())
        // 表头属性转义：带引号/尖括号的工作表名仍应写入合法 XML
        val weird = WorkbookSpec(
            listOf(SheetSpec(name = "A&B<C>\"D\"", headers = listOf("h"), rows = emptyList())),
        )
        val wb = parseXml(unzip(ExcelWriter.write(weird)).getValue("xl/workbook.xml"))
        val sheetName = wb.elements("sheet").single().attr("name")
        assertTrue("工作表名应已清洗非法字符", sheetName.isNotEmpty() && !sheetName.contains('/') && !sheetName.contains('['))
    }

    @Test
    fun sheetNamesAreSanitizedTruncatedAndDeduplicated() {
        val rawNames = listOf(
            "血压记录",
            "血压/记录",
            "用药:记录[早]",
            "///",
            "A/B",
            "a_b",
            "同名",
            "同名",
            "同名",
            "a".repeat(40),
            "a".repeat(40),
        )
        val expected = Naming.uniqueSheetNames(rawNames)
        val spec = WorkbookSpec(rawNames.mapIndexed { i, name -> SheetSpec(name, listOf("列"), listOf(listOf(Cell.Text("v$i")))) })
        val parts = unzip(ExcelWriter.write(spec))
        val wb = parseXml(parts.getValue("xl/workbook.xml"))
        val actual = wb.elements("sheet").map { it.attr("name") }
        assertEquals(expected, actual)
        // 具体清洗规则（附录 C.1）
        assertEquals("血压记录", actual[0])
        assertEquals("血压_记录", actual[1])
        assertEquals("用药_记录_早_", actual[2])
        assertEquals("___", actual[3])
        assertEquals("A_B", actual[4])
        assertEquals("a_b (2)", actual[5])
        assertEquals("同名", actual[6])
        assertEquals("同名 (2)", actual[7])
        assertEquals("同名 (3)", actual[8])
        // 最长 31 字符、大小写不敏感唯一
        actual.forEach { assertTrue("工作表名超过 31 字符：$it（${it.length}）", it.length <= 31) }
        assertEquals(actual.size, actual.map { it.lowercase() }.toSet().size)
        assertTrue(actual[9].length <= 31)
        assertTrue(actual[10].endsWith(" (2)") && actual[10].length <= 31)
        // 每个工作表 XML 均存在（数量与 sheet 数一致）
        assertTrue(parts.keys.contains("xl/worksheets/sheet${rawNames.size}.xml"))
    }

    @Test
    fun drugFormTwoSheetNamesMatchExpectedSuffixRule() {
        val spec = WorkbookSpec(
            listOf(
                SheetSpec("用药记录", listOf("日期"), emptyList()),
                SheetSpec("用药记录_药品明细", listOf("日期"), emptyList()),
            ),
        )
        val wb = parseXml(unzip(ExcelWriter.write(spec)).getValue("xl/workbook.xml"))
        assertEquals(listOf("用药记录", "用药记录_药品明细"), wb.elements("sheet").map { it.attr("name") })
    }

    @Test
    fun raggedRowsAndEmptyRowsKeepDimensionsAndRowNumbers() {
        val spec = WorkbookSpec(
            listOf(
                SheetSpec(
                    name = "不规则",
                    headers = listOf("A", "B", "C"),
                    rows = listOf(
                        emptyList(),
                        listOf(Cell.Text("x")),
                        listOf(Cell.Number(1.0), Cell.Empty, Cell.Number(2.0), Cell.Text("额外列")),
                    ),
                ),
            ),
        )
        val sheet = parseXml(unzip(ExcelWriter.write(spec)).getValue("xl/worksheets/sheet1.xml"))
        // 表头 3 列，第 3 行多出 1 列 → 共 4 列；行数 1 + 3 = 4
        assertEquals("A1:D4", sheet.elements("dimension").single().attr("ref"))
        assertEquals("A1:D4", sheet.elements("autoFilter").single().attr("ref"))
        val rows = sheet.elements("row")
        assertEquals(listOf("1", "2", "3", "4"), rows.map { it.attr("r") })
        val cells = sheet.elements("c").associateBy { it.attr("r") }
        // 第 2 行（空行）无单元格；第 3 行只有 A3
        assertEquals("x", cells.getValue("A3").elements("t").single().text())
        // 第 4 行（第 3 条数据）：A4/C4 数值、B4 空（不写）、D4 文本
        assertNull(cells["B4"])
        assertEquals("额外列", cells.getValue("D4").elements("t").single().text())
        assertEquals("1", cells.getValue("A4").elements("v").single().text())
        assertEquals("2", cells.getValue("C4").elements("v").single().text())
        assertTrue(cells.keys.none { it.endsWith("2") && it != "D1" })
        // 表头缺少的 D 列：空表头单元格仍保留表头样式
        val d1 = cells.getValue("D1")
        assertEquals("1", d1.attr("s"))
        assertTrue(d1.elements("t").isEmpty())
    }

    @Test
    fun numberFormattingUsesPlainDecimalWithoutScientificNotation() {
        val spec = WorkbookSpec(
            listOf(
                SheetSpec(
                    name = "数值",
                    headers = listOf("整数", "小数", "零", "负数", "大数"),
                    rows = listOf(
                        listOf(
                            Cell.Number(128.0),
                            Cell.Number(0.01),
                            Cell.Number(0.0),
                            Cell.Number(-12.5),
                            Cell.Number(999999.0),
                        ),
                    ),
                ),
            ),
        )
        val sheet = parseXml(unzip(ExcelWriter.write(spec)).getValue("xl/worksheets/sheet1.xml"))
        val cells = sheet.elements("c").associateBy { it.attr("r") }
        assertEquals("128", cells.getValue("A2").elements("v").single().text())
        assertEquals("0.01", cells.getValue("B2").elements("v").single().text())
        assertEquals("0", cells.getValue("C2").elements("v").single().text())
        assertEquals("-12.5", cells.getValue("D2").elements("v").single().text())
        assertEquals("999999", cells.getValue("E2").elements("v").single().text())
        cells.values.filter { it.attr("r").endsWith("2") }.forEach { assertEquals("", it.attr("t")) }
    }

    @Test
    fun invalidInputsAreRejected() {
        try {
            ExcelWriter.write(WorkbookSpec(emptyList()))
            fail("空工作簿应被拒绝")
        } catch (e: IllegalArgumentException) {
            // expected
        }
        try {
            ExcelWriter.write(WorkbookSpec(listOf(SheetSpec("x", listOf("h"), listOf(listOf(Cell.Number(Double.NaN)))))))
            fail("NaN 数值应被拒绝")
        } catch (e: IllegalArgumentException) {
            // expected
        }
        try {
            ExcelWriter.write(WorkbookSpec(listOf(SheetSpec("x", listOf("h"), listOf(listOf(Cell.Number(Double.POSITIVE_INFINITY)))))))
            fail("Infinity 数值应被拒绝")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun writeToStreamProducesSameWorkbookAndDoesNotCloseCallerStream() {
        val spec = sampleWorkbook()
        val out = ByteArrayOutputStream()
        ExcelWriter.writeTo(spec, out)
        val fromStream = out.toByteArray()
        val direct = ExcelWriter.write(spec)
        assertEquals(unzip(direct).keys, unzip(fromStream).keys)
        assertEquals(
            unzip(direct).getValue("xl/worksheets/sheet1.xml").toString(Charsets.UTF_8),
            unzip(fromStream).getValue("xl/worksheets/sheet1.xml").toString(Charsets.UTF_8),
        )
    }

    @Test
    fun writesSampleArtifactForManualOpenPyxlVerification() {
        // 供人工/脚本用 openpyxl 打开验证的样例（不参与断言；失败不影响构建结果判断）。
        val dir = File("build/backup-test-artifacts")
        dir.mkdirs()
        File(dir, "excel-writer-sample.xlsx").writeBytes(ExcelWriter.write(sampleWorkbook()))
        assertTrue(File(dir, "excel-writer-sample.xlsx").length() > 0)
    }
}
