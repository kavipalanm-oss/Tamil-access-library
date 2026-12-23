package com.kavibalan.tamilaccesslibrary

import android.os.Bundle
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
import androidx.compose.material.icons.filled.Pause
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

private enum class Page { HOME, READER, LIBRARY, SETTINGS }
private enum class Language { TA, EN }
private data class BookItem(val title: String, val filename: String)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { TamilAccessApp() }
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
    prefs.edit().putString("title_$count", book.title).putString("file_$count", book.filename).putInt("count", count + 1).apply()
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
            html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
                .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</h[1-6]>"), "\\n")
                .replace(Regex("<[^>]+>"), " ")
                .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace(Regex("[ \\t]+"), " ").trim()
        }
        return chapters.joinToString("\\n\\n").ifBlank { error("EPUB text is empty or unsupported") }
    }
}

private fun loadBookText(context: android.content.Context, book: BookItem): String {
    val file = File(context.filesDir, book.filename)
    return if (book.filename.endsWith(".epub", true)) extractEpub(file)
    else file.readText(Charsets.UTF_8)
}

private fun pagesOf(text: String): List<String> {
    val clean = text.replace("\r", "").trim()
    if (clean.isEmpty()) return listOf("")
    val result = mutableListOf<String>()
    var start = 0
    while (start < clean.length) {
        var end = minOf(start + 1800, clean.length)
        if (end < clean.length) {
            val split = clean.lastIndexOfAny(charArrayOf(' ', '\n', '\t'), end)
            if (split > start + 900) end = split
        }
        result.add(clean.substring(start, end).trim())
        start = end
        while (start < clean.length && clean[start].isWhitespace()) start++
    }
    return result
}

