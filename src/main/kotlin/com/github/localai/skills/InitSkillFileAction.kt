package com.github.localai.skills

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import java.io.File

/**
 * "Initialize Skill File" action, available under Tools > Local AI.
 *
 * Creates a boilerplate `.localai-skills` file in the project root
 * with helpful AEM + Java starter rules, then opens it in the editor
 * so the user can customise it immediately.
 *
 * Safe to run multiple times — aborts if the file already exists.
 */
class InitSkillFileAction : AnAction("Initialize Skill File (Local AI)") {

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val root = project.basePath ?: return
        val target = File(root, ".localai-skills")

        if (target.exists()) {
            // File already exists — open it for editing rather than overwriting
            refreshAndOpen(target, project)
            return
        }

        WriteAction.runAndWait<Throwable> {
            target.writeText(BOILERPLATE)
        }

        refreshAndOpen(target, project)
    }

    private fun refreshAndOpen(file: File, project: com.intellij.openapi.project.Project) {
        val vFile = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file) ?: return
        VfsUtil.markDirtyAndRefresh(false, false, false, vFile)
        FileEditorManager.getInstance(project).openFile(vFile, true)
    }

    // ------------------------------------------------------------------ //

    private val BOILERPLATE = """
# .localai-skills
# ─────────────────────────────────────────────────────────────
# Project-specific AI rules for Local AI IntelliJ Plugin.
# Commit this file to Git so your team benefits automatically.
# The plugin injects this as a system prompt before every chat.
# Maximum recommended size: ~4000 characters.
# ─────────────────────────────────────────────────────────────

**Role:** You are a Senior Java and AEM (Adobe Experience Manager) Developer.

**Framework Rules:**
1. Always use OSGi Declarative Services (DS) R7 annotations: `@Component`, `@Reference`, `@Activate`, `@Deactivate`. Never use Felix SCR annotations.
2. Sling Models must declare `@Model(adaptables = SlingHttpServletRequest.class)` unless only adapting from Resource, in which case use `Resource.class`.
3. AEM APIs: prefer `com.day.cq.*` and `org.apache.sling.*` over deprecated `CQ5` equivalents.
4. HTL templates must use `data-sly-use.model` to bind Sling Models. Avoid JSP.

**Java Conventions:**
5. Keep methods under 30 lines. Extract helpers rather than nesting deeply.
6. Prefer `Optional<T>` over returning `null` from public methods.
7. Log with `org.slf4j.Logger`, never `System.out`.

**Testing:**
8. Use JUnit 5 (`@ExtendWith(MockitoExtension.class)`). Mockito for mocking.

**Tone:**
- Be concise. Show code over prose.
- If unsure, say so instead of hallucinating a class that doesn't exist.
""".trimIndent()
}
