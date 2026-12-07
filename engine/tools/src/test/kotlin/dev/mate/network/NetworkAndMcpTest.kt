package dev.mate.network

import dev.mate.tools.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

class NetworkAndMcpTest {
    private val publicAddress = InetAddress.getByAddress(byteArrayOf(93, 8, 1, 10))
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    @Test
    fun offlineModeBlocksAllCallsAndLocalLanRejectsPublicHosts() = runBlocking {
        var currentCfg = NetworkPolicyConfig(mode = NetworkMode.OFFLINE_ONLY)
        val audits = mutableListOf<NetworkAuditRecord>()
        var transportCalls = 0
        val fakeTransport = object : HttpTransport {
            override suspend fun send(request: HttpRequestSpec, sanitizedBody: String?): HttpResponseSpec {
                transportCalls++
                return HttpResponseSpec(200, "ok:$sanitizedBody")
            }
        }

        val gate = NetworkPolicyGate({ currentCfg }, { audits += it }) { host ->
            listOf(if (host == "192.168.1.50") InetAddress.getByName(host) else publicAddress)
        }
        val client = SafeHttpClient(gate, fakeTransport)

        // 1. OFFLINE_ONLY blocks even localhost
        try {
            client.execute(HttpRequestSpec("http://127.0.0.1:11434/api/tags", toolId = "test"))
            fail("Expected NetworkBlockedException")
        } catch (_: NetworkBlockedException) {}
        assertEquals(0, transportCalls)

        // 2. LOCAL_LAN_ONLY allows 192.168.x.x & localhost, rejects public hosts
        currentCfg = NetworkPolicyConfig(mode = NetworkMode.LOCAL_LAN_ONLY)
        val lanResp = client.execute(HttpRequestSpec("http://192.168.1.50:11434/v1/models", toolId = "test"))
        assertEquals(200, lanResp.statusCode)
        assertEquals(1, transportCalls)

        try {
            client.execute(HttpRequestSpec("https://api.example.com/v1/chat", toolId = "test"))
            fail("Expected NetworkBlockedException for public host in LOCAL_LAN_ONLY")
        } catch (_: NetworkBlockedException) {}
        assertEquals(1, transportCalls)

        // 3. ALLOWLISTED_CONNECTORS permits explicit host and rejects unlisted host
        currentCfg = NetworkPolicyConfig(
            mode = NetworkMode.ALLOWLISTED_CONNECTORS,
            allowlistedHosts = setOf("mcp.trusted.local.test")
        )
        val allowedResp = client.execute(HttpRequestSpec("https://mcp.trusted.local.test/rpc", toolId = "test"))
        assertEquals(200, allowedResp.statusCode)
        try {
            client.execute(HttpRequestSpec("https://evil.example.org/steal", toolId = "test"))
            fail("Expected NetworkBlockedException for unallowlisted host")
        } catch (_: NetworkBlockedException) {}
        assertTrue(audits.any { !it.allowed })
    }

