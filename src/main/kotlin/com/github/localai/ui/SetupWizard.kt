package com.github.localai.ui

import com.github.localai.settings.PluginSettings
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.*
import kotlinx.coroutines.*
import com.github.localai.model.BinaryManager

/**
 * 4-step first-run Setup Wizard.
 *
 * Steps:
 *   1 Binary   — locate llama-server binary (Windows: cpu/cuda/vulkan dropdown)
 *   2 Model    — download recommended model or browse for existing .gguf
 *   3 Ports    — confirm 18080/18081, test availability
 *   4 Ready    — launch servers
 *
 * Opens automatically when Settings > setupWizardCompleted == false.
 * Can also be opened via Help > Local AI Setup Wizard.
 */
class SetupWizard : DialogWrapper(null, true) {

    private val settings = PluginSettings.getInstance()
    private val cards = CardLayout()
    private val cardPanel = JPanel(cards)

    // Step 1 — Binary
    private val binaryField = TextFieldWithBrowseButton()
    private val binaryVariantCombo = JComboBox(arrayOf("CPU (AVX2)", "CUDA (NVIDIA)", "Vulkan (AMD/Intel)")).apply {
        isVisible = System.getProperty("os.name").lowercase().contains("win")
    }

    // Step 2 — Model
    private val modelField = TextFieldWithBrowseButton()

    // Step 3 — Ports
    private val chatPortField = JTextField("18080", 8)
    private val embedPortField = JTextField("18081", 8)
    private val portStatusLabel = JBLabel("").apply { border = JBUI.Borders.empty(0, 4) }

    // Step 4 — Ready
    private val readyLabel = JBLabel(
        "<html><center>All set!<br>Click <b>Start Server</b> below to load your model.</center></html>"
    )

    private var currentStep = 0

    private val prevButton = JButton("← Back").apply {
        isEnabled = false
        addActionListener { navigate(-1) }
    }
    private val nextButton = JButton("Next →").apply {
        addActionListener { navigate(+1) }
    }

    init {
        title = "Local AI — Setup Wizard"
        
        // Fetch dynamic models in background while user is on Step 1
        PluginSettings.fetchRemotePresets {}
        
        init()
    }

    override fun createCenterPanel(): JComponent {
        setupBinaryCard()
        setupModelCard()
        setupPortsCard()
        setupReadyCard()

        val navPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            border = JBUI.Borders.empty(8)
            add(prevButton)
            add(Box.createHorizontalGlue())
            add(nextButton)
        }

