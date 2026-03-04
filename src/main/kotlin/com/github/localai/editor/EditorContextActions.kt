package com.github.localai.editor

import com.github.localai.http.ChatMessage
import com.github.localai.http.LlamaHttpClient
import com.github.localai.settings.PluginSettings
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Base class for right-click editor context actions.
 *
 * Each concrete action gets the selected code + surrounding context,
 * sends it to the chat server with a system prompt, and inserts/shows the response.
 */
abstract class BaseEditorAction(title: String) : AnAction(title) {

    protected val log = logger<BaseEditorAction>()
    protected val settings = PluginSettings.getInstance()

    abstract fun buildPrompt(selectedText: String, fileContent: String, fileName: String): List<ChatMessage>
    abstract fun applyResult(editor: Editor, result: String, selectionStart: Int, selectionEnd: Int)

    override fun actionPerformed(event: AnActionEvent) {
        val editor = event.getData(CommonDataKeys.EDITOR) ?: return
        val project = event.project ?: return
        val selectionModel = editor.selectionModel
        val selectedText = selectionModel.selectedText?.trim()
        if (selectedText.isNullOrBlank()) return

        val fileContent = editor.document.text
        val fileName = event.getData(CommonDataKeys.VIRTUAL_FILE)?.name ?: "file.java"
        
        val selStart = selectionModel.selectionStart
        val selEnd = selectionModel.selectionEnd

        ProgressManager.getInstance().run(object : Task.Backgroundable(project, "Local AI — generating…", true) {
            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                val client = LlamaHttpClient(settings)
                val messages = buildPrompt(selectedText, fileContent, fileName)
                val sb = StringBuilder()
                var error: String? = null

                val job = CoroutineScope(Dispatchers.IO).launch {
                    try {
                        client.streamChat(messages).collect { chunk ->
                            sb.append(chunk)
                            indicator.text2 = "${sb.length} chars received…"
                        }
                    } catch (e: Exception) {
                        error = e.message
                    }
                }

                // Block until complete (inside background thread)
                kotlinx.coroutines.runBlocking { job.join() }

                if (error != null) {
                    log.warn("Editor action error: $error")
                    return
                }

                val result = sb.toString().trim()

                ApplicationManager.getApplication().invokeLater {
                    WriteCommandAction.runWriteCommandAction(project) {
                        applyResult(editor, result, selStart, selEnd)
                    }
                }
            }
        })
    }

    override fun update(event: AnActionEvent) {
        val editor = event.getData(CommonDataKeys.EDITOR)
        event.presentation.isEnabledAndVisible =
            editor != null && editor.selectionModel.hasSelection()
    }
}

// ------------------------------------------------------------------ //
//  Concrete Actions
// ------------------------------------------------------------------ //

/** Explain selected code in plain English — inserts as a block comment above */
class ExplainCodeAction : BaseEditorAction("Explain with Local AI") {
    override fun buildPrompt(selectedText: String, fileContent: String, fileName: String) = listOf(
        ChatMessage("system",
            "You are a senior Java/Kotlin developer. Explain the following code snippet concisely. " +
            "Return ONLY a block comment (/* ... */) with your explanation, nothing else."
        ),
        ChatMessage("user", "File: $fileName\n\n```\n$selectedText\n```"),
    )

    override fun applyResult(editor: Editor, result: String, selectionStart: Int, selectionEnd: Int) {
        // Clean up common LLM artifacts: stop tokens, markdown code blocks, and existing comment wrappers
        val cleanResult = result
            .replace("<|im_end|>", "")
            .replace("</s>", "")
            .replace(Regex("```[a-zA-Z]*\n"), "")
            .replace("```", "")
            .replace(Regex("^/\\*+\\s*", RegexOption.MULTILINE), "")
            .replace(Regex("\\s*\\*/$"), "")
            .trim()

        // Safely wrap every line as a line comment
        val formatted = cleanResult.lines().joinToString("\n") { "// $it" }

        val lineStart = editor.document.getLineStartOffset(
            editor.document.getLineNumber(selectionStart)
        )
        editor.document.insertString(lineStart, "$formatted\n")
    }
}