@Composable
private fun TamilAccessApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var language by remember { mutableStateOf(Language.TA) }
    val profilePrefs = remember { context.getSharedPreferences("profile", android.content.Context.MODE_PRIVATE) }
    var userName by remember { mutableStateOf(profilePrefs.getString("user_name", "").orEmpty()) }
    var nameSaved by remember { mutableStateOf(profilePrefs.getBoolean("name_saved", false) && userName.isNotBlank()) }
    var showExitDialog by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(Page.HOME) }
    var dark by remember { mutableStateOf(false) }
    var books by remember { mutableStateOf(savedBooks(context)) }
    var currentBook by remember { mutableStateOf<BookItem?>(null) }
    var readerPages by remember { mutableStateOf(listOf<String>()) }
    var pageNumber by remember { mutableIntStateOf(0) }
    var importMessage by remember { mutableStateOf("") }
    val isTa = language == Language.TA

    BackHandler(enabled = true) {
        when {
            showExitDialog -> showExitDialog = false
            !nameSaved -> showExitDialog = true
            page != Page.HOME -> page = Page.HOME
            else -> showExitDialog = true
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                val mime = context.contentResolver.getType(uri).orEmpty()
                val original = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "புதிய புத்தகம்"
                val extension = when {
                    mime.contains("epub", true) || original.endsWith(".epub", true) -> ".epub"
                    mime.startsWith("text/") || original.endsWith(".txt", true) -> ".txt"
                    else -> error(if (isTa) "TXT அல்லது EPUB கோப்பை மட்டும் தேர்ந்தெடுக்கவும்." else "Please select a TXT or EPUB file.")
                }
                val safeName = "book_${System.currentTimeMillis()}$extension"
                val destination = File(context.filesDir, safeName)
                context.contentResolver.openInputStream(uri)?.use { input -> destination.outputStream().use { output -> input.copyTo(output) } }
                    ?: error("Could not open selected file")
                val title = original.substringBeforeLast('.').ifBlank { if (isTa) "புதிய புத்தகம்" else "New book" }
                val item = BookItem(title, safeName)
                saveBook(context, item)
                books = books + item
                importMessage = if (isTa) "புத்தகம் நூலகத்தில் நிரந்தரமாகச் சேமிக்கப்பட்டது." else "Book saved permanently in your library."
            } catch (e: Exception) {
                importMessage = e.message ?: if (isTa) "கோப்பை இறக்குமதி செய்ய முடியவில்லை." else "Could not import the file."
            }
        }
    }

    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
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
                    Button(onClick = { profilePrefs.edit().putString("user_name", userName.trim()).putBoolean("name_saved", true).apply(); userName = userName.trim(); nameSaved = true }, enabled = userName.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text(if (isTa) "தொடர்க" else "Continue") }
                    TextButton(onClick = { language = if (isTa) Language.EN else Language.TA }) { Text(if (isTa) "English" else "தமிழ்") }
                }
            } else {
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(page == Page.HOME, { page = Page.HOME }, icon = { Icon(Icons.Default.Home, contentDescription = if (isTa) "முகப்பு" else "Home") }, label = { Text(if (isTa) "முகப்பு" else "Home") })
                            NavigationBarItem(page == Page.LIBRARY, { page = Page.LIBRARY }, icon = { Icon(Icons.Default.LibraryBooks, contentDescription = if (isTa) "நூலகம்" else "Library") }, label = { Text(if (isTa) "நூலகம்" else "Library") })
                            NavigationBarItem(page == Page.READER, { if (currentBook != null) page = Page.READER else page = Page.LIBRARY }, icon = { Icon(Icons.Default.MenuBook, contentDescription = if (isTa) "வாசிப்பு" else "Reader") }, label = { Text(if (isTa) "வாசிப்பு" else "Reader") })
                            NavigationBarItem(page == Page.SETTINGS, { page = Page.SETTINGS }, icon = { Icon(Icons.Default.Settings, contentDescription = if (isTa) "அமைப்புகள்" else "Settings") }, label = { Text(if (isTa) "அமைப்புகள்" else "Settings") })
                        }
                    },
                    floatingActionButton = {
                        if (page == Page.LIBRARY) {
                            FloatingActionButton(
                                onClick = { picker.launch(arrayOf("text/plain", "application/epub+zip", "application/octet-stream")) },
                                modifier = Modifier.semantics {
                                    contentDescription = if (isTa) "சேமிப்பு பக்கத்திலிருந்து TXT அல்லது EPUB புத்தகத்தை இறக்குமதி செய்ய கூட்டல் பொத்தானை இருமுறை தட்டவும்" else "Double tap Add to import a TXT or EPUB book from device storage"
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
                            Button(onClick = { page = Page.LIBRARY }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) { Text(if (isTa) "என் நூலகம்" else "My Library") }
                        }
                        Page.LIBRARY -> Column(Modifier.fillMaxSize().padding(padding).padding(20.dp)) {
                            Text(if (isTa) "என் நூலகம்" else "My Library", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                            Text(if (isTa) "கீழே உள்ள கூட்டல் பொத்தானைத் தட்டினால், சேமிப்பிடத்திலிருந்து TXT அல்லது EPUB கோப்பைத் தேர்ந்தெடுக்கலாம்." else "Tap the Add button below to choose a TXT or EPUB file from device storage.", modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
                            Text(if (isTa) "TXT அல்லது EPUB — இரண்டையும் ஒரே கூட்டல் பொத்தானில் இறக்குமதி செய்யலாம்." else "One Add button imports either TXT or EPUB.", fontSize = 14.sp)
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
                                                pageNumber = 0
                                                page = Page.READER
                                            } catch (e: Exception) {
                                                importMessage = e.message ?: if (isTa) "புத்தகத்தைத் திறக்க முடியவில்லை." else "Could not open book."
                                            }
                                        }) {
                                            Column(Modifier.padding(16.dp)) {
                                                Text(book.title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                                Text(if (book.filename.endsWith(".epub", true)) "EPUB" else "TXT", fontSize = 13.sp)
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
                                IconButton(onClick = { if (pageNumber > 0) pageNumber-- }, enabled = pageNumber > 0, modifier = Modifier.semantics { contentDescription = if (isTa) "முந்தைய பக்கம்" else "Previous page" }) { Icon(Icons.Default.SkipPrevious, contentDescription = null, modifier = Modifier.size(34.dp)) }
                                IconButton(onClick = { }, modifier = Modifier.semantics { contentDescription = if (isTa) "வாசிக்கவும்" else "Play" }) { Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(38.dp)) }
                                IconButton(onClick = { }, modifier = Modifier.semantics { contentDescription = if (isTa) "இடைநிறுத்து" else "Pause" }) { Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(34.dp)) }
                                IconButton(onClick = { if (pageNumber < readerPages.lastIndex) pageNumber++ }, enabled = pageNumber < readerPages.lastIndex, modifier = Modifier.semantics { contentDescription = if (isTa) "அடுத்த பக்கம்" else "Next page" }) { Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(34.dp)) }
                            }
                        }
                        Page.SETTINGS -> Column(Modifier.fillMaxSize().padding(padding).padding(20.dp)) {
                            Text(if (isTa) "அமைப்புகள்" else "Settings", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                            Row(verticalAlignment = Alignment.CenterVertically) { Text(if (isTa) "இருண்ட தீம்" else "Dark theme", modifier = Modifier.weight(1f)); Switch(dark, { dark = it }) }
                            TextButton(onClick = { language = if (isTa) Language.EN else Language.TA }) { Text(if (isTa) "மொழி: தமிழ் (மாற்ற தட்டவும்)" else "Language: English (tap to change)") }
                        }
                    }
                }
            }
        }
    }
}
