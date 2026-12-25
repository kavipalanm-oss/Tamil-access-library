package com.kavibalan.tamilaccesslibrary

import android.os.Bundle
import android.graphics.Bitmap
import android.os.BatteryManager
import android.os.SystemClock
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Html
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipFile
import java.util.Locale
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.UUID

private enum class Page { HOME, READER, LIBRARY, SETTINGS, APPEARANCE, ACCESSIBILITY, PLAYBACK }
private enum class Language { TA, EN }
private data class BookItem(val title: String, val filename: String)

private class PageTurnSound {
    private val sampleRate = 22050
    private val samples: ShortArray = ShortArray(sampleRate * 16 / 100).also { buffer ->
        val random = Random(23L)
        for (i in buffer.indices) {
            val t = i.toDouble() / sampleRate
            val envelope = exp(-t * 18.0) * (0.55 + 0.45 * sin(PI * (t / 0.16)).coerceAtLeast(0.0))
            val noise = (random.nextDouble() * 2.0 - 1.0) * 0.20
            val softClick = sin(2.0 * PI * (520.0 - 2100.0 * t) * t) * 0.10
            buffer[i] = ((noise + softClick) * envelope * Short.MAX_VALUE * 0.72)
                .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }
    private val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build())
        .setAudioFormat(AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build())
        .setBufferSizeInBytes(samples.size * 2)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()

    init {
        track.write(samples, 0, samples.size)
        track.setVolume(0.35f)
    }

    fun play() {
        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
        track.reloadStaticData()
        track.play()
    }

    fun release() {
        track.release()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { TamilAccessApp() }
    }
}


private data class SpeechChunk(val text: String, val locale: Locale, val page: Int)

private fun speechChunks(pages: List<String>, firstPage: Int = 0): List<SpeechChunk> {
    fun localeFor(cp: Int): Locale = when (Character.UnicodeScript.of(cp)) {
        Character.UnicodeScript.TAMIL -> Locale("ta", "IN")
        Character.UnicodeScript.LATIN -> Locale.UK
        Character.UnicodeScript.DEVANAGARI -> Locale("hi", "IN")
        Character.UnicodeScript.BENGALI -> Locale("bn", "IN")
        Character.UnicodeScript.TELUGU -> Locale("te", "IN")
        Character.UnicodeScript.KANNADA -> Locale("kn", "IN")
        Character.UnicodeScript.MALAYALAM -> Locale("ml", "IN")
        Character.UnicodeScript.GUJARATI -> Locale("gu", "IN")
        Character.UnicodeScript.GURMUKHI -> Locale("pa", "IN")
        Character.UnicodeScript.SINHALA -> Locale("si", "LK")
        Character.UnicodeScript.ARABIC -> Locale("ar")
        Character.UnicodeScript.HEBREW -> Locale("he", "IL")
        Character.UnicodeScript.CYRILLIC -> Locale("ru", "RU")
        Character.UnicodeScript.GREEK -> Locale("el", "GR")
        Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> Locale("ja", "JP")
        Character.UnicodeScript.HANGUL -> Locale("ko", "KR")
        Character.UnicodeScript.HAN -> Locale.SIMPLIFIED_CHINESE
        Character.UnicodeScript.THAI -> Locale("th", "TH")
        else -> Locale.UK
    }
    val result = mutableListOf<SpeechChunk>()
    pages.forEachIndexed { pageIndex, page ->
        if (pageIndex >= firstPage) {
            var currentLocale: Locale? = null
            val part = StringBuilder()
            fun flush() {
                val value = part.toString().trim()
                if (value.isNotEmpty() && currentLocale != null) result.add(SpeechChunk(value, currentLocale!!, pageIndex))
                part.clear()
            }
            var offset = 0
            while (offset < page.length) {
                val cp = page.codePointAt(offset)
                val candidate = if (Character.isWhitespace(cp) || Character.getType(cp) in intArrayOf(
                    Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
                    Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
                    Character.OTHER_PUNCTUATION.toInt(), Character.MATH_SYMBOL.toInt(),
                    Character.CURRENCY_SYMBOL.toInt()
                )) currentLocale ?: Locale.UK else localeFor(cp)
                if (currentLocale != null && candidate != currentLocale && !Character.isWhitespace(cp) &&
                    Character.UnicodeScript.of(cp) != Character.UnicodeScript.COMMON &&
                    Character.UnicodeScript.of(cp) != Character.UnicodeScript.INHERITED) flush()
                if (currentLocale == null || (!Character.isWhitespace(cp) &&
                    Character.UnicodeScript.of(cp) != Character.UnicodeScript.COMMON &&
                    Character.UnicodeScript.of(cp) != Character.UnicodeScript.INHERITED)) currentLocale = candidate
                part.appendCodePoint(cp)
                offset += Character.charCount(cp)
            }
            flush()
        }
    }
    return result
}

