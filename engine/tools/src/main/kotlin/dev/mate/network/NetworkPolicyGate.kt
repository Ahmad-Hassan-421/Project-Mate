package dev.mate.network

import dev.mate.tools.JsonCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class NetworkMode { OFFLINE_ONLY, LOCAL_LAN_ONLY, ALLOWLISTED_CONNECTORS }

class NetworkBlockedException(message: String) : SecurityException(message)
class NetworkBlockedByPrivacyException : SecurityException("Privacy Mode blocks connector requests.")

data class NetworkPolicyConfig(
    val mode: NetworkMode = NetworkMode.OFFLINE_ONLY,
    val privacyMode: Boolean = false,
    val allowlistedHosts: Set<String> = emptySet(),
    val sensitiveTerms: Set<String> = emptySet(),
    val privatePortsByHost: Map<String, Set<Int>> = emptyMap()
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
    val timeoutMs: Int = 12_000,
    val requiredHttpsHost: String? = null,
    val maxRequestBytes: Int = 256 * 1024,
    val maxResponseBytes: Int = 1024 * 1024,
    val readRetries: Int = 0,
    val authorizationCheck: (() -> Boolean)? = null
)

data class HttpResponseSpec(val statusCode: Int, val body: String)

data class AuthorizedRequest(
    val sanitizedBody: String?,
    val resolvedAddress: InetAddress,
    val isLan: Boolean,
    val sensitiveTerms: Set<String> = emptySet()
) {
    val resolvedLanAddress get() = resolvedAddress.takeIf { isLan }
}

fun interface HttpTransport {
    suspend fun send(request: HttpRequestSpec, sanitizedBody: String?): HttpResponseSpec
}

interface ResolvedHttpTransport : HttpTransport {
    override suspend fun send(request: HttpRequestSpec, sanitizedBody: String?): HttpResponseSpec =
        throw NetworkBlockedException("The transport requires a validated address.")

    suspend fun sendResolved(
        request: HttpRequestSpec,
        authorized: AuthorizedRequest,
        checkPolicy: () -> Unit
    ): HttpResponseSpec
}

object OutboundPayloadSanitizer {
    private val phoneRegex = Regex("(?<!\\w)\\+?\\d[\\d ()-]{6,18}\\d(?!\\w)")
    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

    fun sanitize(payload: String, extraSensitiveTerms: Set<String> = emptySet(), allowSensitive: Boolean = false): String {
        if (allowSensitive || payload.isBlank()) return payload
        fun redact(text: String): String {
            var output = text.replace(emailRegex, "[REDACTED_EMAIL]").replace(phoneRegex, "[REDACTED_PHONE]")
            for (term in extraSensitiveTerms) {
                val clean = term.trim()
                if (clean.length >= 3) output = output.replace(clean, "[REDACTED_PRIVATE]", ignoreCase = true)
            }
            return output
        }
        fun redactValue(value: Any?): Any? = when (value) {
            is String -> redact(value)
            is Map<*, *> -> value.mapValues { (_, item) -> redactValue(item) }
            is List<*> -> value.map(::redactValue)
            else -> value
        }
        val content = payload.trim()
        val structured: Any? = when {
            content.startsWith('{') && content.endsWith('}') -> JsonCodec.parseObject(content).getOrNull()
            content.startsWith('[') && content.endsWith(']') -> JsonCodec.parseArray(content).getOrNull()
            else -> null
        }
        return if (structured == null) redact(payload) else JsonCodec.encode(redactValue(structured))
    }
}

