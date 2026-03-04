package com.github.localai.process

/**
 * Configuration for a single llama-server instance.
 *
 * @param binaryPath  Absolute path to the llama-server binary (or llama-server.exe on Windows)
 * @param modelPath   Absolute path to the .gguf model file
 * @param port        Port to bind on. Default: 18080 (chat) or 18081 (embed)
 * @param ctxSize     Context window size. Default: 4096 (16 GB safe)
 * @param parallel    Concurrent request slots. Default: 1 (16 GB safe)
 * @param gpuLayers   Number of layers to offload to GPU via --ngl. 0 = CPU only (omitted from command).
 * @param apiKey      Optional per-session auth token. Null = auth disabled.
 */
data class ServerConfig(
    val binaryPath: String,
    val modelPath: String,
    val port: Int,
    val ctxSize: Int = 4096,
    val parallel: Int = 1,
    val gpuLayers: Int = 0,
    val apiKey: String? = null,
)
