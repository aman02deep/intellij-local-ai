package com.github.localai.rag

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import java.io.File

/**
 * "Sync Project Context" menu action (Tools > Local AI > Sync Project Context).
 *
 * What it does:
 * 1. Reads .aiignore from project root
 * 2. Walks all source roots via PSI, respecting the ignore filter
 * 3. Extracts indexable chunks (Java classes/methods, AEM HTL, XML dialogs)
 * 4. Builds a fresh Lucene/BM25 index in ~/.config/localai/index/{projectHash}/
 *
 * Rules:
 * - NEVER auto-runs (no file watchers, no build-time hooks)
 * - Only triggered explicitly by the user
 * - Runs in a cancellable background task with progress reporting
 */
class SyncProjectContextAction : AnAction("Sync Project Context") {

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return

        ProgressManager.getInstance().run(
            object : Task.Backgroundable(project, "Local AI — Indexing project context…", true) {

                override fun run(indicator: ProgressIndicator) {
                    indicator.isIndeterminate = false
                    indicator.fraction = 0.0
                    indicator.text = "Reading .aiignore…"

                    val projectRoot = File(project.basePath ?: return)
                    val indexDir = File(
                        System.getProperty("user.home"),
                        ".config/localai/index/${project.locationHash}"
                    )

                    val filter = AiIgnoreFilter(projectRoot)
                    indicator.fraction = 0.1
                    if (indicator.isCanceled) return

                    indicator.text = "Extracting source symbols…"
                    val indexer = PsiIndexer(project)
                    val chunks = indexer.indexProject(filter)

                    indicator.fraction = 0.6
                    if (indicator.isCanceled) return

                    indicator.text = "Building Lucene index (${chunks.size} chunks)…"
                    val retriever = LuceneRetriever(indexDir)
                    retriever.buildIndex(chunks)

                    indicator.fraction = 1.0
                    indicator.text = "Index ready — ${chunks.size} chunks indexed"
                }
            }
        )
    }
}
