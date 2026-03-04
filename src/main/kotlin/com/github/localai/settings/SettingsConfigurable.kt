package com.github.localai.settings

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import java.io.IOException
import java.net.ServerSocket
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import com.intellij.openapi.ui.Messages
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import com.github.localai.model.BinaryManager
import java.awt.BorderLayout

/**
 * Settings UI page under Tools > Local AI.
 *
 * Sections:
 *  - Server Ports (18080 chat, 18081 embed) — validated via ServerSocket probe
 *  - Binary & Model paths
 *  - Windows Build Variant (CPU / CUDA / Vulkan) — --ngl only injected for GPU builds
 *  - Performance: ctx-size, parallel, ngl, auto-unload timeout
 *  - Security: auth token opt-in
 */
class SettingsConfigurable : Configurable {

    private var panel: JPanel? = null

    // Ports
    private val chatPortField = JBTextField(6).apply { text = "18080" }
    private val embedPortField = JBTextField(6).apply { text = "18081" }

    // Binary & Model
    private val chatBinaryField = TextFieldWithBrowseButton()
    private val chatModelField = TextFieldWithBrowseButton()

    // Binary variant (Windows GPU selector)
    private val binaryVariantCombo = ComboBox(arrayOf("CPU (AVX2)", "CUDA (NVIDIA)", "Vulkan (AMD/Intel)"))

    // Performance
    private val ctxSizeField = JBTextField(8).apply { text = "4096" }
    private val parallelField = JBTextField(4).apply { text = "1" }
    private val nglField = JBTextField(4).apply { text = "0" }
    private val autoUnloadField = JBTextField(4).apply { text = "10" }
    private val temperatureField = JBTextField(6).apply { text = "0.7" }

    // Security
    private val requireAuthCheck = javax.swing.JCheckBox("Require per-session auth token (opt-in)")

    override fun getDisplayName() = "Local AI"

    override fun createComponent(): JComponent {
        panel = FormBuilder.createFormBuilder()
            // Ports
            .addSeparator()
            .addLabeledComponent(JBLabel("Chat port (default 18080):"), chatPortField)
            .addLabeledComponent(JBLabel("Embed port (default 18081):"), embedPortField)
            // Binary & Model
            .addSeparator()
            .addLabeledComponent(JBLabel("llama-server binary:"), JPanel(BorderLayout(8, 0)).apply {
                add(chatBinaryField, BorderLayout.CENTER)
                val autoUpdateBtn = JButton("Auto-Download Latest").apply {
                    addActionListener {
                        val btn = this
                        btn.isEnabled = false
                        btn.text = "Fetching release info..."
                        val cancelled = AtomicBoolean(false)
                        val baseDir = File(System.getProperty("user.home"), ".localai/bin")
                        val binaryManager = BinaryManager(baseDir)
                        CoroutineScope(Dispatchers.IO).launch {
                            val variant = PluginSettings.BinaryVariant.entries[binaryVariantCombo.selectedIndex]
                            binaryManager.autoDownload(
                                preferredVariant = variant,
                                onProgress = { msg, pct -> 
                                    javax.swing.SwingUtilities.invokeLater { btn.text = "$msg ($pct%)" }
                                },
                                cancelled = cancelled
                            ).onSuccess { exe ->
                                javax.swing.SwingUtilities.invokeLater {
                                    chatBinaryField.text = exe.absolutePath
                                    btn.text = "Downloaded ✓"
                                    btn.isEnabled = true
                                }
                            }.onFailure { ex ->
                                javax.swing.SwingUtilities.invokeLater {
                                    btn.text = "Auto-Download Latest"
                                    btn.isEnabled = true
                                    Messages.showErrorDialog(panel, "Failed: ${ex.message}", "Error")
                                }
                            }
                        }
                    }
                }
                add(autoUpdateBtn, BorderLayout.EAST)
            })
            .addLabeledComponent(JBLabel("Chat model (.gguf):"), chatModelField)
            .addLabeledComponent(JBLabel("Build variant (Windows):"), binaryVariantCombo)
            // Performance
            .addSeparator()
            .addLabeledComponent(JBLabel("Context size (--ctx-size):"), ctxSizeField)
            .addLabeledComponent(JBLabel("Parallel requests (--parallel):"), parallelField)
            .addLabeledComponent(JBLabel("GPU layers (--ngl, 0 = CPU only):"), nglField)
            .addLabeledComponent(JBLabel("Chat auto-unload (minutes, 0 = never):"), autoUnloadField)
            .addLabeledComponent(JBLabel("Temperature:"), temperatureField)
            // Security
            .addSeparator()
            .addComponent(requireAuthCheck)
            .addComponentFillVertically(JPanel(), 0)
            .panel.also { it.border = JBUI.Borders.empty(8) }

        reset()
        return panel!!
    }

