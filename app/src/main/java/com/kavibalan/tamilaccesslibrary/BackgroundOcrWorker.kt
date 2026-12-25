package com.kavibalan.tamilaccesslibrary

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

class BackgroundOcrWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    private val channelId = "background_ocr"
    private val notificationId = 4207

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.failure()
        val title = inputData.getString(KEY_TITLE) ?: "PDF"
        val sourcePath = inputData.getString(KEY_SOURCE) ?: return Result.failure()
        val source = File(sourcePath)
        if (!source.isFile) return Result.failure(workDataOf(KEY_ERROR to "PDF கோப்பு கிடைக்கவில்லை."))
        val jobDir = File(applicationContext.filesDir, "background_ocr/$jobId")
        val pagesDir = File(jobDir, "pages").apply { mkdirs() }
        createChannel()
        setForeground(createForegroundInfo("OCR தயாராகிறது", 0, 0))
        val speech = ProgressSpeech(applicationContext)
        return try {
            val pageTexts = mutableMapOf<Int, String>()
            val fullText = PdfOcrEngine.extractText(
                applicationContext,
                source,
                onProgress = { status -> updateNotification(status, 0, 0) },
                beforePage = { page, total ->
                    while (applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                            .getBoolean("paused_$jobId", false)) {
                        updateNotification("OCR இடைநிறுத்தப்பட்டுள்ளது", page - 1, total)
                        Thread.sleep(400)
                        if (isStopped) throw InterruptedException("OCR cancelled")
                    }
                    if (isStopped) throw InterruptedException("OCR cancelled")
                    runBlocking {
                        setProgress(workDataOf(KEY_CURRENT to page, KEY_TOTAL to total, KEY_STATUS to "scanning"))
                    }
                    updateNotification("பக்கம் $page சாய்வு $total ஸ்கேன் ஆகிறது", page - 1, total)
                    speech.announce(page, total)
                },
                onPage = { page, total, text ->
                    val pageFile = File(pagesDir, "page_${page.toString().padStart(5, '0')}.txt")
                    pageFile.writeText(text, Charsets.UTF_8)
                    pageTexts[page] = text
                    runBlocking {
                        setProgress(workDataOf(KEY_CURRENT to page, KEY_TOTAL to total, KEY_STATUS to "running"))
                    }
                    updateNotification("பக்கம் $page சாய்வு $total முடிந்தது", page, total)
                }
            )
            val finalFile = File(jobDir, "completed.txt")
            finalFile.writeText(fullText, Charsets.UTF_8)
            val libraryFileName = "ocr_${System.currentTimeMillis()}.txt"
            File(applicationContext.filesDir, libraryFileName).writeText(fullText, Charsets.UTF_8)
            val prefs = applicationContext.getSharedPreferences("library", Context.MODE_PRIVATE)
            synchronized(prefs) {
                val count = prefs.getInt("count", 0)
                prefs.edit().putString("title_$count", title)
                    .putString("file_$count", libraryFileName)
                    .putInt("count", count + 1).commit()
            }
            source.delete()
            runBlocking {
                setProgress(workDataOf(KEY_CURRENT to pageTexts.size, KEY_TOTAL to pageTexts.size, KEY_STATUS to "completed"))
            }
            speech.awaitFinalAnnouncement()
            updateNotification("OCR வெற்றிகரமாக செய்யப்பட்டது", pageTexts.size, pageTexts.size, true)
            Result.success(workDataOf(KEY_RESULT_FILE to finalFile.absolutePath, KEY_BOOK_FILE to libraryFileName, KEY_TITLE to title))
        } catch (error: InterruptedException) {
            Result.failure(workDataOf(KEY_ERROR to "OCR நிறுத்தப்பட்டது."))
        } catch (error: Exception) {
            updateNotification(error.message ?: "OCR தோல்வியடைந்தது", 0, 0, true)
            Result.failure(workDataOf(KEY_ERROR to (error.message ?: "OCR தோல்வியடைந்தது.")))
        } finally {
            speech.close()
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(channelId, "PDF OCR", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun createForegroundInfo(message: String, current: Int, total: Int): ForegroundInfo {
        val openIntent = PendingIntent.getActivity(
            applicationContext, 0,
            Intent(applicationContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Tamil Access Library")
            .setContentText(message)
            .setContentIntent(openIntent)
            .setOngoing(current < total || total == 0)
            .setOnlyAlertOnce(true)
            .setProgress(total, current, total == 0)
        val notification = builder.build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(notificationId, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(notificationId, notification)
    }

    private fun updateNotification(message: String, current: Int, total: Int, finished: Boolean = false) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(if (finished) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_download)
            .setContentTitle("Tamil Access Library")
            .setContentText(message)
            .setOngoing(!finished)
            .setOnlyAlertOnce(true)
            .setProgress(total, current, total == 0)
            .build()
        manager.notify(notificationId, notification)
    }

    private class ProgressSpeech(context: Context) {
        private val ready = CountDownLatch(1)
        private val finalAnnouncementDone = CountDownLatch(1)
        @Volatile private var engineReady = false
        @Volatile private var finalUtteranceId: String? = null
        private var tts: TextToSpeech? = null
        init {
            // Use the app-bundled eSpeak NG engine; do not fall back to Android system voices.
            tts = TextToSpeech(context.applicationContext, { status ->
                engineReady = status == TextToSpeech.SUCCESS
                ready.countDown()
            }, context.packageName)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId != null && utteranceId == finalUtteranceId) finalAnnouncementDone.countDown()
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId != null && utteranceId == finalUtteranceId) finalAnnouncementDone.countDown()
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId != null && utteranceId == finalUtteranceId) finalAnnouncementDone.countDown()
                }
            })
        }
        fun announce(page: Int, total: Int) {
            if (!ready.await(8, TimeUnit.SECONDS) || !engineReady) return
            tts?.language = Locale("ta", "IN")
            val utteranceId = "ocr_progress_$page"
            if (page == total) finalUtteranceId = utteranceId
            tts?.speak("பக்கம் $page சாய்வு $total ஸ்கேன் ஆகிறது", TextToSpeech.QUEUE_ADD, null, utteranceId)
        }
        fun awaitFinalAnnouncement() {
            if (engineReady && finalUtteranceId != null) finalAnnouncementDone.await(2, TimeUnit.MINUTES)
        }
        fun close() { tts?.stop(); tts?.shutdown(); tts = null }
    }

    companion object {
        const val KEY_JOB_ID = "job_id"
        const val KEY_TITLE = "title"
        const val KEY_SOURCE = "source"
        const val KEY_CURRENT = "current"
        const val KEY_TOTAL = "total"
        const val KEY_STATUS = "status"
        const val KEY_ERROR = "error"
        const val KEY_RESULT_FILE = "result_file"
        const val KEY_BOOK_FILE = "book_file"
        const val PREFS = "ocr_jobs"
    }
}
