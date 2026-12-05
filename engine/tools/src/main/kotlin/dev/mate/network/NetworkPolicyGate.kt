package dev.mate.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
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

data class AuthorizedRequest(
    val sanitizedBody: String?,
    val resolvedLanAddress: InetAddress? = null
)

interface HttpTransport {
    suspend fun send(request: HttpRequestSpec, sanitizedBody: String?): HttpResponseSpec
}

interface ResolvedHttpTransport : HttpTransport {
    suspend fun send(request: HttpRequestSpec, sanitizedBody: String?, resolvedLanAddress: InetAddress?): HttpResponseSpec {
        return send(request, sanitizedBody)
    }
}

class UrlConnectionHttpTransport : ResolvedHttpTransport {
    override suspend fun send(request: HttpRequestSpec, sanitizedBody: String?): HttpResponseSpec =
        send(request, sanitizedBody, null)

    override suspend fun send(
        request: HttpRequestSpec,
        sanitizedBody: String?,
        resolvedLanAddress: InetAddress?
    ): HttpResponseSpec = withContext(Dispatchers.IO) {
        val uri = URI.create(request.url)
        val isHttp = uri.scheme.equals("http", ignoreCase = true)
        val verifiedLan = resolvedLanAddress?.takeIf { NetworkPolicyGate.isPrivateOrLoopbackAddress(it) }
        if (isHttp && verifiedLan != null && NetworkPolicyGate.isNumericIpHost(uri.host.orEmpty())) {
            // Execute directly against the verified RFC1918/loopback address so Android 9+
            // base-config cleartext restrictions never block private LAN IPv4 servers.
            return@withContext sendPlainLanHttp(uri, verifiedLan, request, sanitizedBody)
        }

        try {
            sendViaUrlConnection(uri, request, sanitizedBody)
        } catch (ioe: IOException) {
            if (isHttp && verifiedLan != null &&
                ioe.message?.contains("CLEARTEXT", ignoreCase = true) == true
            ) {
                sendPlainLanHttp(uri, verifiedLan, request, sanitizedBody)
            } else {
                throw ioe
            }
        }
    }

    private fun sendViaUrlConnection(
        uri: URI,
        request: HttpRequestSpec,
        sanitizedBody: String?
    ): HttpResponseSpec {
        val conn = (uri.toURL().openConnection() as HttpURLConnection).apply {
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
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            HttpResponseSpec(code, text)
        } finally {
            conn.disconnect()
        }
    }

