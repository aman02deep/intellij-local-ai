package com.github.localai.ui

import com.github.localai.model.ModelEntry
import com.github.localai.model.ModelManager
import com.github.localai.settings.PluginSettings
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.*
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.*

/**
 * Model Manager panel — lives inside a dedicated "Models" tab in the tool window.
 *
 * Features:
 * - Download model from HuggingFace URL or direct URL
 * - Browse for local .gguf file
 * - Pre-populated model suggestions dropdown
 * - Progress bar per model (MB / total MB)
 * - Pause / Cancel / Resume / Delete / Unquarantine buttons
 * - SHA256 checksum field (optional but recommended)
 */
class ModelManagerPanel(
    private val modelManager: ModelManager,
    private val settings: PluginSettings,
) {
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeDownloads = mutableMapOf<String, AtomicBoolean>() // modelId → cancelled flag

    // -- Input controls --
    private val urlField = JTextField(40).apply { toolTipText = "HuggingFace or direct .gguf URL" }
    private val sha256Field = JTextField(20).apply { toolTipText = "Optional SHA256 checksum" }

    // Model presets dropdown
    private val modelPresetsCombo = JComboBox<String>().apply {
        addItem("📌 Select a model preset...")
        PluginSettings.COMMON_MODELS.keys.forEach { addItem(it) }
        addActionListener {
            if (selectedIndex > 0) {
                val selectedModel = selectedItem as String
                urlField.text = PluginSettings.COMMON_MODELS[selectedModel] ?: ""
                selectedIndex = 0  // Reset combo back to placeholder
            }
        }
        toolTipText = "Quick select from popular models (Mistral, Llama, Zephyr, etc.)"
    }

    private val localFileField = TextFieldWithBrowseButton().apply {
        addBrowseFolderListener(
            "Select .gguf model", null, null,
            FileChooserDescriptorFactory.createSingleFileDescriptor("gguf")
        )
    }
    private val downloadBtn = JButton("Download")
    private val importBtn = JButton("Import Local File")

    // -- Model list --
    private val listModel = DefaultListModel<ModelEntry>()
    private val modelList = JList(listModel)
    private val progressBar = JProgressBar(0, 100).apply { isStringPainted = true; isVisible = false }
    private val statusLabel = JBLabel("").apply { border = JBUI.Borders.empty(0, 4) }

    // -- Action buttons --
    private val pauseBtn = JButton("Pause").apply { isEnabled = false }
    private val deleteBtn = JButton("Delete").apply { isEnabled = false }
    private val setChatModelBtn = JButton("Set as Chat Model").apply { isEnabled = false }

    val panel: JPanel = JPanel(BorderLayout()).also { root ->
        root.border = JBUI.Borders.empty(8)

        // Top: URL input
        val inputPanel = JPanel(GridBagLayout()).apply {
            border = BorderFactory.createTitledBorder("Add Model")
            val gbc = GridBagConstraints().apply { insets = JBUI.insets(3, 4); fill = GridBagConstraints.HORIZONTAL }

            // Presets row
            gbc.gridx = 0; gbc.gridy = 0; gbc.weightx = 0.0; add(JBLabel("Preset:"), gbc)
            gbc.gridx = 1; gbc.weightx = 1.0; gbc.gridwidth = 2; add(modelPresetsCombo, gbc)
            gbc.gridwidth = 1

            gbc.gridx = 0; gbc.gridy = 1; gbc.weightx = 0.0; add(JBLabel("URL:"), gbc)
            gbc.gridx = 1; gbc.weightx = 1.0; add(urlField, gbc)
            gbc.gridx = 2; gbc.weightx = 0.0; add(downloadBtn, gbc)

            gbc.gridx = 0; gbc.gridy = 2; add(JBLabel("SHA256:"), gbc)
            gbc.gridx = 1; gbc.weightx = 1.0; add(sha256Field, gbc)

            gbc.gridx = 0; gbc.gridy = 3; gbc.weightx = 0.0; add(JBLabel("Local file:"), gbc)
            gbc.gridx = 1; gbc.weightx = 1.0; add(localFileField, gbc)
            gbc.gridx = 2; gbc.weightx = 0.0; add(importBtn, gbc)

            // Helpful hint
            gbc.gridx = 0; gbc.gridy = 4; gbc.gridwidth = 3; gbc.weightx = 1.0; gbc.weighty = 1.0
            add(JBLabel("<html><i>💡 Tip: Select a preset or paste any .gguf URL from HuggingFace or a direct link</i></html>"), gbc)
            gbc.gridwidth = 1; gbc.weighty = 0.0
        }

        // Centre: Model list + progress
        val listPanel = JPanel(BorderLayout()).apply {
            border = BorderFactory.createTitledBorder("Managed Models")
            modelList.cellRenderer = ModelListCellRenderer()
            modelList.addListSelectionListener { updateButtons() }
            add(JBScrollPane(modelList), BorderLayout.CENTER)
            add(JPanel(BorderLayout()).apply {
                add(progressBar, BorderLayout.CENTER)
                add(statusLabel, BorderLayout.EAST)
            }, BorderLayout.SOUTH)
        }

        // Bottom: action buttons
        val actionsPanel = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(pauseBtn); add(deleteBtn); add(setChatModelBtn)
        }

        root.add(inputPanel, BorderLayout.NORTH)
        root.add(listPanel, BorderLayout.CENTER)
        root.add(actionsPanel, BorderLayout.SOUTH)

        refreshList()
        setupListeners()
        
        // Fetch latest models and update UI
        PluginSettings.fetchRemotePresets {
            SwingUtilities.invokeLater { refreshPresetsCombo() }
        }
    }

    fun getComponent() = panel

    // ------------------------------------------------------------------ //

    private fun setupListeners() {
        downloadBtn.addActionListener { startDownload() }
        importBtn.addActionListener { importLocalFile() }
        pauseBtn.addActionListener { pauseSelected() }
        deleteBtn.addActionListener { deleteSelected() }
        setChatModelBtn.addActionListener { setAsChatModel() }
    }

    private fun startDownload() {
        val url = urlField.text.trim().ifEmpty {
            statusLabel.text = "⚠ Enter a URL or select a preset model"
            return
        }
        val fileName = url.substringAfterLast("/").ifEmpty { "model.gguf" }
            .let { if (it.endsWith(".gguf")) it else "$it.gguf" }
        val ggufFile = File(settings.chatModelPath.ifBlank { System.getProperty("user.home") })
            .let { if (it.isDirectory) it else it.parentFile }
            .resolve(fileName)

        val entry = ModelEntry(
            id = ggufFile.nameWithoutExtension,
            displayName = ggufFile.nameWithoutExtension,
            file = ggufFile,
            expectedSha256 = sha256Field.text.trim().ifEmpty { null },
        )
        modelManager.models   // trigger refresh
        listModel.addElement(entry)

        val cancelled = AtomicBoolean(false)
        activeDownloads[entry.id] = cancelled

        progressBar.isVisible = true
        progressBar.value = 0
        progressBar.string = "Starting…"
        pauseBtn.isEnabled = true

        coroutineScope.launch {
            modelManager.download(entry, url, cancelled) { downloaded, total ->
                SwingUtilities.invokeLater {
                    if (total > 0) {
                        val pct = ((downloaded.toDouble() / total) * 100).toInt()
                        progressBar.value = pct

                        val dlMB = "%.1f".format(downloaded / 1e6)
                        val totalMB = "%.1f".format(total / 1e6)
                        progressBar.string = "$dlMB / $totalMB MB"
                    }
                    refreshList()
                }
            }.onSuccess {
                SwingUtilities.invokeLater {
                    progressBar.value = 100
                    progressBar.string = "Complete"
                    statusLabel.text = "✓ ${entry.displayName} ready"
                    activeDownloads.remove(entry.id)
                    pauseBtn.isEnabled = false
                    refreshList()
                }
            }.onFailure { ex ->
                SwingUtilities.invokeLater {
                    statusLabel.text = "✗ ${ex.message}"
                    progressBar.isVisible = false
                    activeDownloads.remove(entry.id)
                }
            }
        }
    }

    private fun pauseSelected() {
        activeDownloads.values.forEach { it.set(true) }
        statusLabel.text = "Download paused — .part file preserved"
        pauseBtn.isEnabled = false
    }

    private fun deleteSelected() {
        val entry = modelList.selectedValue ?: return
        val confirm = JOptionPane.showConfirmDialog(
            panel, "Delete ${entry.displayName}?", "Confirm Delete", JOptionPane.YES_NO_OPTION
        )
        if (confirm == JOptionPane.YES_OPTION) {
            modelManager.delete(entry)
            refreshList()
        }
    }

    private fun importLocalFile() {
        val path = localFileField.text.trim().ifEmpty { return }
        val file = File(path)
        if (!file.exists()) { statusLabel.text = "⚠ File not found"; return }
        val entry = modelManager.importLocal(file, file.nameWithoutExtension)
        listModel.addElement(entry)
        statusLabel.text = "✓ Imported ${entry.displayName}"
        refreshList()
    }

    private fun setAsChatModel() {
        val entry = modelList.selectedValue ?: return
        if (entry.state == ModelEntry.ModelState.READY) {
            settings.chatModelPath = entry.file.absolutePath
            statusLabel.text = "✓ Chat model set to: ${entry.displayName}"
        }
    }

    private fun updateButtons() {
        val entry = modelList.selectedValue
        deleteBtn.isEnabled = entry != null
        setChatModelBtn.isEnabled = entry?.state == ModelEntry.ModelState.READY
    }

    private fun refreshList() {
        listModel.clear()
        modelManager.models.forEach { listModel.addElement(it) }

        // Also show the currently configured chat model from Settings if it exists on disk
        // and is not already tracked by the model manager
        val configuredPath = settings.chatModelPath
        if (configuredPath.isNotBlank()) {
            val configuredFile = File(configuredPath)
            val alreadyTracked = (0 until listModel.size()).any {
                listModel.getElementAt(it).file.absolutePath.equals(configuredPath, ignoreCase = true)
            }
            if (!alreadyTracked && configuredFile.exists()) {
                val syntheticEntry = ModelEntry(
                    id = configuredFile.nameWithoutExtension,
                    displayName = configuredFile.nameWithoutExtension + " [configured]",
                    file = configuredFile,
                    expectedSha256 = null,
                ).apply {
                    state = ModelEntry.ModelState.READY
                    totalBytes = configuredFile.length()
                }
                listModel.addElement(syntheticEntry)
            }
        }
    }

    private fun refreshPresetsCombo() {
        val currentSelection = modelPresetsCombo.selectedItem as? String
        modelPresetsCombo.removeAllItems()
        modelPresetsCombo.addItem("📌 Select a model preset...")
        PluginSettings.COMMON_MODELS.keys.sorted().forEach { modelPresetsCombo.addItem(it) }
        
        if (currentSelection != null && currentSelection != "📌 Select a model preset...") {
             modelPresetsCombo.selectedItem = currentSelection
        } else {
             modelPresetsCombo.selectedIndex = 0
        }
    }

    /** Renders model entries showing name, size, state and quarantine label. */
    private class ModelListCellRenderer : DefaultListCellRenderer() {
        override fun getListCellRendererComponent(
            list: JList<*>, value: Any?, index: Int, isSelected: Boolean, hasFocus: Boolean
        ) = super.getListCellRendererComponent(list, value, index, isSelected, hasFocus).also {
            val entry = value as? ModelEntry ?: return@also
            val sizeMB = if (entry.totalBytes > 0) " — ${"%.1f".format(entry.totalBytes / 1e6)} MB" else ""
            val stateTag = when (entry.state) {
                ModelEntry.ModelState.READY -> "✓"
                ModelEntry.ModelState.DOWNLOADING -> "↓ ${"%.0f".format((entry.downloadedBytes.toDouble() / maxOf(entry.totalBytes, 1)) * 100)}%"
                ModelEntry.ModelState.QUARANTINED -> "⚠ QUARANTINED"
                ModelEntry.ModelState.NOT_DOWNLOADED -> "○"
            }
            (it as JLabel).text = "[$stateTag] ${entry.displayName}$sizeMB"
        }
    }
}
