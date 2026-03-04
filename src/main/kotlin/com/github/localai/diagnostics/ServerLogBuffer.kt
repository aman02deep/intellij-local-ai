package com.github.localai.diagnostics

import com.intellij.openapi.diagnostic.logger
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * In-memory rotating ring buffer for llama-server stdout/stderr capture.
 * Also writes to disk log file with rotation.
 *
 * Specs:
 * - Max 2000 lines per server in memory
 * - Disk: 5 MB max, 2 rotations kept
 * - Log level: INFO (default) or DEBUG
 */
class ServerLogBuffer(
    private val serverTag: String,   // "chat" or "embed"
    private val logDir: File,
    private val maxLines: Int = 2000,
    private val maxFileSizeBytes: Long = 5 * 1024 * 1024, // 5 MB
) {
    private val log = logger<ServerLogBuffer>()
    private val lock = ReentrantReadWriteLock()
    private val buffer = ArrayDeque<String>(maxLines)
    private val dateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val logFile: File = logDir.resolve("local-ai-$serverTag.log").also {
        logDir.mkdirs()
    }

    /** Append a line to the ring buffer and disk log. */
    fun appendLine(line: String) {
        val timestamped = "[${dateFormat.format(Date())}][$serverTag] $line"
        lock.write {
            if (buffer.size >= maxLines) buffer.removeFirst()
            buffer.addLast(timestamped)
        }
        writeToDisc(timestamped)
    }

    /** Return all buffered lines as a snapshot. */
    fun getLines(): List<String> = lock.read { buffer.toList() }

    /** Return the last [n] lines as a single string, newest last. */
    fun getLastLines(n: Int): String = lock.read {
        buffer.toList().takeLast(n).joinToString("\n")
    }

    /** Clear the in-memory buffer (disk log is preserved). */
    fun clear() = lock.write { buffer.clear() }

    private fun writeToDisc(line: String) {
        try {
            // Rotate if needed
            if (logFile.exists() && logFile.length() >= maxFileSizeBytes) {
                rotate()
            }
            PrintWriter(FileWriter(logFile, true)).use { it.println(line) }
        } catch (e: Exception) {
            log.warn("[$serverTag] Failed to write log to disk: ${e.message}")
        }
    }

    private fun rotate() {
        val backup2 = logFile.resolveSibling("local-ai-$serverTag.log.2")
        val backup1 = logFile.resolveSibling("local-ai-$serverTag.log.1")
        backup2.delete()
        if (backup1.exists()) backup1.renameTo(backup2)
        logFile.renameTo(backup1)
        log.info("[$serverTag] Log file rotated")
    }
}