    override fun isModified(): Boolean {
        val s = PluginSettings.getInstance()
        return chatPortField.text != s.chatPort.toString()
            || embedPortField.text != s.embedPort.toString()
            || chatBinaryField.text != s.chatBinaryPath
            || chatModelField.text != s.chatModelPath
            || binaryVariantCombo.selectedIndex != s.binaryVariant.ordinal
            || ctxSizeField.text != s.ctxSize.toString()
            || parallelField.text != s.parallel.toString()
            || nglField.text != s.gpuLayers.toString()
            || autoUnloadField.text != s.chatAutoUnloadMinutes.toString()
            || temperatureField.text != s.temperature.toString()
            || requireAuthCheck.isSelected != s.requireAuthToken
    }

    @Throws(Exception::class)
    override fun apply() {
        val chatPort = chatPortField.text.trim().toIntOrNull()
            ?: throw Exception("Chat port must be a number")
        val embedPort = embedPortField.text.trim().toIntOrNull()
            ?: throw Exception("Embed port must be a number")

        validatePort(chatPort, "Chat")
        validatePort(embedPort, "Embed")
        if (chatPort == embedPort) throw Exception("Chat and Embed ports must be different")

        val s = PluginSettings.getInstance()
        s.chatPort = chatPort
        s.embedPort = embedPort
        s.chatBinaryPath = chatBinaryField.text.trim()
        s.chatModelPath = chatModelField.text.trim()
        s.binaryVariant = PluginSettings.BinaryVariant.entries[binaryVariantCombo.selectedIndex]
        s.ctxSize = ctxSizeField.text.trim().toIntOrNull() ?: 4096
        s.parallel = parallelField.text.trim().toIntOrNull() ?: 1
        s.gpuLayers = nglField.text.trim().toIntOrNull() ?: 0
        s.chatAutoUnloadMinutes = autoUnloadField.text.trim().toIntOrNull() ?: 10
        s.temperature = temperatureField.text.trim().toDoubleOrNull() ?: 0.7
        s.requireAuthToken = requireAuthCheck.isSelected
    }

    override fun reset() {
        val s = PluginSettings.getInstance()
        chatPortField.text = s.chatPort.toString()
        embedPortField.text = s.embedPort.toString()
        chatBinaryField.text = s.chatBinaryPath
        chatModelField.text = s.chatModelPath
        binaryVariantCombo.selectedIndex = s.binaryVariant.ordinal
        ctxSizeField.text = s.ctxSize.toString()
        parallelField.text = s.parallel.toString()
        nglField.text = s.gpuLayers.toString()
        autoUnloadField.text = s.chatAutoUnloadMinutes.toString()
        temperatureField.text = s.temperature.toString()
        requireAuthCheck.isSelected = s.requireAuthToken
    }

    private fun validatePort(port: Int, label: String) {
        if (port !in 1024..65535) throw Exception("$label port $port is out of range (1024–65535)")
        try { ServerSocket(port).close() } catch (e: IOException) {
            throw Exception("$label port $port is already in use. Stop the process or choose another port.")
        }
    }
}
