package com.healthmanager.app.backup

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** 测试用 xlsx 探针：解包 ZIP、解析 workbook/worksheet，读取表名、表头、行、单元格类型、冻结与筛选。 */
internal data class ProbeCell(
    val ref: String,
    val isNumber: Boolean,
    val value: String,
)

internal class ProbeSheet(
    val name: String,
    val colCount: Int,
    val headers: List<ProbeCell?>,
    val rows: List<List<ProbeCell?>>,
    val autoFilter: String?,
    val frozenFirstRow: Boolean,
    val rawXml: String,
) {
    fun headerValues(): List<String> = headers.map { it?.value ?: "" }
    fun rowValues(index: Int): List<String?> = rows[index].map { it?.value }
    fun rowIsNumber(index: Int): List<Boolean> = rows[index].map { it?.isNumber ?: false }
}

internal class XlsxProbe(bytes: ByteArray) {
    val parts: Map<String, ByteArray>
    private val documents = HashMap<String, Document>()

    val sheetNames: List<String>
    val sheetCount: Int

    init {
        require(bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) { "不是 ZIP 包" }
        parts = unzip(bytes)
        val wb = doc("xl/workbook.xml")
        val sheets = wb.getElementsByTagName("sheet")
        sheetNames = (0 until sheets.length).map { (sheets.item(it) as Element).getAttribute("name") }
        sheetCount = sheetNames.size
    }

    fun partText(name: String): String = parts[name]?.toString(Charsets.UTF_8) ?: error("缺少部件 $name")

    fun sheet(index: Int): ProbeSheet {
        val raw = partText("xl/worksheets/sheet${index + 1}.xml")
        val doc = doc("xl/worksheets/sheet${index + 1}.xml")
        val dim = doc.getElementsByTagName("dimension").let { if (it.length == 0) null else (it.item(0) as Element).getAttribute("ref") }
        var colCount = 0
        var lastRow = 1
        if (dim != null) {
            val m = Regex("""([A-Z]+)(\d+):([A-Z]+)(\d+)""").matchEntire(dim)
            if (m != null) {
                colCount = colIndex(m.groupValues[3]) + 1
                lastRow = m.groupValues[4].toInt()
            }
        }
        val cellMap = HashMap<String, ProbeCell>()
        val cells = doc.getElementsByTagName("c")
        var maxCol = 0
        for (i in 0 until cells.length) {
            val c = cells.item(i) as Element
            val ref = c.getAttribute("r")
            val m = Regex("""([A-Z]+)(\d+)""").matchEntire(ref) ?: continue
            val col = colIndex(m.groupValues[1])
            maxCol = maxOf(maxCol, col + 1)
            val type = c.getAttribute("t")
            val probe = if (type == "inlineStr") {
                val ts = c.getElementsByTagName("t")
                if (ts.length == 0) null else ProbeCell(ref, false, (ts.item(0) as Element).textContent)
            } else {
                val vs = c.getElementsByTagName("v")
                if (vs.length == 0) null else ProbeCell(ref, true, (vs.item(0) as Element).textContent)
            }
            if (probe != null) cellMap[ref] = probe
        }
        if (colCount == 0) colCount = maxCol
        val headers = (0 until colCount).map { c -> cellMap["${colName(c)}1"] }
        val rows = ArrayList<List<ProbeCell?>>()
        for (r in 2..lastRow) {
            rows.add((0 until colCount).map { c -> cellMap["${colName(c)}$r"] })
        }
        val autoFilter = doc.getElementsByTagName("autoFilter").let {
            if (it.length == 0) null else (it.item(0) as Element).getAttribute("ref")
        }
        val panes = doc.getElementsByTagName("pane")
        val frozen = panes.length > 0 && (panes.item(0) as Element).let {
            it.getAttribute("state") == "frozen" && it.getAttribute("ySplit") == "1"
        }
        return ProbeSheet(
            name = sheetNames[index],
            colCount = colCount,
            headers = headers,
            rows = rows,
            autoFilter = autoFilter,
            frozenFirstRow = frozen,
            rawXml = raw,
        )
    }

    private fun doc(name: String): Document = documents.getOrPut(name) {
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }.newDocumentBuilder()
            .parse(ByteArrayInputStream(parts[name] ?: error("缺少部件 $name")))
    }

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

    private fun colIndex(letters: String): Int {
        var n = 0
        for (ch in letters) {
            require(ch in 'A'..'Z') { "非法列名 $letters" }
            n = n * 26 + (ch - 'A' + 1)
        }
        return n - 1
    }

    private fun colName(index: Int): String {
        var n = index
        val sb = StringBuilder()
        while (n >= 0) {
            sb.append('A' + (n % 26))
            n = n / 26 - 1
        }
        return sb.reverse().toString()
    }
}