private class EspeakBookReader(
    private val context: android.content.Context,
    private val onPage: (Int) -> Unit,
    private val onState: (String) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var chunks: List<SpeechChunk> = emptyList()
    private var index = 0
    private var ready = false
    private var paused = false
    private var resumeOffset = 0
    private var lastPage = 0
    private var speechRateValue = 300
    private var pitchValue = 50
    private var pendingAnnouncement: String? = null
    private var announcementLocale: Locale = Locale("ta", "IN")
    private var continueAfterAnnouncement = false
    private var batteryAnnouncementEnabled = false
    private var batteryIntervalMinutes = 0
    private var lastBatteryAnnouncementAt = 0L
    private var timeAnnouncementEnabled = false
    private var timeIntervalMinutes = 60
    private var lastTimeAnnouncementAt = 0L

    init {
        tts = TextToSpeech(context.applicationContext, { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { handler.post { onState("speaking") } }
                    override fun onDone(utteranceId: String?) {
                        handler.post {
                            if (utteranceId == "page_announcement") {
                                if (continueAfterAnnouncement) {
                                    continueAfterAnnouncement = false
                                    speakCurrent()
                                } else {
                                    onState("stopped")
                                }
                            } else if (utteranceId == "battery_announcement" || utteranceId == "time_announcement") {
                                speakCurrent()
                            } else if (utteranceId?.startsWith("battery_test_") == true) {
                                // A test utterance must not advance the book's reading position.
                            } else if (!paused) {
                                resumeOffset = 0
                                val completedPage = chunks.getOrNull(index)?.page
                                index++
                                val nextPage = chunks.getOrNull(index)?.page
                                val intervalMinutes = when (batteryIntervalMinutes) { 61 -> 60; 62 -> 120; else -> batteryIntervalMinutes }
                                val pageBoundary = completedPage != null && nextPage != null && nextPage != completedPage
                                val batteryDue = pageBoundary && batteryAnnouncementEnabled && intervalMinutes > 0 &&
                                    SystemClock.elapsedRealtime() - lastBatteryAnnouncementAt >= intervalMinutes * 60_000L
                                val timeDue = pageBoundary && timeAnnouncementEnabled && timeIntervalMinutes > 0 &&
                                    SystemClock.elapsedRealtime() - lastTimeAnnouncementAt >= timeIntervalMinutes * 60_000L
                                if (batteryDue) {
                                    speakBatteryAnnouncement()
                                } else if (timeDue) {
                                    speakTimeAnnouncement()
                                } else {
                                    speakCurrent()
                                }
                            }
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { handler.post { onState("error") } }
                    override fun onError(utteranceId: String?, errorCode: Int) { handler.post { onState("error") } }
                    override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                        resumeOffset = start
                    }
                })
                // Reapply persisted rate and pitch after the TTS engine is fully initialized.
                // Settings may have been selected before the engine finished starting.
                applyVoiceSettings()
                if (pendingAnnouncement != null) speakPendingAnnouncement() else if (chunks.isNotEmpty()) speakCurrent()
            } else onState("error")
        }, context.packageName)
    }

    fun setBatteryAnnouncement(enabled: Boolean, intervalMinutes: Int) {
        if (enabled && !batteryAnnouncementEnabled) lastBatteryAnnouncementAt = SystemClock.elapsedRealtime()
        batteryAnnouncementEnabled = enabled
        batteryIntervalMinutes = intervalMinutes.coerceIn(0, 62)
    }

    fun setTimeAnnouncement(enabled: Boolean, intervalMinutes: Int) {
        if (enabled && !timeAnnouncementEnabled) lastTimeAnnouncementAt = SystemClock.elapsedRealtime()
        timeAnnouncementEnabled = enabled
        timeIntervalMinutes = intervalMinutes.coerceIn(1, 60)
    }

    private fun speakTimeAnnouncement() {
        val now = java.util.Calendar.getInstance()
        val hour24 = now.get(java.util.Calendar.HOUR_OF_DAY)
        val hour12 = (hour24 % 12).let { if (it == 0) 12 else it }
        val minute = now.get(java.util.Calendar.MINUTE)
        val message = if (announcementLocale.language == "ta") {
            val period = when {
                hour24 < 12 -> "காலை"
                hour24 < 16 -> "மதியம்"
                hour24 < 20 -> "மாலை"
                else -> "இரவு"
            }
            if (minute == 0) "இப்போது $period $hour12 மணி" else "இப்போது $period $hour12 மணி $minute நிமிடம்"
        } else {
            "The time is $hour12:${minute.toString().padStart(2, '0')} ${if (hour24 < 12) "AM" else "PM"}."
        }
        lastTimeAnnouncementAt = SystemClock.elapsedRealtime()
        tts?.setLanguage(announcementLocale)
        applyVoiceSettings()
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "time_announcement")
    }

    private fun speakBatteryAnnouncement() {
        val manager = context.getSystemService(android.content.Context.BATTERY_SERVICE) as? BatteryManager
        val level = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } ?: return speakCurrent()
        val message = if (announcementLocale.language == "ta") "பேட்டரி $level விழுக்காடு" else "Battery $level percent"
        lastBatteryAnnouncementAt = SystemClock.elapsedRealtime()
        tts?.setLanguage(announcementLocale)
        applyVoiceSettings()
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "battery_announcement")
    }

    fun speakBatteryTest(isTamil: Boolean, level: Int) {
        if (!ready) return
        val locale = if (isTamil) Locale("ta", "IN") else Locale.UK
        val message = if (isTamil) "பேட்டரி $level விழுக்காடு" else "Battery $level percent"
        tts?.setLanguage(locale)
        applyVoiceSettings()
        tts?.speak(message, TextToSpeech.QUEUE_ADD, null, "battery_test_${SystemClock.elapsedRealtime()}")
    }

    fun setRatePitch(rate: Int, pitch: Int) {
        speechRateValue = rate.coerceIn(0, 600)
        pitchValue = pitch.coerceIn(0, 100)
        applyVoiceSettings()
    }

    private fun applyVoiceSettings() {
        // Map the full UI range to eSpeak NG's supported 80–450 words/minute.
        // A non-zero minimum avoids Android TTS treating 0 as an invalid/stopped rate.
        val wordsPerMinute = 80f + (speechRateValue.coerceIn(0, 600) / 600f) * 370f
        tts?.setSpeechRate(wordsPerMinute / 175f)
        // Android requires a positive multiplier; zero maps to the lowest audible pitch.
        tts?.setPitch((pitchValue.coerceIn(0, 100) + 1) / 50f)
    }

    fun navigateToPage(pages: List<String>, page: Int, isTamil: Boolean, continueReading: Boolean) {
        stopInternal()
        val safePage = page.coerceIn(0, pages.lastIndex.coerceAtLeast(0))
        chunks = if (continueReading) speechChunks(pages, safePage) else emptyList()
        index = 0
        paused = false
        resumeOffset = 0
        announcementLocale = if (isTamil) Locale("ta", "IN") else Locale.UK
        pendingAnnouncement = if (isTamil) {
            "பக்கம் ${safePage + 1}. மொத்தப் பக்கங்கள் ${pages.size}."
        } else {
            "Page ${safePage + 1}. Total pages ${pages.size}."
        }
        continueAfterAnnouncement = continueReading && chunks.isNotEmpty()
        if (ready) speakPendingAnnouncement() else onState("loading")
    }

    private fun speakPendingAnnouncement() {
        val message = pendingAnnouncement ?: return
        pendingAnnouncement = null
        tts?.setLanguage(announcementLocale)
        applyVoiceSettings()
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "page_announcement")
    }

    fun play(pages: List<String>, fromPage: Int = 0, isTamil: Boolean = true) {
        stopInternal()
        announcementLocale = if (isTamil) Locale("ta", "IN") else Locale.UK
        chunks = speechChunks(pages, fromPage)
        index = 0
        lastPage = fromPage
        lastBatteryAnnouncementAt = SystemClock.elapsedRealtime()
        paused = false
        resumeOffset = 0
        if (chunks.isEmpty()) { onState("complete"); return }
        if (ready) speakCurrent() else onState("loading")
    }

    private fun speakCurrent() {
        if (!ready || paused) return
        if (index >= chunks.size) { onState("complete"); return }
        val chunk = chunks[index]
        onPage(chunk.page)
        val text = if (resumeOffset in 1 until chunk.text.length) chunk.text.substring(resumeOffset) else chunk.text
        resumeOffset = 0
        val langResult = tts?.setLanguage(chunk.locale) ?: TextToSpeech.ERROR
        applyVoiceSettings()
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts?.setLanguage(Locale.UK)
        }
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "espeak_chunk_$index")
    }

    fun pause() {
        if (!ready || paused) return
        paused = true
        tts?.stop()
        onState("paused")
    }

    fun resume() {
        if (!ready || !paused) return
        paused = false
        speakCurrent()
    }

    fun stop() {
        stopInternal()
        chunks = emptyList()
        onState("stopped")
    }

    fun nextPage(pages: List<String>, page: Int) = play(pages, (page + 1).coerceAtMost(pages.lastIndex))
    fun previousPage(pages: List<String>, page: Int) = play(pages, (page - 1).coerceAtLeast(0))

    private fun stopInternal() {
        paused = false
        tts?.stop()
        resumeOffset = 0
        pendingAnnouncement = null
        continueAfterAnnouncement = false
    }

    fun shutdown() {
        stopInternal()
        tts?.shutdown()
        tts = null
        ready = false
    }
}

private fun savedBooks(context: android.content.Context): List<BookItem> {
    val prefs = context.getSharedPreferences("library", android.content.Context.MODE_PRIVATE)
    val count = prefs.getInt("count", 0)
    return (0 until count).mapNotNull { i ->
        val title = prefs.getString("title_$i", null)
        val filename = prefs.getString("file_$i", null)
        if (title != null && filename != null && File(context.filesDir, filename).exists()) BookItem(title, filename) else null
    }
}

private fun saveBook(context: android.content.Context, book: BookItem) {
    val prefs = context.getSharedPreferences("library", android.content.Context.MODE_PRIVATE)
    val count = prefs.getInt("count", 0)
    prefs.edit().putString("title_$count", book.title).putString("file_$count", book.filename).putInt("count", count + 1).commit()
}

