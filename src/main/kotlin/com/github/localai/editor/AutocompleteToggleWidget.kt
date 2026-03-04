package com.github.localai.editor

import com.github.localai.settings.PluginSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.util.Consumer
import java.awt.event.MouseEvent

/**
 * Status bar toggle for inline autocomplete.
 *
 * Displays: "AI ✓" (enabled) or "AI ✗" (disabled)
 * Click: toggles [PluginSettings.autocompleteEnabled]
 */
class AutocompleteToggleWidget : StatusBarWidget, StatusBarWidget.TextPresentation {

    companion object {
        const val ID = "LocalAI.AutocompleteToggle"
    }

    private val settings = PluginSettings.getInstance()
    private var statusBar: StatusBar? = null

    override fun ID() = ID
    override fun getPresentation() = this
    override fun install(statusBar: StatusBar) { this.statusBar = statusBar }
    override fun dispose() { statusBar = null }

    override fun getText(): String = if (settings.autocompleteEnabled) "AI ✓" else "AI ✗"

    override fun getTooltipText() =
        if (settings.autocompleteEnabled) "Local AI Autocomplete: ON (click to disable)"
        else "Local AI Autocomplete: OFF (click to enable)"

    override fun getClickConsumer(): Consumer<MouseEvent> = Consumer {
        settings.autocompleteEnabled = !settings.autocompleteEnabled
        statusBar?.updateWidget(ID)
    }

    override fun getAlignment() = 0f
}

class AutocompleteToggleWidgetFactory : StatusBarWidgetFactory {
    override fun getId() = AutocompleteToggleWidget.ID
    override fun getDisplayName() = "Local AI Autocomplete Toggle"
    override fun isAvailable(project: Project) = true
    override fun createWidget(project: Project): StatusBarWidget = AutocompleteToggleWidget()
    override fun disposeWidget(widget: StatusBarWidget) = widget.dispose()
    override fun canBeEnabledOn(statusBar: StatusBar) = true
}
