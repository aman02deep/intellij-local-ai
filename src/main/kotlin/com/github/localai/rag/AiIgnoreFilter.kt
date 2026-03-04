package com.github.localai.rag

import com.intellij.openapi.diagnostic.logger
import java.io.File

/**
 * Parses .aiignore files (AEM/Java project root) to determine which files
 * and directories should be excluded from RAG indexing.
 *
 * Syntax: follows .gitignore conventions (* wildcard, double-star recursive,
 * leading / for root-anchored, trailing / for directory-only, # for comments).
 *
 * Always-excluded: .git, .idea, build, out, target, node_modules, .gradle
 */
class AiIgnoreFilter(projectRoot: File) {

    private val log = logger<AiIgnoreFilter>()

    private val hardcodedExcludes = setOf(
        ".git", ".idea", "build", "out", "target",
        "node_modules", ".gradle", ".mvn"
    )

    private val patterns: List<String>

    init {
        val aiIgnoreFile = File(projectRoot, ".aiignore")
        patterns = if (aiIgnoreFile.exists()) {
            aiIgnoreFile.readLines()
                .map { it.trim() }
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .also { log.info("[rag] Loaded ${it.size} .aiignore patterns") }
        } else {
            log.info("[rag] No .aiignore found at ${aiIgnoreFile.absolutePath}")
            emptyList()
        }
    }

    /**
     * Returns true if [file] should be included in the index.
     * Files inside hardcoded excluded dirs or matching any .aiignore pattern are excluded.
     */
    fun isIncluded(file: File, projectRoot: File): Boolean {
        val relativePath = file.toRelativeString(projectRoot).replace('\\', '/')

        // Check hardcoded top-level exclusions
        val firstSegment = relativePath.substringBefore("/")
        if (firstSegment in hardcodedExcludes) return false

        // Check .aiignore patterns
        for (pattern in patterns) {
            if (matchesGlob(relativePath, pattern)) return false
        }

        return true
    }

    /**
     * Simplified glob matching:
     *  ** matches any path segments
     *  *  matches any chars within a segment
     */
    private fun matchesGlob(path: String, pattern: String): Boolean {
        val normalised = pattern.trimStart('/')
        val regex = normalised
            .replace(".", "\\.")
            .replace("**", "\u0001")
            .replace("*", "[^/]*")
            .replace("\u0001", ".*")
        return Regex("^$regex$").containsMatchIn(path)
    }
}
