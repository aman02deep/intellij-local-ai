package com.github.localai.model

import com.intellij.openapi.diagnostic.logger
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages the lifecycle of .gguf model files:
 *  - Streaming download (8 KB chunks → .part file, zero JVM heap)
 *  - Resumable downloads via Range header
 *  - Disk space pre-check before starting
 *  - SHA256 checksum verification before atomic rename
 *  - Corruption quarantine on load-time crash
 *  - Orphan .part file recovery on startup
 */
class ModelManager(private val modelsDir: File) {

    private val log = logger<ModelManager>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)   // no timeout on download stream
        .build()

    private val CHUNK_SIZE = 8 * 1024       // 8 KB chunks — zero JVM heap pressure
    private val _models = mutableListOf<ModelEntry>()
    val models: List<ModelEntry> get() = _models.toList()

    init {
        modelsDir.mkdirs()
        recoverOrphanedPartFiles()
    }

    // ------------------------------------------------------------------ //
    //  Public API
    // ------------------------------------------------------------------ //

    /**
     * Start a download. Streams directly to [entry.partFile] in 8 KB chunks.
     *
     * @param entry     The ModelEntry to download (state will be updated live)
     * @param url       Download URL
     * @param cancelled AtomicBoolean — set to true to pause/cancel the download
     * @param onProgress Called with (downloadedBytes, totalBytes)
     */
    fun download(
        entry: ModelEntry,
        url: String,
        cancelled: AtomicBoolean,
        onProgress: (Long, Long) -> Unit,
    ): Result<Unit> = runCatching {

        // Pre-check disk space
        val existingPartSize = if (entry.partFile.exists()) entry.partFile.length() else 0L
        checkDiskSpace(entry, url, existingPartSize)

        val requestBuilder = Request.Builder().url(url)
        // Resume from where we left off if a .part file already exists
        if (existingPartSize > 0) {
            log.info("[model] Resuming download from byte $existingPartSize")
            requestBuilder.addHeader("Range", "bytes=$existingPartSize-")
        }

        entry.state = ModelEntry.ModelState.DOWNLOADING
        log.info("[model] Starting download: $url → ${entry.partFile}")

        val response = client.newCall(requestBuilder.build()).execute()

        if (!response.isSuccessful && response.code != 206) {
            error("HTTP ${response.code} — ${response.message}")
        }

        val contentLength = response.header("Content-Length")?.toLongOrNull() ?: 0L
        entry.totalBytes = existingPartSize + contentLength

        val append = existingPartSize > 0 && response.code == 206
        FileOutputStream(entry.partFile, append).use { fos ->
            response.body?.byteStream()?.use { input ->
                val buf = ByteArray(CHUNK_SIZE)
                var written = existingPartSize
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    if (cancelled.get()) {
                        log.info("[model] Download paused/cancelled — .part file preserved")
                        return@runCatching
                    }
                    fos.write(buf, 0, read)
                    written += read
                    entry.downloadedBytes = written
                    onProgress(written, entry.totalBytes)
                }
            }
        }

        // Full download complete — verify and rename atomically
        if (!cancelled.get()) {
            verifySha256AndRename(entry)
        }
    }

    /** Mark a model as quarantined (crashed on load). */
    fun quarantine(entry: ModelEntry) {
        entry.state = ModelEntry.ModelState.QUARANTINED
        log.warn("[model] Quarantined: ${entry.file.name}")
    }

    /** Remove quarantine — allows the model to be started again. */
    fun unquarantine(entry: ModelEntry) {
        entry.state = if (entry.file.exists()) ModelEntry.ModelState.READY
                       else ModelEntry.ModelState.NOT_DOWNLOADED
    }

    /** Delete the model file permanently. */
    fun delete(entry: ModelEntry) {
        entry.file.delete()
        entry.partFile.delete()
        entry.state = ModelEntry.ModelState.NOT_DOWNLOADED
        _models.remove(entry)
    }

    /** Add an externally imported .gguf file to the managed list. */
    fun importLocal(file: File, displayName: String): ModelEntry {
        val entry = ModelEntry(
            id = file.nameWithoutExtension,
            displayName = displayName.ifBlank { file.nameWithoutExtension },
            file = file,
            state = ModelEntry.ModelState.READY,
            downloadedBytes = file.length(),
            totalBytes = file.length(),
        )
        _models.add(entry)
        return entry
    }

    // ------------------------------------------------------------------ //
    //  SHA256 Verification
    // ------------------------------------------------------------------ //

    private fun verifySha256AndRename(entry: ModelEntry) {
        val expected = entry.expectedSha256
        if (expected != null) {
            log.info("[model] Verifying SHA256 for ${entry.partFile.name}…")
            val actual = sha256(entry.partFile)
            if (!actual.equals(expected, ignoreCase = true)) {
                entry.partFile.delete()
                error(
                    "SHA256 mismatch — download corrupted.\n" +
                    "Expected: $expected\nActual:   $actual\n" +
                    "The partial file has been deleted. Please retry the download."
                )
            }
            log.info("[model] SHA256 verified ✓")
        } else {
            log.warn("[model] No SHA256 provided for ${entry.file.name} — skipping integrity check")
        }

        // Atomic rename: .part → .gguf  (only after verification)
        val success = entry.partFile.renameTo(entry.file)
        if (!success) error("Failed to rename ${entry.partFile} → ${entry.file}")

        entry.state = ModelEntry.ModelState.READY
        entry.downloadedBytes = entry.file.length()
        log.info("[model] Download complete: ${entry.file}")
        if (!_models.contains(entry)) _models.add(entry)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(CHUNK_SIZE)
            var read: Int
            while (input.read(buf).also { read = it } != -1) {
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // ------------------------------------------------------------------ //
    //  Disk Space Pre-Check
    // ------------------------------------------------------------------ //

    private fun checkDiskSpace(entry: ModelEntry, url: String, alreadyDownloaded: Long) {
        // HEAD request to get Content-Length without downloading
        val headResponse = try {
            client.newCall(Request.Builder().url(url).head().build()).execute()
        } catch (e: IOException) {
            log.warn("[model] Could not HEAD $url to check size: ${e.message}")
            return
        }
        val remoteSize = headResponse.header("Content-Length")?.toLongOrNull() ?: return
        val needed = (remoteSize + alreadyDownloaded) * 1.1   // 10% headroom
        val available = modelsDir.usableSpace.toLong()
        if (available < needed) {
            val needGB = "%.1f".format(needed / 1e9)
            val haveGB = "%.1f".format(available / 1e9)
            error("Insufficient disk space. Need ${needGB} GB, have ${haveGB} GB available in $modelsDir")
        }
    }

    // ------------------------------------------------------------------ //
    //  Orphan Recovery
    // ------------------------------------------------------------------ //

    /** On startup, scan for leftover .part files and offer resume. */
    private fun recoverOrphanedPartFiles() {
        modelsDir.listFiles { f -> f.name.endsWith(".gguf.part") }?.forEach { part ->
            val gguf = File(part.absolutePath.removeSuffix(".part"))
            log.info("[model] Found orphaned .part file: ${part.name} (${part.length()} bytes)")
            val entry = ModelEntry(
                id = gguf.nameWithoutExtension,
                displayName = gguf.nameWithoutExtension,
                file = gguf,
                state = ModelEntry.ModelState.NOT_DOWNLOADED,
                downloadedBytes = part.length(),
            )
            _models.add(entry)
        }
    }
}
