package com.alyssis.meshfiles.data.pairing

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * `GET /health` with short timeouts, so a pairing check against an unreachable name fails fast and the
 * IP fallback gets its turn. The latency is the time until the response headers arrive.
 * Nothing here logs the token.
 */
class OkHttpHealthFetcher(base: OkHttpClient) : HealthFetcher {
    private val client = base.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    override fun fetch(baseUrl: String, token: String): HealthResponse {
        val url = "$baseUrl/health".toHttpUrlOrNull() ?: return HealthResponse.Failed("invalid address")
        val request = Request.Builder()
            .url(url)
            .header("X-MeshFiles-Token", token)
            .get()
            .build()
        val started = System.nanoTime()
        return try {
            client.newCall(request).execute().use { resp ->
                val latencyMs = (System.nanoTime() - started) / 1_000_000L
                when {
                    resp.code == 401 || resp.code == 403 -> HealthResponse.Unauthorized
                    !resp.isSuccessful -> HealthResponse.Failed("HTTP ${resp.code}")
                    else -> parse(resp.body?.string().orEmpty(), latencyMs)
                }
            }
        } catch (e: IOException) {
            HealthResponse.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun parse(body: String, latencyMs: Long): HealthResponse = try {
        val o = JSONObject(body)
        HealthResponse.Ok(
            alias = o.optString("alias", "").takeIf { it.isNotBlank() },
            isRooted = o.optBoolean("is_rooted", false),
            storageUsedBytes = o.optLong("storage_used_bytes", 0L),
            storageTotalBytes = o.optLong("storage_total_bytes", 0L),
            indexCount = o.optInt("index_count", 0),
            latencyMs = latencyMs,
        )
    } catch (e: Exception) {
        HealthResponse.Failed("not a MeshFiles server")
    }
}