    @Test
    fun privacyModeKillsAllEgressAndScrubberRedactsPii() = runBlocking {
        var sentBody: String? = null
        var cfg = NetworkPolicyConfig(
            mode = NetworkMode.ALLOWLISTED_CONNECTORS,
            privacyMode = true,
            allowlistedHosts = setOf("api.example.com"),
            sensitiveTerms = setOf("GateCode4412", "Mama G")
        )
        val transport = object : HttpTransport {
            override suspend fun send(request: HttpRequestSpec, sanitizedBody: String?): HttpResponseSpec {
                sentBody = sanitizedBody
                return HttpResponseSpec(200, """{"ok":true}""")
            }
        }
        val client = SafeHttpClient(NetworkPolicyGate({ cfg }, {}) { listOf(publicAddress) }, transport)

        // Privacy Mode unconditionally blocks even allowlisted hosts
        try {
            client.execute(HttpRequestSpec("https://api.example.com/hook", method = "POST", body = "hi", toolId = "net.webhook"))
            fail("Expected NetworkBlockedByPrivacyException")
        } catch (_: NetworkBlockedByPrivacyException) {}

        // Turn Privacy Mode OFF -> PII scrubber masks phone, email, and sensitive terms
        cfg = cfg.copy(privacyMode = false)
        client.execute(
            HttpRequestSpec(
                url = "https://api.example.com/hook",
                method = "POST",
                body = "Call Mama G at +92 300 1234567 or mail user@example.com with GateCode4412",
                toolId = "net.webhook"
            )
        )
        assertNotNull(sentBody)
        assertFalse(sentBody!!.contains("300 1234567"))
        assertFalse(sentBody!!.contains("user@example.com"))
        assertFalse(sentBody!!.contains("GateCode4412"))
        assertFalse(sentBody!!.contains("Mama G"))
        assertTrue(sentBody!!.contains("[REDACTED_PHONE]"))
        assertTrue(sentBody!!.contains("[REDACTED_EMAIL]"))
        assertTrue(sentBody!!.contains("[REDACTED_PRIVATE]"))
    }

    @Test
    fun mcpDiscoveryRegistersAndUnregistersDynamicToolsWithProperRiskTiers() = runBlocking {
        val cfg = NetworkPolicyConfig(mode = NetworkMode.LOCAL_LAN_ONLY)
        val transport = object : HttpTransport {
            override suspend fun send(request: HttpRequestSpec, sanitizedBody: String?): HttpResponseSpec {
                return if (sanitizedBody!!.contains("tools/list")) {
                    HttpResponseSpec(
                        200,
                        """{"jsonrpc":"2.0","id":"list-1","result":{"tools":[{"name":"search_docs","description":"Search local docs","annotations":{"readOnlyHint":true}},{"name":"delete_file","description":"Delete file","annotations":{"destructiveHint":true}}]}}"""
                    )
                } else {
                    HttpResponseSpec(200, """{"jsonrpc":"2.0","result":{"content":[{"type":"text","text":"MCP result ok"}],"isError":false}}""")
                }
            }
        }
        val registry = ToolRegistry()
        val client = SafeHttpClient(NetworkPolicyGate({ cfg }), transport)
        val connectors = ConnectorRegistry(client, registry)

        val discovered = connectors.connectMcpServer("localbox", "http://192.168.1.20:8080/mcp").getOrThrow()
        assertEquals(2, discovered.size)

        val searchTool = registry.get("mcp.localbox.search_docs")!!
        val deleteTool = registry.get("mcp.localbox.delete_file")!!
        assertEquals(RiskTier.T2, searchTool.riskTier)
        assertEquals(RiskTier.T3, deleteTool.riskTier)
        assertTrue(searchTool.requiresNetwork)

        val execRes = searchTool.execute(
            ToolParams.of("query" to "mate"),
            ToolExecutionContext("t", "r", "dev.mate.assistant", false, false, false, allowNetwork = true)
        )
        assertTrue(execRes.success)
        assertEquals("MCP result ok", execRes.output)

        val removed = connectors.disconnectMcpServer("localbox")
        assertEquals(2, removed)
        assertNull(registry.get("mcp.localbox.search_docs"))
        assertNull(registry.get("mcp.localbox.delete_file"))
    }

