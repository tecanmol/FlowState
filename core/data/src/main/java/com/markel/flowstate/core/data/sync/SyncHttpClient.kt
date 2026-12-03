package com.markel.flowstate.core.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/** Raw HTTP result: status code + body text (error bodies included). */
data class SyncHttpResponse(val code: Int, val body: String) {
    val isSuccessful: Boolean get() = code in 200..299
}

/**
 * Minimal HTTP client for the sync service, built on [HttpURLConnection]
 * so the app gains no new networking dependency. All calls run on IO,
 * carry the sync token as a Bearer header, and never follow redirects
 * (an authenticated request must not be silently re-sent elsewhere).
 *
 * Contract (Phase 1 server, see server/README.md):
 *  - `POST /sync/push`  body `{"entities": { ... }}`
 *  - `GET  /sync/pull?since=<epoch_ms>`
 *  - `GET  /health`     (no auth)
 */
@Singleton
class SyncHttpClient @Inject constructor() {

    suspend fun push(baseUrl: String, token: String, jsonBody: String): SyncHttpResponse =
        request(baseUrl, token, "/sync/push", method = "POST", jsonBody = jsonBody)

    suspend fun pull(baseUrl: String, token: String, since: Long): SyncHttpResponse =
        request(baseUrl, token, "/sync/pull?since=$since", method = "GET", jsonBody = null)

    suspend fun health(baseUrl: String): SyncHttpResponse =
        request(baseUrl, token = null, path = "/health", method = "GET", jsonBody = null)

    private suspend fun request(
        baseUrl: String,
        token: String?,
        path: String,
        method: String,
        jsonBody: String?
    ): SyncHttpResponse = withContext(Dispatchers.IO) {
        val url = URL(baseUrl.trimEnd('/') + path)
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (jsonBody != null) {
                connection.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            SyncHttpResponse(code, body)
        } catch (e: IOException) {
            throw SyncTransportException("Sync request to $path failed: ${e.message}", e)
        } finally {
            connection.disconnect()
        }
    }
}

/** Network-level failure (DNS, timeout, connection refused…). */
class SyncTransportException(message: String, cause: Throwable) : Exception(message, cause)
