package com.wheelchairdrivecontroller.logging

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import androidx.core.content.FileProvider
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zentrale Logging-Klasse für die SMOOV App.
 * Schreibt strukturierte CSV-Logs in den externen App-Speicher (Dateimanager sichtbar).
 * Behält die letzten 3 App-Sessions bei, max. 5 MB pro Session-Datei (Roll-over bei Überschreitung).
 */
object SmoovLogger {

    private const val TAG = "SmoovLogger"
    private const val PREFS_NAME = "smoov_logger_prefs"
    private const val KEY_MIN_LEVEL = "min_level"
    private const val LOG_DIR_NAME = "logs"
    private const val LOG_FILE_PREFIX = "smoov_log_"
    private const val LOG_FILE_EXT = ".csv"
    private const val MAX_SESSIONS = 3
    private const val MAX_FILE_SIZE_BYTES = 5 * 1024 * 1024 // 5 MB
    private const val FLUSH_INTERVAL_MS = 2000L
    private const val MAX_PARTS_PER_SESSION = 3

    enum class Level(val priority: Int) {
        VERBOSE(2), DEBUG(3), INFO(4), WARN(5), ERROR(6)
    }

    data class LogFileInfo(
        val fileName: String,
        val sizeBytes: Long,
        val lastModified: Long,
        val sessionId: String,
        val partNumber: Int
    )

    private var contextRef: Context? = null
    private var minLevel = Level.DEBUG
    private var sessionId: String = ""
    private var currentLogFile: File? = null
    private var currentWriter: BufferedWriter? = null
    private var currentFileSize = 0L
    private var currentPartNumber = 1

    private val logQueue = ConcurrentLinkedQueue<LogEntry>()
    private val writerThread = HandlerThread("SmoovLoggerWriter", android.os.Process.THREAD_PRIORITY_BACKGROUND)
    private val writerHandler: Handler by lazy { Handler(writerThread.looper) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isInitialized = AtomicBoolean(false)
    private val flushRunnable = Runnable { flushBuffer() }
    private val shutdownRequested = AtomicBoolean(false)

    private data class LogEntry(
        val level: Level,
        val tag: String,
        val message: String,
        val throwable: Throwable?,
        val timestamp: Long,
        val threadName: String
    )

    /**
     * Initialisiert den Logger. Muss einmalig beim App-Start aufgerufen werden (z. B. in MainActivity.onCreate).
     */
    @JvmStatic
    fun init(context: Context, minLevel: Level = Level.DEBUG) {
        if (isInitialized.getAndSet(true)) {
            Log.w(TAG, "Logger already initialized")
            return
        }

        this.contextRef = context.applicationContext
        this.minLevel = minLevel

        // Session-ID generieren (App-Start-Zeit)
        sessionId = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())

        // Writer-Thread starten
        writerThread.start()

        // Log-Verzeichnis vorbereiten & alte Sessions aufräumen
        prepareLogDirectory()
        cleanupOldSessions()

        // Aktuelle Log-Datei öffnen
        openNewLogFile()

        // Bestehendes Log-Level aus SharedPreferences laden
        loadMinLevel()

        // Periodischer Flush
        scheduleFlush()

        // Header schreiben
        logInternal(Level.INFO, TAG, "=== SMOOV Logger Session Started: $sessionId ===")

        Log.i(TAG, "Logger initialized, session: $sessionId, minLevel: $minLevel")
    }

    /** Setzt das minimale Log-Level zur Laufzeit (persistiert). */
    @JvmStatic
    fun setMinLevel(level: Level) {
        minLevel = level
        saveMinLevel()
        logInternal(Level.INFO, TAG, "Log level changed to: $level")
    }

    /** Gibt das aktuelle minimale Log-Level zurück. */
    @JvmStatic
    fun getMinLevel(): Level = minLevel

    /** Loggt eine Nachricht mit Level VERBOSE. */
    @JvmStatic
    fun v(tag: String, message: String) = logInternal(Level.VERBOSE, tag, message)

    /** Loggt eine Nachricht mit Level DEBUG. */
    @JvmStatic
    fun d(tag: String, message: String) = logInternal(Level.DEBUG, tag, message)

    /** Loggt eine Nachricht mit Level INFO. */
    @JvmStatic
    fun i(tag: String, message: String) = logInternal(Level.INFO, tag, message)

    /** Loggt eine Nachricht mit Level WARN. */
    @JvmStatic
    fun w(tag: String, message: String) = logInternal(Level.WARN, tag, message)

    /** Loggt eine Nachricht mit Level ERROR (optional mit Exception). */
    @JvmStatic
    fun e(tag: String, message: String, throwable: Throwable? = null) = logInternal(Level.ERROR, tag, message, throwable)

