package com.github.localai.editor

import com.github.localai.settings.PluginSettings
import com.intellij.codeInsight.inline.completion.*
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionGrayTextElement
import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * FIM (Fill-In-the-Middle) inline autocomplete provider.
 *
 * Returns InlineCompletionSuggestion per the IntelliJ 2023.3 API.
 * InlineCompletionSuggestion.Default wraps a Flow<InlineCompletionElement>.
 *
 * Uses prefix (up to 2000 chars) + suffix (up to 500 chars) window.
 * 8s timeout, MEDIUM priority — dropped when chat is in flight.
 */
class AutocompleteProvider : InlineCompletionProvider {

    private val log = logger<AutocompleteProvider>()
    private val settings = PluginSettings.getInstance()
    private val priorityClient = PriorityHttpClient(settings)

    override val id = InlineCompletionProviderID("LocalAI.Autocomplete")

    override suspend fun getSuggestion(request: InlineCompletionRequest): InlineCompletionSuggestion {
        if (!settings.autocompleteEnabled) return InlineCompletionSuggestion.Default(emptyFlow())

        val document = request.document
        val offset = request.endOffset
        val text = document.text

        val prefix = text.substring(maxOf(0, offset - 2000), offset)
        val suffix = text.substring(offset, minOf(text.length, offset + 500))

        return InlineCompletionSuggestion.Default(
            channelFlow {
                val result = CompletableDeferred<String>()
                priorityClient.completeFim(prefix, suffix) { completion ->
                    result.complete(completion)
                }
                val completion = try {
                    withTimeout(8_000) { result.await() }
                } catch (_: TimeoutCancellationException) {
                    log.debug("FIM timed out")
                    return@channelFlow
                }
                if (completion.isNotBlank()) {
                    send(InlineCompletionGrayTextElement(completion))
                }
            }
        )
    }

    override fun isEnabled(event: InlineCompletionEvent): Boolean {
        return settings.autocompleteEnabled && event is InlineCompletionEvent.DocumentChange
    }
}
