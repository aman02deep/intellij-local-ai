package com.github.localai.editor

import com.github.localai.http.ChatMessage
import com.github.localai.http.LlamaHttpClient
import com.github.localai.settings.PluginSettings
import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.*
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * HTTP client wrapper with request prioritisation.
 *
 * - Chat / Editor actions → HIGH priority → always executed immediately
 * - Autocomplete (FIM)   → MEDIUM priority → dropped if a HIGH is in flight
 * - RAG retrieval        → LOW priority → dropped when queue depth > threshold
 *
 * Autocomplete cancellation:
 * - Uses AtomicReference<Job?> to track the current FIM coroutine
 * - New FIM request cancels the previous one before starting
 * - Any HIGH request sets [highInFlight] = true which causes the FIM poll to abort
 */
class PriorityHttpClient(private val settings: PluginSettings) {

    private val log = logger<PriorityHttpClient>()
    private val base = LlamaHttpClient(settings)

    private val queue = PriorityBlockingQueue<PrioritizedRequest<suspend () -> Unit>>()
    private val highInFlight = AtomicBoolean(false)
    private val currentFimJob = AtomicReference<Job?>(null)

    private val processorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val LOW_DROP_THRESHOLD = 3

    init {
        startQueueProcessor()
    }

    // ------------------------------------------------------------------ //
    //  Public API
    // ------------------------------------------------------------------ //

    /** Submit a HIGH-priority chat request (streaming). Never dropped. */
    fun chatStream(
        messages: List<ChatMessage>,
        onChunk: (String) -> Unit,
        onDone: () -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        enqueue(RequestPriority.HIGH) {
            highInFlight.set(true)
            cancelFim()
            try {
                base.streamChat(messages).collect { onChunk(it) }
                onDone()
            } catch (e: Exception) {
                onError(e)
            } finally {
                highInFlight.set(false)
            }
        }
    }

    /**
     * Submit a MEDIUM-priority FIM autocomplete request.
     * Cancels any previous pending FIM automatically.
     * Result delivered via [onResult] callback on the IO thread.
     */
    fun completeFim(
        prefix: String,
        suffix: String,
        onResult: (String) -> Unit,
    ) {
        cancelFim()
        if (highInFlight.get()) {
            log.debug("FIM dropped — HIGH request in flight")
            return
        }
        enqueue(RequestPriority.MEDIUM) {
            if (highInFlight.get()) return@enqueue
            try {
                val result = base.completeFim(prefix, suffix)
                if (!highInFlight.get()) onResult(result)
            } catch (_: CancellationException) {
                log.debug("FIM cancelled")
            } catch (e: Exception) {
                log.debug("FIM error: ${e.message}")
            }
        }
    }

    /**
     * Submit a LOW-priority background task (e.g., RAG prefetch).
     * Dropped when queue already has too many low-priority items.
     */
    fun submitLow(block: suspend () -> Unit) {
        val lowCount = queue.count { it.priority == RequestPriority.LOW }
        if (lowCount >= LOW_DROP_THRESHOLD) {
            log.debug("LOW request dropped (queue depth $lowCount)")
            return
        }
        enqueue(RequestPriority.LOW, block)
    }

    fun cancel() {
        cancelFim()
        queue.clear()
    }

    // ------------------------------------------------------------------ //

    private fun enqueue(priority: RequestPriority, block: suspend () -> Unit) {
        queue.offer(PrioritizedRequest(priority = priority, payload = block))
    }

    private fun cancelFim() {
        currentFimJob.getAndSet(null)?.cancel()
    }

    private fun startQueueProcessor() {
        processorScope.launch {
            while (isActive) {
                val req = withContext(Dispatchers.IO) {
                    try { queue.take() } catch (_: InterruptedException) { null }
                } ?: continue

                if (req.priority == RequestPriority.MEDIUM) {
                    val job = processorScope.launch { req.payload() }
                    currentFimJob.set(job)
                    job.join()
                    currentFimJob.compareAndSet(job, null)
                } else {
                    req.payload()
                }
            }
        }
    }
}