private fun extractEpub(file: File): String {
    ZipFile(file).use { zip ->
        val container = zip.getEntry("META-INF/container.xml")
        val containerText = container?.let { zip.getInputStream(it).bufferedReader().use { r -> r.readText() } } ?: ""
        val opfPath = Regex("full-path=[\"']([^\"']+)[\"']").find(containerText)?.groupValues?.get(1)
            ?: zip.entries().asSequence().firstOrNull { it.name.endsWith(".opf") }?.name
            ?: error("EPUB package file not found")
        val opf = zip.getEntry(opfPath) ?: error("EPUB package file missing")
        val opfText = zip.getInputStream(opf).bufferedReader().use { it.readText() }
        val base = opfPath.substringBeforeLast('/', "")
        val manifest = Regex("<item\\b[^>]*>").findAll(opfText).associate { tag ->
            val id = Regex("id=[\"']([^\"']+)[\"']").find(tag.value)?.groupValues?.get(1).orEmpty()
            val href = Regex("href=[\"']([^\"']+)[\"']").find(tag.value)?.groupValues?.get(1).orEmpty()
            id to if (base.isEmpty()) href else "$base/$href"
        }
        val spine = Regex("<itemref\\b[^>]*>").findAll(opfText).mapNotNull { tag ->
            Regex("idref=[\"']([^\"']+)[\"']").find(tag.value)?.groupValues?.get(1)
        }.toList()
        val paths = if (spine.isNotEmpty()) spine.mapNotNull { manifest[it] } else manifest.values.toList()
        val chapters = paths.mapNotNull { path ->
            val normalized = URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
            val entry = zip.getEntry(normalized) ?: return@mapNotNull null
            val html = zip.getInputStream(entry).bufferedReader().use { it.readText() }
            val withoutActiveContent = html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), "")
            Html.fromHtml(withoutActiveContent).toString().trim()
        }
        return chapters.joinToString("\n\n").ifBlank { error("EPUB text is empty or unsupported") }
    }
}

private fun loadBookText(context: android.content.Context, book: BookItem): String {
    val file = File(context.filesDir, book.filename)
    return if (book.filename.endsWith(".epub", true)) extractEpub(file)
    else file.readText(Charsets.UTF_8)
}

private fun pagesOf(text: String): List<String> {
    // Pagination must not trim, normalize, omit, or rewrite any source character.
    if (text.isEmpty()) return listOf("")
    val result = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        var end = minOf(start + 1800, text.length)
        if (end < text.length) {
            val split = text.lastIndexOfAny(charArrayOf(' ', '\n', '\t'), end)
            if (split > start + 900) end = split + 1
        }
        if (end <= start) end = minOf(start + 1800, text.length)
        result.add(text.substring(start, end))
        start = end
    }
    return result
}

