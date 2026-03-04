package com.github.localai.security

import com.github.localai.settings.PluginSettings
import com.intellij.openapi.diagnostic.logger
import java.security.SecureRandom

/**
 * Manages the optional per-session auth token.
 *
 * Token is:
 * - Generated fresh on each IDE session (never persisted to disk)
 * - 32 bytes from SecureRandom, hex-encoded (64 chars)
 * - Passed to llama-server via --api-key
 * - Injected into every outgoing HTTP request as "Authorization: Bearer {token}"
 * - Only active when Settings > Security > Require Auth Token is enabled
 */
object AuthTokenManager {
    private val log = logger<AuthTokenManager>()
    private val rng = SecureRandom()

    /** Generate a new random 32-byte hex token and store it in the settings session field. */
    fun generateAndStore(settings: PluginSettings) {
        val bytes = ByteArray(32)
        rng.nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        settings.apiKey = token
        log.info("[security] New session auth token generated (not logged for security)")
    }

    /** Clear the in-memory token (e.g. on server stop or when auth is disabled). */
    fun clear(settings: PluginSettings) {
        settings.apiKey = null
    }

    /**
     * Called when the server is about to start.
     * If auth is enabled, generates a token; otherwise clears any stale token.
     */
    fun prepareForServerStart(settings: PluginSettings) {
        if (settings.requireAuthToken) {
            generateAndStore(settings)
        } else {
            clear(settings)
        }
    }
}
