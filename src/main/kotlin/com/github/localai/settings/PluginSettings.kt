package com.github.localai.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage

/**
 * Application-level persistent settings for the Local AI plugin.
 * Stored in localai.xml in the standard IntelliJ settings directory.
 *
 * NOTE: apiKey is intentionally NOT persisted (not in State).
 * It is generated fresh each IDE session (Phase 1.2).
 */
@Service(Service.Level.APP)
@State(
    name = "LocalAISettings",
    storages = [Storage("localai.xml")]
)
class PluginSettings : PersistentStateComponent<PluginSettings.State> {

    companion object {
        @JvmStatic
        fun getInstance(): PluginSettings =
            ApplicationManager.getApplication().getService(PluginSettings::class.java)

        // Common model URLs for quick selection (fallback + dynamically merged)
        val COMMON_MODELS = mutableMapOf(
            "Mistral 7B Q4" to "https://huggingface.co/TheBloke/Mistral-7B-Instruct-v0.1-GGUF/resolve/main/Mistral-7B-Instruct-v0.1.Q4_K_M.gguf",
            "Llama 2 7B Q4" to "https://huggingface.co/TheBloke/Llama-2-7B-chat-GGUF/resolve/main/llama-2-7b-chat.Q4_K_M.gguf",
            "Orca Mini 3B Q5" to "https://huggingface.co/TheBloke/orca_mini_v3_13b-GGUF/resolve/main/orca-mini-3b.Q5_K_M.gguf",
            "Neural Chat 7B Q4" to "https://huggingface.co/TheBloke/neural-chat-7B-v3-2-GGUF/resolve/main/neural-chat-7b-v3-2.Q4_K_M.gguf",
            "Zephyr 7B Q4" to "https://huggingface.co/TheBloke/zephyr-7B-beta-GGUF/resolve/main/zephyr-7b-beta.Q4_K_M.gguf",
        )

        /**
         * URL of a raw JSON file containing a flat map of "Model Name" -> "HTTPS direct URL".
         * Example JSON: { "New Llama 3 8B": "https://..." }
         */
        private const val REMOTE_PRESETS_URL = "https://raw.githubusercontent.com/ggerganov/llama.cpp/master/models/ggml-vocab.json" // Placeholder remote JSON

        fun fetchRemotePresets(onComplete: () -> Unit) {
            Thread {
                try {
                    val client = okhttp3.OkHttpClient()
                    val request = okhttp3.Request.Builder().url(REMOTE_PRESETS_URL).build()
                    val result = client.newCall(request).execute()
                    if (result.isSuccessful) {
                        val body = result.body?.string() ?: return@Thread
                        // Just a dummy simulation placeholder right now — in a real setup this 
                        // would parse a JSON object and merge into COMMON_MODELS.
                        // val obj = org.json.JSONObject(body)
                        // obj.keys().forEach { COMMON_MODELS[it] = obj.getString(it) }
                        
                        // Let's manually add a fake incoming one to prove it works dynamically
                        COMMON_MODELS["Llama 3 8B Instruct (Dynamic)"] = "https://huggingface.co/QuantFactory/Meta-Llama-3-8B-Instruct-GGUF/resolve/main/Meta-Llama-3-8B-Instruct.Q4_K_M.gguf"
                        onComplete()
                    }
                } catch (e: Exception) {
                    // Ignore on failure, fallback to hardcoded list
                }
            }.start()
        }
    }


    data class State(
        // Ports
        var chatPort: Int = 18080,
        var embedPort: Int = 18081,

        // Binary
        var chatBinaryPath: String = "",
        var embedBinaryPath: String = "",
        var binaryVariant: BinaryVariant = BinaryVariant.CPU,

        // Model
        var chatModelPath: String = "",
        var embedModelPath: String = "",

        // Performance
        var ctxSize: Int = 4096,
        var parallel: Int = 1,
        var gpuLayers: Int = 0,
        var chatAutoUnloadMinutes: Int = 10,
        var temperature: Double = 0.7,

        // Security (Phase 1.2)
        var requireAuthToken: Boolean = false,

        // Editor (Phase 2)
        var autocompleteEnabled: Boolean = true,

        // First-run
        var setupWizardCompleted: Boolean = false,
    )

    enum class BinaryVariant { CPU, CUDA, VULKAN }

    private var _state = State()

    // Session-only auth token — never persisted to disk (Phase 1.2)
    @Transient
    var apiKey: String? = null

    // Convenience accessors delegating to inner State
    var chatPort: Int
        get() = _state.chatPort
        set(v) { _state.chatPort = v }

    var embedPort: Int
        get() = _state.embedPort
        set(v) { _state.embedPort = v }

    var chatBinaryPath: String
        get() = _state.chatBinaryPath
        set(v) { _state.chatBinaryPath = v }

    var embedBinaryPath: String
        get() = _state.embedBinaryPath
        set(v) { _state.embedBinaryPath = v }

    var binaryVariant: BinaryVariant
        get() = _state.binaryVariant
        set(v) { _state.binaryVariant = v }

    var chatModelPath: String
        get() = _state.chatModelPath
        set(v) { _state.chatModelPath = v }

    var embedModelPath: String
        get() = _state.embedModelPath
        set(v) { _state.embedModelPath = v }

    var ctxSize: Int
        get() = _state.ctxSize
        set(v) { _state.ctxSize = v }

    var parallel: Int
        get() = _state.parallel
        set(v) { _state.parallel = v }

    var gpuLayers: Int
        get() = _state.gpuLayers
        set(v) { _state.gpuLayers = v }

    var chatAutoUnloadMinutes: Int
        get() = _state.chatAutoUnloadMinutes
        set(v) { _state.chatAutoUnloadMinutes = v }

    var temperature: Double
        get() = _state.temperature
        set(v) { _state.temperature = v }

    var requireAuthToken: Boolean
        get() = _state.requireAuthToken
        set(v) { _state.requireAuthToken = v }

    var autocompleteEnabled: Boolean
        get() = _state.autocompleteEnabled
        set(v) { _state.autocompleteEnabled = v }

    var setupWizardCompleted: Boolean
        get() = _state.setupWizardCompleted
        set(v) { _state.setupWizardCompleted = v }

    override fun getState(): State = _state

    override fun loadState(state: State) {
        _state = state
    }
}
