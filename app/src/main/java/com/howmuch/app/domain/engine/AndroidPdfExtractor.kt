package com.howmuch.app.domain.engine

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayInputStream

sealed class PdfExtractResult {
    data class Text(val text: String, val pageCount: Int) : PdfExtractResult()
    data class PasswordRequired(val isWrongPassword: Boolean) : PdfExtractResult()
    data class Error(val message: String) : PdfExtractResult()
}

object AndroidPdfExtractor {
    @Volatile
    private var initialized = false

    fun extractText(context: Context?, bytes: ByteArray, password: String?): PdfExtractResult {
        return try {
            if (!initialized && context != null) synchronized(this) {
                if (!initialized) {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    initialized = true
                }
            }
            val pwd = password ?: ""
            PDDocument.load(ByteArrayInputStream(bytes), pwd).use { doc ->
                val stripper = PDFTextStripper().apply {
                    sortByPosition = true
                }
                val text = stripper.getText(doc)
                PdfExtractResult.Text(text = text, pageCount = doc.numberOfPages)
            }
        } catch (_: InvalidPasswordException) {
            PdfExtractResult.PasswordRequired(isWrongPassword = !password.isNullOrBlank())
        } catch (t: Throwable) {
            PdfExtractResult.Error(t.message ?: t.javaClass.simpleName)
        }
    }
}
