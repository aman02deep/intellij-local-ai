package com.github.localai.ui

import com.github.localai.diagnostics.ServerLogBuffer
import com.github.localai.model.ModelManager
import com.github.localai.settings.PluginSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import com.intellij.openapi.application.ApplicationManager
import java.io.File

/**
 * Registers the "Local AI" tool window on the right side of the IDE.
 *
 * Tabs:
 *  - Chat
 *  - Models  (Phase 1.5)
 *  - Diagnostics
 *
 * On first open (setupWizardCompleted == false), triggers the Setup Wizard.
 */
class ChatToolWindowFactory : ToolWindowFactory {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val settings = PluginSettings.getInstance()
        val logDir = File(System.getProperty("user.home"), ".config/localai/logs")
        val modelsDir = File(System.getProperty("user.home"), ".config/localai/models")

        // Shared log buffers — one per server
        val chatLogBuffer = ServerLogBuffer("chat", logDir)
        val embedLogBuffer = ServerLogBuffer("embed", logDir)

        // Shared model manager
        val modelManager = ModelManager(modelsDir)

        val contentFactory = ContentFactory.getInstance()

        // Chat tab
        val chatPanel = ChatPanel(project, chatLogBuffer)
        toolWindow.contentManager.addContent(
            contentFactory.createContent(chatPanel.getComponent(), "Chat", false)
        )

        // Models tab
        val modelManagerPanel = ModelManagerPanel(modelManager, settings)
        toolWindow.contentManager.addContent(
            contentFactory.createContent(modelManagerPanel.getComponent(), "Models", false)
        )

        // Diagnostics tab
        val diagnosticsPanel = DiagnosticsPanel(chatLogBuffer, embedLogBuffer, logDir)
        toolWindow.contentManager.addContent(
            contentFactory.createContent(diagnosticsPanel.getComponent(), "Diagnostics", false)
        )

        // Wire diagnostics refresh on tab switch
        toolWindow.contentManager.addContentManagerListener(
            object : com.intellij.ui.content.ContentManagerListener {
                override fun selectionChanged(event: com.intellij.ui.content.ContentManagerEvent) {
                    if (event.content.displayName == "Diagnostics") {
                        diagnosticsPanel.refresh()
                    }
                }
            }
        )

        // First-run wizard
        if (!settings.setupWizardCompleted) {
            ApplicationManager.getApplication().invokeLater {
                SetupWizard().show()
            }
        }
    }

    override fun shouldBeAvailable(project: Project) = true
}
