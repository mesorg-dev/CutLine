package com.cutline.app.logging

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import uniffi.cutline_ffi.coreVersion
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel(val short: String) {
    DEBUG("D"),
    INFO("I"),
    WARN("W"),
    ERROR("E"),
}

/**
 * Thread-safe application logger and global crash collector.
 *
 * Writes rolling session logs to `filesDir/logs/session.log` (rotated at 512 KB)
 * and captures uncaught exceptions into `filesDir/logs/crash_latest.txt`.
 */
object CutlineLogger {

    const val DEFAULT_MAX_SESSION_BYTES: Long = 512L * 1024L
    private const val RING_BUFFER_CAPACITY: Int = 400
    private const val CRASH_TAIL_LINES: Int = 80
    private const val LOGCAT_TAG = "Cutline"

    private val lock = Any()
    private val ringBuffer = ArrayDeque<String>(RING_BUFFER_CAPACITY)

    @Volatile
    private var logsDir: File? = null

    @Volatile
    private var maxSessionBytes: Long = DEFAULT_MAX_SESSION_BYTES

    @Volatile
    private var appVersionLabel: String = "0.1.0"

    @Volatile
    private var cachedCoreVersion: String? = null

    private var previousExceptionHandler: Thread.UncaughtExceptionHandler? = null
    private var crashHandlerInstalled: Boolean = false

    fun init(context: Context) {
        val appContext = context.applicationContext
        val dir = File(appContext.filesDir, "logs")
        val versionName = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
        }.getOrNull() ?: "0.1.0"

        var shouldLogInit = false
        synchronized(lock) {
            val sameDir = logsDir?.absolutePath == dir.absolutePath && crashHandlerInstalled
            appVersionLabel = versionName
            logsDir = dir
            maxSessionBytes = DEFAULT_MAX_SESSION_BYTES
            dir.mkdirs()
            if (cachedCoreVersion == null) {
                cachedCoreVersion = runCatching { coreVersion() }.getOrNull()
            }
            installUncaughtHandlerLocked()
            if (!sameDir) {
                shouldLogInit = true
            }
        }

