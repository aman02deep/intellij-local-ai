package com.github.localai.model

import com.github.localai.settings.PluginSettings
import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/**
 * Automatically downloads and extracts the llama-server binary from GitHub matching the user's OS.
 */
class BinaryManager(private val baseDir: File) {

    private val log = logger<BinaryManager>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val API_LATEST = "https://api.github.com/repos/ggerganov/llama.cpp/releases/latest"

    init {
        baseDir.mkdirs()
    }

    suspend fun autoDownload(
        preferredVariant: PluginSettings.BinaryVariant = PluginSettings.BinaryVariant.VULKAN,
        onProgress: (String, Int) -> Unit,
        cancelled: AtomicBoolean
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            // 1. Fetch latest release
            onProgress("Fetching latest release info...", 0)
            val request = Request.Builder().url(API_LATEST).build()
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) error("Failed to fetch release info: HTTP ${response.code}")
            
            val json = JSONObject(response.body?.string() ?: "{}")
            val assets = json.optJSONArray("assets") ?: error("No assets found in release")

            // 2. Identify the matching asset
            val (osName, isWin) = getOsName()
            val arch = getArch()
            val variant = if (isWin) {
                when (preferredVariant) {
                    PluginSettings.BinaryVariant.CUDA -> "cuda-12.4"
                    PluginSettings.BinaryVariant.VULKAN -> "vulkan"
                    PluginSettings.BinaryVariant.CPU -> "cpu"
                }
            } else ""

            var matchedUrl: String? = null
            var matchedName: String? = null
            var isZip = true

            // Basic loose matching logic
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.getString("name").lowercase()
                
                if (isWin) {
                    if (name.contains("win-$variant-$arch.zip")) {
                        matchedUrl = asset.getString("browser_download_url")
                        matchedName = name
                        break
                    }
                } else if (osName == "macos") {
                    if (name.contains("macos-$arch.tar.gz")) {
                        matchedUrl = asset.getString("browser_download_url")
                        matchedName = name
                        isZip = false
                        break
                    }
                } else if (osName == "ubuntu") {
                    // Just fallback to ubuntu-vulkan or ubuntu
                    if (name.contains("ubuntu-vulkan-$arch.tar.gz") || name.contains("ubuntu-$arch.tar.gz")) {
                        matchedUrl = asset.getString("browser_download_url")
                        matchedName = name
                        isZip = false
                        break
                    }
                }
            }
            
            // Fallback for Windows if variant wasn't found (e.g. Vulkan unavailable)
            if (matchedUrl == null && isWin) {
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.getString("name").lowercase()
                    if (name.contains("win-cpu-x64.zip")) {
                        matchedUrl = asset.getString("browser_download_url")
                        matchedName = name
                        break
                    }
                }
            }

            if (matchedUrl == null) error("Could not find a compatible binary for $osName $arch")
            
            // 3. Download the archive
            val archiveFile = File(baseDir, matchedName!!)
            onProgress("Downloading $matchedName...", 10)
            downloadFile(matchedUrl, archiveFile, cancelled) { down, total ->
                val pct = 10 + ((down.toDouble() / maxOf(total, 1L)) * 70).toInt()
                onProgress("Downloading $matchedName...", pct)
            }
            if (cancelled.get()) error("Cancelled")

            // 4. Extract
            onProgress("Extracting binary...", 85)
            val extractedExe = if (isZip) extractZip(archiveFile) else extractTarGz(archiveFile)
            if (cancelled.get()) error("Cancelled")
            
            // 5. Cleanup
            archiveFile.delete()
            onProgress("Complete!", 100)
            
            extractedExe
        }
    }

    private fun getOsName(): Pair<String, Boolean> {
        val os = System.getProperty("os.name").lowercase()
        return when {
            os.contains("win") -> "win" to true
            os.contains("mac") -> "macos" to false
            else -> "ubuntu" to false // simplifying linux as ubuntu
        }
    }

    private fun getArch(): String {
        val arch = System.getProperty("os.arch").lowercase()
        return when {
            arch.contains("aarch64") || arch.contains("arm") -> "arm64"
            else -> "x64" // amd64, x86_64
        }
    }

    private fun downloadFile(url: String, dest: File, cancelled: AtomicBoolean, onProgress: (Long, Long) -> Unit) {
        val response = client.newCall(Request.Builder().url(url).build()).execute()
        val contentLength = response.header("Content-Length")?.toLongOrNull() ?: 1L
        
        FileOutputStream(dest).use { out ->
            response.body?.byteStream()?.use { input ->
                val buf = ByteArray(8192)
                var read: Int
                var downloaded = 0L
                while (input.read(buf).also { read = it } != -1) {
                    if (cancelled.get()) return
                    out.write(buf, 0, read)
                    downloaded += read
                    onProgress(downloaded, contentLength)
                }
            }
        }
    }

    private fun extractZip(archive: File): File {
        var exeFile: File? = null
        ZipInputStream(FileInputStream(archive)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val name = entry.name.substringAfterLast('/')
                    // Extract the server executable and any shared libraries it might need
                    if (name.endsWith("llama-server.exe") || name.endsWith("llama-server") 
                        || name.endsWith(".dll") || name.endsWith(".so") || name.endsWith(".dylib")) {
                        
                        val isExe = name.startsWith("llama-server")
                        val destName = if (isExe) "llama-server" + if (System.getProperty("os.name").lowercase().contains("win")) ".exe" else "" else name
                        val dest = File(baseDir, destName)
                        
                        FileOutputStream(dest).use { out -> zis.copyTo(out) }
                        
                        if (isExe) {
                            dest.setExecutable(true)
                            exeFile = dest
                        }
                    }
                }
            }
        }
        return exeFile ?: error("llama-server binary not found in archive")
    }

    private fun extractTarGz(archive: File): File {
        val pb = ProcessBuilder("tar", "-xzf", archive.absolutePath, "-C", baseDir.absolutePath)
        val p = pb.start()
        p.waitFor()
        
        // Find llama-server inside the extracted output (sometimes it's inside a build folder depending on how they packaged it, but usually it's bare or in a known dir)
        var exeFile = File(baseDir, "llama-server")
        if (!exeFile.exists()) {
            val buildDir = File(baseDir, "build/bin/llama-server")
            if (buildDir.exists()) exeFile = buildDir
        }
        
        if (!exeFile.exists()) {
            // Find any file named llama-server in the baseDir recursively
            exeFile = baseDir.walkTopDown().find { it.name == "llama-server" } ?: error("llama-server binary not found in archive")
        }
        
        exeFile.setExecutable(true)
        return exeFile
    }
}