        return JPanel(BorderLayout()).apply {
            preferredSize = Dimension(480, 360)
            add(stepHeader(), BorderLayout.NORTH)
            add(cardPanel, BorderLayout.CENTER)
            add(navPanel, BorderLayout.SOUTH)
        }
    }

    // ------------------------------------------------------------------ //
    //  Step Cards
    // ------------------------------------------------------------------ //

    private fun setupBinaryCard() {
        binaryField.addBrowseFolderListener(
            "Select llama-server binary", null, null,
            FileChooserDescriptorFactory.createSingleFileDescriptor()
        )
        if (settings.chatBinaryPath.isNotBlank()) binaryField.text = settings.chatBinaryPath

        val autoDownloadBtn = JButton("Auto-Download Latest Binary").apply {
            addActionListener {
                val btn = this
                btn.isEnabled = false
                btn.text = "Fetching release info..."
                
                val cancelled = AtomicBoolean(false)
                val baseDir = File(System.getProperty("user.home"), ".localai/bin")
                val binaryManager = BinaryManager(baseDir)
                
                CoroutineScope(Dispatchers.IO).launch {
                    val variant = when (binaryVariantCombo.selectedIndex) {
                        1 -> PluginSettings.BinaryVariant.CUDA
                        2 -> PluginSettings.BinaryVariant.VULKAN
                        else -> PluginSettings.BinaryVariant.CPU
                    }
                    binaryManager.autoDownload(
                        preferredVariant = variant,
                        onProgress = { msg, pct -> 
                            SwingUtilities.invokeLater { btn.text = "$msg ($pct%)" }
                        },
                        cancelled = cancelled
                    ).onSuccess { exe ->
                        SwingUtilities.invokeLater {
                            binaryField.text = exe.absolutePath
                            btn.text = "Downloaded ✓"
                        }
                    }.onFailure { ex ->
                        SwingUtilities.invokeLater {
                            btn.text = "Auto-Download Latest Binary"
                            btn.isEnabled = true
                            JOptionPane.showMessageDialog(cardPanel, "Failed: ${ex.message}", "Error", JOptionPane.ERROR_MESSAGE)
                        }
                    }
                }
            }
        }

        val panel = centeredForm {
            addRow("llama-server binary:", binaryField)
            if (binaryVariantCombo.isVisible) addRow("Build variant:", binaryVariantCombo)
            addWidget(JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0)).apply {
                add(autoDownloadBtn)
            })
            addNote(
                "Or click here to download manually from GitHub.",
                onClick = { BrowserUtil.browse("https://github.com/ggerganov/llama.cpp/releases") }
            )
        }
        cardPanel.add(panel, "binary")
    }

    private fun setupModelCard() {
        modelField.addBrowseFolderListener(
            "Select .gguf model file", null, null,
            FileChooserDescriptorFactory.createSingleFileDescriptor()
        )
        if (settings.chatModelPath.isNotBlank()) modelField.text = settings.chatModelPath

        val panel = centeredForm {
            addNote(
                "Recommended: Mistral 7B Q4_K_M (~5 GB, 16 GB RAM safe).",
                onClick = { BrowserUtil.browse("https://huggingface.co/TheBloke/Mistral-7B-v0.1-GGUF") }
            )
            addRow("Model file (.gguf):", modelField)
        }
        cardPanel.add(panel, "model")
    }

    private fun setupPortsCard() {
        val testBtn = JButton("Test Ports").apply {
            addActionListener { testPorts() }
        }

        val panel = centeredForm {
            addRow("Chat server port:", chatPortField)
            addRow("Embed server port:", embedPortField)
            addWidget(JPanel().apply {
                layout = BoxLayout(this, BoxLayout.X_AXIS)
                add(testBtn)
                add(portStatusLabel)
            })
        }
        cardPanel.add(panel, "ports")
    }

    private fun setupReadyCard() {
        cardPanel.add(JPanel(BorderLayout()).apply {
            add(readyLabel, BorderLayout.CENTER)
        }, "ready")
    }

    // ------------------------------------------------------------------ //
    //  Navigation
    // ------------------------------------------------------------------ //

    private val stepNames = listOf("binary", "model", "ports", "ready")
    private val stepTitles = listOf(
        "Step 1 of 4 — Select Binary",
        "Step 2 of 4 — Choose Model",
        "Step 3 of 4 — Confirm Ports",
        "Step 4 of 4 — Ready",
    )
    private val headerLabel: JBLabel by lazy {
        JBLabel(stepTitles[0]).apply {
            border = JBUI.Borders.empty(12, 12, 4, 12)
            font = font.deriveFont(java.awt.Font.BOLD, 13f)
        }
    }

    private fun stepHeader() = JPanel(BorderLayout()).apply {
        add(headerLabel, BorderLayout.WEST)
        border = BorderFactory.createMatteBorder(0, 0, 1, 0, java.awt.Color.GRAY)
    }

    private fun navigate(direction: Int) {
        if (direction > 0 && !validateCurrentStep()) return
        saveCurrentStep()
        currentStep = (currentStep + direction).coerceIn(0, stepNames.size - 1)
        cards.show(cardPanel, stepNames[currentStep])
        headerLabel.text = stepTitles[currentStep]
        prevButton.isEnabled = currentStep > 0
        nextButton.text = if (currentStep == stepNames.size - 1) "Finish" else "Next →"
        if (currentStep == stepNames.size - 1) {
            nextButton.removeActionListener(nextButton.actionListeners.firstOrNull())
            nextButton.addActionListener { finishWizard() }
        }
    }

    private fun validateCurrentStep(): Boolean {
        return when (currentStep) {
            0 -> binaryField.text.isNotBlank().also {
                if (!it) JOptionPane.showMessageDialog(contentPane, "Please select the llama-server binary.")
            }
            1 -> modelField.text.isNotBlank().also {
                if (!it) JOptionPane.showMessageDialog(contentPane, "Please select a .gguf model file.")
            }
            else -> true
        }
    }

    private fun saveCurrentStep() {
        when (currentStep) {
            0 -> {
                settings.chatBinaryPath = binaryField.text.trim()
                settings.binaryVariant = when (binaryVariantCombo.selectedIndex) {
                    1 -> PluginSettings.BinaryVariant.CUDA
                    2 -> PluginSettings.BinaryVariant.VULKAN
                    else -> PluginSettings.BinaryVariant.CPU
                }
            }
            1 -> settings.chatModelPath = modelField.text.trim()
            2 -> {
                chatPortField.text.trim().toIntOrNull()?.let { settings.chatPort = it }
                embedPortField.text.trim().toIntOrNull()?.let { settings.embedPort = it }
            }
        }
    }

    private fun testPorts() {
        val chatPort = chatPortField.text.trim().toIntOrNull()
        val embedPort = embedPortField.text.trim().toIntOrNull()
        if (chatPort == null || embedPort == null) {
            portStatusLabel.text = "⚠ Invalid port number"
            return
        }
        val chatFree = isPortFree(chatPort)
        val embedFree = isPortFree(embedPort)
        portStatusLabel.text = when {
            chatFree && embedFree -> "✓ Both ports are available"
            !chatFree -> "✗ Port $chatPort is busy"
            else -> "✗ Port $embedPort is busy"
        }
    }

    private fun isPortFree(port: Int): Boolean = try {
        java.net.ServerSocket(port).close(); true
    } catch (_: Exception) { false }

    private fun finishWizard() {
        saveCurrentStep()
        settings.setupWizardCompleted = true
        close(OK_EXIT_CODE)
    }

    override fun createActions(): Array<Action> = emptyArray() // Nav handled by our buttons

    // ------------------------------------------------------------------ //
    //  DSL helpers for consistent card layout
    // ------------------------------------------------------------------ //

    private inner class FormDsl {
        val panel = JPanel(GridBagLayout())
        private var row = 0
        private val gbc = GridBagConstraints().apply {
            insets = JBUI.insets(4, 8)
            fill = GridBagConstraints.HORIZONTAL
        }

        fun addRow(label: String, widget: JComponent) {
            gbc.gridx = 0; gbc.gridy = row; gbc.weightx = 0.0
            panel.add(JBLabel(label), gbc)
            gbc.gridx = 1; gbc.weightx = 1.0
            panel.add(widget, gbc)
            row++
        }

        fun addWidget(widget: JComponent) {
            gbc.gridx = 0; gbc.gridy = row; gbc.gridwidth = 2; gbc.weightx = 1.0
            panel.add(widget, gbc)
            gbc.gridwidth = 1
            row++
        }

        fun addNote(text: String, onClick: () -> Unit) {
            val lbl = JLabel("<html><a href='#'>$text</a></html>").apply {
                cursor = java.awt.Cursor(java.awt.Cursor.HAND_CURSOR)
                addMouseListener(object : java.awt.event.MouseAdapter() {
                    override fun mouseClicked(e: java.awt.event.MouseEvent) = onClick()
                })
            }
            addWidget(lbl)
        }
    }

    private fun centeredForm(block: FormDsl.() -> Unit): JPanel {
        val dsl = FormDsl().apply(block)
        return JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(16)
            add(dsl.panel, BorderLayout.NORTH)
        }
    }
}
