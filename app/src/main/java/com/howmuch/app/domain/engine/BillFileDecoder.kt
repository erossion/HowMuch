package com.howmuch.app.domain.engine

import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import java.io.File
import java.nio.charset.Charset
import java.util.Locale

sealed class BillDecodeResult {
    data class Success(val report: BillParseReport) : BillDecodeResult()
    data class PasswordRequired(
        val isPdf: Boolean,
        val isWrongPassword: Boolean,
        val fileName: String
    ) : BillDecodeResult()

    data class Error(
        val message: String,
        val diagnostics: List<String> = emptyList()
    ) : BillDecodeResult()
}

object BillFileDecoder {

    fun decodeBillFile(
        bytes: ByteArray,
        fileName: String,
        password: String? = null,
        pdfExtractor: (ByteArray, String?) -> PdfExtractResult,
        depth: Int = 0,
        cacheDir: File? = null
    ): BillDecodeResult {
        if (bytes.isEmpty()) {
            return BillDecodeResult.Error("选中的文件为空 (0 字节)")
        }
        if (depth > 2) {
            return BillDecodeResult.Error("压缩包嵌套层级过深，请先手动解压后再试")
        }

        val lowerName = fileName.lowercase(Locale.ROOT)
        val isPdfMagic = bytes.size >= 4 &&
            bytes[0] == 0x25.toByte() && // %
            bytes[1] == 0x50.toByte() && // P
            bytes[2] == 0x44.toByte() && // D
            bytes[3] == 0x46.toByte()    // F

        val isZipMagic = bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && // P
            bytes[1] == 0x4B.toByte()    // K

        // Check legacy binary OLE2 (.xls) magic: D0 CF 11 E0 A1 B1 1A E1
        val isLegacyXlsMagic = bytes.size >= 8 &&
            bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte() &&
            bytes[2] == 0x11.toByte() && bytes[3] == 0xE0.toByte()

        if (isLegacyXlsMagic || lowerName.endsWith(".xls")) {
            return BillDecodeResult.Error(
                message = "暂不支持老式二进制 .xls 格式，请导出或另存为 .xlsx、.csv 或 .pdf 格式",
                diagnostics = listOf("文件名: $fileName", "检测到旧版 Excel (.xls) 文件头")
            )
        }

        if (isPdfMagic || lowerName.endsWith(".pdf")) {
            return when (val res = pdfExtractor(bytes, password)) {
                is PdfExtractResult.PasswordRequired -> BillDecodeResult.PasswordRequired(
                    isPdf = true,
                    isWrongPassword = res.isWrongPassword,
                    fileName = fileName
                )
                is PdfExtractResult.Error -> BillDecodeResult.Error(
                    message = "PDF 读取失败：${res.message}",
                    diagnostics = listOf("文件名: $fileName")
                )
                is PdfExtractResult.Text -> {
                    val report = PdfStatementParser.parsePdfText(res.text)
                    BillDecodeResult.Success(report)
                }
            }
        }

        if (isZipMagic || lowerName.endsWith(".xlsx") || lowerName.endsWith(".zip")) {
            return decodePkContainer(bytes, fileName, password, pdfExtractor, depth, cacheDir)
        }

        val csvReport = CsvBillParser.parseCsvWithDiagnostics(bytes)
        return BillDecodeResult.Success(csvReport)
    }

