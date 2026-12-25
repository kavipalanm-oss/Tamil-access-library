package com.kavibalan.tamilaccesslibrary

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.googlecode.tesseract.android.TessBaseAPI
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Two-stage PDF text pipeline:
 * 1) Preserve embedded PDF text through PDFBox whenever it is usable.
 * 2) Render only pages without usable text and recognize them with offline Tamil/English Tesseract.
 *
 * OCR models are downloaded once into app-private storage. No book content is uploaded.
 */
internal class OcrControl {
    @Volatile private var paused = false
    @Volatile private var cancelled = false
    fun pause() { paused = true }
    fun resume() { paused = false }
    fun cancel() { cancelled = true; paused = false }
    fun checkpoint() {
        while (paused && !cancelled) Thread.sleep(100)
        if (cancelled || Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException("OCR_CANCELLED")
    }
}

internal object PdfOcrEngine {
    private const val DATA_DIR = "tesseract"
    private const val MODEL_BASE =
        "https://raw.githubusercontent.com/tesseract-ocr/tessdata_best/main/"

    fun extractText(
        context: Context,
        pdfFile: File,
        onProgress: (String) -> Unit = {},
        onPageProgress: (Int, Int) -> Unit = { _, _ -> },
        control: OcrControl? = null,
        onPartialText: (String) -> Unit = {}
    ): String {
        require(pdfFile.isFile && pdfFile.length() > 0L) { "PDF கோப்பு காலியாக உள்ளது." }
        PDFBoxResourceLoader.init(context.applicationContext)

        val pageTexts = mutableListOf<String>()
        val pagesNeedingOcr = mutableListOf<Int>()
        var completedPages = 0
        PDDocument.load(pdfFile).use { document ->
            require(!document.isEncrypted) { "கடவுச்சொல் பாதுகாப்புள்ள PDF-ஐ இப்போது திறக்க முடியவில்லை." }
            val totalPages = document.numberOfPages
            require(totalPages > 0) { "இந்த PDF-ல் பக்கங்கள் இல்லை." }
            onPageProgress(0, totalPages)
            for (pageIndex in 0 until totalPages) {
                control?.checkpoint()
                onProgress("PDF உரையைப் படிக்கிறது: ${pageIndex + 1}/$totalPages")
                val stripper = PDFTextStripper().apply {
                    startPage = pageIndex + 1
                    endPage = pageIndex + 1
                    sortByPosition = true
                }
                val extracted = stripper.getText(document)
                if (isUsableText(extracted)) {
                    pageTexts.add(extracted)
                    completedPages++
                    onPageProgress(completedPages, totalPages)
                } else {
                    pageTexts.add("")
                    pagesNeedingOcr.add(pageIndex)
                }
                onPartialText(pageTexts.joinToString("\n\n").trim())
            }
        }

        if (pagesNeedingOcr.isEmpty()) {
            return pageTexts.joinToString("\n\n").also {
                require(it.isNotBlank()) { "இந்த PDF-ல் வாசிக்கக்கூடிய உரை கிடைக்கவில்லை." }
            }
        }

        onProgress("தமிழ் OCR மொழித் தரவைத் தயாரிக்கிறது…")
        ensureModel(context, "tam")
        ensureModel(context, "eng")
        val dataPath = File(context.filesDir, DATA_DIR).absolutePath
        val tess = TessBaseAPI()
        check(tess.init(dataPath, "tam+eng")) {
            tess.recycle()
            "External OCR-ஐ தொடங்க முடியவில்லை. மொழித் தரவை மீண்டும் பதிவிறக்கவும்."
        }

        try {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    for (pageIndex in pagesNeedingOcr) {
                        control?.checkpoint()
                        onProgress("External OCR வாசிக்கிறது: ${pageIndex + 1}/${renderer.pageCount}")
                        val page = renderer.openPage(pageIndex)
                        val bitmap = try {
                            val maxDimension = maxOf(page.width, page.height).coerceAtLeast(1)
                            val scale = minOf(2.5f, 3000f / maxDimension)
                            val width = (page.width * scale).toInt().coerceAtLeast(1)
                            val height = (page.height * scale).toInt().coerceAtLeast(1)
                            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { image ->
                                image.eraseColor(Color.WHITE)
                                page.render(image, Rect(0, 0, width, height), null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            }
                        } finally {
                            page.close()
                        }
                        val prepared = improveForOcr(bitmap)
                        try {
                            tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
                            tess.setImage(prepared)
                            pageTexts[pageIndex] = tess.getUTF8Text().orEmpty()
                            completedPages++
                            onPageProgress(completedPages, renderer.pageCount)
                            onPartialText(pageTexts.joinToString("\n\n").trim())
                        } finally {
                            if (prepared !== bitmap) prepared.recycle()
                            bitmap.recycle()
                        }
                    }
                }
            }
        } finally {
            tess.recycle()
        }