    /** Convenience: Loggt nur eine Exception als ERROR. */
    @JvmStatic
    fun e(tag: String, throwable: Throwable) = logInternal(Level.ERROR, tag, throwable.message ?: throwable.class.simpleName, throwable)

    /**
     * Interner Log-Einstiegspunkt (package-private für Java-Interop).
     * Prüft Level-Filter und queued den Eintrag für den Writer-Thread.
     */
    internal fun log(level: Level, tag: String, message: String, throwable: Throwable? = null) {
        if (!isInitialized.get() || level.priority < minLevel.priority) return
        val entry = LogEntry(
            level = level,
            tag = tag,
            message = message,
            throwable = throwable,
            timestamp = System.currentTimeMillis(),
            threadName = Thread.currentThread().name
        )
        logQueue.offer(entry)
        // Bei ERROR sofort flushen
        if (level == Level.ERROR) writerHandler.removeCallbacks(flushRunnable).also { writerHandler.post(flushRunnable) }
    }

    /** Gibt alle Log-Dateien der aktuellen Sessions zurück (neueste zuerst). */
    @JvmStatic
    fun getLogFiles(): List<LogFileInfo> {
        val dir = getLogDirectory() ?: return emptyList()
        val files = dir.listFiles()?.filter { it.name.startsWith(LOG_FILE_PREFIX) && it.name.endsWith(LOG_FILE_EXT) }
            ?.map { file ->
                val (sessionId, partNumber) = parseFileName(file.name)
                LogFileInfo(file.name, file.length(), file.lastModified(), sessionId, partNumber)
            }
            ?.sortedByDescending { it.lastModified } ?: emptyList()
        return files
    }

    /** Liest den kompletten Inhalt einer Log-Datei als String (für Viewer). */
    @JvmStatic
    fun readLogFile(fileName: String): String {
        val file = File(getLogDirectory()!!, fileName)
        return if (file.exists()) file.readText() else ""
    }

    /** Löscht eine einzelne Log-Datei. */
    @JvmStatic
    fun deleteLogFile(fileName: String): Boolean {
        return File(getLogDirectory()!!, fileName).delete()
    }

    /** Löscht ALLE Log-Dateien. */
    @JvmStatic
    fun deleteAllLogs(): Boolean {
        val dir = getLogDirectory() ?: return false
        var success = true
        dir.listFiles()?.forEach { file ->
            if (file.name.startsWith(LOG_FILE_PREFIX) && file.name.endsWith(LOG_FILE_EXT)) {
                if (!file.delete()) success = false
            }
        }
        // Neue leere Log-Datei für aktuelle Session öffnen
        if (isInitialized.get()) {
            closeCurrentFile()
            openNewLogFile()
        }
        return success
    }

    /**
     * Erstellt einen teilbaren URI für eine Log-Datei (via FileProvider).
     * Für Intent.ACTION_SEND (Export per Mail, Drive, etc.).
     */
    @JvmStatic
    fun exportLogFile(fileName: String, context: Context): Uri? {
        val file = File(getLogDirectory()!!, fileName)
        return if (file.exists()) {
            try {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
            } catch (e: Exception) {
                Log.e(TAG, "Export failed", e)
                null
            }
        } else null
    }

