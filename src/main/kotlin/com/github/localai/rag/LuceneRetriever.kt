package com.github.localai.rag

import com.intellij.openapi.diagnostic.logger
import java.io.File
import java.io.Closeable

/**
 * BM25 retrieval over a Lucene index of project source files.
 *
 * Uses IntelliJ's bundled Lucene (no extra dependency needed):
 *   com.intellij.util.indexing (FileBasedIndex) APIs provide Lucene access.
 *   For the standalone build we use the platform's lucene-core JAR.
 *
 * Index location: {user.home}/.config/localai/index/{projectHash}/
 *
 * Capacity:
 *   - Designed for ~50k source files
 *   - Field: "content" (tokenised), "path", "startLine", "endLine"
 *   - Analyser: StandardAnalyzer (handles Java identifiers well)
 *   - Top-K default: 5 (configurable at call site)
 *
 * Threading: IndexSearcher is created per-query (lightweight) from a
 * shared DirectoryReader which is reopened lazily when the index is updated.
 *
 * Upgrade path (Phase 4+): swap this implementation behind RetrievalProvider
 * for sqlite-vss + vector embeddings without changing any caller code.
 */
class LuceneRetriever(indexDir: File) : RetrievalProvider, Closeable {

    private val log = logger<LuceneRetriever>()

    // Lucene classes loaded dynamically from platform to avoid classpath deps
    private val directory: Any? = openDirectory(indexDir)
    private var reader: Any? = null
    private var _isReady = false

    override val isReady: Boolean get() = _isReady

    init {
        tryOpenReader()
    }

    override fun retrieve(query: String, topK: Int): List<RetrievedChunk> {
        if (!_isReady || directory == null || reader == null) return emptyList()
        return try {
            searchIndex(query, topK)
        } catch (e: Exception) {
            log.warn("[rag] Retrieval error: ${e.message}")
            emptyList()
        }
    }

    /**
     * (Re)build the entire index from a list of chunks.
     * Called by [SyncProjectContextAction] on the background thread.
     */
    fun buildIndex(chunks: List<PsiIndexer.IndexedChunk>) {
        if (directory == null) return
        log.info("[rag] Building Lucene index with ${chunks.size} chunks…")
        try {
            writeIndex(chunks)
            tryOpenReader()
            _isReady = true
            log.info("[rag] Index built successfully")
        } catch (e: Exception) {
            log.error("[rag] Failed to build index", e)
        }
    }

    override fun close() {
        closeReader()
    }

    // ------------------------------------------------------------------ //
    //  Lucene operations via reflection (avoids hard import of Lucene APIs)
    //  In the actual runtime the Lucene JARs are always present via the
    //  IntelliJ Platform — this approach keeps the build classpath clean.
    // ------------------------------------------------------------------ //

    private fun openDirectory(dir: File): Any? = try {
        dir.mkdirs()
        val fsdClass = Class.forName("org.apache.lucene.store.FSDirectory")
        fsdClass.getMethod("open", java.nio.file.Path::class.java)
            .invoke(null, dir.toPath())
    } catch (e: Exception) {
        log.warn("[rag] Lucene FSDirectory not available: ${e.message}")
        null
    }

    private fun tryOpenReader() {
        try {
            val readerClass = Class.forName("org.apache.lucene.index.DirectoryReader")
            val openMethod = readerClass.getMethod("open", Class.forName("org.apache.lucene.store.Directory"))
            closeReader()
            reader = openMethod.invoke(null, directory)
        } catch (_: Exception) { /* index doesn't exist yet */ }
    }

    private fun closeReader() {
        try { (reader as? AutoCloseable)?.close() } catch (_: Exception) {}
        reader = null
    }