@Composable
private fun TamilAccessApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val appPrefs = remember { context.getSharedPreferences("app_settings", android.content.Context.MODE_PRIVATE) }
    var language by remember { mutableStateOf(if (appPrefs.getString("language", "TA") == "EN") Language.EN else Language.TA) }
    val profilePrefs = remember { context.getSharedPreferences("profile", android.content.Context.MODE_PRIVATE) }
    var userName by remember { mutableStateOf(profilePrefs.getString("user_name", "").orEmpty()) }
    var nameSaved by remember { mutableStateOf(profilePrefs.getBoolean("name_saved", false) && userName.isNotBlank()) }
    var showExitDialog by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(Page.SETTINGS) }
    var dark by remember { mutableStateOf(appPrefs.getBoolean("dark_theme", true)) }
    var largeText by remember { mutableStateOf(appPrefs.getBoolean("large_text", false)) }
    var highContrast by remember { mutableStateOf(appPrefs.getBoolean("high_contrast", false)) }
    var books by remember { mutableStateOf(savedBooks(context)) }
    val readingPrefs = remember { context.getSharedPreferences("reading_progress", android.content.Context.MODE_PRIVATE) }
    var currentBook by remember { mutableStateOf(books.firstOrNull { it.filename == readingPrefs.getString("last_book", null) }) }
    var readerPages by remember { mutableStateOf(currentBook?.let { runCatching { pagesOf(loadBookText(context, it)) }.getOrDefault(emptyList()) } ?: emptyList()) }
    var pageNumber by remember { mutableIntStateOf(currentBook?.let { readingPrefs.getInt("page_${it.filename}", 0).coerceAtLeast(0) } ?: 0) }
    var importMessage by remember { mutableStateOf("") }
    var importingPdf by remember { mutableStateOf(false) }
    var showOcrDialog by remember { mutableStateOf(false) }
    var previousPage by remember { mutableStateOf(Page.SETTINGS) }
    val ocrJobPrefs = remember { context.getSharedPreferences(BackgroundOcrWorker.PREFS, android.content.Context.MODE_PRIVATE) }
    var activeOcrJobId by remember { mutableStateOf(ocrJobPrefs.getString("active_job_id", null)) }
    var activeOcrTitle by remember { mutableStateOf(ocrJobPrefs.getString("active_title", "PDF").orEmpty()) }
    var ocrProgress by remember { mutableIntStateOf(0) }
    var ocrTotal by remember { mutableIntStateOf(0) }
    var ocrStatus by remember { mutableStateOf("idle") }
    var ocrPaused by remember { mutableStateOf(false) }
    var readingFromOcr by remember { mutableStateOf(false) }
    var ocrPageTexts by remember { mutableStateOf(emptyList<String>()) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var ocrDownloading by remember { mutableStateOf(false) }
    var ocrDownloadMessage by remember { mutableStateOf("") }
    var externalOcrReady by remember { mutableStateOf(PdfOcrEngine.isLanguageDataInstalled(context)) }
    val importScope = rememberCoroutineScope()
    var speechState by remember { mutableStateOf("stopped") }
    val speechPrefs = remember { context.getSharedPreferences("speech_settings", android.content.Context.MODE_PRIVATE) }
    var speechRate by remember { mutableFloatStateOf(speechPrefs.getInt("speech_rate", 300).toFloat()) }
    var speechPitch by remember { mutableFloatStateOf(speechPrefs.getInt("speech_pitch", 50).toFloat()) }
    var speechReader by remember { mutableStateOf<EspeakBookReader?>(null) }
    var pageTurnSound by remember { mutableStateOf<PageTurnSound?>(null) }
    var batteryAnnouncementEnabled by remember { mutableStateOf(speechPrefs.getBoolean("battery_announcement", false)) }
    var batteryIntervalMinutes by remember { mutableIntStateOf(speechPrefs.getInt("battery_interval_minutes", 0)) }
    var intervalMenuExpanded by remember { mutableStateOf(false) }
    var timeAnnouncementEnabled by remember { mutableStateOf(speechPrefs.getBoolean("time_announcement", false)) }
    var timeIntervalMinutes by remember { mutableIntStateOf(speechPrefs.getInt("time_interval_minutes", 60).coerceIn(1, 60)) }
    var timeIntervalMenuExpanded by remember { mutableStateOf(false) }
    var voiceSettingsDialog by remember { mutableStateOf(false) }
    val isTa = language == Language.TA
    LaunchedEffect(language) { appPrefs.edit().putString("language", language.name).commit() }
    LaunchedEffect(dark) { appPrefs.edit().putBoolean("dark_theme", dark).commit() }
    LaunchedEffect(largeText) { appPrefs.edit().putBoolean("large_text", largeText).commit() }
    LaunchedEffect(highContrast) { appPrefs.edit().putBoolean("high_contrast", highContrast).commit() }
    LaunchedEffect(currentBook?.filename, pageNumber) {
        currentBook?.let { book ->
            readingPrefs.edit().putString("last_book", book.filename)
                .putInt("page_${book.filename}", pageNumber.coerceAtLeast(0)).commit()
        }
    }
    DisposableEffect(context) {
        val reader = EspeakBookReader(context, { spokenPage -> pageNumber = spokenPage }, { state -> speechState = state })
        speechReader = reader
        reader.setRatePitch(speechRate.toInt(), speechPitch.toInt())
        reader.setBatteryAnnouncement(batteryAnnouncementEnabled, batteryIntervalMinutes)
        reader.setTimeAnnouncement(timeAnnouncementEnabled, timeIntervalMinutes)
        val pageSound = PageTurnSound()
        pageTurnSound = pageSound
        onDispose { reader.shutdown(); speechReader = null; pageSound.release(); pageTurnSound = null }
    }

    LaunchedEffect(batteryAnnouncementEnabled, batteryIntervalMinutes) {
        speechPrefs.edit().putBoolean("battery_announcement", batteryAnnouncementEnabled)
            .putInt("battery_interval_minutes", batteryIntervalMinutes).commit()
        speechReader?.setBatteryAnnouncement(batteryAnnouncementEnabled, batteryIntervalMinutes)
    }
    LaunchedEffect(timeAnnouncementEnabled, timeIntervalMinutes) {
        speechPrefs.edit().putBoolean("time_announcement", timeAnnouncementEnabled)
            .putInt("time_interval_minutes", timeIntervalMinutes).commit()
        speechReader?.setTimeAnnouncement(timeAnnouncementEnabled, timeIntervalMinutes)
    }

    LaunchedEffect(activeOcrJobId) {
        val jobId = activeOcrJobId ?: return@LaunchedEffect
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("background_ocr_$jobId").collect { infos ->
            val info = infos.firstOrNull()
            if (info != null) {
                ocrProgress = info.progress.getInt(BackgroundOcrWorker.KEY_CURRENT, ocrProgress)
                ocrTotal = info.progress.getInt(BackgroundOcrWorker.KEY_TOTAL, ocrTotal)
                ocrStatus = when (info.state) {
                    androidx.work.WorkInfo.State.ENQUEUED, androidx.work.WorkInfo.State.RUNNING, androidx.work.WorkInfo.State.BLOCKED -> "running"
                    androidx.work.WorkInfo.State.SUCCEEDED -> "completed"
                    androidx.work.WorkInfo.State.FAILED -> "failed"
                    androidx.work.WorkInfo.State.CANCELLED -> "cancelled"
                }
                ocrPaused = ocrJobPrefs.getBoolean("paused_$jobId", false)
                if (info.state == androidx.work.WorkInfo.State.ENQUEUED || info.state == androidx.work.WorkInfo.State.RUNNING || info.state == androidx.work.WorkInfo.State.BLOCKED) showOcrDialog = true
                val dir = File(context.filesDir, "background_ocr/$jobId/pages")
                val loaded = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") }?.sortedBy { it.name }?.map { it.readText(Charsets.UTF_8) } ?: emptyList()
                if (loaded != ocrPageTexts) {
                    ocrPageTexts = loaded
                    if (readingFromOcr) { readerPages = loaded; if (pageNumber >= readerPages.size) pageNumber = (readerPages.size - 1).coerceAtLeast(0) }
                }
                if (info.state == androidx.work.WorkInfo.State.SUCCEEDED) {
                    books = savedBooks(context)
                    val savedName = info.outputData.getString(BackgroundOcrWorker.KEY_BOOK_FILE)
                    if (savedName != null) { currentBook = BookItem(activeOcrTitle, savedName); if (readingFromOcr) readerPages = pagesOf(File(context.filesDir, savedName).readText(Charsets.UTF_8)) }
                }
                if (info.state == androidx.work.WorkInfo.State.FAILED) importMessage = info.outputData.getString(BackgroundOcrWorker.KEY_ERROR) ?: "OCR செய்ய முடியவில்லை."
            }
        }
    }
    BackHandler(enabled = true) {
        when {
            showExitDialog -> showExitDialog = false
            page == Page.READER -> {
                page = previousPage
                if (previousPage == Page.ACCESSIBILITY && activeOcrJobId != null && ocrStatus in listOf("running", "completed", "failed")) showOcrDialog = true
                readingFromOcr = false
            }
            !nameSaved -> showExitDialog = true
            page == Page.APPEARANCE || page == Page.ACCESSIBILITY || page == Page.PLAYBACK || page == Page.LIBRARY -> page = Page.SETTINGS
            page != Page.SETTINGS -> page = Page.SETTINGS
            else -> showExitDialog = true
        }
    }

    suspend fun saveOcrText(title: String, text: String) {
        val filename = "ocr_${System.currentTimeMillis()}.txt"
        withContext(Dispatchers.IO) {
            File(context.filesDir, filename).writeText(text, Charsets.UTF_8)
        }
        val item = BookItem(title, filename)
        saveBook(context, item)
        books = books + item
        importMessage = if (isTa) "OCR மூலம் உரை எடுக்கப்பட்டு நூலகத்தில் சேமிக்கப்பட்டது." else "OCR text was extracted and saved to the library."
    }

    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importScope.launch {
            importingPdf = true
            try {
                val original = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
                }?.takeIf { it.isNotBlank() } ?: "PDF"
                val jobId = UUID.randomUUID().toString()
                val jobDir = File(context.filesDir, "background_ocr/$jobId").apply { mkdirs() }
                val source = File(jobDir, "source.pdf")
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input -> source.outputStream().use { output -> input.copyTo(output) } }
                        ?: error("PDF கோப்பைத் திறக்க முடியவில்லை.")
                }
                activeOcrJobId = jobId
                activeOcrTitle = original.substringBeforeLast('.', original)
                ocrPageTexts = emptyList(); ocrProgress = 0; ocrTotal = 0; ocrStatus = "running"; ocrPaused = false
                ocrJobPrefs.edit().putString("active_job_id", jobId).putString("active_title", activeOcrTitle).putBoolean("paused_$jobId", false).commit()
                if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
                val request = OneTimeWorkRequestBuilder<BackgroundOcrWorker>().setInputData(workDataOf(
                    BackgroundOcrWorker.KEY_JOB_ID to jobId,
                    BackgroundOcrWorker.KEY_TITLE to activeOcrTitle,
                    BackgroundOcrWorker.KEY_SOURCE to source.absolutePath
                )).addTag("background_pdf_ocr").build()
                WorkManager.getInstance(context).enqueueUniqueWork("background_ocr_$jobId", ExistingWorkPolicy.REPLACE, request)
                importMessage = ""
                page = Page.ACCESSIBILITY
                showOcrDialog = true
            } catch (error: Exception) { importMessage = error.message ?: "PDF-ஐ இம்போர்ட் செய்ய முடியவில்லை." }
            finally { importingPdf = false }
        }
    }

    val libraryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importScope.launch {
            importingPdf = true
            try {
                val displayName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
                }?.takeIf { it.isNotBlank() } ?: "book.txt"
                val extension = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                require(extension == "txt" || extension == "epub") {
                    if (isTa) "TXT அல்லது EPUB கோப்புகளை மட்டும் நூலகத்தில் சேர்க்கலாம்." else "Only TXT and EPUB files can be added to the Library."
                }
                val storedName = "book_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.$extension"
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        File(context.filesDir, storedName).outputStream().use { output -> input.copyTo(output) }
                    } ?: error(if (isTa) "கோப்பைத் திறக்க முடியவில்லை." else "Could not open the file.")
                }
                val item = BookItem(displayName.substringBeforeLast('.', displayName), storedName)
                saveBook(context, item)
                books = books + item
                importMessage = if (isTa) "புத்தகம் நூலகத்தில் சேர்க்கப்பட்டது." else "Book added to Library."
            } catch (error: Exception) {
                importMessage = error.message ?: if (isTa) "புத்தகத்தைச் சேர்க்க முடியவில்லை." else "Could not add the book."
            } finally { importingPdf = false }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importScope.launch {
            importingPdf = true
            try {
                uris.forEachIndexed { index, uri ->
                    val title = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
                    }?.takeIf { it.isNotBlank() } ?: "படம் ${index + 1}"
                    val text = withContext(Dispatchers.IO) {
                        val bitmap = context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
                            ?: error("படத்தைத் திறக்க முடியவில்லை.")
                        try {
                            PdfOcrEngine.extractImageText(context, bitmap) { status ->
                                Handler(Looper.getMainLooper()).post { importMessage = status }
                            }
                        } finally { bitmap.recycle() }
                    }
                    saveOcrText(title, text)
                }
            } catch (error: Exception) {
                importMessage = error.message ?: "படங்களை இம்போர்ட் செய்ய முடியவில்லை."
            } finally { importingPdf = false }
        }
    }

    val cameraCapture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) importScope.launch {
            importingPdf = true
            try {
                val text = withContext(Dispatchers.IO) {
                    PdfOcrEngine.extractImageText(context, bitmap) { status ->
                        Handler(Looper.getMainLooper()).post { importMessage = status }
                    }
                }
                saveOcrText("கேமரா புகைப்படம் ${System.currentTimeMillis()}", text)
            } catch (error: Exception) {
                importMessage = error.message ?: "புகைப்படத்திலிருந்து உரையை எடுக்க முடியவில்லை."
            } finally {
                bitmap.recycle()
                importingPdf = false
            }
        }
    }

    val appColorScheme = when {
        highContrast && dark -> darkColorScheme(
            primary = Color.Yellow, onPrimary = Color.Black,
            background = Color.Black, onBackground = Color.White,
            surface = Color.Black, onSurface = Color.White,
            secondary = Color.White, onSecondary = Color.Black
        )
        highContrast -> lightColorScheme(
            primary = Color.Black, onPrimary = Color.White,
            background = Color.White, onBackground = Color.Black,
            surface = Color.White, onSurface = Color.Black,
            secondary = Color.Black, onSecondary = Color.White
        )
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    val currentDensity = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
            currentDensity.density,
            currentDensity.fontScale * if (largeText) 1.25f else 1f
        )
    ) {
    MaterialTheme(colorScheme = appColorScheme) {
        Surface(Modifier.fillMaxSize()) {
            if (showExitDialog) {
                AlertDialog(
                    onDismissRequest = { showExitDialog = false },
                    title = { Text(if (isTa) "வெளியேற விரும்புகிறீர்களா?" else "Do you want to exit?") },
                    text = { Text(if (isTa) "Tamil Access Library-ஐ எப்படிச் செயல்படுத்த வேண்டும்?" else "What would you like to do with Tamil Access Library?") },
                    confirmButton = {
                        TextButton(onClick = { showExitDialog = false; (context as? ComponentActivity)?.finishAndRemoveTask() }) {
                            Text(if (isTa) "முழுமையாக மூடவும்" else "Close completely")
                        }
                    },
                    dismissButton = {
                        Column {
                            TextButton(onClick = { showExitDialog = false; (context as? ComponentActivity)?.moveTaskToBack(true) }) {
                                Text(if (isTa) "பின்னணியில் இயக்கவும்" else "Run in background")
                            }
                            TextButton(onClick = { showExitDialog = false }) {
                                Text(if (isTa) "இல்லை" else "Cancel")
                            }
                        }
                    }
                )
            }
            if (!nameSaved) {
                Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                    Text("Tamil Access Library", fontSize = 27.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(18.dp))
                    Text(if (isTa) "உங்கள் பெயர்" else "Your name", fontSize = 20.sp)
                    OutlinedTextField(userName, { userName = it }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { profilePrefs.edit().putString("user_name", userName.trim()).putBoolean("name_saved", true).commit(); userName = userName.trim(); nameSaved = true }, enabled = userName.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text(if (isTa) "தொடர்க" else "Continue") }
                    TextButton(onClick = { language = if (isTa) Language.EN else Language.TA }) { Text(if (isTa) "English" else "தமிழ்") }
                }
            } else {
                Scaffold(
                    bottomBar = {
                        if (page == Page.SETTINGS) {
                            NavigationBar {
                                NavigationBarItem(selected = false, onClick = {
                                    if (currentBook != null) {
                                        if (readerPages.isEmpty()) readerPages = runCatching { pagesOf(loadBookText(context, currentBook!!)) }.getOrDefault(emptyList())
                                        pageNumber = pageNumber.coerceIn(0, (readerPages.size - 1).coerceAtLeast(0))
                                        previousPage = Page.SETTINGS
                                        page = Page.READER
                                    } else page = Page.LIBRARY
                                }, icon = { Icon(Icons.Default.MenuBook, contentDescription = if (isTa) "வாசிப்பு" else "Reader") }, label = { Text(if (isTa) "வாசிப்பு" else "Reader") })
                                NavigationBarItem(selected = false, onClick = { page = Page.LIBRARY }, icon = { Icon(Icons.Default.LibraryBooks, contentDescription = if (isTa) "நூலகம்" else "Library") }, label = { Text(if (isTa) "நூலகம்" else "Library") })
                                NavigationBarItem(selected = false, onClick = {
                                    page = Page.ACCESSIBILITY
                                    if (activeOcrJobId != null && ocrStatus in listOf("running", "completed", "failed")) showOcrDialog = true
                                }, icon = { Icon(Icons.Default.Settings, contentDescription = if (isTa) "எழுத்துணரி" else "OCR") }, label = { Text(if (isTa) "எழுத்துணரி" else "OCR") })
                                NavigationBarItem(selected = true, onClick = { page = Page.SETTINGS }, icon = { Icon(Icons.Default.Settings, contentDescription = if (isTa) "அமைப்புகள்" else "Settings") }, label = { Text(if (isTa) "அமைப்புகள்" else "Settings") })
                            }
                        }
                    },
                    floatingActionButton = {
                        if (page == Page.LIBRARY) {
                            FloatingActionButton(
                                onClick = { libraryPicker.launch(arrayOf("text/plain", "application/epub+zip")) },
                                modifier = Modifier.semantics {
                                    contentDescription = if (isTa) "TXT அல்லது EPUB புத்தகத்தை நூலகத்தில் சேர்க்க கூட்டல் பொத்தானை இருமுறை தட்டவும்" else "Double tap Add to import a TXT or EPUB book into the Library"
                                }
                            ) { Icon(Icons.Default.Add, contentDescription = null) }
                        }
                    }
                ) { padding ->
                    when (page) {
                        Page.HOME -> Column(Modifier.fillMaxSize().padding(padding).padding(22.dp)) {
                            Text("Tamil Access Library", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                            Text((if (isTa) "வணக்கம், " else "Hello, ") + userName, fontSize = 20.sp)
                            Spacer(Modifier.height(22.dp))
                            Text(if (isTa) "உங்கள் புத்தகங்களை நூலகத்தில் சேர்த்து வாசிக்கலாம்." else "Add your books to the library and read them.", fontSize = 18.sp)
                        }
                        Page.LIBRARY -> Column(Modifier.fillMaxSize().padding(padding).padding(20.dp)) {
                            Text(if (isTa) "என் நூலகம்" else "My Library", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                            if (books.isEmpty()) {
                                Text(if (isTa) "கீழே உள்ள கூட்டல் பொத்தானைத் தட்டினால், சேமிப்பிடத்திலிருந்து TXT அல்லது EPUB கோப்பைத் தேர்ந்தெடுக்கலாம்." else "Tap the Add button below to choose a TXT or EPUB file from device storage.", modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
                                Text(if (isTa) "TXT அல்லது EPUB — இரண்டையும் ஒரே கூட்டல் பொத்தானில் இறக்குமதி செய்யலாம்." else "One Add button imports either TXT or EPUB.", fontSize = 14.sp)
                            }
                            if (importMessage.isNotBlank()) Text(importMessage, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
                            if (books.isEmpty()) {
                                Spacer(Modifier.height(20.dp))
                                Text(if (isTa) "இன்னும் புத்தகங்கள் சேர்க்கப்படவில்லை." else "No books added yet.", fontSize = 18.sp)
                            } else {
                                LazyColumn {
                                    items(books) { book ->
                                        Card(Modifier.fillMaxWidth().padding(vertical = 5.dp).clickable {
                                            try {
                                                readerPages = pagesOf(loadBookText(context, book))
                                                currentBook = book
                                                previousPage = Page.LIBRARY
                                                pageNumber = readingPrefs.getInt("page_${book.filename}", 0).coerceIn(0, (readerPages.size - 1).coerceAtLeast(0))
                                                readingPrefs.edit().putString("last_book", book.filename).commit()
                                                page = Page.READER
                                            } catch (e: Exception) {
                                                importMessage = e.message ?: if (isTa) "புத்தகத்தைத் திறக்க முடியவில்லை." else "Could not open book."
                                            }
                                        }) {
                                            Column(Modifier.padding(16.dp)) {
                                                Text(book.title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                                Text(if (isTa) "வாசிக்க இருமுறை தட்டவும்" else "Double tap to read", fontSize = 14.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Page.READER -> Column(Modifier.fillMaxSize().padding(padding).padding(18.dp)) {
                            Text(currentBook?.title ?: if (isTa) "வாசிப்பு" else "Reader", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                            Text(if (readerPages.isEmpty()) (if (isTa) "நூலகத்திலிருந்து ஒரு புத்தகத்தைத் தேர்ந்தெடுக்கவும்." else "Choose a book from the library.") else if (isTa) "பக்கம் ${pageNumber + 1} / ${readerPages.size}" else "Page ${pageNumber + 1} / ${readerPages.size}")
                            Spacer(Modifier.height(12.dp))
                            Card(Modifier.fillMaxWidth().weight(1f)) {
                                LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
                                    item { Text(readerPages.getOrNull(pageNumber) ?: "", fontSize = 19.sp, lineHeight = 29.sp) }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = {
                                    if (pageNumber > 0) {
                                        val nextPage = pageNumber - 1
                                        val continueReading = speechState == "speaking" || speechState == "paused"
                                        pageNumber = nextPage
                                        pageTurnSound?.play()
                                        speechReader?.navigateToPage(readerPages, nextPage, isTa, continueReading)
                                    }
                                }, enabled = pageNumber > 0, modifier = Modifier.semantics { contentDescription = if (isTa) "முந்தைய பக்கம்" else "Previous page" }) { Icon(Icons.Default.SkipPrevious, contentDescription = null, modifier = Modifier.size(34.dp)) }
                                IconButton(
                                    onClick = {
                                        if (speechState == "speaking" || speechState == "loading" || speechState == "paused") speechReader?.stop()
                                        else speechReader?.play(readerPages, pageNumber, isTa)
                                    },
                                    modifier = Modifier.semantics { contentDescription = if (isTa) "வாசிப்பை தொடங்கு அல்லது நிறுத்து" else "Play or stop reading" }
                                ) { Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(38.dp)) }
                                IconButton(onClick = {
                                    if (pageNumber < readerPages.lastIndex) {
                                        val nextPage = pageNumber + 1
                                        val continueReading = speechState == "speaking" || speechState == "paused"
                                        pageNumber = nextPage
                                        pageTurnSound?.play()
                                        speechReader?.navigateToPage(readerPages, nextPage, isTa, continueReading)
                                    }
                                }, enabled = pageNumber < readerPages.lastIndex, modifier = Modifier.semantics { contentDescription = if (isTa) "அடுத்த பக்கம்" else "Next page" }) { Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(34.dp)) }
                            }
                            Text(when (speechState) { "loading" -> if (isTa) "eSpeak NG தயாராகிறது…" else "eSpeak NG is starting…"; "speaking" -> if (isTa) "eSpeak வாசிக்கிறது" else "eSpeak is reading"; "paused" -> if (isTa) "இடைநிறுத்தப்பட்டது" else "Paused"; "complete" -> if (isTa) "புத்தகம் முழுவதும் வாசிக்கப்பட்டது" else "Book finished"; "error" -> if (isTa) "eSpeak தொடங்க முடியவில்லை" else "Could not start eSpeak"; else -> "" }, modifier = Modifier.padding(top = 4.dp))
                        }
                        Page.SETTINGS -> Column(Modifier.fillMaxSize().padding(padding).padding(20.dp)) {
                            Text(if (isTa) "அமைப்புகள்" else "Settings", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                            Card(Modifier.fillMaxWidth().padding(vertical = 8.dp).clickable { page = Page.APPEARANCE }) {
                                Column(Modifier.fillMaxWidth().padding(18.dp)) {
                                    Text(if (isTa) "வண்ணங்கள் மற்றும் தீம் மாறுபாடு" else "Appearance and Theme", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                    Text(if (isTa) "இருண்ட பயன்பாடு, எழுத்தளவு மற்றும் கான்ட்ராஸ்ட்" else "Dark mode, text size and contrast", modifier = Modifier.padding(top = 6.dp))
                                }
                            }
                            Card(Modifier.fillMaxWidth().padding(vertical = 8.dp).clickable { page = Page.PLAYBACK }) {
                                Column(Modifier.fillMaxWidth().padding(18.dp)) {
                                    Text(if (isTa) "வாசிப்பு அமைப்புகள்" else "Playback Settings", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                    Text(if (isTa) "பேட்டரி அறிவிப்பு மற்றும் குரல் அமைப்புகள்" else "Battery announcements and voice settings", modifier = Modifier.padding(top = 6.dp))
                                }
                            }
                            Spacer(Modifier.height(18.dp))
                            Slider(
                                modifier = Modifier.semantics { contentDescription = "Speech rate ${speechRate.toInt()} percent slider" },
                                value = speechRate,
                                onValueChange = {
                                    speechRate = it
                                    speechPrefs.edit().putInt("speech_rate", it.toInt()).commit()
                                    speechReader?.setRatePitch(it.toInt(), speechPitch.toInt())
                                },
                                valueRange = 0f..600f
                            )
                            Slider(
                                modifier = Modifier.semantics { contentDescription = "Pitch ${speechPitch.toInt()} percent slider" },
                                value = speechPitch,
                                onValueChange = {
                                    speechPitch = it
                                    speechPrefs.edit().putInt("speech_pitch", it.toInt()).commit()
                                    speechReader?.setRatePitch(speechRate.toInt(), it.toInt())
                                },
                                valueRange = 0f..100f
                            )
                            Text(if (isTa) "இயல்புநிலை குரல்: eSpeak NG ஆண் குரல்" else "Default voice: eSpeak NG male voice", fontSize = 14.sp)
                            TextButton(onClick = { language = if (isTa) Language.EN else Language.TA }) { Text(if (isTa) "மொழி: தமிழ் (மாற்ற தட்டவும்)" else "Language: English (tap to change)") }
                        }

                        Page.PLAYBACK -> Column(Modifier.fillMaxSize().padding(padding).padding(20.dp)) {
                            TextButton(onClick = { page = Page.SETTINGS }) {
                                Text(if (isTa) "அமைப்புகளுக்குத் திரும்பு" else "Back to Settings")
                            }
                            Text(if (isTa) "வாசிப்பு அமைப்புகள்" else "Playback Settings", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(14.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = batteryAnnouncementEnabled,
                                    onCheckedChange = { batteryAnnouncementEnabled = it },
                                    modifier = Modifier.semantics {
                                        contentDescription = if (isTa) "பேட்டரி அறிவிப்பு, ${if (batteryAnnouncementEnabled) "டிக் செய்யப்பட்டது" else "டிக் செய்யப்படவில்லை"}" else "Battery announcement, ${if (batteryAnnouncementEnabled) "checked" else "not checked"}"
                                    }
                                )
                                Text(
                                    if (isTa) "பேட்டரி அறிவிப்பு" else "Battery announcement",
                                    modifier = Modifier.weight(1f).clickable { batteryAnnouncementEnabled = !batteryAnnouncementEnabled }
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = timeAnnouncementEnabled,
                                    onCheckedChange = { timeAnnouncementEnabled = it },
                                    modifier = Modifier.semantics {
                                        contentDescription = if (isTa) "நேர அறிவிப்பு, ${if (timeAnnouncementEnabled) "டிக் செய்யப்பட்டது" else "டிக் செய்யப்படவில்லை"}" else "Time announcement, ${if (timeAnnouncementEnabled) "checked" else "not checked"}"
                                    }
                                )
                                Text(
                                    if (isTa) "நேர அறிவிப்பு" else "Time announcement",
                                    modifier = Modifier.weight(1f).clickable { timeAnnouncementEnabled = !timeAnnouncementEnabled }
                                )
                                if (timeAnnouncementEnabled) {
                                    Box {
                                        OutlinedButton(onClick = { timeIntervalMenuExpanded = true }) {
                                            Text(if (isTa) "$timeIntervalMinutes நிமிடம்" else "$timeIntervalMinutes minute${if (timeIntervalMinutes == 1) "" else "s"}")
                                        }
                                        DropdownMenu(expanded = timeIntervalMenuExpanded, onDismissRequest = { timeIntervalMenuExpanded = false }) {
                                            (1..60).forEach { minutes ->
                                                DropdownMenuItem(
                                                    text = { Text(if (isTa) "$minutes நிமிடம்" else "$minutes minute${if (minutes == 1) "" else "s"}") },
                                                    onClick = { timeIntervalMinutes = minutes; timeIntervalMenuExpanded = false }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (batteryAnnouncementEnabled) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box {
                                        OutlinedButton(onClick = { intervalMenuExpanded = true }) {
                                            Text(if (isTa) {
                                                when (batteryIntervalMinutes) {
                                                    0 -> "எதுவும் இல்லை"
                                                    61 -> "1 மணி நேரம்"
                                                    62 -> "2 மணி நேரம்"
                                                    else -> "$batteryIntervalMinutes நிமிடம்"
                                                }
                                            } else {
                                                when (batteryIntervalMinutes) {
                                                    0 -> "None"
                                                    61 -> "1 hour"
                                                    62 -> "2 hours"
                                                    else -> "$batteryIntervalMinutes minutes"
                                                }
                                            })
                                        }
                                        DropdownMenu(expanded = intervalMenuExpanded, onDismissRequest = { intervalMenuExpanded = false }) {
                                            DropdownMenuItem(text = { Text(if (isTa) "எதுவும் இல்லை" else "None") }, onClick = { batteryIntervalMinutes = 0; intervalMenuExpanded = false })
                                            (1..60).forEach { minutes ->
                                                DropdownMenuItem(
                                                    text = { Text(if (isTa) "$minutes நிமிடம்" else "$minutes minute${if (minutes == 1) "" else "s"}") },
                                                    onClick = { batteryIntervalMinutes = minutes; intervalMenuExpanded = false }
                                                )
                                            }
                                            DropdownMenuItem(text = { Text(if (isTa) "1 மணி நேரம்" else "1 hour") }, onClick = { batteryIntervalMinutes = 61; intervalMenuExpanded = false })
                                            DropdownMenuItem(text = { Text(if (isTa) "2 மணி நேரம்" else "2 hours") }, onClick = { batteryIntervalMinutes = 62; intervalMenuExpanded = false })
                                        }
                                    }
                                    OutlinedButton(onClick = { voiceSettingsDialog = true }) {
                                        Text(if (isTa) "குரல் அமைப்புகள்" else "Voice settings")
                                    }
                                }
                                TextButton(onClick = {
                                    val manager = context.getSystemService(android.content.Context.BATTERY_SERVICE) as? BatteryManager
                                    val level = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
                                    if (level != null) speechReader?.speakBatteryTest(isTa, level)
                                }) {
                                    Text(if (isTa) "குரலைச் சோதிக்கவும்" else "Test voice")
                                }
                            }
                            if (voiceSettingsDialog) {
                                AlertDialog(
                                    onDismissRequest = { voiceSettingsDialog = false },
                                    title = { Text(if (isTa) "குரல் அமைப்புகள்" else "Voice settings") },
                                    text = {
                                        Column {
                                            Slider(modifier = Modifier.semantics { contentDescription = "Speech rate ${speechRate.toInt()} percent slider" }, value = speechRate, onValueChange = {
                                                speechRate = it
                                                speechPrefs.edit().putInt("speech_rate", it.toInt()).commit()
                                                speechReader?.setRatePitch(it.toInt(), speechPitch.toInt())
                                            }, valueRange = 0f..600f)
                                            Slider(modifier = Modifier.semantics { contentDescription = "Pitch ${speechPitch.toInt()} percent slider" }, value = speechPitch, onValueChange = {
                                                speechPitch = it
                                                speechPrefs.edit().putInt("speech_pitch", it.toInt()).commit()
                                                speechReader?.setRatePitch(speechRate.toInt(), it.toInt())
                                            }, valueRange = 0f..100f)
                                        }
                                    },
                                    confirmButton = {
                                        TextButton(onClick = { voiceSettingsDialog = false }) {
                                            Text(if (isTa) "முடிந்தது" else "Done")
                                        }
                                    }
                                )
                            }
                        }

                        Page.ACCESSIBILITY -> Column(Modifier.fillMaxSize().padding(padding).padding(20.dp)) {
                            Text(if (isTa) "எழுத்துணரி" else "OCR", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                            if (!showOcrDialog && !importingPdf) {
                                Button(onClick = { pdfPicker.launch(arrayOf("application/pdf")) }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                    Text(if (isTa) "சேமிப்பகத்திலிருந்து PDFஐ இம்போர்ட் செய்க" else "Import PDF from storage")
                                }
                                Button(onClick = { imagePicker.launch(arrayOf("image/*")) }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                    Text(if (isTa) "சேமிப்பகத்திலிருந்து படங்களை இம்போர்ட் செய்க" else "Import images from storage")
                                }
                                Button(onClick = { cameraCapture.launch(null) }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                    Text(if (isTa) "கேமரா மூலம் புகைப்படம் எடுக்கவும்" else "Take a photo with camera")
                                }
                            }
                            if (importingPdf) Text(importMessage.ifBlank { if (isTa) "OCR செயல்படுகிறது. காத்திருக்கவும்." else "OCR is processing. Please wait." }, modifier = Modifier.padding(top = 12.dp))
                            else if (importMessage.isNotBlank()) Text(importMessage, modifier = Modifier.padding(top = 12.dp))
                            if (showOcrDialog && activeOcrJobId != null) {
                                AlertDialog(
                                    onDismissRequest = { if (ocrStatus != "running") showOcrDialog = false },
                                    title = { Text(if (isTa) "PDF எழுத்துணரி" else "PDF OCR") },
                                    text = {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (ocrStatus == "running") Text(if (isTa) "இந்த PDF-ஐ OCR செய்யக் கொஞ்ச நேரம் ஆகலாம். கீழே உள்ள ‘இப்போதே படி’ பட்டனை அழுத்தி, OCR நடக்கும்போதே படிக்கலாம். OCR பின்னணியில் தொடர்ந்து நடக்கும்." else "This PDF may take a little time to OCR. Select Read Now below to read while OCR continues in the background.")
                                            Text(when (ocrStatus) {
                                                "running" -> if (isTa) "பக்கம் $ocrProgress சாய்வு $ocrTotal ஸ்கேன் ஆகிறது." else "Scanning page $ocrProgress of $ocrTotal."
                                                "completed" -> if (isTa) "எழுத்துணரி வெற்றிகரமாக முடிந்தது." else "OCR completed successfully."
                                                "failed" -> if (isTa) "எழுத்துணரியில் பிழை ஏற்பட்டது." else "OCR failed."
                                                else -> if (isTa) "எழுத்துணரி தயாராகிறது." else "Preparing OCR."
                                            })
                                            if (ocrTotal > 0 && ocrStatus == "running") LinearProgressIndicator(progress = (ocrProgress.toFloat() / ocrTotal.toFloat()).coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
                                            else if (ocrStatus == "running") LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                            if (ocrPageTexts.isNotEmpty() && ocrStatus == "running") {
                                                OutlinedButton(onClick = {
                                                    importScope.launch {
                                                        val snapshot = withContext(Dispatchers.IO) { ocrPageTexts.joinToString(System.lineSeparator() + System.lineSeparator()) }
                                                        if (snapshot.isNotBlank()) saveOcrText(if (isTa) "$activeOcrTitle (தற்காலிக ஆவணம்)" else "$activeOcrTitle (Temporary)", snapshot)
                                                    }
                                                }, modifier = Modifier.fillMaxWidth()) { Text(if (isTa) "தற்காலிக ஆவணத்தை சேமிக்கவும்" else "Save Temporary Document") }
                                                OutlinedButton(onClick = {
                                                    val id = activeOcrJobId
                                                    if (id != null) {
                                                        val next = !ocrPaused
                                                        ocrJobPrefs.edit().putBoolean("paused_$id", next).commit()
                                                        ocrPaused = next
                                                    }
                                                }, modifier = Modifier.fillMaxWidth()) {
                                                    Text(if (ocrPaused) { if (isTa) "OCR தொடர்க" else "Resume OCR" } else { if (isTa) "OCR இடைநிறுத்துக" else "Pause OCR" })
                                                }
                                                Button(onClick = {
                                                    readerPages = ocrPageTexts
                                                    currentBook = BookItem(activeOcrTitle, "background_ocr_$activeOcrJobId.txt")
                                                    pageNumber = 0
                                                    readingFromOcr = true
                                                    previousPage = Page.ACCESSIBILITY
                                                    showOcrDialog = false
                                                    page = Page.READER
                                                }, modifier = Modifier.fillMaxWidth()) {
                                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                                    Text(if (isTa) "இப்போதே படி" else "Read Now")
                                                }
                                            }
                                        }
                                    },
                                    confirmButton = {
                                        if (ocrStatus != "running") TextButton(onClick = { showOcrDialog = false }) { Text(if (isTa) "மூடு" else "Close") }
                                    },
                                    dismissButton = {
                                        if (ocrStatus == "running") TextButton(onClick = {
                                            val id = activeOcrJobId
                                            if (id != null) importScope.launch {
                                                withContext(Dispatchers.IO) {
                                                    runCatching { WorkManager.getInstance(context).cancelUniqueWork("background_ocr_$id").result.get() }
                                                    File(context.filesDir, "background_ocr/$id").deleteRecursively()
                                                }
                                                ocrJobPrefs.edit().remove("active_job_id").remove("active_title").remove("paused_$id").commit()
                                                activeOcrJobId = null
                                                ocrPageTexts = emptyList()
                                                ocrProgress = 0
                                                ocrTotal = 0
                                                ocrStatus = "cancelled"
                                                ocrPaused = false
                                                showOcrDialog = false
                                                importMessage = if (isTa) "OCR நீக்கப்பட்டது." else "OCR was cancelled and removed."
                                            }
                                        }) { Text(if (isTa) "OCR-ஐ ரத்து செய்" else "Cancel OCR") }
                                    }
                                )
                            }
                        }
                        Page.APPEARANCE -> Column(Modifier.fillMaxSize().padding(padding).padding(20.dp)) {
                            TextButton(onClick = { page = Page.SETTINGS }) {
                                Text(if (isTa) "அமைப்புகளுக்குத் திரும்பு" else "Back to Settings")
                            }
                            Text(if (isTa) "வண்ணங்கள் மற்றும் தீம் மாறுபாடு" else "Appearance and Theme", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(18.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (isTa) "இருண்ட பயன்பாடு" else "Dark mode", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                Switch(
                                    checked = dark,
                                    onCheckedChange = { dark = it },
                                    modifier = Modifier.semantics {
                                        contentDescription = if (isTa) "இருண்ட பயன்பாடு, ${if (dark) "ஆன்" else "ஆஃப்"}" else "Dark mode, ${if (dark) "on" else "off"}"
                                    }
                                )
                            }
                            Spacer(Modifier.height(18.dp))
                            Text(if (isTa) "எழுத்தளவு" else "Text size", fontWeight = FontWeight.SemiBold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = !largeText, onClick = { largeText = false })
                                Text(if (isTa) "நார்மல்" else "Normal", modifier = Modifier.clickable { largeText = false }.padding(end = 16.dp))
                                RadioButton(selected = largeText, onClick = { largeText = true })
                                Text(if (isTa) "பெரிய எழுத்து" else "Large text", modifier = Modifier.clickable { largeText = true })
                            }
                            Spacer(Modifier.height(18.dp))
                            Text(if (isTa) "கான்ட்ராஸ்ட்" else "Contrast", fontWeight = FontWeight.SemiBold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = !highContrast, onClick = { highContrast = false })
                                Text(if (isTa) "நார்மல்" else "Normal", modifier = Modifier.clickable { highContrast = false }.padding(end = 16.dp))
                                RadioButton(selected = highContrast, onClick = { highContrast = true })
                                Text(if (isTa) "ஹை கான்ட்ராஸ்ட்" else "High contrast", modifier = Modifier.clickable { highContrast = true })
                            }
                        }
                    }
                }
            }
        }
    }
    }
}