    internal fun sendPlainLanHttp(
        uri: URI,
        address: InetAddress,
        request: HttpRequestSpec,
        sanitizedBody: String?
    ): HttpResponseSpec {
        require(NetworkPolicyGate.isPrivateOrLoopbackAddress(address)) {
            "Plaintext HTTP is only permitted to verified RFC1918/loopback addresses."
        }
        val port = if (uri.port > 0) uri.port else 80
        val rawPath = buildString {
            append(uri.rawPath?.takeIf { it.isNotBlank() } ?: "/")
            if (!uri.rawQuery.isNullOrBlank()) append('?').append(uri.rawQuery)
        }
        val hostHeader = if (uri.port > 0) "${uri.host}:${uri.port}" else uri.host
        val bodyBytes = sanitizedBody?.toByteArray(Charsets.UTF_8)
        val method = request.method.uppercase(Locale.ROOT)

        Socket().use { socket ->
            socket.soTimeout = request.timeoutMs
            socket.connect(InetSocketAddress(address, port), request.timeoutMs)

            val out = socket.getOutputStream()
            val headers = buildString {
                append("$method $rawPath HTTP/1.1\r\n")
                append("Host: $hostHeader\r\n")
                append("Connection: close\r\n")
                append("Accept: */*\r\n")
                var hasContentType = false
                request.headers.forEach { (k, v) ->
                    val lk = k.lowercase(Locale.ROOT)
                    if (lk == "host" || lk == "connection" || lk == "content-length") return@forEach
                    if (lk == "content-type") hasContentType = true
                    append("$k: $v\r\n")
                }
                if (bodyBytes != null) {
                    if (!hasContentType) append("Content-Type: application/json; charset=utf-8\r\n")
                    append("Content-Length: ${bodyBytes.size}\r\n")
                }
                append("\r\n")
            }
            out.write(headers.toByteArray(Charsets.US_ASCII))
            if (bodyBytes != null) out.write(bodyBytes)
            out.flush()

            val input = BufferedInputStream(socket.getInputStream())
            val statusLine = readAsciiLine(input) ?: throw IOException("Empty HTTP response from $address")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw IOException("Malformed HTTP status line: $statusLine")

            val respHeaders = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    respHeaders[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                        line.substring(colon + 1).trim()
                }
            }

            val chunked = respHeaders["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
            val contentLength = respHeaders["content-length"]?.toIntOrNull()
            val payloadBytes = when {
                chunked -> readChunkedBody(input)
                contentLength != null && contentLength >= 0 -> readFixedBytes(input, contentLength)
                else -> input.readBytes()
            }
            return HttpResponseSpec(code, payloadBytes.toString(Charsets.UTF_8))
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(64)
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("US-ASCII")
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val end = if (bytes.isNotEmpty() && bytes[bytes.lastIndex] == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, end, Charsets.US_ASCII)
            }
            baos.write(b)
        }
    }

    private fun readFixedBytes(input: BufferedInputStream, length: Int): ByteArray {
        val out = ByteArrayOutputStream(length)
        var remaining = length
        val buf = ByteArray(4096)
        while (remaining > 0) {
            val read = input.read(buf, 0, minOf(buf.size, remaining))
            if (read == -1) break
            out.write(buf, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    private fun readChunkedBody(input: BufferedInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input) ?: break
            val hex = sizeLine.substringBefore(';').trim()
            val chunkSize = hex.toIntOrNull(16) ?: break
            if (chunkSize == 0) {
                // Consume trailing headers if any
                while (true) {
                    val trailer = readAsciiLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            out.write(readFixedBytes(input, chunkSize))
            readAsciiLine(input) // CRLF after chunk
        }
        return out.toByteArray()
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
 * - Defaults to NetworkMode.OFFLINE_ONLY (zero DNS lookups, zero sockets).
 * - Privacy Mode acts as an unconditional kill-switch before any DNS resolution.
 * - LOCAL_LAN_ONLY validates BOTH host classification and resolved IP addresses (anti-DNS-rebinding).
 * - ALLOWLISTED_CONNECTORS permits explicitly allowlisted HTTPS hosts (never public cleartext HTTP).
 */
class NetworkPolicyGate(
    private val configProvider: () -> NetworkPolicyConfig,
    private val auditLogger: suspend (NetworkAuditRecord) -> Unit = {},
    private val dnsResolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() }
) {
    fun canAttempt(url: String): Boolean = runCatching {
        val cfg = configProvider()
        if (cfg.privacyMode || cfg.mode == NetworkMode.OFFLINE_ONLY) return false
        val uri = URI(url.trim())
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return false
        when (cfg.mode) {
            NetworkMode.OFFLINE_ONLY -> false
            NetworkMode.LOCAL_LAN_ONLY -> (scheme == "http" || scheme == "https") && isLanOrLoopbackHost(host)
            NetworkMode.ALLOWLISTED_CONNECTORS ->
                if (isLanOrLoopbackHost(host)) (scheme == "http" || scheme == "https")
                else scheme == "https" && cfg.allowlistedHosts.any { it.equals(host, ignoreCase = true) }
        }
    }.getOrDefault(false)

    suspend fun authorizeAndSanitize(request: HttpRequestSpec): String? =
        authorizeAndResolve(request).sanitizedBody

    suspend fun authorizeAndResolve(request: HttpRequestSpec): AuthorizedRequest {
        val cfg = configProvider()
        val uri = runCatching { URI(request.url.trim()) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.ROOT).orEmpty()
        val host = uri?.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }.orEmpty()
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

        if (host.isBlank() || (scheme != "http" && scheme != "https")) {
            auditLogger(
                NetworkAuditRecord(host, request.url, request.method, rawBytes, 0, request.toolId, allowed = false, reason = "Invalid URL or scheme")
            )
            throw NetworkBlockedException("Invalid destination URL or unsupported scheme.")
        }

        val isLanHost = isLanOrLoopbackHost(host)
        var verifiedLanAddr: InetAddress? = null

        when (cfg.mode) {
            NetworkMode.LOCAL_LAN_ONLY -> {
                if (!isLanHost) {
                    val reason = "Host '$host' not permitted under LOCAL_LAN_ONLY"
                    auditLogger(NetworkAuditRecord(host, request.url, request.method, rawBytes, 0, request.toolId, allowed = false, reason = reason))
                    throw NetworkBlockedException(reason)
                }
                verifiedLanAddr = resolveAndVerifyPrivateIps(host, request, rawBytes)
            }
            NetworkMode.ALLOWLISTED_CONNECTORS -> {
                val allowlisted = cfg.allowlistedHosts.any { it.equals(host, ignoreCase = true) }
                if (!isLanHost && !allowlisted) {
                    val reason = "Host '$host' not permitted under ALLOWLISTED_CONNECTORS"
                    auditLogger(NetworkAuditRecord(host, request.url, request.method, rawBytes, 0, request.toolId, allowed = false, reason = reason))
                    throw NetworkBlockedException(reason)
                }
                if (!isLanHost && scheme != "https") {
                    val reason = "Cleartext HTTP to non-LAN host '$host' blocked"
                    auditLogger(NetworkAuditRecord(host, request.url, request.method, rawBytes, 0, request.toolId, allowed = false, reason = reason))
                    throw NetworkBlockedException(reason)
                }
                if (isLanHost) {
                    verifiedLanAddr = resolveAndVerifyPrivateIps(host, request, rawBytes)
                }
            }
            NetworkMode.OFFLINE_ONLY -> Unit
        }

        val sanitized = request.body?.let {
            OutboundPayloadSanitizer.sanitize(it, cfg.sensitiveTerms, request.allowSensitivePayload)
        }
        return AuthorizedRequest(sanitized, verifiedLanAddr)
    }

    private suspend fun resolveAndVerifyPrivateIps(
        host: String,
        request: HttpRequestSpec,
        rawBytes: Int
    ): InetAddress {
        val cleanHost = host.trim('[', ']')
        val addresses = try {
            withContext(Dispatchers.IO) { dnsResolver(cleanHost) }
        } catch (e: Exception) {
            val reason = "DNS resolution failed for LAN host '$host'"
            auditLogger(NetworkAuditRecord(host, request.url, request.method, rawBytes, 0, request.toolId, allowed = false, reason = reason))
            throw NetworkBlockedException(reason)
        }
        if (addresses.isEmpty() || addresses.any { !isPrivateOrLoopbackAddress(it) }) {
            val bad = addresses.firstOrNull { !isPrivateOrLoopbackAddress(it) }?.hostAddress ?: "none"
            val reason = "DNS rebinding guard blocked '$host' (resolved to non-private IP: $bad)"
            auditLogger(NetworkAuditRecord(host, request.url, request.method, rawBytes, 0, request.toolId, allowed = false, reason = reason))
            throw NetworkBlockedException(reason)
        }
        return addresses.first()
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

        fun isNumericIpHost(host: String): Boolean {
            val h = host.lowercase(Locale.ROOT).trim('[', ']')
            val parts = h.split('.')
            if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) return true
            return h.contains(':')
        }

        fun isPrivateOrLoopbackAddress(addr: InetAddress): Boolean {
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
            val raw = addr.address
            if (raw.size == 4) {
                val a = raw[0].toInt() and 0xFF
                val b = raw[1].toInt() and 0xFF
                if (a == 10 || a == 127) return true
                if (a == 192 && b == 168) return true
                if (a == 172 && b in 16..31) return true
                if (a == 169 && b == 254) return true
                return false
            }
            if (raw.size == 16) {
                val first = raw[0].toInt() and 0xFF
                // Unique Local IPv6 (fc00::/7) or link-local fe80::/10
                if ((first and 0xFE) == 0xFC) return true
            }
            return false
        }

        fun isLanOrLoopbackHost(host: String): Boolean {
            val h = host.lowercase(Locale.ROOT).trim('[', ']')
            if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".local") ||
                h.endsWith(".home.arpa") || h.endsWith(".lan")
            ) return true
            val parts = h.split('.')
            if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
                val a = parts[0].toInt()
                val b = parts[1].toInt()
                if (a == 10 || a == 127) return true
                if (a == 192 && b == 168) return true
                if (a == 172 && b in 16..31) return true
                if (a == 169 && b == 254) return true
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
        val authorized = gate.authorizeAndResolve(request)
        val outBytes = authorized.sanitizedBody?.toByteArray(Charsets.UTF_8)?.size ?: 0
        val resp = if (transport is ResolvedHttpTransport) {
            transport.send(request, authorized.sanitizedBody, authorized.resolvedLanAddress)
        } else {
            transport.send(request, authorized.sanitizedBody)
        }
        val inBytes = resp.body.toByteArray(Charsets.UTF_8).size
        gate.recordSuccess(request, outBytes, inBytes, resp.statusCode)
        return resp
    }
}
