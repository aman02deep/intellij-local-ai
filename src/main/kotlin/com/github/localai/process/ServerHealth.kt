package com.github.localai.process

import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Polls /health on a llama-server and exposes the current [HealthState].
 * Always queries via 127.0.0.1 loopback.
 */
class ServerHealth(
    private val port: Int,
    private val serverTag: String,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build(),
) {
    private val log = logger<ServerHealth>()
    private var pollingJob: Job? = null

    enum class HealthState { UNKNOWN, STARTING, OK, ERROR }

    @Volatile var state: HealthState = HealthState.UNKNOWN
        private set

    /** Start polling /health every [intervalMs] milliseconds. */
    fun startPolling(
        scope: CoroutineScope,
        intervalMs: Long = 5_000L,
        onStateChange: (HealthState) -> Unit = {},
    ) {
        pollingJob?.cancel()
        pollingJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val newState = checkHealth()
                if (newState != state) {
                    state = newState
                    withContext(Dispatchers.Main) { onStateChange(newState) }
                }
                delay(intervalMs)
            }
        }
    }

    fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
        state = HealthState.UNKNOWN
    }

    /** Single health check. Returns [HealthState.OK] on HTTP 200, else [HealthState.ERROR]. */
    fun checkHealth(): HealthState = try {
        val request = Request.Builder()
            .url("http://127.0.0.1:$port/health")
            .get()
            .build()
        val code = httpClient.newCall(request).execute().use { it.code }
        if (code == 200) HealthState.OK else HealthState.ERROR
    } catch (e: Exception) {
        log.debug("[$serverTag] Health check failed: ${e.message}")
        HealthState.ERROR
    }
}
