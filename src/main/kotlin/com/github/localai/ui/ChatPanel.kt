package com.github.localai.ui

import com.github.localai.diagnostics.ServerLogBuffer
import com.github.localai.http.ChatMessage
import com.github.localai.http.LlamaHttpClient
import com.github.localai.process.OsProcessManager
import com.github.localai.process.ServerConfig
import com.github.localai.process.ServerHealth
import com.github.localai.security.AuthTokenManager
import com.github.localai.settings.PluginSettings
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.*
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.*

/**
 * The main Chat panel in the Local AI tool window.
 *
 * Phase 1.2 additions:
 * - Calls AuthTokenManager.prepareForServerStart() before server start
 * - Shows empty state with wizard link when not configured
 *
 * Layout:
 * ┌─────────────────────────┐
 * │  [Status bar]           │
 * ├─────────────────────────┤
 * │  [Conversation history] │
 * ├─────────────────────────┤
 * │  [Input] [Send] [Stop]  │
 * └─────────────────────────┘
 */
class ChatPanel(
    private val project: Project,
    private val chatLogBuffer: ServerLogBuffer,
) {
    private val log = logger<ChatPanel>()
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var currentStreamJob: Job? = null

    private val settings = PluginSettings.getInstance()
    private val httpClient = LlamaHttpClient(settings)
    private val chatProcessManager = OsProcessManager(OsProcessManager.ServerType.CHAT, chatLogBuffer)
    private val serverHealth = ServerHealth(settings.chatPort, "chat")

    // -- UI Components --
    private val statusLabel = JLabel("● Server: Unknown").apply {
        border = JBUI.Borders.empty(4, 8)
        font = font.deriveFont(11f)
    }

    private val historyArea = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        margin = JBUI.insets(8)
    }

    private val inputField = JBTextArea(3, 40).apply {
        lineWrap = true
        wrapStyleWord = true
        margin = JBUI.insets(4)
    }

    private val sendButton = JButton("Send")
    private val stopButton = JButton("Stop").apply { isEnabled = false }
    private val startServerButton = JButton("Start Server")
    private val stopServerButton = JButton("Stop Server").apply { isVisible = false }
    private val wizardButton = JButton("Run Setup Wizard").apply {
        isVisible = !settings.setupWizardCompleted
        addActionListener { SetupWizard().show() }
    }

    private val conversationHistory = mutableListOf<ChatMessage>()

    private val mainPanel: JPanel = JPanel(BorderLayout()).also { root ->
        val topBar = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            add(statusLabel)
            add(startServerButton)
            add(stopServerButton)
            add(wizardButton)
        }

        val scrollPane = JBScrollPane(historyArea).apply {
            border = JBUI.Borders.empty()
        }

        val inputPanel = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(4)
            val inputScroll = JBScrollPane(inputField)
            val buttonPanel = JPanel(FlowLayout(FlowLayout.RIGHT)).apply {
                add(stopButton)
                add(sendButton)
            }
            add(inputScroll, BorderLayout.CENTER)
            add(buttonPanel, BorderLayout.SOUTH)
        }

        root.add(topBar, BorderLayout.NORTH)
        root.add(scrollPane, BorderLayout.CENTER)
        root.add(inputPanel, BorderLayout.SOUTH)
    }

    init {
        setupListeners()
        startHealthPolling()
        showEmptyStateIfNeeded()
    }

    fun getComponent(): JComponent = mainPanel

    // ------------------------------------------------------------------ //
    //  Actions
    // ------------------------------------------------------------------ //

    private fun setupListeners() {
        sendButton.addActionListener { sendMessage() }
        stopButton.addActionListener { stopStreaming() }
        startServerButton.addActionListener { startServer() }
        stopServerButton.addActionListener { 
            chatProcessManager.stop() 
            appendToHistory("System", "Stopping server...")
        }

        inputField.inputMap.put(KeyStroke.getKeyStroke("ctrl ENTER"), "send")
        inputField.actionMap.put("send", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent) = sendMessage()
        })
    }

    private fun sendMessage() {
        val text = inputField.text.trim().ifEmpty { return }
        inputField.text = ""
        appendToHistory("You", text)
        conversationHistory.add(ChatMessage("user", text))

        setStreamingState(true)
        currentStreamJob = coroutineScope.launch {
            try {
                val responseBuilder = StringBuilder()
                appendToHistory("AI", "")
                httpClient.streamChat(conversationHistory).collect { chunk ->
                    responseBuilder.append(chunk)
                    appendChunkToLastMessage(chunk)
                }
                conversationHistory.add(ChatMessage("assistant", responseBuilder.toString()))
            } catch (e: CancellationException) {
                log.info("Stream cancelled by user")
            } catch (e: Exception) {
                appendToHistory("Error", e.message ?: "Unknown error")
                log.warn("Chat stream error", e)
            } finally {
                setStreamingState(false)
            }
        }
    }

    private fun stopStreaming() {
        currentStreamJob?.cancel()
        currentStreamJob = null
    }

    private fun startServer() {
        if (settings.chatBinaryPath.isBlank() || settings.chatModelPath.isBlank()) {
            appendToHistory(
                "System",
                "⚠ Binary or model path not configured.\n" +
                "Use the Setup Wizard or go to Settings → Tools → Local AI."
            )
            wizardButton.isVisible = true
            return
        }

        // Phase 1.2: generate auth token before starting server
        AuthTokenManager.prepareForServerStart(settings)
        wizardButton.isVisible = false

        val config = ServerConfig(
            binaryPath = settings.chatBinaryPath,
            modelPath = settings.chatModelPath,
            port = settings.chatPort,
            ctxSize = settings.ctxSize,
            parallel = settings.parallel,
            gpuLayers = settings.gpuLayers,
            apiKey = settings.apiKey,
        )
        chatProcessManager.start(config)
            .onSuccess { appendToHistory("System", "✓ Chat server starting on port ${settings.chatPort}…") }
            .onFailure { appendToHistory("System", "✗ Failed to start server: ${it.message}") }
    }

    // ------------------------------------------------------------------ //
    //  Health & Status
    // ------------------------------------------------------------------ //

    private fun startHealthPolling() {
        serverHealth.startPolling(coroutineScope) { state ->
            updateStatusLabel(state)
        }
    }

    private fun updateStatusLabel(state: ServerHealth.HealthState) {
        // If the port responds but we didn't start the process, treat it as offline.
        // This prevents false-green when a leftover/other process is on port 18080.
        val effectiveState = if (state == ServerHealth.HealthState.OK && !chatProcessManager.isRunning()) {
            ServerHealth.HealthState.ERROR
        } else {
            state
        }

        val (dot, text) = when (effectiveState) {
            ServerHealth.HealthState.OK -> "●" to "Server: Running"
            ServerHealth.HealthState.STARTING -> "◌" to "Server: Starting…"
            ServerHealth.HealthState.ERROR -> "●" to "Server: Offline"
            ServerHealth.HealthState.UNKNOWN -> "●" to "Server: Unknown"
        }
        statusLabel.text = "$dot $text"
        statusLabel.foreground = when (effectiveState) {
            ServerHealth.HealthState.OK -> java.awt.Color(0x4CAF50)
            ServerHealth.HealthState.STARTING -> java.awt.Color(0xFFC107)
            else -> java.awt.Color(0xF44336)
        }
        
        // Toggle action buttons based on effective state
        startServerButton.isVisible = effectiveState == ServerHealth.HealthState.ERROR || effectiveState == ServerHealth.HealthState.UNKNOWN
        stopServerButton.isVisible = effectiveState == ServerHealth.HealthState.OK || effectiveState == ServerHealth.HealthState.STARTING
    }

    private fun showEmptyStateIfNeeded() {
        if (settings.chatBinaryPath.isBlank()) {
            appendToHistory(
                "System",
                "👋 Welcome to Local AI!\n" +
                "No binary configured yet. Click 'Run Setup Wizard' above to get started in under 5 minutes."
            )
        }
    }

    // ------------------------------------------------------------------ //
    //  Helpers
    // ------------------------------------------------------------------ //

    private fun setStreamingState(streaming: Boolean) {
        sendButton.isEnabled = !streaming
        stopButton.isEnabled = streaming
        inputField.isEditable = !streaming
    }

    private fun appendToHistory(role: String, text: String) {
        ApplicationManager.getApplication().invokeLater {
            if (historyArea.text.isNotEmpty()) historyArea.append("\n\n")
            historyArea.append("$role:\n$text")
            historyArea.caretPosition = historyArea.document.length
        }
    }

    private fun appendChunkToLastMessage(chunk: String) {
        ApplicationManager.getApplication().invokeLater {
            historyArea.append(chunk)
            historyArea.caretPosition = historyArea.document.length
        }
    }
}