    /** Schließt den Logger sauber (bei App-Ende). */
    @JvmStatic
    fun shutdown() {
        if (!isInitialized.getAndSet(false)) return
        shutdownRequested.set(true)
        writerHandler.removeCallbacks(flushRunnable)
        flushBuffer()
        closeCurrentFile()
        writerThread.quitSafely()
        Log.i(TAG, "Logger shutdown complete")

    // ========== Private Implementation ==========

    private fun logInternal(level: Level, tag: String, message: String, throwable: Throwable? = null) {
        if (!isInitialized.get() || level.priority < minLevel.priority) return
        val logMsg = if (throwable != null) "$message\n${Log.getStackTraceString(throwable)}" else message
        when (level) {
            Level.VERBOSE -> Log.v(tag, logMsg)
            Level.DEBUG -> Log.d(tag, logMsg)
            Level.INFO -> Log.i(tag, logMsg)
            Level.WARN -> Log.w(tag, logMsg)
            Level.ERROR -> Log.e(tag, logMsg)
        }
        val entry = LogEntry(level, tag, message, throwable, System.currentTimeMillis(), Thread.currentThread().name)
        logQueue.offer(entry)
        if (level == Level.ERROR) writerHandler.post(flushRunnable)
    }

    private fun prepareLogDirectory() {
        val dir = getLogDirectory() ?: return
        if (!dir.exists()) dir.mkdirs()
    }

    private fun getLogDirectory(): File? {
        return contextRef?.getExternalFilesDir(null)?.let { File(it, LOG_DIR_NAME) }
    }

    private fun cleanupOldSessions() {
        val dir = getLogDirectory() ?: return
        val sessionFiles = dir.listFiles()?.filter { it.name.startsWith(LOG_FILE_PREFIX) && it.name.endsWith(LOG_FILE_EXT) }
            ?.groupBy { parseFileName(it.name).first }
            ?.entries
            ?.sortedByDescending { key -> key }
            ?.drop(MAX_SESSIONS)
            ?.flatMap { it.value } ?: return
        sessionFiles.forEach { file ->
            file.delete()
            Log.d(TAG, "Deleted old session file: ${file.name}")
        }
    }

    private fun parseFileName(fileName: String): Pair<String, Int> {
        val withoutExt = fileName.removeSuffix(LOG_FILE_EXT).removePrefix(LOG_FILE_PREFIX)
        val parts = withoutExt.split("_part")
        val sessionId = parts[0]
        val partNumber = if (parts.size > 1) parts[1].toIntOrNull() ?: 1 else 1
        return sessionId to partNumber
    }

    private fun openNewLogFile() {
        val dir = getLogDirectory() ?: return
        val fileName = "$LOG_FILE_PREFIX${sessionId}${if (currentPartNumber > 1) "_part$currentPartNumber" else ""}$LOG_FILE_EXT"
        currentLogFile = File(dir, fileName)
        try {
            currentWriter = BufferedWriter(FileWriter(currentLogFile!!, true))
            if (currentLogFile!!.length() == 0L) {
                currentWriter!!.write("timestamp,level,tag,thread,message\n")
                currentWriter!!.flush()
            }
            currentFileSize = currentLogFile!!.length()
            Log.d(TAG, "Opened log file: ${currentLogFile!!.absolutePath} (size: $currentFileSize)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open log file", e)
            currentLogFile = null
            currentWriter = null
        }
    }

    private fun closeCurrentFile() {
        try {
            currentWriter?.flush()
            currentWriter?.close()
        } catch (e: Exception) {
            Log.e(TAG, "Error closing log file", e)
        } finally {
            currentWriter = null
            currentLogFile = null
            currentFileSize = 0
        }
    }

    private fun checkRollOver() {
        if (currentFileSize >= MAX_FILE_SIZE_BYTES && currentPartNumber < MAX_PARTS_PER_SESSION) {
            Log.i(TAG, "Log file size limit reached ($currentFileSize bytes), rolling over to part ${currentPartNumber + 1}")
            closeCurrentFile()
            currentPartNumber++
            openNewLogFile()
        }
    }

    private fun flushBuffer() {
        if (shutdownRequested.get()) return
        val writer = currentWriter ?: return
        var entry: LogEntry?
        var count = 0
        while (logQueue.poll().also { entry = it } != null) {
            writeEntry(writer, entry!!)
            count++
            if (count > 1000) break
        }
        try {
            writer.flush()
            currentFileSize = currentLogFile?.length() ?: 0
            checkRollOver()
        } catch (e: Exception) {
            Log.e(TAG, "Error flushing log buffer", e)
        }
        if (!logQueue.isEmpty() || !shutdownRequested.get()) {
            writerHandler.postDelayed(flushRunnable, FLUSH_INTERVAL_MS)
        }
    }

    private fun writeEntry(writer: BufferedWriter, entry: LogEntry) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.getDefault()).format(Date(entry.timestamp))
        val levelStr = entry.level.name
        val tag = escapeCsv(entry.tag)
        val thread = escapeCsv(entry.threadName)
        var message = escapeCsv(entry.message)
        if (entry.throwable != null) {
            message += " | EXCEPTION: ${escapeCsv(Log.getStackTraceString(entry.throwable!!))}"
        }
        writer.write("$timestamp,$levelStr,$tag,$thread,$message\n")
    }

    private fun escapeCsv(text: String): String {
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"${text.replace("\"", "\"\"")}\""
        }
        return text
    }

    private fun scheduleFlush() {
        writerHandler.postDelayed(flushRunnable, FLUSH_INTERVAL_MS)
    }

    private fun loadMinLevel() {
        val prefs = contextRef?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val levelName = prefs?.getString(KEY_MIN_LEVEL, Level.DEBUG.name) ?: Level.DEBUG.name
        minLevel = Level.valueOf(levelName)
    }

    private fun saveMinLevel() {
        contextRef?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putString(KEY_MIN_LEVEL, minLevel.name)
            ?.apply()
    }
}