        val result = pageTexts.joinToString("\n\n").trim()
        require(result.isNotBlank()) { "இந்த PDF-ல் இருந்து உரையை OCR மூலம் பெற முடியவில்லை." }
        return result
    }

    fun extractImageText(context: Context, bitmap: Bitmap, onProgress: (String) -> Unit = {}, control: OcrControl? = null): String {
        control?.checkpoint()
        ensureModel(context, "tam")
        ensureModel(context, "eng")
        onProgress("External OCR படத்தைப் படிக்கிறது…")
        val tess = TessBaseAPI()
        check(tess.init(File(context.filesDir, DATA_DIR).absolutePath, "tam+eng")) {
            tess.recycle()
            "External OCR-ஐ தொடங்க முடியவில்லை. மொழித் தரவை மீண்டும் பதிவிறக்கவும்."
        }
        return try {
            control?.checkpoint()
            val prepared = improveForOcr(bitmap)
            try {
                tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
                tess.setImage(prepared)
                tess.getUTF8Text().orEmpty().trim().also {
                    require(it.isNotBlank()) { "இந்தப் படத்தில் இருந்து உரையை OCR மூலம் பெற முடியவில்லை." }
                }
            } finally {
                prepared.recycle()
            }
        } finally {
            tess.recycle()
        }
    }

    fun downloadLanguageData(context: Context, onProgress: (String) -> Unit = {}) {
        onProgress("தமிழ் OCR மொழித் தரவைப் பதிவிறக்குகிறது…")
        ensureModel(context, "tam")
        onProgress("ஆங்கில OCR மொழித் தரவைப் பதிவிறக்குகிறது…")
        ensureModel(context, "eng")
    }

    fun isLanguageDataInstalled(context: Context): Boolean {
        val folder = File(context.filesDir, "$DATA_DIR/tessdata")
        return listOf("tam", "eng").all { language ->
            File(folder, "$language.traineddata").let { it.isFile && it.length() > 100_000L }
        }
    }

    private fun isUsableText(text: String): Boolean {
        val letters = text.count { it.isLetter() }
        return letters >= 12
    }

    private fun ensureModel(context: Context, language: String) {
        val root = File(context.filesDir, DATA_DIR)
        val tessdata = File(root, "tessdata")
        if (!tessdata.exists()) check(tessdata.mkdirs()) { "OCR தரவுக் கோப்புறையை உருவாக்க முடியவில்லை." }
        val model = File(tessdata, "$language.traineddata")
        if (model.isFile && model.length() > 100_000L) return

        val temporary = File(tessdata, "$language.traineddata.download")
        val connection = (URL(MODEL_BASE + "$language.traineddata").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 60000
            requestMethod = "GET"
        }
        try {
            connection.connect()
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "OCR மொழித் தரவைப் பதிவிறக்க முடியவில்லை (HTTP ${connection.responseCode})."
            }
            connection.inputStream.use { input ->
                temporary.outputStream().use { output -> input.copyTo(output) }
            }
            check(temporary.length() > 100_000L) { "பதிவிறக்கப்பட்ட OCR மொழித் தரவு முழுமையில்லை." }
            if (model.exists()) model.delete()
            check(temporary.renameTo(model)) { "OCR மொழித் தரவைச் சேமிக்க முடியவில்லை." }
        } finally {
            connection.disconnect()
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun improveForOcr(source: Bitmap): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = android.graphics.ColorMatrixColorFilter(
                android.graphics.ColorMatrix().apply {
                    val contrast = 1.35f
                    val translate = 128f * (1f - contrast)
                    val red = 0.213f * contrast
                    val green = 0.715f * contrast
                    val blue = 0.072f * contrast
                    set(floatArrayOf(
                        red, green, blue, 0f, translate,
                        red, green, blue, 0f, translate,
                        red, green, blue, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    ))
                }
            )
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
    }
}
