package dev.mate.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

enum class NetworkMode {
    OFFLINE_ONLY,
    LOCAL_LAN_ONLY,
    ALLOWLISTED_CONNECTORS
}

class NetworkBlockedException(message: String) : SecurityException(message)

class NetworkBlockedByPrivacyException(
    message: String = "Outbound network access blocked because Privacy Mode is active."
) : SecurityException(message)

data class NetworkPolicyConfig(
    val mode: NetworkMode = NetworkMode.OFFLINE_ONLY,
    val privacyMode: Boolean = false,
    val allowlistedHosts: Set<String> = emptySet(),
    val sensitiveTerms: Set<String> = emptySet()
)

data class NetworkAuditRecord(
    val host: String,
    val url: String,
    val method: String,
    val bytesOut: Int,
    val bytesIn: Int,
    val toolId: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val allowed: Boolean,
    val reason: String
)

data class HttpRequestSpec(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val toolId: String = "unknown",
    val allowSensitivePayload: Boolean = false,
    val timeoutMs: Int = 12_000
)

data class HttpResponseSpec(
    val statusCode: Int,
    val body: String
)

interface HttpTransport {
    suspend fun send(request: HttpRequestSpec, sanitizedBody: String?): HttpResponseSpec
}

class UrlConnectionHttpTransport : HttpTransport {
    override suspend fun send(request: HttpRequestSpec, sanitizedBody: String?): HttpResponseSpec =
        withContext(Dispatchers.IO) {
            val conn = (URI.create(request.url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = request.method.uppercase(Locale.ROOT)
                connectTimeout = request.timeoutMs
                readTimeout = request.timeoutMs
                doInput = true
                request.headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (sanitizedBody != null) {
                    doOutput = true
                    if (!request.headers.keys.any { it.equals("Content-Type", ignoreCase = true) }) {
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                    outputStream.use { it.write(sanitizedBody.toByteArray(Charsets.UTF_8)) }
                }
            }
            try {
                val code = conn.responseCode
                val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                HttpResponseSpec(code, text)
            } finally {
                conn.disconnect()
            }
        }
}

/**
 * Masks raw phone numbers, emails, and private contacts/notes before any outbound payload leaves the device.
 */
object OutboundPayloadSanitizer {
    private val phoneRegex = Regex("(?<!\\w)\\+?\\d[\\d ()-]{6,18}\\d(?!\\w)")
    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

    fun sanitize(payload: String, extraSensitiveTerms: Set<String> = emptySet(), allowSensitive: Boolean = false): String {
        if (allowSensitive || payload.isBlank()) return payload
        var out = payload
            .replace(emailRegex, "[REDACTED_EMAIL]")
            .replace(phoneRegex, "[REDACTED_PHONE]")
        for (term in extraSensitiveTerms) {
            val clean = term.trim()
            if (clean.length >= 3) {
                out = out.replace(clean, "[REDACTED_PRIVATE]", ignoreCase = true)
            }
        }
        return out
    }
}

/**
 * Single mandatory zero-trust egress policy gate for ALL network operations in Mate.
 * - Defaults to NetworkMode.OFFLINE_ONLY.
 * - Privacy Mode acts as an unconditional kill-switch.
 * - LOCAL_LAN_ONLY allows only loopback / RFC1918 private LAN addresses.
 * - ALLOWLISTED_CONNECTORS additionally permits explicitly user-consented hostnames.
 */
class NetworkPolicyGate(
    private val configProvider: () -> NetworkPolicyConfig,
    private val auditLogger: suspend (NetworkAuditRecord) -> Unit = {}
) {
    fun canAttempt(url: String): Boolean = runCatching {
        val cfg = configProvider()
        if (cfg.privacyMode || cfg.mode == NetworkMode.OFFLINE_ONLY) return false
        val host = extractHost(url) ?: return false
        when (cfg.mode) {
            NetworkMode.OFFLINE_ONLY -> false
            NetworkMode.LOCAL_LAN_ONLY -> isLanOrLoopbackHost(host)
            NetworkMode.ALLOWLISTED_CONNECTORS ->
                isLanOrLoopbackHost(host) || cfg.allowlistedHosts.any { it.equals(host, ignoreCase = true) }
        }
    }.getOrDefault(false)

    suspend fun authorizeAndSanitize(request: HttpRequestSpec): String? {
        val cfg = configProvider()
        val host = extractHost(request.url).orEmpty()
        val rawBytes = request.body?.toByteArray(Charsets.UTF_8)?.size ?: 0

        if (cfg.privacyMode) {
            auditLogger(
                NetworkAuditRecord(host, request.url, request.method, rawBytes, 0, request.toolId, allowed = false, reason = "Privacy Mode active")
            )
            throw NetworkBlockedByPrivacyException()
        }

        if (cfg.mode == NetworkMode.OFFLINE_ONLY) {
            auditLogger(
                NetworkAuditRecord(host, request.url, request.method, rawBytes, 0, request.toolId, allowed = false, reason = "OFFLINE_ONLY")
            )
            throw NetworkBlockedException("Outbound call to '$host' blocked: Mate is in OFFLINE_ONLY mode.")
        }

        if (host.isBlank()) {
            auditLogger(
                NetworkAuditRecord(host, request.url, request.method, rawBytes, 0, request.toolId, allowed = false, reason = "Invalid URL")
            )
            throw NetworkBlockedException("Invalid destination URL.")
        }

        val allowed = when (cfg.mode) {
            NetworkMode.LOCAL_LAN_ONLY -> isLanOrLoopbackHost(host)
            NetworkMode.ALLOWLISTED_CONNECTORS ->
                isLanOrLoopbackHost(host) || cfg.allowlistedHosts.any { it.equals(host, ignoreCase = true) }
            NetworkMode.OFFLINE_ONLY -> false
        }
        if (!allowed) {
            val reason = "Host '$host' not permitted under ${cfg.mode.name}"
            auditLogger(
                NetworkAuditRecord(host, request.url, request.method, rawBytes, 0, request.toolId, allowed = false, reason = reason)
            )
            throw NetworkBlockedException(reason)
        }

        return request.body?.let {
            OutboundPayloadSanitizer.sanitize(it, cfg.sensitiveTerms, request.allowSensitivePayload)
        }
    }

    suspend fun recordSuccess(request: HttpRequestSpec, bytesOut: Int, bytesIn: Int, statusCode: Int) {
        val host = extractHost(request.url).orEmpty()
        auditLogger(
            NetworkAuditRecord(
                host = host,
                url = request.url,
                method = request.method,
                bytesOut = bytesOut,
                bytesIn = bytesIn,
                toolId = request.toolId,
                allowed = true,
                reason = "HTTP $statusCode"
            )
        )
    }

    companion object {
        fun extractHost(url: String): String? = runCatching {
            URI(url.trim()).host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        }.getOrNull()

        fun isLanOrLoopbackHost(host: String): Boolean {
            val h = host.lowercase(Locale.ROOT).trim('[', ']')
            if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".local")) return true
            val parts = h.split('.')
            if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
                val a = parts[0].toInt()
                val b = parts[1].toInt()
                if (a == 10) return true
                if (a == 192 && b == 168) return true
                if (a == 172 && b in 16..31) return true
                if (a == 169 && b == 254) return true
                if (a == 127) return true
            }
            return false
        }
    }
}

/** Single outbound HTTP chokepoint enforcing [NetworkPolicyGate] and PII scrubbing. */
class SafeHttpClient(
    val gate: NetworkPolicyGate,
    private val transport: HttpTransport = UrlConnectionHttpTransport()
) {
    suspend fun execute(request: HttpRequestSpec): HttpResponseSpec {
        val sanitizedBody = gate.authorizeAndSanitize(request)
        val outBytes = sanitizedBody?.toByteArray(Charsets.UTF_8)?.size ?: 0
        val resp = transport.send(request, sanitizedBody)
        val inBytes = resp.body.toByteArray(Charsets.UTF_8).size
        gate.recordSuccess(request, outBytes, inBytes, resp.statusCode)
        return resp
    }
}