        if (shouldLogInit) {
            i("App", "Logger initialized (version=$versionName, core=${cachedCoreVersion ?: "unknown"})")
        }
    }

    internal fun initForTest(
        directory: File,
        maxBytes: Long = DEFAULT_MAX_SESSION_BYTES,
        installCrashHandler: Boolean = false,
        appVersion: String = "test",
        coreVer: String = "test-core",
    ) {
        synchronized(lock) {
            directory.mkdirs()
            logsDir = directory
            maxSessionBytes = maxBytes.coerceAtLeast(256L)
            appVersionLabel = appVersion
            cachedCoreVersion = coreVer
            ringBuffer.clear()
            if (installCrashHandler) {
                installUncaughtHandlerLocked()
            }
        }
    }

    fun d(tag: String, message: String) = log(LogLevel.DEBUG, tag, message, null)

    fun i(tag: String, message: String) = log(LogLevel.INFO, tag, message, null)

    fun w(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.WARN, tag, message, throwable)

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.ERROR, tag, message, throwable)

    fun logFfiError(tag: String, operation: String, throwable: Throwable) {
        e(tag, "FFI failure during $operation: ${throwable.message ?: throwable::class.simpleName}", throwable)
    }

    fun log(level: LogLevel, tag: String, message: String, throwable: Throwable? = null) {
        val timestamp = formatTimestamp(System.currentTimeMillis())
        val threadName = Thread.currentThread().name
        val baseLine = "$timestamp [${level.short}/$tag] ($threadName) $message"
        val fullEntry = if (throwable != null) {
            "$baseLine\n${stackTraceOf(throwable).trimEnd()}"
        } else {
            baseLine
        }

        runCatching {
            when (level) {
                LogLevel.DEBUG -> Log.d(LOGCAT_TAG, "[$tag] $message", throwable)
                LogLevel.INFO -> Log.i(LOGCAT_TAG, "[$tag] $message", throwable)
                LogLevel.WARN -> Log.w(LOGCAT_TAG, "[$tag] $message", throwable)
                LogLevel.ERROR -> Log.e(LOGCAT_TAG, "[$tag] $message", throwable)
            }
        }

        synchronized(lock) {
            for (line in fullEntry.lineSequence()) {
                if (ringBuffer.size >= RING_BUFFER_CAPACITY) {
                    ringBuffer.removeFirst()
                }
                ringBuffer.addLast(line)
            }
            appendToSessionFileLocked(fullEntry)
        }
    }

    fun recordCrash(
        threadName: String,
        throwable: Throwable,
        coreVersionOverride: String? = null,
    ): File? {
        return synchronized(lock) {
            val dir = logsDir ?: return@synchronized null
            runCatching {
                dir.mkdirs()
                val now = System.currentTimeMillis()
                val timestamp = formatTimestamp(now)
                val coreVer = coreVersionOverride
                    ?: cachedCoreVersion
                    ?: runCatching { coreVersion() }.getOrNull()
                    ?: "unavailable"
                val freeSpaceMb = queryFreeSpaceMb(dir)
                val tailLines = readSessionTailLocked(CRASH_TAIL_LINES)
                val stackTrace = stackTraceOf(throwable)

                val report = buildString {
                    appendLine("=== CUTLINE CRASH REPORT ===")
                    appendLine("Time: $timestamp")
                    appendLine("Thread: $threadName")
                    appendLine("App Version: $appVersionLabel")
                    appendLine("Core Version: $coreVer")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
                    appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine("Free Storage: $freeSpaceMb MB")
                    appendLine()
                    appendLine("--- Stacktrace ---")
                    appendLine(stackTrace.trimEnd())
                    appendLine()
                    appendLine("--- Last $CRASH_TAIL_LINES lines of session.log ---")
                    if (tailLines.isEmpty()) {
                        appendLine("(empty)")
                    } else {
                        tailLines.forEach { appendLine(it) }
                    }
                }

                val crashFile = File(dir, CRASH_FILE_NAME)
                crashFile.writeText(report, Charsets.UTF_8)
                File(dir, UNREAD_MARKER_NAME).writeText(now.toString(), Charsets.UTF_8)
                appendToSessionFileLocked("$timestamp [E/Crash] Uncaught exception on $threadName: ${throwable.message}")
                crashFile
            }.getOrNull()
        }
    }

    fun hasUnreadCrash(): Boolean {
        synchronized(lock) {
            val dir = logsDir ?: return false
            val marker = File(dir, UNREAD_MARKER_NAME)
            val crash = File(dir, CRASH_FILE_NAME)
            return marker.exists() && crash.exists() && crash.length() > 0L
        }
    }

    fun markCrashAsRead() {
        synchronized(lock) {
            val dir = logsDir ?: return
            runCatching { File(dir, UNREAD_MARKER_NAME).delete() }
        }
    }

    fun readLatestCrash(): String {
        synchronized(lock) {
            val dir = logsDir ?: return ""
            val crash = File(dir, CRASH_FILE_NAME)
            if (!crash.exists()) return ""
            return runCatching { crash.readText(Charsets.UTF_8) }.getOrDefault("")
        }
    }

    fun readSessionLog(): String {
        synchronized(lock) {
            val dir = logsDir
            if (dir != null) {
                val sessionFile = File(dir, SESSION_FILE_NAME)
                if (sessionFile.exists()) {
                    val fileText = runCatching { sessionFile.readText(Charsets.UTF_8) }.getOrNull()
                    if (!fileText.isNullOrBlank()) {
                        return fileText
                    }
                }
            }
            return ringBuffer.joinToString("\n")
        }
    }

    fun clearAllLogs() {
        synchronized(lock) {
            ringBuffer.clear()
            val dir = logsDir ?: return
            runCatching {
                File(dir, SESSION_FILE_NAME).delete()
                File(dir, SESSION_BACKUP_NAME).delete()
                File(dir, CRASH_FILE_NAME).delete()
                File(dir, UNREAD_MARKER_NAME).delete()
                File(dir, SHARE_DIR_NAME).deleteRecursively()
            }
        }
    }

    fun createShareableLogFile(crashTab: Boolean): File? {
        synchronized(lock) {
            val dir = logsDir ?: return null
            return runCatching {
                val shareDir = File(dir, SHARE_DIR_NAME).apply { mkdirs() }
                val targetName = if (crashTab) "cutline_crash_report.txt" else "cutline_session_log.txt"
                val outFile = File(shareDir, targetName)
                val content = if (crashTab) {
                    readLatestCrash().ifBlank { "Краш-отчёт отсутствует.\n\n" + readSessionLog() }
                } else {
                    readSessionLog().ifBlank { "Лог сессии пуст." }
                }
                outFile.writeText(content, Charsets.UTF_8)
                outFile
            }.getOrNull()
        }
    }

    fun saveLogToDownloads(context: Context, crashTab: Boolean): Result<String> {
        val content = synchronized(lock) {
            if (crashTab) {
                readLatestCrash().ifBlank { "Краш-отчёт отсутствует.\n\n" + readSessionLog() }
            } else {
                readSessionLog().ifBlank { "Лог сессии пуст." }
            }
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = if (crashTab) {
            "cutline_crash_$stamp.txt"
        } else {
            "cutline_session_$stamp.txt"
        }

        return runCatching {
            val appContext = context.applicationContext
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = appContext.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("MediaStore.Downloads вернул null")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    } ?: error("Не удалось открыть поток записи")
                    resolver.update(
                        uri,
                        ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                        null,
                        null,
                    )
                    fileName
                } catch (e: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                File(dir, fileName).writeText(content, Charsets.UTF_8)
                fileName
            }
        }.onFailure { err ->
            e("Logs", "Failed to save log to Downloads", err)
        }
    }

    fun recentLines(count: Int = 80): List<String> {
        synchronized(lock) {
            return readSessionTailLocked(count)
        }
    }

    private fun installUncaughtHandlerLocked() {
        if (crashHandlerInstalled) return
        val existing = Thread.getDefaultUncaughtExceptionHandler()
        previousExceptionHandler = existing
        val cutlineHandler = Thread.UncaughtExceptionHandler { thread, throwable ->
            runCatching {
                recordCrash(thread.name, throwable)
            }
            previousExceptionHandler?.uncaughtException(thread, throwable)
        }
        Thread.setDefaultUncaughtExceptionHandler(cutlineHandler)
        crashHandlerInstalled = true
    }

    private fun appendToSessionFileLocked(entry: String) {
        val dir = logsDir ?: return
        runCatching {
            dir.mkdirs()
            val sessionFile = File(dir, SESSION_FILE_NAME)
            val payload = "$entry\n"
            if (sessionFile.exists() && sessionFile.length() + payload.toByteArray().size > maxSessionBytes) {
                val backup = File(dir, SESSION_BACKUP_NAME)
                if (backup.exists()) {
                    backup.delete()
                }
                if (!sessionFile.renameTo(backup)) {
                    sessionFile.delete()
                }
            }
            sessionFile.appendText(payload, Charsets.UTF_8)
        }
    }

    private fun readSessionTailLocked(limit: Int): List<String> {
        val dir = logsDir
        if (dir != null) {
            val sessionFile = File(dir, SESSION_FILE_NAME)
            if (sessionFile.exists()) {
                val lines = runCatching {
                    sessionFile.readLines(Charsets.UTF_8)
                }.getOrNull()
                if (!lines.isNullOrEmpty()) {
                    return if (lines.size <= limit) lines else lines.takeLast(limit)
                }
            }
        }
        return if (ringBuffer.size <= limit) {
            ringBuffer.toList()
        } else {
            ringBuffer.takeLast(limit)
        }
    }

    private fun queryFreeSpaceMb(dir: File): Long {
        return runCatching {
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes / (1024L * 1024L)
        }.getOrElse {
            runCatching { dir.usableSpace / (1024L * 1024L) }.getOrDefault(-1L)
        }
    }

    private fun stackTraceOf(throwable: Throwable): String {
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        throwable.printStackTrace(pw)
        pw.flush()
        return sw.toString()
    }

    private fun formatTimestamp(epochMs: Long): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return formatter.format(Date(epochMs))
    }

    private const val SESSION_FILE_NAME = "session.log"
    private const val SESSION_BACKUP_NAME = "session.prev.log"
    private const val CRASH_FILE_NAME = "crash_latest.txt"
    private const val UNREAD_MARKER_NAME = "has_unread_crash"
    private const val SHARE_DIR_NAME = "share"
}
