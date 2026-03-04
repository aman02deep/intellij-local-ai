package com.github.localai.editor

/**
 * Request priority levels for the PriorityBlockingQueue.
 *
 * Ordering (highest priority first):
 *  HIGH   — Chat messages and explicit editor actions (Explain, JavaDoc, Refactor)
 *  MEDIUM — Inline autocomplete (FIM)
 *  LOW    — Background RAG context retrieval
 *
 * Design rule:
 * - Autocomplete (MEDIUM) is paused/dropped when a HIGH request is in-flight
 * - RAG (LOW) is dropped silently if queue is full; never blocks Chat
 */
enum class RequestPriority(val value: Int) {
    HIGH(0),
    MEDIUM(1),
    LOW(2);
}

/**
 * A request wrapper that the PriorityBlockingQueue can order by priority.
 * Lower value = higher priority.
 */
data class PrioritizedRequest<T>(
    val priority: RequestPriority,
    val payload: T,
    val id: Long = System.nanoTime(),   // tie-break by arrival time
) : Comparable<PrioritizedRequest<T>> {
    override fun compareTo(other: PrioritizedRequest<T>): Int =
        compareValuesBy(this, other, { it.priority.value }, { it.id })
}
