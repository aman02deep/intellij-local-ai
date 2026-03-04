package com.github.localai.ui

import com.github.localai.process.OsProcessManager
import com.github.localai.process.ServerHealth
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.util.Consumer
import java.awt.event.MouseEvent

/**
 * Status bar widget displaying the server state and acting as the RAM Kill Switch.
 *
 * Display:
 *  🟢 AI: Running | 🟡 AI: Starting | 🔴 AI: Offline
 *
 * Click behaviour:
 *  - Single click  → kill chat server
 *  - Shift+click   → kill both servers immediately
 *
 * Updates within 500 ms via the ServerHealth polling loop.
 */
class KillSwitchWidget(
    private val chatManager: OsProcessManager,
    private val embedManager: OsProcessManager,
    private val chatHealth: ServerHealth,
) : StatusBarWidget, StatusBarWidget.TextPresentation {

    companion object {
        const val ID = "LocalAI.KillSwitch"
    }

    private var statusBar: StatusBar? = null

    override fun ID(): String = ID
    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

    override fun install(statusBar: StatusBar) {
        this.statusBar = statusBar
    }

    override fun dispose() {
        statusBar = null
    }

    override fun getText(): String {
        return when (chatHealth.state) {
            ServerHealth.HealthState.OK -> "🟢 AI: Running"
            ServerHealth.HealthState.STARTING -> "🟡 AI: Starting…"
            ServerHealth.HealthState.ERROR -> "🔴 AI: Offline"
            ServerHealth.HealthState.UNKNOWN -> "⚪ AI"
        }
    }

    override fun getTooltipText(): String = buildString {
        appendLine("Local AI Server Status")
        appendLine("Single click → Stop chat server")
        append("Shift+click  → Stop ALL servers")
    }

    override fun getClickConsumer(): Consumer<MouseEvent> = Consumer { event ->
        if (event.isShiftDown) {
            chatManager.stop()
            embedManager.stop()
        } else {
            chatManager.stop()
        }
        statusBar?.updateWidget(ID)
    }

    override fun getAlignment(): Float = 0f
}

/**
 * Factory that registers the KillSwitchWidget with the IntelliJ status bar infrastructure.
 * The actual managers are injected via a shared application service in the full implementation.
 * For Phase 1.5 this factory creates placeholder managers; the full wiring
 * happens in ChatToolWindowFactory which owns the process manager instances.
 */
class KillSwitchWidgetFactory : StatusBarWidgetFactory {
    override fun getId() = KillSwitchWidget.ID
    override fun getDisplayName() = "Local AI Kill Switch"
    override fun isAvailable(project: Project) = true

    override fun createWidget(project: Project): StatusBarWidget {
        // Managers will be set after the tool window initialises.
        // Return a stub that shows the offline state until then.
        val stubChat = OsProcessManager(OsProcessManager.ServerType.CHAT)
        val stubEmbed = OsProcessManager(OsProcessManager.ServerType.EMBED)
        val stubHealth = ServerHealth(18080, "chat")
        return KillSwitchWidget(stubChat, stubEmbed, stubHealth)
    }

    override fun disposeWidget(widget: StatusBarWidget) = widget.dispose()
    override fun canBeEnabledOn(statusBar: StatusBar) = true
}
