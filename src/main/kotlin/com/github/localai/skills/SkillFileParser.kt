package com.github.localai.skills

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Parses and caches the project's `.localai-skills` file.
 *
 * File location: {project root}/.localai-skills
 * Alternative : {project root}/localai.instructions.md
 *
 * The file is:
 *  - Read once on first call to [getSystemPrompt]
 *  - Hot-reloaded automatically when saved (IntelliJ VFS listener)
 *  - Trimmed and size-capped at 8000 chars to avoid blowing the context window
 *
 * Thread-safe via [AtomicReference]. Safe to call from coroutines.
 */
class SkillFileParser(private val project: Project) {

    private val log = logger<SkillFileParser>()

    companion object {
        /** Candidate filenames, checked in order. First match wins. */
        private val CANDIDATE_NAMES = listOf(".localai-skills", "localai.instructions.md")

        /** Hard cap on injected system prompt characters. */
        private const val MAX_CHARS = 8_000
    }

    private val cachedPrompt = AtomicReference<String?>(null)

    init {
        loadFromDisk()
        registerVfsWatcher()
    }

    /**
     * Returns the system prompt to prepend, or null if no skill file exists.
     * Result is always trimmed and length-capped.
     */
    fun getSystemPrompt(): String? = cachedPrompt.get()

    /** True when a skill file is present on disk and non-empty. */
    val isActive: Boolean get() = cachedPrompt.get() != null

    // ------------------------------------------------------------------ //

    private fun loadFromDisk() {
        val root = project.basePath ?: return
        val file = CANDIDATE_NAMES
            .map { File(root, it) }
            .firstOrNull { it.exists() && it.isFile }

        if (file == null) {
            cachedPrompt.set(null)
            log.info("[skills] No skill file found in $root")
            return
        }

        val content = file.readText(Charsets.UTF_8).trim()
        val capped = if (content.length > MAX_CHARS) {
            log.warn("[skills] Skill file truncated from ${content.length} to $MAX_CHARS chars")
            content.take(MAX_CHARS)
        } else content

        cachedPrompt.set(capped.ifBlank { null })
        log.info("[skills] Loaded skill file: ${file.name} (${capped.length} chars)")
    }

    /** Listen for VFS save events and hot-reload when our skill file changes. */
    private fun registerVfsWatcher() {
        project.messageBus.connect().subscribe(
            VirtualFileManager.VFS_CHANGES,
            object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    val root = project.basePath ?: return
                    val relevant = events.any { event ->
                        val path = event.path
                        CANDIDATE_NAMES.any { name -> path.endsWith(name) && path.startsWith(root) }
                    }
                    if (relevant) {
                        log.info("[skills] Skill file changed — reloading")
                        loadFromDisk()
                    }
                }
            }
        )
    }
}