    private fun decodePkContainer(
        bytes: ByteArray,
        fileName: String,
        password: String?,
        pdfExtractor: (ByteArray, String?) -> PdfExtractResult,
        depth: Int,
        cacheDir: File?
    ): BillDecodeResult {
        val validCacheDir = cacheDir?.takeIf { it.isDirectory }
        val tmpZip = if (validCacheDir != null) {
            File.createTempFile("howmuch_pkg_", ".zip", validCacheDir)
        } else {
            File.createTempFile("howmuch_pkg_", ".zip")
        }
        val extractDir = createTempDirCompat("howmuch_unzip_", validCacheDir)
        try {
            tmpZip.writeBytes(bytes)
            val zipFile = ZipFile(tmpZip).apply {
                // Decode legacy GBK/GB18030 entry names (common in WeChat/Alipay Windows exports);
                // ZIP entries with UTF-8 flag bit still use UTF-8 automatically in zip4j.
                charset = Charset.forName("GB18030")
            }
            val entryNames = runCatching {
                zipFile.fileHeaders.map { it.fileName.replace('\\', '/').lowercase(Locale.ROOT) }
            }.getOrElse { emptyList() }

            val looksLikeXlsx = entryNames.any {
                it == "xl/workbook.xml" || it == "[content_types].xml" || it.startsWith("xl/worksheets/")
            }

            if (looksLikeXlsx) {
                return runCatching {
                    val sheets = XlsxBillReader.readAllSheets(bytes, validCacheDir)
                    if (sheets.isEmpty()) {
                        BillDecodeResult.Error(
                            message = "未能从 .xlsx 中读取到任何工作表",
                            diagnostics = listOf("文件名: $fileName", "ZIP条目: ${entryNames.take(8).joinToString(", ")}")
                        )
                    } else {
                        var bestReport: BillParseReport? = null
                        for (sheet in sheets) {
                            val report = CsvBillParser.parseTableWithDiagnostics(sheet.rows, "XLSX:${sheet.name}")
                            if (report.rows.isNotEmpty()) {
                                return@runCatching BillDecodeResult.Success(report)
                            }
                            if (bestReport == null || report.totalRawRows > bestReport.totalRawRows) {
                                bestReport = report
                            }
                        }
                        BillDecodeResult.Success(bestReport!!)
                    }
                }.getOrElse { e ->
                    BillDecodeResult.Error(
                        message = "XLSX 解析异常：${e.message ?: e.javaClass.simpleName}",
                        diagnostics = listOf("文件名: $fileName")
                    )
                }
            }

            // Otherwise treat as .zip archive (e.g. WeChat / Alipay official ZIP export)
            if (zipFile.isEncrypted) {
                if (password.isNullOrBlank()) {
                    return BillDecodeResult.PasswordRequired(
                        isPdf = false,
                        isWrongPassword = false,
                        fileName = fileName
                    )
                }
                zipFile.setPassword(password.toCharArray())
            }

            try {
                val headers = zipFile.fileHeaders
                require(headers.size <= 256) { "压缩包条目过多" }
                var remaining = 32 * 1024 * 1024
                headers.forEachIndexed { index, header ->
                    val ext = header.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (!header.isDirectory && ext in setOf("xlsx","csv","pdf","txt","zip") &&
                        !header.fileName.contains("__MACOSX") && !header.fileName.substringAfterLast('/').startsWith("._")) {
                        val safeName = File(extractDir, "bill-$index.$ext")
                        zipFile.getInputStream(header).use { input ->
                            safeName.outputStream().use { output ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    require(count <= remaining) { "解压后账单过大，请拆分导入" }
                                    output.write(buffer,0,count)
                                    remaining -= count
                                }
                            }
                        }
                    }
                }
            } catch (e: ZipException) {
                val wrongPwdHint = e.type == ZipException.Type.WRONG_PASSWORD ||
                    e.type == ZipException.Type.CHECKSUM_MISMATCH ||
                    e.message?.contains("password", ignoreCase = true) == true ||
                    e.message?.contains("crc", ignoreCase = true) == true ||
                    e.message?.contains("wrong", ignoreCase = true) == true
                if (zipFile.isEncrypted && wrongPwdHint) {
                    return BillDecodeResult.PasswordRequired(
                        isPdf = false,
                        isWrongPassword = !password.isNullOrBlank(),
                        fileName = fileName
                    )
                }
                return BillDecodeResult.Error(
                    message = "ZIP 解压失败：${e.message}",
                    diagnostics = listOf("文件名: $fileName")
                )
            }

            val candidates = extractDir.walkTopDown()
                .filter { it.isFile && !it.absolutePath.contains("__MACOSX") && !it.name.startsWith("._") }
                .sortedBy {
                    when (it.extension.lowercase(Locale.ROOT)) {
                        "xlsx" -> 0
                        "csv" -> 1
                        "pdf" -> 2
                        "txt" -> 3
                        else -> 9
                    }
                }
                .toList()

            if (candidates.isEmpty()) {
                return BillDecodeResult.Error(
                    message = "压缩包内未找到可用的账单文件",
                    diagnostics = listOf("文件名: $fileName", "包含条目: ${entryNames.take(10).joinToString(", ")}")
                )
            }

            var lastResult: BillDecodeResult? = null
            for (candidate in candidates) {
                if (candidate.extension.lowercase(Locale.ROOT) !in setOf("xlsx", "csv", "pdf", "txt", "zip")) continue
                val res = decodeBillFile(
                    bytes = candidate.readBytes(),
                    fileName = candidate.name,
                    password = password,
                    pdfExtractor = pdfExtractor,
                    depth = depth + 1,
                    cacheDir = validCacheDir
                )
                if (res is BillDecodeResult.Success && res.report.rows.isNotEmpty()) {
                    return res
                }
                lastResult = res
            }
            return lastResult ?: BillDecodeResult.Error("压缩包中未发现支持的 .xlsx / .csv / .pdf 文件")
        } finally {
            runCatching { tmpZip.delete() }
            runCatching { extractDir.deleteRecursively() }
        }
    }

    private fun createTempDirCompat(prefix: String, cacheDir: File? = null): File {
        val parent = cacheDir?.takeIf { it.isDirectory }
            ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
        val dir = File(parent, "$prefix${System.nanoTime()}")
        dir.mkdirs()
        return dir
    }
}