/** Generate Javadoc for a method/class — inserts above selection */
class GenerateJavadocAction : BaseEditorAction("Generate Javadoc with Local AI") {
    override fun buildPrompt(selectedText: String, fileContent: String, fileName: String) = listOf(
        ChatMessage("system",
            "You are a Java documentation expert. Generate a complete Javadoc comment for the following code. " +
            "Return ONLY the Javadoc (/** ... */), no other text."
        ),
        ChatMessage("user", "```java\n$selectedText\n```"),
    )

    override fun applyResult(editor: Editor, result: String, selectionStart: Int, selectionEnd: Int) {
        // Extract content inside markdown blocks if present, otherwise use raw
        val blockMatch = Regex("```[a-zA-Z]*\\n([\\s\\S]*?)```").find(result)
        val extractedText = blockMatch?.groupValues?.get(1) ?: result

        // Clean up artifacts
        val cleanResult = extractedText
            .replace("<|im_end|>", "")
            .replace("</s>", "")
            .trim()

        // Ensure it is formatted as a proper Javadoc block
        val formatted = if (cleanResult.startsWith("/**") && cleanResult.endsWith("*/")) {
            cleanResult
        } else {
            val inner = cleanResult.replace(Regex("^/\\*+\\s*"), "").replace(Regex("\\s*\\*/$"), "")
            "/**\n" + inner.lines().joinToString("\n") { " * $it" } + "\n */"
        }

        val lineStart = editor.document.getLineStartOffset(
            editor.document.getLineNumber(selectionStart)
        )
        editor.document.insertString(lineStart, "$formatted\n")
    }
}

/** Refactor selected code — shows diff preview, user must approve before applying */
class RefactorCodeAction : BaseEditorAction("Refactor with Local AI") {
    override fun buildPrompt(selectedText: String, fileContent: String, fileName: String) = listOf(
        ChatMessage("system",
            "You are a refactoring expert working on a Kotlin/Java codebase. " +
            "Your task: take the exact code snippet the user provides and return an improved version. " +
            "Rules: fix naming, reduce duplication, simplify logic. " +
            "CRITICAL: return ONLY the refactored code. No explanations, no markdown, no backticks. " +
            "The output must be valid ${fileName.substringAfterLast(".").uppercase()} code that compiles."
        ),
        ChatMessage("user", selectedText),
    )

    override fun applyResult(editor: Editor, result: String, selectionStart: Int, selectionEnd: Int) {
        // Extract content inside markdown blocks if present, otherwise use raw
        val blockMatch = Regex("```[a-zA-Z]*\\n([\\s\\S]*?)```").find(result)
        val extractedText = blockMatch?.groupValues?.get(1) ?: result

        val cleanResult = extractedText
            .replace("<|im_end|>", "")
            .replace("</s>", "")
            .trim()

        // Show preview dialog — user must approve before code is replaced
        ApplicationManager.getApplication().invokeLater {
            val textArea = javax.swing.JTextArea(cleanResult).apply {
                font = java.awt.Font("Monospaced", java.awt.Font.PLAIN, 12)
                isEditable = true
                lineWrap = false
            }
            val scroll = javax.swing.JScrollPane(textArea).apply {
                preferredSize = java.awt.Dimension(700, 400)
            }

            val choice = javax.swing.JOptionPane.showConfirmDialog(
                null,
                scroll,
                "Local AI — Refactor Preview (review & edit before applying)",
                javax.swing.JOptionPane.OK_CANCEL_OPTION,
                javax.swing.JOptionPane.PLAIN_MESSAGE
            )

            if (choice == javax.swing.JOptionPane.OK_OPTION) {
                val finalCode = textArea.text.trim()
                WriteCommandAction.runWriteCommandAction(editor.project) {
                    editor.document.replaceString(selectionStart, selectionEnd, finalCode)
                }
            }
        }
    }
}
