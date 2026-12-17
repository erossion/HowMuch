package com.howmuch.app.domain.engine

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

data class XlsxSheetData(
    val name: String,
    val rows: List<List<String>>
)

object XlsxBillReader {

    private val BUILT_IN_DATE_NUM_FMT_IDS = setOf(
        14, 15, 16, 17, 18, 19, 20, 21, 22,
        27, 28, 29, 30, 31, 32, 33, 34, 35, 36,
        45, 46, 47,
        50, 51, 52, 53, 54, 55, 56, 57, 58
    )

    fun readRows(inputStream: InputStream): List<List<String>> {
        val bytes = inputStream.readBounded()
        return readAllSheets(bytes).firstOrNull { it.rows.isNotEmpty() }?.rows.orEmpty()
    }

    fun readAllSheets(bytes: ByteArray, cacheDir: File? = null): List<XlsxSheetData> {
        if (bytes.isEmpty()) return emptyList()
        val tmpFile = if (cacheDir != null && cacheDir.isDirectory) {
            File.createTempFile("howmuch_xlsx_", ".xlsx", cacheDir)
        } else {
            File.createTempFile("howmuch_xlsx_", ".xlsx")
        }
        try {
            tmpFile.writeBytes(bytes)
            ZipFile(tmpFile).use { zip ->
                val entryByNormPath = linkedMapOf<String, ZipEntry>()
                require(zip.size() <= 2048) { "表格内文件数量过多" }
                var remaining = 32 * 1024 * 1024
                val enumEntries = zip.entries()
                while (enumEntries.hasMoreElements()) {
                    val entry = enumEntries.nextElement()
                    if (!entry.isDirectory) {
                        val norm = normalizePath(entry.name)
                        entryByNormPath[norm] = entry
                    }
                }

                fun readEntry(normPath: String): ByteArray? =
                    entryByNormPath[normPath]?.let { entry ->
                        zip.getInputStream(entry).use { it.readBounded(remaining) }.also { remaining -= it.size }
                    }

                val sharedStrings = readEntry("xl/sharedstrings.xml")
                    ?.let { parseSharedStrings(it) }
                    ?: emptyList()

                val dateStyleIndices = readEntry("xl/styles.xml")
                    ?.let { parseDateStyleIndices(it) }
                    ?: emptySet()

                val sheetDefs = resolveSheetTargets(
                    workbookBytes = readEntry("xl/workbook.xml"),
                    relsBytes = readEntry("xl/_rels/workbook.xml.rels"),
                    entryKeys = entryByNormPath.keys
                )

                return sheetDefs.mapNotNull { (sheetName, normPath) ->
                    val sheetBytes = readEntry(normPath) ?: return@mapNotNull null
                    val rows = parseSheet(sheetBytes, sharedStrings, dateStyleIndices)
                    XlsxSheetData(name = sheetName, rows = rows)
                }
            }
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    private fun normalizePath(raw: String): String =
        raw.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)

    private fun resolveSheetTargets(
        workbookBytes: ByteArray?,
        relsBytes: ByteArray?,
        entryKeys: Set<String>
    ): List<Pair<String, String>> {
        val relMap = mutableMapOf<String, String>()
        if (relsBytes != null) {
            runCatching {
                val doc = newXmlBuilder().parse(ByteArrayInputStream(relsBytes))
                for (el in allElementsByLocalName(doc.documentElement, "Relationship")) {
                    val id = el.getAttribute("Id")
                    val target = el.getAttribute("Target")
                    if (id.isNotBlank() && target.isNotBlank()) {
                        val cleaned = target.replace('\\', '/').trimStart('/')
                        val full = if (cleaned.startsWith("xl/", ignoreCase = true)) cleaned else "xl/$cleaned"
                        relMap[id] = full.lowercase(Locale.ROOT)
                    }
                }
            }
        }

        val resolved = mutableListOf<Pair<String, String>>()
        if (workbookBytes != null) {
            runCatching {
                val doc = newXmlBuilder().parse(ByteArrayInputStream(workbookBytes))
                for (sheetEl in allElementsByLocalName(doc.documentElement, "sheet")) {
                    val name = sheetEl.getAttribute("name").ifBlank { "Sheet${resolved.size + 1}" }
                    val rId = attrAnyNs(sheetEl, "id").orEmpty()
                    val target = relMap[rId]
                    if (target != null && target in entryKeys) {
                        resolved += name to target
                    }
                }
            }
        }
        if (resolved.isNotEmpty()) return resolved

        return entryKeys
            .filter { it.startsWith("xl/worksheets/") && it.endsWith(".xml") }
            .sortedWith(compareBy({ Regex("(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE }, { it }))
            .mapIndexed { idx, path -> "Sheet${idx + 1}" to path }
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val doc = newXmlBuilder().parse(ByteArrayInputStream(bytes))
        val siNodes = allElementsByLocalName(doc.documentElement, "si")
        return siNodes.map { si ->
            val sb = StringBuilder()
            for (tEl in allElementsByLocalName(si, "t")) {
                sb.append(tEl.textContent.orEmpty())
            }
            sb.toString()
        }
    }

    private fun parseDateStyleIndices(bytes: ByteArray): Set<Int> {
        val dateStyleIndices = mutableSetOf<Int>()
        runCatching {
            val doc = newXmlBuilder().parse(ByteArrayInputStream(bytes))
            val customDateNumFmts = mutableSetOf<Int>()
            for (el in allElementsByLocalName(doc.documentElement, "numFmt")) {
                val id = el.getAttribute("numFmtId").toIntOrNull() ?: continue
                val code = el.getAttribute("formatCode")
                if (isExcelDateFormatCode(code)) {
                    customDateNumFmts += id
                }
            }

            val cellXfs = allElementsByLocalName(doc.documentElement, "cellXfs").firstOrNull() ?: return@runCatching
            val xfs = directChildrenByLocalName(cellXfs, "xf")
            xfs.forEachIndexed { idx, xf ->
                val numFmtId = xf.getAttribute("numFmtId").toIntOrNull() ?: return@forEachIndexed
                if (numFmtId in BUILT_IN_DATE_NUM_FMT_IDS || numFmtId in customDateNumFmts) {
                    dateStyleIndices += idx
                }
            }
        }
        return dateStyleIndices
    }

    private fun isExcelDateFormatCode(rawCode: String): Boolean {
        if (rawCode.isBlank()) return false
        val cleaned = rawCode
            .replace(Regex("\"[^\"]*\""), "")
            .replace(Regex("\\[[^\\]]*\\]"), "")
            .lowercase(Locale.ROOT)
        if (cleaned.contains("general") || cleaned.contains("#") || cleaned.contains("0.00")) return false
        return cleaned.contains("yy") || cleaned.contains("dd") ||
            cleaned.contains("hh:mm") || (cleaned.contains("yyyy") && cleaned.contains("mm"))
    }

    private fun parseSheet(
        bytes: ByteArray,
        sharedStrings: List<String>,
        dateStyleIndices: Set<Int>
    ): List<List<String>> {
        val doc = newXmlBuilder().parse(ByteArrayInputStream(bytes))
        val rowNodes = allElementsByLocalName(doc.documentElement, "row")
        val rows = ArrayList<List<String>>(rowNodes.size)
        for (rowEl in rowNodes) {
            val cellNodes = directChildrenByLocalName(rowEl, "c")
            val rowMap = sortedMapOf<Int, String>()
            var runningCol = 0
            for (cellEl in cellNodes) {
                val ref = cellEl.getAttribute("r")
                val colIdx = if (ref.isNotBlank()) columnIndexFromRef(ref) else runningCol
                runningCol = colIdx + 1

                val type = cellEl.getAttribute("t")
                val styleIdx = cellEl.getAttribute("s").toIntOrNull()
                val value = when (type) {
                    "s" -> {
                        val idx = firstDescendantText(cellEl, "v")?.trim()?.toIntOrNull()
                        if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                    }
                    "inlineStr" -> {
                        val isEl = directChildrenByLocalName(cellEl, "is").firstOrNull() ?: cellEl
                        allElementsByLocalName(isEl, "t").joinToString("") { it.textContent.orEmpty() }
                    }
                    "str", "e" -> firstDescendantText(cellEl, "v").orEmpty()
                    "b" -> if (firstDescendantText(cellEl, "v")?.trim() == "1") "TRUE" else "FALSE"
                    else -> {
                        val rawNum = firstDescendantText(cellEl, "v").orEmpty().trim()
                        val serial = rawNum.toDoubleOrNull()
                        if (serial != null && styleIdx != null && styleIdx in dateStyleIndices && serial in 1.0..2958465.0) {
                            excelSerialToDateTime(serial)
                        } else {
                            rawNum
                        }
                    }
                }
                rowMap[colIdx] = cleanCellText(value)
            }
            if (rowMap.isNotEmpty()) {
                val maxCol = rowMap.lastKey()
                rows += MutableList(maxCol + 1) { idx -> rowMap[idx].orEmpty() }
            }
        }
        return rows
    }

    fun excelSerialToDateTime(serial: Double): String {
        val wholeDays = serial.toLong()
        val fracDay = (serial - wholeDays).coerceIn(0.0, 0.999999)
        val totalSeconds = (fracDay * 86400.0).roundToLong()
        val adjustedDays = if (wholeDays > 60) wholeDays - 1 else wholeDays

        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA).apply {
            clear()
            set(1899, Calendar.DECEMBER, 31, 0, 0, 0)
            add(Calendar.DAY_OF_YEAR, adjustedDays.toInt())
            add(Calendar.SECOND, totalSeconds.toInt())
        }
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }
        return sdf.format(cal.time)
    }

    private fun cleanCellText(raw: String): String =
        raw.trim { it <= ' ' || it == '\uFEFF' || it == '\u00A0' }

    private fun newXmlBuilder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { isExpandEntityReferences = false }
        runCatching { setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true) }
    }.newDocumentBuilder()

    private fun localNameOf(node: Node): String =
        node.localName ?: node.nodeName.substringAfter(':')

    private fun allElementsByLocalName(root: Element?, target: String): List<Element> {
        if (root == null) return emptyList()
        val out = mutableListOf<Element>()
        fun walk(el: Element) {
            val children = el.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i) as? Element ?: continue
                if (localNameOf(child) == target) {
                    out += child
                }
                walk(child)
            }
        }
        walk(root)
        return out
    }

    private fun directChildrenByLocalName(parent: Element, target: String): List<Element> {
        val out = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localNameOf(child) == target) {
                out += child
            }
        }
        return out
    }

    private fun firstDescendantText(el: Element, target: String): String? =
        allElementsByLocalName(el, target).firstOrNull()?.textContent

    private fun attrAnyNs(el: Element, localAttrName: String): String? {
        val direct = el.getAttribute(localAttrName)
        if (direct.isNotBlank()) return direct
        val attrs = el.attributes
        for (i in 0 until attrs.length) {
            val attr = attrs.item(i)
            val name = attr.localName ?: attr.nodeName.substringAfter(':')
            if (name == localAttrName && !attr.nodeValue.isNullOrBlank()) {
                return attr.nodeValue
            }
        }
        return null
    }

    private fun columnIndexFromRef(ref: String): Int {
        var col = 0
        for (ch in ref) {
            if (!ch.isLetter()) break
            col = col * 26 + (ch.uppercaseChar() - 'A' + 1)
        }
        return (col - 1).coerceAtLeast(0)
    }
}
