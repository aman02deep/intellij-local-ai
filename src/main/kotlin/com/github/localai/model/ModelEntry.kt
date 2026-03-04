package com.github.localai.model

import java.io.File

/**
 * Represents a single .gguf model file managed by the plugin.
 */
data class ModelEntry(
    val id: String,                          // unique slug, e.g. "mistral-7b-q4km"
    val displayName: String,
    val file: File,                          // final .gguf path
    val partFile: File = File("${file.absolutePath}.part"),
    val expectedSha256: String? = null,      // null = no checksum provided
    var state: ModelState = detectInitialState(file),
    var downloadedBytes: Long = if (file.exists()) file.length() else partFile.length(),
    var totalBytes: Long = 0L,
) {
    enum class ModelState {
        NOT_DOWNLOADED,   // neither .gguf nor .part exists
        DOWNLOADING,      // .part file in progress
        READY,            // .gguf verified and ready to load
        QUARANTINED,      // loaded but crashed within 10 s
    }

    companion object {
        fun detectInitialState(ggufFile: File): ModelState {
            return when {
                ggufFile.exists() -> ModelState.READY
                File("${ggufFile.absolutePath}.part").exists() -> ModelState.NOT_DOWNLOADED
                else -> ModelState.NOT_DOWNLOADED
            }
        }
    }
}
