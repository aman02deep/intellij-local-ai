package com.github.localai.rag

/**
 * Retrieval provider abstraction — the swap point between Lucene/BM25 (v1)
 * and sqlite-vss / vector embeddings (Phase 4+).
 *
 * Implementations must be thread-safe and handle the case where the index
 * has not yet been built (returning an empty list).
 */
interface RetrievalProvider {
    /**
     * Retrieve the top [topK] most relevant document chunks for [query].
     * Returns an empty list if the index is unavailable or empty.
     */
    fun retrieve(query: String, topK: Int = 5): List<RetrievedChunk>

    /** True when the index has been built and is ready to query. */
    val isReady: Boolean

    /** Dispose of any resources held (e.g. Lucene IndexReader). */
    fun close()
}

/**
 * A single retrieved code chunk with its source location.
 */
data class RetrievedChunk(
    val content: String,         // the actual code/text snippet
    val filePath: String,        // relative to project root
    val startLine: Int,          // 1-indexed
    val endLine: Int,
    val score: Float,            // BM25 relevance score
)