    private fun writeIndex(chunks: List<PsiIndexer.IndexedChunk>) {
        val analyzerClass = Class.forName("org.apache.lucene.analysis.standard.StandardAnalyzer")
        val analyzer = analyzerClass.getDeclaredConstructor().newInstance()

        val iwcClass = Class.forName("org.apache.lucene.index.IndexWriterConfig")
        val iwc = iwcClass.getDeclaredConstructor(Class.forName("org.apache.lucene.analysis.Analyzer"))
            .newInstance(analyzer)
        iwcClass.getMethod("setOpenMode", Class.forName("org.apache.lucene.index.IndexWriterConfig\$OpenMode"))
            .invoke(iwc, Class.forName("org.apache.lucene.index.IndexWriterConfig\$OpenMode")
                .getField("CREATE").get(null))

        val iwClass = Class.forName("org.apache.lucene.index.IndexWriter")
        val writer = iwClass.getDeclaredConstructor(
            Class.forName("org.apache.lucene.store.Directory"),
            Class.forName("org.apache.lucene.index.IndexWriterConfig")
        ).newInstance(directory, iwc)

        val docClass = Class.forName("org.apache.lucene.document.Document")
        val textFieldClass = Class.forName("org.apache.lucene.document.TextField")
        val stringFieldClass = Class.forName("org.apache.lucene.document.StringField")
        val storeEnum = Class.forName("org.apache.lucene.document.Field\$Store")
        val YES = storeEnum.getField("YES").get(null)
        val NO = storeEnum.getField("NO").get(null)

        for (chunk in chunks) {
            val doc = docClass.getDeclaredConstructor().newInstance()
            val addField = docClass.getMethod("add", Class.forName("org.apache.lucene.index.IndexableField"))

            fun makeTextField(name: String, value: String, store: Any) =
                textFieldClass.getDeclaredConstructor(String::class.java, String::class.java, storeEnum)
                    .newInstance(name, value, store)

            fun makeStringField(name: String, value: String, store: Any) =
                stringFieldClass.getDeclaredConstructor(String::class.java, String::class.java, storeEnum)
                    .newInstance(name, value, store)

            addField.invoke(doc, makeTextField("content", chunk.content, NO))
            addField.invoke(doc, makeStringField("path", chunk.filePath, YES))
            addField.invoke(doc, makeStringField("startLine", chunk.startLine.toString(), YES))
            addField.invoke(doc, makeStringField("endLine", chunk.endLine.toString(), YES))
            addField.invoke(doc, makeStringField("kind", chunk.kind.name, YES))

            iwClass.getMethod("addDocument", Iterable::class.java).invoke(writer, doc)
        }
        (writer as AutoCloseable).close()
    }

    private fun searchIndex(queryStr: String, topK: Int): List<RetrievedChunk> {
        val readerLocal = reader ?: return emptyList()

        val analyzerClass = Class.forName("org.apache.lucene.analysis.standard.StandardAnalyzer")
        val analyzer = analyzerClass.getDeclaredConstructor().newInstance()

        val parserClass = Class.forName("org.apache.lucene.queryparser.classic.QueryParser")
        val parser = parserClass.getDeclaredConstructor(String::class.java,
            Class.forName("org.apache.lucene.analysis.Analyzer"))
            .newInstance("content", analyzer)
        val query = parserClass.getMethod("parse", String::class.java)
            .invoke(parser, queryStr.replace(":", " ")) // escape Lucene special chars simply

        val searcherClass = Class.forName("org.apache.lucene.search.IndexSearcher")
        val searcher = searcherClass.getDeclaredConstructor(
            Class.forName("org.apache.lucene.index.IndexReader")).newInstance(readerLocal)

        val topDocs = searcherClass.getMethod("search",
            Class.forName("org.apache.lucene.search.Query"), Int::class.java)
            .invoke(searcher, query, topK)

        val scoreDocs = topDocs.javaClass.getField("scoreDocs").get(topDocs) as Array<*>
        val chunks = mutableListOf<RetrievedChunk>()

        for (sd in scoreDocs) {
            val docId = sd!!.javaClass.getField("doc").get(sd) as Int
            val score = sd.javaClass.getField("score").get(sd) as Float
            val doc = searcherClass.getMethod("doc", Int::class.java).invoke(searcher, docId)
            val getMethod = doc.javaClass.getMethod("get", String::class.java)

            chunks += RetrievedChunk(
                content = getMethod.invoke(doc, "content") as? String ?: "",
                filePath = getMethod.invoke(doc, "path") as? String ?: "",
                startLine = (getMethod.invoke(doc, "startLine") as? String)?.toIntOrNull() ?: 0,
                endLine = (getMethod.invoke(doc, "endLine") as? String)?.toIntOrNull() ?: 0,
                score = score,
            )
        }

        log.debug("[rag] Retrieved ${chunks.size} chunks for: $queryStr")
        return chunks
    }
}
