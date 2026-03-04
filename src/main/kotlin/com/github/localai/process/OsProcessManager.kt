package com.github.localai.process

import com.github.localai.diagnostics.ServerLogBuffer
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.ProjectManager
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * OS-aware process manager for llama-server instances.
 *
 * Key contracts:
 * - ALWAYS passes --host 127.0.0.1 (loopback only, not user-configurable)
 * - Windows: resolves .exe, uses destroyForcibly()
 * - POSIX: sends SIGTERM first, then SIGKILL after grace period
 * - Captures stdout/stderr into [logBuffer] and disk log
 * - Monitors process exit codes; unexpected exits trigger crash recovery
 */
class OsProcessManager(
    val serverType: ServerType,
    val logBuffer: ServerLogBuffer? = null,
) {
    private val log = logger<OsProcessManager>()
    private val processRef = AtomicReference<Process?>(null)
    private val crashCount = AtomicInteger(0)
    private var startTimeMs = 0L
    private var logCaptureScope: CoroutineScope? = null
    private var watchdogScope: CoroutineScope? = null

    val isWindows: Boolean = System.getProperty("os.name")
        .lowercase()
        .contains("win")

    enum class ServerType(val defaultPort: Int, val logTag: String) {
        CHAT(18080, "chat"),
        EMBED(18081, "embed"),
    }

    /** Start llama-server with the given configuration. Always binds to 127.0.0.1. */
    fun start(config: ServerConfig): Result<Unit> = runCatching {
        if (processRef.get()?.isAlive == true) {
            log.warn("[${serverType.logTag}] Server already running, skipping start")
            return@runCatching
        }

        val binary = resolveBinary(config.binaryPath) ?: error(
            "Binary not found at: ${config.binaryPath}"
        )

        val command = buildCommand(binary, config)
        logBuffer?.appendLine("Starting: ${command.joinToString(" ")}")
        log.info("[${serverType.logTag}] Launching: ${command.joinToString(" ")}")

        val process = ProcessBuilder(command)
            .redirectErrorStream(false)
            .start()

        startTimeMs = System.currentTimeMillis()
        processRef.set(process)
        log.info("[${serverType.logTag}] Started with PID ${process.pid()}")
        logBuffer?.appendLine("Server started with PID ${process.pid()}")

        startLogCapture(process)
        startWatchdog(process, config)
    }

    /**
     * Gracefully stop the server.
     * Windows: destroyForcibly()
     * POSIX: SIGTERM → 5s grace period → SIGKILL
     */
    fun stop(): Result<Unit> = runCatching {
        val process = processRef.getAndSet(null) ?: return@runCatching
        log.info("[${serverType.logTag}] Stopping server (PID ${process.pid()})")
        logBuffer?.appendLine("Stopping server...")

        if (isWindows) {
            // Windows Process.destroyForcibly() doesn't always kill child threads of llama.cpp properly
            ProcessHandle.of(process.pid()).ifPresent { handle ->
                handle.descendants().forEach { it.destroyForcibly() }
                handle.destroyForcibly()
            }
            process.destroyForcibly()
        } else {
            process.destroy()
            val exited = process.waitFor(5, TimeUnit.SECONDS)
            if (!exited) {
                log.warn("[${serverType.logTag}] SIGTERM timeout, sending SIGKILL")
                process.destroyForcibly()
            }
        }

        logCaptureScope?.cancel()
        watchdogScope?.cancel()
        crashCount.set(0)
        logBuffer?.appendLine("Server stopped")
        log.info("[${serverType.logTag}] Server stopped")
    }

    fun isRunning(): Boolean = processRef.get()?.isAlive == true
    fun getProcess(): Process? = processRef.get()

    // ------------------------------------------------------------------ //
    //  Log Capture
    // ------------------------------------------------------------------ //

    private fun startLogCapture(process: Process) {
        logBuffer ?: return
        logCaptureScope?.cancel()
        logCaptureScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        // Stdout reader
        logCaptureScope!!.launch {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { logBuffer.appendLine(it) }
            }
        }

        // Stderr reader
        logCaptureScope!!.launch {
            process.errorStream.bufferedReader().useLines { lines ->
                lines.forEach { logBuffer.appendLine("[ERR] $it") }
            }
        }
    }

    // ------------------------------------------------------------------ //
    //  Crash Watchdog
    // ------------------------------------------------------------------ //

    private fun startWatchdog(process: Process, config: ServerConfig) {
        watchdogScope?.cancel()
        watchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        watchdogScope!!.launch {
            val exitCode = withContext(Dispatchers.IO) { process.waitFor() }

            // If the exit was triggered by stop() the processRef is already null — ignore
            if (processRef.get() == null) return@launch

            val uptimeMs = System.currentTimeMillis() - startTimeMs
            val isCrash = exitCode != 0 || uptimeMs < 10_000L
            processRef.set(null)

            if (!isCrash) {
                logBuffer?.appendLine("Server exited cleanly (code $exitCode)")
                return@launch
            }

            val count = crashCount.incrementAndGet()
            val lastLog = logBuffer?.getLastLines(5) ?: "(no logs)"
            logBuffer?.appendLine("CRASH detected (exit=$exitCode, count=$count)")
            log.warn("[${serverType.logTag}] Crash #$count detected (exit=$exitCode), uptime=${uptimeMs}ms")

            withContext(Dispatchers.Main) {
                if (count >= 3) {
                    // Too many crashes — stop auto-restart, notify user
                    notifyCrash(
                        title = "Local AI: ${serverType.logTag} server unstable",
                        message = "Crashed 3+ times in 5 minutes. Auto-restart disabled.\n\n$lastLog",
                        autoRestart = false,
                    )
                    crashCount.set(0)
                } else {
                    notifyCrash(
                        title = "Local AI: ${serverType.logTag} server crashed",
                        message = "Exit code: $exitCode\n\n$lastLog",
                        autoRestart = serverType == ServerType.EMBED,
                    )

                    // Embed server auto-restarts once after 3s delay
                    if (serverType == ServerType.EMBED) {
                        delay(3_000L)
                        log.info("[${serverType.logTag}] Auto-restarting after crash...")
                        logBuffer?.appendLine("Auto-restarting after crash...")
                        start(config)
                    }
                }
            }
        }
    }

    private fun notifyCrash(title: String, message: String, autoRestart: Boolean) {
        val project = ProjectManager.getInstance().openProjects.firstOrNull() ?: return
        val suffix = if (autoRestart) " Restarting in 3s…" else ""
        NotificationGroupManager.getInstance()
            .getNotificationGroup("Local AI Notifications")
            .createNotification(title, message + suffix, NotificationType.ERROR)
            .notify(project)
    }

    // ------------------------------------------------------------------ //
    //  Private Helpers
    // ------------------------------------------------------------------ //

    private fun resolveBinary(path: String): File? {
        val file = File(path)
        if (file.exists()) return file
        if (isWindows && !path.endsWith(".exe", ignoreCase = true)) {
            val exeFile = File("$path.exe")
            if (exeFile.exists()) return exeFile
        }
        return null
    }

    private fun buildCommand(binary: File, config: ServerConfig): List<String> {
        return buildList {
            add(binary.absolutePath)
            // SECURITY: loopback is hardcoded — never 0.0.0.0
            add("--host"); add("127.0.0.1")
            add("--port"); add(config.port.toString())
            add("--model"); add(config.modelPath)
            add("--ctx-size"); add(config.ctxSize.toString())
            add("--parallel"); add(config.parallel.toString())
            add("-n"); add("-1")
            // --ngl only injected when a GPU binary is explicitly selected
            if (config.gpuLayers > 0) {
                add("--ngl"); add(config.gpuLayers.toString())
            }
            config.apiKey?.let { add("--api-key"); add(it) }
            if (serverType == ServerType.EMBED) add("--embeddings")
        }
    }
}