class NetworkPolicyGate(
    private val configProvider: () -> NetworkPolicyConfig,
    private val auditLogger: suspend (NetworkAuditRecord) -> Unit = {},
    private val dnsResolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }
) {
    private data class Destination(val host: String, val port: Int, val isLan: Boolean)

    fun canAttempt(url: String): Boolean = runCatching {
        destination(HttpRequestSpec(url), configProvider())
    }.isSuccess

    suspend fun authorizeAndSanitize(request: HttpRequestSpec): String? =
        authorizeAndResolve(request).sanitizedBody

    suspend fun authorizeAndResolve(request: HttpRequestSpec): AuthorizedRequest {
        try {
            val cfg = configProvider()
            val target = destination(request, cfg)
            validateRequest(request)
            val addresses = try {
                runInterruptible(Dispatchers.IO) { dnsResolver(target.host) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw NetworkBlockedException("The connector's destination could not be resolved.")
            }
            if (addresses.isEmpty() || addresses.any { !validAddress(it, target.isLan) }) {
                throw NetworkBlockedException("DNS rebinding protection rejected the resolved address.")
            }

            val body = request.body?.let {
                OutboundPayloadSanitizer.sanitize(it, cfg.sensitiveTerms, request.allowSensitivePayload)
            }
            if (body.utf8Size() > request.maxRequestBytes) {
                throw NetworkBlockedException("Connector request exceeds its size limit.")
            }
            return AuthorizedRequest(body, addresses.first(), target.isLan, cfg.sensitiveTerms.toSet()).also { recheck(request, it) }
        } catch (failure: SecurityException) {
            audit(request, false, failure.message ?: "Connector request blocked.")
            throw failure
        }
    }

    fun recheck(request: HttpRequestSpec, authorized: AuthorizedRequest) {
        val config = configProvider()
        val target = destination(request, config)
        if (target.isLan != authorized.isLan || !validAddress(authorized.resolvedAddress, target.isLan)) {
            throw NetworkBlockedException("The connector's destination changed while preparing the request.")
        }
        if (request.body != null && !request.allowSensitivePayload && !authorized.sensitiveTerms.containsAll(config.sensitiveTerms)) {
            throw NetworkBlockedException("The privacy context changed while preparing the request.")
        }
    }

    private fun destination(request: HttpRequestSpec, cfg: NetworkPolicyConfig): Destination {
        if (cfg.privacyMode) throw NetworkBlockedByPrivacyException()
        if (cfg.mode == NetworkMode.OFFLINE_ONLY) throw NetworkBlockedException("Offline Mode blocks connector requests.")
        if (request.authorizationCheck?.invoke() == false)
            throw NetworkBlockedException("Connector consent or access is unavailable.")
        val uri = parseHttpUri(request.url)
        val scheme = uri.scheme.lowercase(Locale.ROOT)
        val host = uri.host.lowercase(Locale.ROOT).trim('[', ']')
        val port = if (uri.port == -1) if (scheme == "https") 443 else 80 else uri.port
        val lan = isLanOrLoopbackHost(host)
        val explicitlyAllowed = cfg.allowlistedHosts.any { it.equals(host, ignoreCase = true) }
        if (request.requiredHttpsHost != null &&
            (cfg.mode != NetworkMode.ALLOWLISTED_CONNECTORS || !explicitlyAllowed || lan ||
                host != request.requiredHttpsHost.lowercase(Locale.ROOT) || scheme != "https" || port != 443)) {
            throw NetworkBlockedException("This connector requires its exact allowlisted HTTPS origin.")
        }
        if (lan) {
            if (port !in defaultLanPorts && port !in cfg.privatePortsByHost[host].orEmpty()) {
                throw NetworkBlockedException("The LAN destination port is outside the configured ports.")
            }
        } else if (cfg.mode != NetworkMode.ALLOWLISTED_CONNECTORS || !explicitlyAllowed || scheme != "https" || port != 443) {
            throw NetworkBlockedException("The destination is outside Mate's allowed network origins.")
        }
        if (scheme != "https" && request.headers.keys.any { it.lowercase(Locale.ROOT) in credentialHeaders }) {
            throw NetworkBlockedException("Connector credentials require HTTPS.")
        }
        return Destination(host, port, lan)
    }

    private fun validateRequest(request: HttpRequestSpec) {
        if (request.method.uppercase(Locale.ROOT) !in supportedMethods ||
            (request.body != null && request.method.uppercase(Locale.ROOT) in setOf("GET", "HEAD"))) {
            throw NetworkBlockedException("Unsupported HTTP request method or body.")
        }
        if (request.maxRequestBytes !in 1..4 * 1024 * 1024 || request.maxResponseBytes !in 1..8 * 1024 * 1024 ||
            request.body.orEmpty().length > request.maxRequestBytes || request.body.utf8Size() > request.maxRequestBytes) {
            throw NetworkBlockedException("Connector request exceeds its size limit.")
        }
        val names = request.headers.keys.map { it.lowercase(Locale.ROOT) }
        if (names.size != names.distinct().size || names.any { it in transportHeaders } ||
            request.headers.size > 32 || request.headers.entries.any { (name, value) ->
                !headerName.matches(name) || value.length > 4096 || value.any { it.code !in 32..126 }
            }) {
            throw NetworkBlockedException("Invalid connector headers.")
        }
    }

    suspend fun recordSuccess(request: HttpRequestSpec, bytesOut: Int, bytesIn: Int, statusCode: Int) {
        audit(request, true, "HTTP $statusCode", bytesOut, bytesIn)
    }

    fun filterResponseCredentials(request: HttpRequestSpec, response: HttpResponseSpec): HttpResponseSpec {
        for ((name, value) in request.headers) {
            if (name.lowercase(Locale.ROOT) !in credentialHeaders || value.isBlank()) continue
            val token = if (name.equals("authorization", true)) value.substringAfter(' ', "") else ""
            if (value in response.body || token.isNotBlank() && token in response.body) {
                return response.copy(body = "")
            }
        }
        return response
    }

    private suspend fun audit(request: HttpRequestSpec, allowed: Boolean, reason: String, bytesOut: Int = 0, bytesIn: Int = 0) {
        val origin = runCatching { parseHttpUri(request.url) }.getOrNull()
        val host = origin?.host.orEmpty()
        val originLabel = origin?.let { "${it.scheme}://${it.rawAuthority}" }.orEmpty()
        auditLogger(NetworkAuditRecord(host, originLabel, request.method.take(12), bytesOut, bytesIn,
            request.toolId.take(100), allowed = allowed, reason = reason))
    }

    companion object {
        private val defaultLanPorts = setOf(80, 443, 8080, 11434, 20128)
        private val supportedMethods = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")
        private val credentialHeaders = setOf("authorization", "proxy-authorization", "cookie", "x-api-key", "x-goog-api-key")
        private val credentialParameters = setOf("key", "apikey", "api_key", "access_token", "token", "password", "secret")
        private val transportHeaders = setOf("host", "connection", "content-length", "transfer-encoding",
            "upgrade", "accept-encoding", "proxy-authorization", "expect", "trailer")
        private val headerName = Regex("[A-Za-z0-9!#%&'*+.^_`|~-]{1,64}")

        internal fun parseHttpUri(url: String): URI {
            val uri = runCatching { URI(url.trim()) }.getOrNull()
            if (uri?.host.isNullOrBlank() || uri == null || !uri.isAbsolute || uri.isOpaque ||
                uri.scheme.lowercase(Locale.ROOT) !in setOf("http", "https") || uri.rawUserInfo != null ||
                uri.rawFragment != null || uri.host.endsWith('.') || '%' in uri.rawAuthority ||
                uri.port !in -1..65535 || uri.port == 0 || url.length > 4096) {
                throw NetworkBlockedException("Invalid connector destination.")
            }
            if (uri.query.orEmpty().split('&').any { it.substringBefore('=').lowercase(Locale.ROOT) in credentialParameters }) {
                throw NetworkBlockedException("Connector credentials belong in HTTPS headers.")
            }
            return uri
        }

        fun extractHost(url: String): String? = runCatching {
            parseHttpUri(url).host.lowercase(Locale.ROOT)
        }.getOrNull()

        fun isNumericIpHost(host: String): Boolean {
            val clean = host.trim('[', ']')
            val parts = clean.split('.')
            return ':' in clean || (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 })
        }

        fun isPrivateOrLoopbackAddress(address: InetAddress): Boolean {
            if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) return true
            val raw = address.address
            return raw.size == 16 && (raw[0].toInt() and 0xFE) == 0xFC
        }

        private fun validAddress(address: InetAddress, expectLan: Boolean): Boolean {
            if (address.isAnyLocalAddress || address.isMulticastAddress) return false
            if (expectLan) return isPrivateOrLoopbackAddress(address)
            if (isPrivateOrLoopbackAddress(address)) return false
            val raw = address.address
            val first = raw[0].toInt() and 0xFF
            val second = raw[1].toInt() and 0xFF
            val third = raw[2].toInt() and 0xFF
            val fourth = raw[3].toInt() and 0xFF
            if (raw.size == 16) return first in 0x20..0x3F &&
                !(first == 0x20 && second == 1 && third == 0x0D && fourth == 0xB8)
            return first in 1..223 && !(first == 100 && second in 64..127) &&
                !(first == 198 && (second in 18..19 || second == 51 && third == 100)) &&
                !(first == 192 && (second == 0 && third in setOf(0, 2) || second == 88 && third == 99)) &&
                !(first == 203 && second == 0 && third == 113)
        }

        fun isLanOrLoopbackHost(host: String): Boolean {
            val name = host.lowercase(Locale.ROOT).trim('[', ']')
            if (name == "localhost" || name.endsWith(".local") || name.endsWith(".home.arpa") || name.endsWith(".lan")) return true
            return isNumericIpHost(name) && runCatching {
                isPrivateOrLoopbackAddress(InetAddress.getByName(name))
            }.getOrDefault(false)
        }
    }
}

