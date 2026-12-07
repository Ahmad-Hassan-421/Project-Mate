package dev.mate.assistant

import dev.mate.network.NetworkMode
import dev.mate.tools.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.time.LocalDate

internal enum class GeminiConnectionStatus(val label: String) {
    DISABLED("Disabled"), NOT_CONFIGURED("Not configured"), READY("Ready to test"), CONNECTING("Connecting"),
    VERIFIED("Connected and verified"), AUTHENTICATION("Authentication failed"), ACCESS_DENIED("API access denied"),
    MODEL_MISSING("Model unavailable"), CONFIGURATION("Unsupported model configuration"),
    QUOTA("Quota exceeded or rate limited"), PRIVACY("Blocked by Privacy Mode"), OFFLINE("Blocked by Offline Mode"),
    POLICY("Blocked by network policy"), KEY_UNAVAILABLE("Secure key unavailable"), LIMIT("Daily request limit reached"),
    FAILED("Connection failed")
}

internal class GeminiBrainManager(private val app: MateApp) {
    data class Check(val revision: Long, val status: GeminiConnectionStatus)

    private val prefs get() = app.preferences
    val usage by lazy {
        GeminiUsageLedger(prefs.geminiUsageSummary(), { LocalDate.now().toString() }, prefs::saveGeminiUsageSummary)
    }
    private val latest = MutableStateFlow<Check?>(null)
    val connection = latest.asStateFlow()
    private val active = MutableStateFlow(0)
    val activeRequests = active.asStateFlow()
    private val testLock = Mutex()

    fun status(observed: Check? = latest.value): GeminiConnectionStatus = when {
        prefs.privacyMode -> GeminiConnectionStatus.PRIVACY
        !prefs.geminiConsent -> GeminiConnectionStatus.DISABLED
        prefs.geminiOffline || app.network.currentMode() == NetworkMode.OFFLINE_ONLY -> GeminiConnectionStatus.OFFLINE
        prefs.geminiCredentialStatus == ApiKeyVault.Status.EMPTY -> GeminiConnectionStatus.NOT_CONFIGURED
        prefs.geminiCredentialStatus == ApiKeyVault.Status.UNAVAILABLE -> GeminiConnectionStatus.KEY_UNAVAILABLE
        !app.network.geminiPermitted() -> GeminiConnectionStatus.POLICY
        observed?.status == GeminiConnectionStatus.CONNECTING && observed.revision == app.network.policyRevision -> observed.status
        usage.attemptsToday() >= prefs.geminiDailyLimit -> GeminiConnectionStatus.LIMIT
        observed != null && observed.revision == app.network.policyRevision && observed.status != GeminiConnectionStatus.LIMIT -> observed.status
        else -> GeminiConnectionStatus.READY
    }

    fun observe(result: GeminiRequestEvidence) {
        if (prefs.privacyMode) return
        usage.native(result)
        val failure = result.failure ?: return
        if (failure in setOf(GeminiFailure.AUTHENTICATION, GeminiFailure.ACCESS_DENIED, GeminiFailure.MODEL_UNAVAILABLE,
                GeminiFailure.RATE_OR_QUOTA, GeminiFailure.USAGE_LIMIT)) {
            latest.value = Check(app.network.policyRevision, statusFor(failure))
        }
    }

    suspend fun testConnection() = withContext(Dispatchers.IO) {
        if (!app.network.geminiPermitted() || prefs.geminiCredentialStatus != ApiKeyVault.Status.STORED || !testLock.tryLock()) return@withContext
        val revision = app.network.policyRevision
        val connecting = Check(revision, GeminiConnectionStatus.CONNECTING)
        latest.value = connecting
        try {
            val tested = app.network.geminiClient.testConnection(prefs.geminiModel)
            if (revision != app.network.policyRevision || !app.network.geminiPermitted()) return@withContext
            val status = when (tested) {
                is GeminiConnectionCheck.Verified -> {
                    usage.verifiedConnection(System.currentTimeMillis())
                    GeminiConnectionStatus.VERIFIED
                }
                is GeminiConnectionCheck.Failed -> statusFor(tested.reason)
            }
            latest.value = Check(revision, status)
        } finally {
            if (latest.value === connecting) latest.value = null
            testLock.unlock()
        }
    }

    fun cancel() {
        app.network.cancelGeminiRequests()
        latest.value = null
    }

    suspend fun <T> trackRequest(block: suspend () -> T): T {
        active.update { it + 1 }
        return try { block() } finally { active.update { it - 1 } }
    }

    private fun statusFor(failure: GeminiFailure): GeminiConnectionStatus = when (failure) {
        GeminiFailure.AUTHENTICATION -> GeminiConnectionStatus.AUTHENTICATION
        GeminiFailure.ACCESS_DENIED -> GeminiConnectionStatus.ACCESS_DENIED
        GeminiFailure.MODEL_UNAVAILABLE -> GeminiConnectionStatus.MODEL_MISSING
        GeminiFailure.UNSUPPORTED_CONFIGURATION -> GeminiConnectionStatus.CONFIGURATION
        GeminiFailure.RATE_OR_QUOTA -> GeminiConnectionStatus.QUOTA
        GeminiFailure.KEY_MISSING -> GeminiConnectionStatus.NOT_CONFIGURED
        GeminiFailure.KEY_UNAVAILABLE -> GeminiConnectionStatus.KEY_UNAVAILABLE
        GeminiFailure.USAGE_LIMIT -> GeminiConnectionStatus.LIMIT
        GeminiFailure.NETWORK_BLOCKED -> GeminiConnectionStatus.POLICY
        else -> GeminiConnectionStatus.FAILED
    }
}
