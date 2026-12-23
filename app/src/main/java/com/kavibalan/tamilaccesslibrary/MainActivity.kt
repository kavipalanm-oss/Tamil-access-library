package com.kavibalan.tamilaccesslibrary

import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
import java.util.Locale

private enum class Page { HOME, READER, LIBRARY, OCR, SETTINGS }
private enum class Language { TA, EN }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { TamilAccessApp() }
    }
}

@Composable
private fun TamilAccessApp() {
    var language by remember { mutableStateOf<Language?>(null) }
    var userName by remember { mutableStateOf("") }
    var nameSaved by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(Page.HOME) }
    var highContrast by remember { mutableStateOf(false) }
    var darkTheme by remember { mutableStateOf(false) }
    var largeText by remember { mutableStateOf(false) }
    var specialFont by remember { mutableStateOf(false) }
    var announceTime by remember { mutableStateOf(false) }
    var announceDate by remember { mutableStateOf(false) }
    var announceBattery by remember { mutableStateOf(false) }
    var pauseOnHeadsetRemoval by remember { mutableStateOf(true) }
    var keepScreenOn by remember { mutableStateOf(false) }
    var screenTimeout by remember { mutableStateOf("20") }
    var selectedBook by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            selectedBook = it.lastPathSegment ?: "Imported book"
            status = if (language == Language.TA) "நூலகத்தில் சேமிக்கப்பட்டது" else "Saved to library"
        }
    }
    val isTa = language == Language.TA
    val bg = if (darkTheme) Color(0xFF101418) else Color(0xFFF7F8FA)
    val fg = if (darkTheme) Color.White else Color(0xFF17212B)
    val accent = if (highContrast) Color(0xFF005FCC) else Color(0xFF2457A6)
    val scale = if (largeText) 1.18f else 1f

    MaterialTheme(colorScheme = if (darkTheme) darkColorScheme(primary = Color(0xFF9FC3FF), background = bg, surface = Color(0xFF1B2229), onSurface = fg) else lightColorScheme(primary = accent, background = bg, surface = Color.White, onSurface = fg)) {
        Surface(Modifier.fillMaxSize(), color = bg) {
            when {
                language == null -> LanguageScreen(onChoose = { language = it })
                !nameSaved -> NameScreen(isTa, userName, { userName = it }, { nameSaved = true })
                else -> Column(Modifier.fillMaxSize().background(bg)) {
                    when (page) {
                        Page.HOME -> HomeScreen(isTa, userName, scale, onRead = { page = Page.READER }, onLibrary = { page = Page.LIBRARY })
                        Page.LIBRARY -> LibraryScreen(isTa, selectedBook, status, onImport = { picker.launch(arrayOf("text/plain", "application/epub+zip")) }, onBook = { page = Page.READER })
                        Page.OCR -> OcrScreen(isTa, onPickPdf = { picker.launch(arrayOf("application/pdf")) }, onPickImage = { picker.launch(arrayOf("image/*")) })
                        Page.READER -> ReaderScreen(isTa, selectedBook, onSpeak = { text ->
                            if (tts == null) tts = TextToSpeech(context) { code -> if (code == TextToSpeech.SUCCESS) tts?.language = if (isTa) Locale("ta", "IN") else Locale.US }
                            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "tal_reader")
                        }, onStop = { tts?.stop() })
                        Page.SETTINGS -> SettingsScreen(
                            isTa, announceTime, { announceTime = it }, announceDate, { announceDate = it },
                            announceBattery, { announceBattery = it }, pauseOnHeadsetRemoval, { pauseOnHeadsetRemoval = it },
                            highContrast, { highContrast = it }, largeText, { largeText = it }, specialFont, { specialFont = it },
                            darkTheme, { darkTheme = it }, { language = it }, keepScreenOn, { keepScreenOn = it },
                            screenTimeout, { screenTimeout = it }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    NavigationBar(containerColor = if (darkTheme) Color(0xFF1B2229) else Color.White) {
                        val items = listOf(
                            Triple(Page.HOME, if (isTa) "முகப்பு" else "Home", Icons.Default.Home),
                            Triple(Page.READER, if (isTa) "வாசிப்பு" else "Reader", Icons.Default.MenuBook),
                            Triple(Page.LIBRARY, if (isTa) "நூலகம்" else "Library", Icons.Default.LibraryBooks),
                            Triple(Page.OCR, "OCR", Icons.Default.DocumentScanner),
                            Triple(Page.SETTINGS, if (isTa) "அமைப்புகள்" else "Settings", Icons.Default.Settings)
                        )
                        items.forEach { (target, label, icon) ->
                            NavigationBarItem(selected = page == target, onClick = { page = target }, icon = { Icon(icon, contentDescription = label) }, label = { Text(label, fontSize = (10 * scale).sp) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageScreen(onChoose: (Language) -> Unit) {
    var selected by remember { mutableStateOf(Language.TA) }
    Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        AppMark()
        Text("Tamil Access Library", fontSize = 27.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(28.dp))
        Text("மொழியைத் தேர்ந்தெடுக்கவும் / Choose your language", fontSize = 20.sp)
        Spacer(Modifier.height(18.dp))
        listOf(Language.TA to "தமிழ்", Language.EN to "English").forEach { (lang, label) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).background(if (selected == lang) Color(0xFFE4EEFF) else Color.Transparent, RoundedCornerShape(12.dp)).clickable { selected = lang }.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected == lang, onClick = { selected = lang })
                Text(label, fontSize = 20.sp, modifier = Modifier.padding(start = 12.dp))
            }
        }
        Button(onClick = { onChoose(selected) }, modifier = Modifier.fillMaxWidth().height(54.dp)) { Text("Continue", fontSize = 18.sp) }
    }
}

@Composable
private fun AppMark() {
    Box(Modifier.size(92.dp).background(Color(0xFF173F78), RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.MenuBook, contentDescription = "Tamil Access Library logo", tint = Color.White, modifier = Modifier.size(52.dp))
    }
}

@Composable
private fun NameScreen(isTa: Boolean, name: String, onName: (String) -> Unit, onContinue: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(26.dp), verticalArrangement = Arrangement.Center) {
        AppMark()
        Text(if (isTa) "உங்கள் பெயர் என்ன?" else "What is your name?", fontSize = 25.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(value = name, onValueChange = onName, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text(if (isTa) "பெயர்" else "Name") })
        Spacer(Modifier.height(18.dp))
        Button(onClick = onContinue, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth().height(54.dp)) { Text(if (isTa) "தொடர்க" else "Continue") }
    }
}

@Composable
private fun HomeScreen(isTa: Boolean, name: String, scale: Float, onRead: () -> Unit, onLibrary: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(22.dp)) {
        Text("Tamil Access Library", fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Text(if (isTa) "வணக்கம், $name" else "Hello, $name", fontSize = 21.sp)
        Spacer(Modifier.height(20.dp))
        Card(Modifier.fillMaxWidth().clickable(onClick = onRead), colors = CardDefaults.cardColors(containerColor = Color(0xFFE4EEFF))) {
            Column(Modifier.padding(22.dp)) {
                Text(if (isTa) "வாசிக்கத் தொடங்கலாம்" else "Let's start reading", fontSize = (23 * scale).sp, fontWeight = FontWeight.Bold, color = Color(0xFF173F78))
                Text(if (isTa) "உங்கள் புத்தகத்தைத் திறந்து வாசிக்கவும்" else "Open a book and start reading", color = Color(0xFF173F78))
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(onClick = onLibrary, modifier = Modifier.fillMaxWidth().height(54.dp)) { Text(if (isTa) "என் நூலகம்" else "My Library") }
    }
}

@Composable
private fun LibraryScreen(isTa: Boolean, book: String, status: String, onImport: () -> Unit, onBook: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(22.dp)) {
        Text(if (isTa) "நூலகம்" else "Library", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        if (book.isBlank()) {
            Spacer(Modifier.height(30.dp))
            Text(if (isTa) "நூலகம் காலியாக உள்ளது" else "Your library is empty", fontSize = 20.sp)
            Text(if (isTa) "கீழே உள்ள பொத்தானைப் பயன்படுத்தி TXT அல்லது EPUB புத்தகங்களை இறக்குமதி செய்யவும்." else "Use the button below to import TXT or EPUB books.")
        } else {
            Card(Modifier.fillMaxWidth().clickable(onClick = onBook)) { Column(Modifier.padding(16.dp)) { Text(book, fontWeight = FontWeight.Bold); Text(status) } }
        }
        Spacer(Modifier.height(20.dp))
        Button(onClick = onImport, modifier = Modifier.fillMaxWidth().height(56.dp)) { Icon(Icons.Default.Add, contentDescription = null); Text(if (isTa) "  TXT / EPUB இறக்குமதி" else "  Import TXT / EPUB") }
    }
}

@Composable
private fun OcrScreen(isTa: Boolean, onPickPdf: () -> Unit, onPickImage: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(22.dp)) {
        Text("OCR", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(18.dp))
        Button(onClick = onPickPdf, modifier = Modifier.fillMaxWidth().height(58.dp)) { Text(if (isTa) "PDF தேர்ந்தெடுக்கவும்" else "Choose PDF") }
        Button(onClick = onPickImage, modifier = Modifier.fillMaxWidth().height(58.dp)) { Text(if (isTa) "படங்களைத் தேர்ந்தெடுக்கவும்" else "Choose images") }
        OutlinedButton(onClick = {}, modifier = Modifier.fillMaxWidth().height(58.dp)) { Text(if (isTa) "கேமரா மூலம் புகைப்படம் எடுக்கவும்" else "Take a photo with camera") }
    }
}

@Composable
private fun ReaderScreen(isTa: Boolean, book: String, onSpeak: (String) -> Unit, onStop: () -> Unit) {
    var pageNumber by remember { mutableIntStateOf(1) }
    var text by remember { mutableStateOf(if (isTa) "வாசிப்புப் பக்கம் இங்கே காண்பிக்கப்படும்." else "The reading page will appear here.") }
    Column(Modifier.fillMaxWidth().padding(18.dp)) {
        Text(if (isTa) "வாசிப்பு" else "Reader", fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Text(book.ifBlank { if (isTa) "புத்தகம் தேர்ந்தெடுக்கப்படவில்லை" else "No book selected" })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { if (pageNumber > 1) pageNumber-- }) { Text(if (isTa) "முந்தைய பக்கம்" else "Previous") }
            Text(if (isTa) "பக்கம் $pageNumber" else "Page $pageNumber")
            OutlinedButton(onClick = { pageNumber++ }) { Text(if (isTa) "அடுத்த பக்கம்" else "Next") }
        }
        OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth().weight(1f), label = { Text(if (isTa) "பக்க உரை" else "Page text") })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Button(onClick = { onSpeak(text) }) { Text(if (isTa) "வாசிக்கவும்" else "Play") }
            OutlinedButton(onClick = onStop) { Text(if (isTa) "இடைநிறுத்து" else "Pause") }
        }
    }
}

@Composable
private fun SettingsScreen(
    isTa: Boolean, time: Boolean, setTime: (Boolean) -> Unit, date: Boolean, setDate: (Boolean) -> Unit,
    battery: Boolean, setBattery: (Boolean) -> Unit, headset: Boolean, setHeadset: (Boolean) -> Unit,
    contrast: Boolean, setContrast: (Boolean) -> Unit, large: Boolean, setLarge: (Boolean) -> Unit,
    special: Boolean, setSpecial: (Boolean) -> Unit, dark: Boolean, setDark: (Boolean) -> Unit,
    setLanguage: (Language) -> Unit, keep: Boolean, setKeep: (Boolean) -> Unit,
    timeout: String, setTimeout: (String) -> Unit
) {
    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        item { Text(if (isTa) "அமைப்புகள்" else "Settings", fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 16.dp)) }
        item { SectionTitle(if (isTa) "ப்ளேபேக்" else "Playback") }
        item { ToggleRow(if (isTa) "ஒவ்வொரு மணி நேரமும் நேரத்தை அறிவிக்கவும்" else "Announce time hourly", time, setTime) }
        item { ToggleRow(if (isTa) "தேதியை அறிவிக்கவும்" else "Announce date", date, setDate) }
        item { ToggleRow(if (isTa) "பேட்டரி அளவை அறிவிக்கவும்" else "Announce battery level", battery, setBattery) }
        item { ToggleRow(if (isTa) "ஹெட்ஃபோன் அகற்றும்போது வாசிப்பை நிறுத்தவும்" else "Pause when headphones are removed", headset, setHeadset) }
        item { SectionTitle(if (isTa) "அணுகல்தன்மை" else "Accessibility") }
        item { ToggleRow(if (isTa) "உயர் மாறுபாடு" else "High contrast", contrast, setContrast) }
        item { ToggleRow(if (isTa) "பெரிய எழுத்து" else "Large text", large, setLarge) }
        item { ToggleRow(if (isTa) "சிறப்பு எழுத்துரு" else "Special font", special, setSpecial) }
        item { SectionTitle(if (isTa) "வண்ணங்கள் மற்றும் தீம்" else "Appearance and color") }
        item { ToggleRow(if (isTa) "இருண்ட தீம்" else "Dark theme", dark, setDark) }
        item { ToggleRow(if (isTa) "வெள்ளைத் தீம்" else "Light theme", !dark, { setDark(!it) }) }
        item { SectionTitle(if (isTa) "மொழி" else "Language") }
        item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { setLanguage(Language.TA) }) { Text("தமிழ்") }
            OutlinedButton(onClick = { setLanguage(Language.EN) }) { Text("English") }
        } }
        item { SectionTitle(if (isTa) "திரை அமைப்பு" else "Screen") }
        item { ToggleRow(if (isTa) "வாசிக்கும்போது திரை அணையாமல் இருக்கவும்" else "Keep screen on while reading", keep, setKeep) }
        item { Text(if (isTa) "திரை அணையும் நேரம்: $timeout நிமிடங்கள்" else "Screen timeout: $timeout minutes") }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("1", "5", "20", "60").forEach { OutlinedButton(onClick = { setTimeout(it) }) { Text(it) } } } }
        item { SectionTitle(if (isTa) "OCR தரவுநிலை" else "OCR data") }
        item { OutlinedButton(onClick = {}) { Text(if (isTa) "வெளிப்புற OCR-ஐப் பதிவிறக்கவும்" else "Download external OCR") } }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp))
}
@Composable
private fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f), fontSize = 16.sp)
        Switch(checked, onCheckedChange = onChange)
    }
}
