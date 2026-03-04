package com.github.localai.rag

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.*
import com.intellij.psi.util.PsiTreeUtil
import java.io.File

/**
 * On-demand PSI indexer for Java and AEM-specific files.
 *
 * Parsed element types:
 * - Java: class, interface, enum declarations + public method signatures
 * - AEM HTL (.html): Sling Use-API bindings (data-sly-use=)
 * - AEM Sling models: @Model annotation metadata
 * - AEM dialog.xml: cq:dialog widget definitions
 * - JCR content files (.content.xml): jcr:primaryType, sling:resourceType
 *
 * Output: flat list of [IndexedChunk] ready for Lucene ingestion.
 * Never auto-runs: only called by [SyncProjectContextAction] or on explicit trigger.
 */
class PsiIndexer(private val project: Project) {

    private val log = logger<PsiIndexer>()

    data class IndexedChunk(
        val content: String,
        val filePath: String,
        val startLine: Int,
        val endLine: Int,
        val kind: ChunkKind,
    )

    enum class ChunkKind {
        JAVA_CLASS, JAVA_METHOD, HTL_USE, SLING_MODEL, AEM_DIALOG, JCR_NODE, OTHER
    }

    /** Extract indexable chunks from a single virtual file. */
    fun indexFile(vFile: VirtualFile): List<IndexedChunk> {
        val psiFile = PsiManager.getInstance(project).findFile(vFile) ?: return emptyList()
        val relativePath = vFile.path.removePrefix(project.basePath ?: "").trimStart('/')

        return when {
            vFile.name.endsWith(".java") -> indexJavaFile(psiFile, relativePath)
            vFile.name.endsWith(".html") -> indexHtlFile(psiFile, relativePath)
            vFile.name.endsWith(".xml") -> indexXmlFile(psiFile, relativePath)
            else -> emptyList()
        }
    }

    /** Scan the whole project and return all chunks (filtered by AiIgnoreFilter). */
    fun indexProject(filter: AiIgnoreFilter): List<IndexedChunk> {
        val projectRoot = File(project.basePath ?: return emptyList())
        val chunks = mutableListOf<IndexedChunk>()
        var fileCount = 0

        ProjectRootManager.getInstance(project).contentSourceRoots.forEach { srcRoot ->
            VfsUtil.iterateChildrenRecursively(srcRoot, null) { vFile ->
                if (!vFile.isDirectory) {
                    val file = File(vFile.path)
                    if (filter.isIncluded(file, projectRoot)) {
                        chunks += indexFile(vFile)
                        fileCount++
                    }
                }
                true  // continue iteration
            }
        }
        log.info("[rag] Indexed $fileCount files, ${chunks.size} chunks")
        return chunks
    }

    // ------------------------------------------------------------------ //
    //  Per-Language Parsers
    // ------------------------------------------------------------------ //

    private fun indexJavaFile(psiFile: PsiFile, relativePath: String): List<IndexedChunk> {
        val chunks = mutableListOf<IndexedChunk>()
        val document = PsiDocumentManager.getInstance(project).getDocument(psiFile)

        // Classes, interfaces, enums
        PsiTreeUtil.findChildrenOfType(psiFile, PsiClass::class.java).forEach { cls ->
            val lineRange = document?.let {
                val start = it.getLineNumber(cls.textOffset) + 1
                val end = it.getLineNumber(cls.textRange.endOffset) + 1
                start to end
            } ?: (0 to 0)

            val header = buildString {
                append(cls.modifierList?.text ?: "")
                append(" ")
                append(if (cls.isInterface) "interface" else if (cls.isEnum) "enum" else "class")
                append(" ${cls.name}")
                cls.extendsListTypes.firstOrNull()?.let { append(" extends ${it.presentableText}") }
                val impls = cls.implementsListTypes.map { it.presentableText }
                if (impls.isNotEmpty()) append(" implements ${impls.joinToString()}")
            }
            chunks += IndexedChunk(header.trim(), relativePath, lineRange.first, lineRange.second, ChunkKind.JAVA_CLASS)

            // Public methods
            cls.methods.filter { it.hasModifierProperty(PsiModifier.PUBLIC) }.forEach { method ->
                val mLine = document?.getLineNumber(method.textOffset)?.plus(1) ?: 0
                val sig = "${method.modifierList.text} ${method.returnType?.presentableText ?: ""} ${method.name}(${method.parameterList.parameters.joinToString { "${it.type.presentableText} ${it.name}" }})"
                chunks += IndexedChunk(sig.trim(), relativePath, mLine, mLine, ChunkKind.JAVA_METHOD)
            }
        }

        return chunks
    }

    private fun indexHtlFile(psiFile: PsiFile, relativePath: String): List<IndexedChunk> {
        // Extract data-sly-use bindings — heuristic text search (PSI for HTML not guaranteed)
        val text = psiFile.text
        val chunks = mutableListOf<IndexedChunk>()
        val regex = Regex("""data-sly-use\.(\w+)=["']([^"']+)["']""")
        regex.findAll(text).forEach { match ->
            val varName = match.groupValues[1]
            val useClass = match.groupValues[2]
            val line = text.substring(0, match.range.first).count { it == '\n' } + 1
            chunks += IndexedChunk("HTL use: $varName = $useClass", relativePath, line, line, ChunkKind.HTL_USE)
        }
        return chunks
    }

    private fun indexXmlFile(psiFile: PsiFile, relativePath: String): List<IndexedChunk> {
        val text = psiFile.text
        val kind = when {
            relativePath.contains("_cq_dialog") || text.contains("cq:dialog") -> ChunkKind.AEM_DIALOG
            text.contains("jcr:primaryType") -> ChunkKind.JCR_NODE
            else -> return emptyList()
        }
        // Capture top-level node attributes as a single chunk
        val snippet = text.lines().take(20).joinToString("\n")
        return listOf(IndexedChunk(snippet, relativePath, 1, minOf(20, text.lines().size), kind))
    }
}

// Minimal VFS utility (avoids import of internal IntelliJ util)
private object VfsUtil {
    fun iterateChildrenRecursively(root: VirtualFile, filter: ((VirtualFile) -> Boolean)?, visitor: (VirtualFile) -> Boolean) {
        val stack = ArrayDeque<VirtualFile>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val file = stack.removeLast()
            if (filter != null && !filter(file)) continue
            if (!visitor(file)) return
            if (file.isDirectory) file.children.forEach { stack.addLast(it) }
        }
    }
}
