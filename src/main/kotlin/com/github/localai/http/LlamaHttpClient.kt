package com.github.localai.http

import com.github.localai.settings.PluginSettings
import com.github.localai.skills.SkillFileParser
import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * OkHttp-based client for llama-server's OpenAI-compatible API.
 * All requests target 127.0.0.1 via configurable port.
 */
class LlamaHttpClient(private val settings: PluginSettings) {

    private val log = logger<LlamaHttpClient>()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    /**
     * Send a chat request and stream back text chunks via a Flow.
     * Uses Server-Sent Events (SSE) from /v1/chat/completions.
     *
     * @param skillParser optional parser whose system prompt is prepended
     *                    as a "system" message before the user conversation.
     */
    fun streamChat(messages: List<ChatMessage>, skillParser: SkillFileParser? = null): Flow<String> = flow {
        val body = JSONObject().apply {
            put("model", "local")
            put("stream", true)
            put("messages", JSONArray().also { arr ->
                // Inject skill system prompt if present
                skillParser?.getSystemPrompt()?.let { systemPrompt ->
                    arr.put(JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                    log.debug("[skills] Injected system prompt (${systemPrompt.length} chars)")
                }
                messages.forEach { msg ->
                    arr.put(JSONObject().apply {
                        put("role", msg.role)
                        put("content", msg.content)
                    })
                }
            })
        }.toString()

        val request = buildRequest(
            url = "http://127.0.0.1:${settings.chatPort}/v1/chat/completions",
            body = body,
        )

        val response = withContext(Dispatchers.IO) {
            client.newCall(request).execute()
        }

        response.use { resp ->
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}: ${resp.body?.string()}")
            }

            val source = resp.body?.source() ?: error("Empty response body")
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (line.startsWith("data: ")) {
                    val data = line.removePrefix("data: ").trim()
                    if (data == "[DONE]") break
                    runCatching {
                        val chunk = JSONObject(data)
                            .getJSONArray("choices")
                            .getJSONObject(0)
                            .getJSONObject("delta")
                            .optString("content", "")
                        if (chunk.isNotEmpty()) emit(chunk)
                    }.onFailure { log.debug("Failed to parse SSE chunk: $data") }
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Single-shot completion.
     */
    suspend fun complete(prompt: String, maxTokens: Int = 128): String =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("prompt", prompt)
                put("n_predict", maxTokens)
                put("stream", false)
            }.toString()
            val request = buildRequest(
                url = "http://127.0.0.1:${settings.chatPort}/v1/completions",
                body = body,
            )
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val json = JSONObject(resp.body?.string() ?: error("Empty response"))
                json.getJSONArray("choices").getJSONObject(0).getString("text")
            }
        }

    /**
     * FIM (Fill-In-the-Middle) completion for inline autocomplete.
     * Uses llama.cpp's <|fim_prefix|>/<|fim_suffix|>/<|fim_middle|> tokens.
     */
    suspend fun completeFim(prefix: String, suffix: String, maxTokens: Int = 64): String =
        complete(
            prompt = "<|fim_prefix|>$prefix<|fim_suffix|>$suffix<|fim_middle|>",
            maxTokens = maxTokens,
        )

    private fun buildRequest(url: String, body: String): Request {
        return Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON_MEDIA))
            .apply {
                settings.apiKey?.let { addHeader("Authorization", "Bearer $it") }
            }
            .build()
    }
}

data class ChatMessage(val role: String, val content: String)
