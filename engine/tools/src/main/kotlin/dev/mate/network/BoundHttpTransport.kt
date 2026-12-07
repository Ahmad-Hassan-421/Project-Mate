package dev.mate.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Locale
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Connects directly to the validated address and authenticates TLS for the URL hostname. */
class BoundHttpTransport : ResolvedHttpTransport {
    override suspend fun sendResolved(
        request: HttpRequestSpec,
        authorized: AuthorizedRequest,
        checkPolicy: () -> Unit
    ): HttpResponseSpec = suspendCancellableCoroutine { continuation ->
        val connection = Socket()
        continuation.invokeOnCancellation { runCatching { connection.close() } }
        Dispatchers.IO.dispatch(continuation.context, Runnable {
            val response = runCatching {
                connection.use { exchange(it, request, authorized, checkPolicy) }
            }
            continuation.resumeWith(response)
        })
    }

    private fun exchange(
        connection: Socket,
        request: HttpRequestSpec,
        authorized: AuthorizedRequest,
        checkPolicy: () -> Unit
    ): HttpResponseSpec {
        val uri = NetworkPolicyGate.parseHttpUri(request.url)
        val tls = uri.scheme.equals("https", ignoreCase = true)
        val host = uri.host.trim('[', ']')
        val port = if (uri.port == -1) if (tls) 443 else 80 else uri.port
        if (!tls && !authorized.isLan) throw NetworkBlockedException("Cleartext requires an approved LAN destination.")
        checkPolicy()
        connection.soTimeout = request.timeoutMs
        connection.connect(InetSocketAddress(authorized.resolvedAddress, port), request.timeoutMs)
        if (connection.inetAddress != authorized.resolvedAddress) {
            throw NetworkBlockedException("Connected address differs from the validated address.")
        }
        if (!tls) return sendAndRead(connection, uri, request, authorized.sanitizedBody, checkPolicy)

        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        (factory.createSocket(connection, host, port, true) as SSLSocket).use { secure ->
            secure.soTimeout = request.timeoutMs
            secure.sslParameters = secure.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
                if (!NetworkPolicyGate.isNumericIpHost(host)) serverNames = listOf(SNIHostName(host))
            }
            secure.startHandshake()
            return sendAndRead(secure, uri, request, authorized.sanitizedBody, checkPolicy)
        }
    }

    private fun sendAndRead(
        socket: Socket,
        uri: URI,
        request: HttpRequestSpec,
        sanitizedBody: String?,
        checkPolicy: () -> Unit
    ): HttpResponseSpec {
        val method = request.method.uppercase(Locale.ROOT)
        val asciiUri = URI(uri.toASCIIString())
        val path = asciiUri.rawPath.orEmpty().ifEmpty { "/" }
        val query = asciiUri.rawQuery?.let { "?$it" }.orEmpty()
        val bytes = sanitizedBody?.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("$method $path$query HTTP/1.1\r\n")
            append("Host: ${uri.rawAuthority}\r\nConnection: close\r\nAccept-Encoding: identity\r\n")
            request.headers.forEach { (name, value) -> append("$name: $value\r\n") }
            if (bytes != null) {
                if (request.headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                    append("Content-Type: application/json; charset=utf-8\r\n")
                }
                append("Content-Length: ${bytes.size}\r\n")
            } else if (method in setOf("POST", "PUT", "PATCH")) {
                append("Content-Length: 0\r\n")
            }
            append("\r\n")
        }
        checkPolicy()
        val output = socket.getOutputStream()
        output.write(headers.toByteArray(Charsets.US_ASCII))
        if (bytes != null) {
            checkPolicy()
            output.write(bytes)
        }
        output.flush()
        return readResponse(BufferedInputStream(socket.getInputStream()), method, request.maxResponseBytes)
    }

    private fun readResponse(input: BufferedInputStream, method: String, limit: Int): HttpResponseSpec {
        val status = readLine(input)
        val code = status.split(' ', limit = 3).getOrNull(1)?.toIntOrNull()
        if (!status.startsWith("HTTP/1.") || code == null || code !in 200..599) {
            throw IOException("The connector returned an invalid HTTP status.")
        }
        if (code in 300..399) throw NetworkBlockedException("Connector redirects are disabled.")
        val headers = readHeaders(input)
        if (method == "HEAD" || code in setOf(204, 205, 304)) return HttpResponseSpec(code, "")

        val encoding = headers["content-encoding"]
        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
            throw IOException("The connector returned an unsupported response encoding.")
        }
        val transfer = headers["transfer-encoding"]
        val lengthText = headers["content-length"]
        if (transfer != null && (!transfer.equals("chunked", ignoreCase = true) || lengthText != null)) {
            throw IOException("The connector returned ambiguous response framing.")
        }
        val body = ByteArrayOutputStream(minOf(4096, limit))
        when {
            transfer != null -> readChunks(input, body, limit)
            lengthText != null -> {
                val length = lengthText.toLongOrNull()?.takeIf { it >= 0 }
                    ?: throw IOException("The connector returned an invalid response length.")
                if (length > limit) throw sizeError()
                readBytes(input, body, length.toInt(), exact = true)
            }
            else -> {
                readBytes(input, body, limit, exact = false)
                if (input.read() != -1) throw sizeError()
            }
        }
        return HttpResponseSpec(code, body.toString(Charsets.UTF_8.name()))
    }

    private fun readHeaders(input: BufferedInputStream): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        var total = 0
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) return headers
            total += line.length + 2
            val colon = line.indexOf(':')
            if (total > 16_384 || colon < 1 || line.first().isWhitespace()) {
                throw IOException("The connector returned invalid response headers.")
            }
            val name = line.substring(0, colon).lowercase(Locale.ROOT)
            val value = line.substring(colon + 1).trim()
            if (headers.put(name, value) != null && name in setOf("content-length", "transfer-encoding", "content-encoding")) {
                throw IOException("The connector returned ambiguous response headers.")
            }
        }
    }

    private fun readChunks(input: BufferedInputStream, body: ByteArrayOutputStream, limit: Int) {
        while (true) {
            val length = readLine(input).substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 }
                ?: throw IOException("The connector returned an invalid chunk length.")
            if (length == 0L) {
                readHeaders(input)
                return
            }
            if (length > limit - body.size()) throw sizeError()
            readBytes(input, body, length.toInt(), exact = true)
            if (readLine(input).isNotEmpty()) throw IOException("The connector returned an invalid chunk delimiter.")
        }
    }

    private fun readBytes(input: BufferedInputStream, target: ByteArrayOutputStream, count: Int, exact: Boolean) {
        var remaining = count
        val buffer = ByteArray(4096)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) {
                if (exact) throw EOFException("The connector ended the response early.")
                return
            }
            target.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun readLine(input: BufferedInputStream): String {
        val result = ByteArrayOutputStream(64)
        while (result.size() <= 8192) {
            val byte = input.read()
            if (byte == -1) throw EOFException("The connector ended the response early.")
            if (byte == '\r'.code && input.read() == '\n'.code) return result.toString(Charsets.US_ASCII.name())
            if (byte !in 32..126 && byte != '\t'.code) throw IOException("The connector returned an invalid HTTP line.")
            result.write(byte)
        }
        throw IOException("The connector returned an oversized HTTP line.")
    }

    private fun sizeError() = NetworkBlockedException("Connector response exceeds its size limit.")
}