private fun String?.utf8Size(): Int = this?.toByteArray(Charsets.UTF_8)?.size ?: 0

class SafeHttpClient(
    val gate: NetworkPolicyGate,
    private val transport: HttpTransport = BoundHttpTransport(),
    private val requestsPerMinute: Int = 60
) {
    private val active = ConcurrentHashMap<Deferred<HttpResponseSpec>, String>()
    private val requestTimes = ArrayDeque<Long>()
    private val inFlight = Semaphore(4)

    fun cancelActiveRequests(toolId: String? = null) {
        active.forEach { (operation, owner) ->
            if (toolId == null || owner == toolId) operation.cancel(CancellationException("Connector request cancelled."))
        }
    }

    suspend fun execute(request: HttpRequestSpec): HttpResponseSpec = coroutineScope {
        val operation = async(start = CoroutineStart.LAZY) {
            val timeout = request.timeoutMs.coerceIn(1000, 60_000)
            withTimeout(timeout.toLong()) {
                try {
                    inFlight.withPermit { executeOnce(request.copy(timeoutMs = timeout)) }
                } catch (failure: java.io.IOException) {
                    val readOnly = request.method.equals("GET", true) || request.method.equals("HEAD", true)
                    if (request.readRetries <= 0 || !readOnly ||
                        (failure !is ConnectException && failure !is SocketTimeoutException)) throw failure
                    inFlight.withPermit { executeOnce(request.copy(timeoutMs = timeout)) }
                }
            }
        }
        active[operation] = request.toolId
        try {
            operation.await()
        } finally {
            active.remove(operation)
        }
    }

    private suspend fun executeOnce(request: HttpRequestSpec): HttpResponseSpec {
        val authorized = gate.authorizeAndResolve(request)
        reserveRequest()
        gate.recheck(request, authorized)
        val response = if (transport is ResolvedHttpTransport) {
            transport.sendResolved(request, authorized) { gate.recheck(request, authorized) }
        } else {
            transport.send(request, authorized.sanitizedBody)
        }
        val bytesIn = response.body.utf8Size()
        if (bytesIn > request.maxResponseBytes) throw NetworkBlockedException("Connector response exceeds its size limit.")
        if (response.statusCode in 300..399) throw NetworkBlockedException("Connector redirects are disabled.")
        gate.recheck(request, authorized)
        gate.recordSuccess(request, authorized.sanitizedBody.utf8Size(), bytesIn, response.statusCode)
        return gate.filterResponseCredentials(request, response)
    }

    private fun reserveRequest() = synchronized(requestTimes) {
        val now = System.nanoTime()
        while (requestTimes.isNotEmpty() && now - requestTimes.first() >= 60_000_000_000L) requestTimes.removeFirst()
        if (requestTimes.size >= requestsPerMinute.coerceIn(1, 120)) {
            throw NetworkBlockedException("Mate's connector request limit has been reached.")
        }
        requestTimes.addLast(now)
    }
}