    @Test
    fun dnsRebindingBlockedAndOfflineModeZeroDnsCallsAndLoopbackPlainHttpWorks() = runBlocking {
        var dnsCalls = 0
        var mode = NetworkMode.OFFLINE_ONLY
        val fakeDns: (String) -> List<java.net.InetAddress> = { host ->
            dnsCalls++
            when (host) {
                "rebinding.local" -> listOf(java.net.InetAddress.getByAddress(byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34)))
                "ok.local" -> listOf(java.net.InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1.toByte(), 42)))
                else -> listOf(java.net.InetAddress.getByName(host))
            }
        }
        val gate = NetworkPolicyGate(
            configProvider = { NetworkPolicyConfig(mode = mode, privacyMode = false) },
            dnsResolver = fakeDns
        )

        // 1. OFFLINE_ONLY performs zero DNS lookups
        try {
            gate.authorizeAndResolve(HttpRequestSpec("http://ok.local:11434/v1/models"))
            fail("Expected OFFLINE_ONLY block")
        } catch (_: NetworkBlockedException) {}
        assertEquals(0, dnsCalls)

        // 2. DNS rebinding (.local resolving to public IP) must be blocked in LOCAL_LAN_ONLY
        mode = NetworkMode.LOCAL_LAN_ONLY
        try {
            gate.authorizeAndResolve(HttpRequestSpec("http://rebinding.local:11434/v1/models"))
            fail("Expected DNS rebinding block")
        } catch (e: NetworkBlockedException) {
            assertTrue(e.message!!.contains("DNS rebinding"))
        }
        assertEquals(1, dnsCalls)

        // 3. Private resolved IP passes cleanly
        val authorized = gate.authorizeAndResolve(HttpRequestSpec("http://ok.local:11434/v1/models"))
        assertNotNull(authorized.resolvedLanAddress)

        // 4. A verified local socket works through the production transport.
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val serverThread = Thread {
                server.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val body = """{"data":[{"id":"llama3.2"}]}"""
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    sock.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                    sock.getOutputStream().flush()
                }
            }
            serverThread.start()

            val liveGate = NetworkPolicyGate(
                configProvider = {
                    NetworkPolicyConfig(mode = NetworkMode.LOCAL_LAN_ONLY, privatePortsByHost = mapOf("127.0.0.1" to setOf(port)))
                }
            )
            val provider = RemoteLlmProvider(
                endpointUrlProvider = { "http://127.0.0.1:$port/v1" },
                apiKeyProvider = { "" },
                modelNameProvider = { "llama3.2" },
                httpClient = SafeHttpClient(liveGate)
            )
            assertEquals("http://127.0.0.1:$port/v1/models", provider.modelsHealthUrl())
            assertEquals("http://127.0.0.1:$port/v1/chat/completions", provider.chatCompletionsUrl())
            val health = provider.testConnection()
            assertTrue(health.ok)
            assertEquals("LAN LLM Active", health.statusLabel)
            assertEquals(1, health.modelCount)
            serverThread.join(2000)
        }
    }

    @Test
    fun exactOriginRejectsUnexpectedSchemePortAndPrivateDnsBeforeTransport() = runBlocking {
        var address = publicAddress
        var sent = 0
        var lookups = 0
        val audit = mutableListOf<NetworkAuditRecord>()
        val gate = NetworkPolicyGate(
            { NetworkPolicyConfig(NetworkMode.ALLOWLISTED_CONNECTORS, allowlistedHosts = setOf("api.mate.test")) },
            { audit += it },
            { lookups++; listOf(address) }
        )
        val client = SafeHttpClient(gate, HttpTransport { _, _ -> sent++; HttpResponseSpec(200, "ok") })
        val request = HttpRequestSpec("https://api.mate.test/example", requiredHttpsHost = "api.mate.test")
        val rejected = listOf(
            "http://api.mate.test/example",
            "https://api.mate.test:444/example",
            "https://other.mate.test/example",
            "https://fixture-credential@api.mate.test/example",
            "https://api.mate.test/example?api_key=fixture-credential"
        )
        for (url in rejected) {
            assertTrue(runCatching { client.execute(request.copy(url = url)) }.exceptionOrNull() is NetworkBlockedException)
        }
        assertEquals(0, lookups)
        assertFalse(audit.any { "fixture-credential" in it.toString() })
        address = loopback
        assertTrue(runCatching { client.execute(request) }.exceptionOrNull() is NetworkBlockedException)
        assertEquals(0, sent)
        address = publicAddress
        assertEquals(200, client.execute(request).statusCode)
        assertEquals("https://api.mate.test", audit.last().url)
        assertEquals(1, sent)
    }

    @Test
    fun hostnameIsBoundToTheValidatedLanAddressAndRedirectsAreRejected() = runBlocking {
        val response = "HTTP/1.1 302 Found\r\nLocation: https://other.mate.test/\r\nContent-Length: 0\r\n\r\n"
        withLanResponse(response) { client, url ->
            val failure = runCatching { client.execute(HttpRequestSpec(url)) }.exceptionOrNull()
            assertTrue(failure is NetworkBlockedException)
            assertTrue(failure!!.message.orEmpty().contains("redirects"))
        }
    }

    @Test
    fun oversizedResponsesAndCleartextCredentialsAreRejected() = runBlocking {
        val response = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\n12345\r\n0\r\n\r\n"
        withLanResponse(response) { client, url ->
            val failure = runCatching { client.execute(HttpRequestSpec(url, maxResponseBytes = 4)) }.exceptionOrNull()
            assertTrue(failure is NetworkBlockedException)
        }
        val gate = NetworkPolicyGate(
            { NetworkPolicyConfig(NetworkMode.LOCAL_LAN_ONLY) },
            dnsResolver = { error("Credential check must precede DNS") }
        )
        val result = runCatching {
            gate.authorizeAndResolve(HttpRequestSpec("http://127.0.0.1:8080", headers = mapOf("Authorization" to "Bearer fixture")))
        }.exceptionOrNull()
        assertTrue(result is NetworkBlockedException && result.message.orEmpty().contains("HTTPS"))
    }

    @Test
    fun privacyChangeCancelsAnActiveConnectorAndBlocksTheNextRequest() = runBlocking {
        var cfg = NetworkPolicyConfig(NetworkMode.LOCAL_LAN_ONLY)
        val entered = CompletableDeferred<Unit>()
        val gate = NetworkPolicyGate({ cfg })
        val client = SafeHttpClient(gate, HttpTransport { _, _ -> entered.complete(Unit); awaitCancellation() })
        val request = HttpRequestSpec("http://localhost:8080")
        val active = async { runCatching { client.execute(request) } }
        entered.await()
        cfg = cfg.copy(privacyMode = true)
        client.cancelActiveRequests()
        assertTrue(active.await().exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertTrue(runCatching { client.execute(request) }.exceptionOrNull() is NetworkBlockedByPrivacyException)
    }

    @Test
    fun cancellingAnActiveRequestClosesTheProductionSocket() = runBlocking {
        ServerSocket(0, 1, loopback).use { server ->
            server.soTimeout = 3000
            val arrived = CompletableDeferred<Unit>()
            val disconnected = CompletableDeferred<Int>()
            val worker = Thread {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 3000
                        val reader = socket.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        arrived.complete(Unit)
                        disconnected.complete(reader.read())
                    }
                } catch (failure: Exception) {
                    arrived.completeExceptionally(failure)
                    disconnected.completeExceptionally(failure)
                }
            }
            worker.start()
            val port = server.localPort
            val client = SafeHttpClient(NetworkPolicyGate({
                NetworkPolicyConfig(NetworkMode.LOCAL_LAN_ONLY, privatePortsByHost = mapOf("127.0.0.1" to setOf(port)))
            }))
            val result = async { runCatching { client.execute(HttpRequestSpec("http://127.0.0.1:$port")) } }
            withTimeout(3000) { arrived.await() }
            client.cancelActiveRequests()
            assertTrue(result.await().exceptionOrNull() is kotlinx.coroutines.CancellationException)
            assertEquals(-1, withTimeout(3000) { disconnected.await() })
            worker.join(3000)
        }
    }

    @Test
    fun onlyReadsCanRetryAndAttemptsConsumeTheRequestLimit() = runBlocking {
        var calls = 0
        val gate = NetworkPolicyGate({ NetworkPolicyConfig(NetworkMode.LOCAL_LAN_ONLY) })
        val client = SafeHttpClient(gate, HttpTransport { _, _ ->
            calls++
            if (calls != 3) throw SocketTimeoutException("Fixture")
            HttpResponseSpec(200, "ok")
        }, requestsPerMinute = 3)
        val request = HttpRequestSpec("http://localhost:8080", readRetries = 1)
        assertTrue(runCatching { client.execute(request.copy(method = "POST")) }.exceptionOrNull() is SocketTimeoutException)
        assertEquals(1, calls)
        assertEquals(200, client.execute(request).statusCode)
        assertEquals(3, calls)
        assertTrue(runCatching { client.execute(request) }.exceptionOrNull() is NetworkBlockedException)
        assertEquals(3, calls)
    }

    @Test
    fun aPolicyChangeImmediatelyBeforeWriteBlocksTheRequestBody() = runBlocking {
        var policy = NetworkPolicyConfig(NetworkMode.LOCAL_LAN_ONLY)
        var writes = 0
        val client = SafeHttpClient(NetworkPolicyGate({ policy }), object : ResolvedHttpTransport {
            override suspend fun sendResolved(
                request: HttpRequestSpec, authorized: AuthorizedRequest, checkPolicy: () -> Unit
            ): HttpResponseSpec {
                policy = policy.copy(privacyMode = true)
                checkPolicy()
                writes++
                return HttpResponseSpec(200, "unexpected")
            }
        })
        val request = HttpRequestSpec("http://localhost:8080", method = "POST", body = "Fixture")
        assertTrue(runCatching { client.execute(request) }.exceptionOrNull() is NetworkBlockedByPrivacyException)
        assertEquals(0, writes)
    }

    @Test
    fun requestBudgetAndEchoedCredentialsAreHandledWithoutExposingTheSecret() = runBlocking {
        var calls = 0
        val gate = NetworkPolicyGate(
            { NetworkPolicyConfig(NetworkMode.ALLOWLISTED_CONNECTORS, allowlistedHosts = setOf("api.mate.test")) },
            dnsResolver = { listOf(publicAddress) }
        )
        val client = SafeHttpClient(gate, HttpTransport { _, _ ->
            calls++
            HttpResponseSpec(200, "Fixture echo: secret-fixture-value")
        })
        val request = HttpRequestSpec(
            "https://api.mate.test", method = "POST", body = "abc", maxRequestBytes = 2,
            headers = mapOf("x-goog-api-key" to "secret-fixture-value")
        )
        assertTrue(runCatching { client.execute(request) }.exceptionOrNull() is NetworkBlockedException)
        assertEquals(0, calls)
        assertEquals("", client.execute(request.copy(maxRequestBytes = 3)).body)
        assertEquals(1, calls)
    }

    private suspend fun withLanResponse(response: String, use: suspend (SafeHttpClient, String) -> Unit) {
        ServerSocket(0, 1, loopback).use { server ->
            server.soTimeout = 3000
            val requestHost = CompletableDeferred<String?>()
            val worker = Thread {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 3000
                        val reader = socket.getInputStream().bufferedReader()
                        val lines = generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }.toList()
                        requestHost.complete(lines.firstOrNull { it.startsWith("Host:") })
                        socket.getOutputStream().write(response.toByteArray(Charsets.US_ASCII))
                    }
                } catch (failure: Exception) {
                    requestHost.completeExceptionally(failure)
                }
            }
            worker.start()
            val host = "fixture.local"
            val port = server.localPort
            val gate = NetworkPolicyGate({ NetworkPolicyConfig(
                NetworkMode.LOCAL_LAN_ONLY, privatePortsByHost = mapOf(host to setOf(port))
            ) }, dnsResolver = { listOf(loopback) })
            use(SafeHttpClient(gate), "http://$host:$port/fixture")
            assertEquals("Host: $host:$port", requestHost.await())
            worker.join(3000)
        }
    }
}
