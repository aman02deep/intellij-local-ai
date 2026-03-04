package com.github.localai.ui

import com.github.localai.diagnostics.ServerLogBuffer
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import javax.swing.*

/**
 * Diagnostics panel showing live log streams from both servers.
 *
 * Tabs:
 *  - Chat Server: stdout/stderr from llama-server on :18080
 *  - Embed Server: stdout/stderr from llama-server on :18081
 *  - Plugin Events: lifecycle events logged by the plugin itself
 *
 * Controls:
 *  - Copy last 500 lines to clipboard
 *  - Open log file in system file explorer
 *  - Auto-scroll toggle
 */
class DiagnosticsPanel(
    private val chatLogBuffer: ServerLogBuffer,
    private val embedLogBuffer: ServerLogBuffer,
    private val logDir: File,
) {
    // Separate plugin events buffer (lightweight, no disk write needed)
    val pluginEventsBuffer = mutableListOf<String>()

    private val chatArea = makeTextArea()
    private val embedArea = makeTextArea()
    private val eventsArea = makeTextArea()
    private var autoScroll = true

    private val tabbedPane = JTabbedPane().apply {
        addTab("Chat Server", JBScrollPane(chatArea))
        addTab("Embed Server", JBScrollPane(embedArea))
        addTab("Plugin Events", JBScrollPane(eventsArea))
    }

    val panel: JPanel = JPanel(BorderLayout()).apply {
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            val copyBtn = JButton("Copy Last 500 Lines").apply {
                addActionListener { copyToClipboard() }
            }
            val openLogBtn = JButton("Open Log Dir").apply {
                addActionListener { openLogDir() }
            }
            val autoScrollBtn = JToggleButton("Auto-scroll", true).apply {
                addActionListener { autoScroll = isSelected }
            }
            add(copyBtn)
            add(openLogBtn)
            add(autoScrollBtn)
        }
        add(toolbar, BorderLayout.NORTH)
        add(tabbedPane, BorderLayout.CENTER)
        border = JBUI.Borders.empty(4)
    }

    fun getComponent() = panel

    /** Refresh all three log views with current buffer content. */
    fun refresh() {
        renderBuffer(chatArea, chatLogBuffer.getLines())
        renderBuffer(embedArea, embedLogBuffer.getLines())
        renderBuffer(eventsArea, pluginEventsBuffer)
    }

    /** Append a plugin event message to the events tab. */
    fun appendPluginEvent(message: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        val line = "[$ts] $message"
        pluginEventsBuffer.add(line)
        SwingUtilities.invokeLater {
            eventsArea.append("\n$line")
            if (autoScroll) eventsArea.caretPosition = eventsArea.document.length
        }
    }

    private fun renderBuffer(area: JBTextArea, lines: List<String>) {
        SwingUtilities.invokeLater {
            val text = lines.joinToString("\n")
            if (area.text != text) {
                area.text = text
                if (autoScroll) area.caretPosition = area.document.length
            }
        }
    }

    private fun copyToClipboard() {
        val idx = tabbedPane.selectedIndex
        val lines = when (idx) {
            0 -> chatLogBuffer.getLastLines(500)
            1 -> embedLogBuffer.getLastLines(500)
            else -> pluginEventsBuffer.takeLast(500).joinToString("\n")
        }
        val selection = StringSelection(lines)
        Toolkit.getDefaultToolkit().systemClipboard.setContents(selection, null)
    }

    private fun openLogDir() {
        runCatching { java.awt.Desktop.getDesktop().open(logDir) }
    }

    private fun makeTextArea() = JBTextArea().apply {
        isEditable = false
        lineWrap = false
        font = java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 11)
        margin = JBUI.insets(4)
    }
}
