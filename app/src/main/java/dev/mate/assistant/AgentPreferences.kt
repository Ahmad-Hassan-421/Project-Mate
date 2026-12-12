package dev.mate.assistant

import android.content.Context
import dev.mate.commands.VoiceTurnPolicy
import dev.mate.tools.GeminiModel
import dev.mate.tools.GeminiReasoningMode
import dev.mate.tools.GeminiUsageSummary
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class QuietGuardControl(val label: String, val enabledByDefault: Boolean) {
    SIM("SIM call screening", true),
    WHATSAPP("WhatsApp call handling", true),
    NOTIFICATIONS("Notification silencing", true),
    SMS_NOTICE("SMS notice", false),
    WHATSAPP_NOTICE("WhatsApp notice", false),
    RINGER("Device-wide ringer changes", false),
    DND("Do Not Disturb changes", false),
    RECORDS("Activity recording", true)
}

class AgentPreferences(context: Context) {
    private val store = context.getSharedPreferences("agent", Context.MODE_PRIVATE)
    private val credentialPreferences = context.getSharedPreferences("connector_credentials", Context.MODE_PRIVATE)
    private val credentialStorage = object : CredentialStorage {
        override fun get(name: String): String? = credentialPreferences.getString(name, null)
        override fun put(name: String, value: String?): Boolean =
            credentialPreferences.edit().putString(name, value).commit()
    }
    private val vault = ApiKeyVault(credentialStorage, AndroidCredentialCipher("mate_lan_api_key_v1"))
    private val geminiVault = ApiKeyVault(credentialStorage, AndroidCredentialCipher("mate_gemini_api_key_v1"))
    private val geminiCredential = "geminiApiKey"
    private val groqCredential = "groqApiKey"
    private val lanCredential = "remoteLlmApiKey"
    private val credentialLock = Any()
    private var legacyCleanupFailed = false

    init {
        val endpoint = store.getString("remoteLlmEndpoint", "").orEmpty()
        if (endpoint.isNotBlank() && lanOrigin(endpoint) == null && !store.edit().remove("remoteLlmEndpoint").commit()) {
            legacyCleanupFailed = true
        }
        store.getString(lanCredential, null)?.let { legacy ->
            vault.migrateLegacy(lanCredential, legacy)
            if (vault.status(lanCredential) == ApiKeyVault.Status.STORED) {
                credentialPreferences.edit().putString("lanCredentialOrigin", lanOrigin(remoteLlmEndpoint)).commit()
            }
            if (!store.edit().remove(lanCredential).commit()) legacyCleanupFailed = true
        }
    }

    @Volatile internal var onNetworkPolicyChanged: (() -> Unit)? = null
    val revision = MutableStateFlow(0)
    private fun notifyChanged() { revision.value = revision.value + 1 }
    internal fun quietGuardEnabled(control: QuietGuardControl): Boolean =
        store.getBoolean("quietGuard.${control.name}", control.enabledByDefault)
    internal fun setQuietGuardEnabled(control: QuietGuardControl, enabled: Boolean) {
        store.edit().putBoolean("quietGuard.${control.name}", enabled).apply()
        notifyChanged()
    }
    internal fun recordVoiceActivation(on: Boolean) { store.edit().putBoolean("voiceActivation", on).apply() }
    internal val lastActivationState get() = store.getBoolean("voiceActivation", false)
    var recognizer: String
        get() = store.getString("recognizer", "auto") ?: "auto"
        set(value) { store.edit().putString("recognizer", value).apply(); notifyChanged() }
    var showFloatingTranscript: Boolean
        get() = store.getBoolean("showFloatingTranscript", false)
        set(value) { store.edit().putBoolean("showFloatingTranscript", value).apply(); notifyChanged() }
    var listeningFeedback: String
        get() = store.getString("listeningFeedback", "silent") ?: "silent"
        set(value) { store.edit().putString("listeningFeedback", value).apply(); notifyChanged() }
    var pitch: Float
        get() = store.getFloat("pitch", 1f).coerceIn(.85f, 1.15f)
        set(value) { store.edit().putFloat("pitch", value.coerceIn(.85f, 1.15f)).apply(); notifyChanged() }
    var language: String
        get() = store.getString("language", "en-GB") ?: "en-GB"
        set(value) { store.edit().putString("language", value).apply(); notifyChanged() }
    var offlineVoice: Boolean
        get() = store.getBoolean("offlineVoice", true)
        set(value) { store.edit().putBoolean("offlineVoice", value).apply(); notifyChanged() }
    var ttsEngine: String
        get() = store.getString("ttsEngine", "sherpa") ?: "sherpa"
        set(value) { store.edit().putString("ttsEngine", value).apply(); notifyChanged() }
    var privacyMode: Boolean
        get() = store.getBoolean("privacyMode", false)
        set(value) {
            if (privacyMode == value) return
            store.edit().putBoolean("privacyMode", value).apply()
            onNetworkPolicyChanged?.invoke()
            notifyChanged()
        }
    internal fun consumeLegacyFastCommunicationFlag(): Boolean {
        val hadLegacy = store.getBoolean("fastCommunication", false)
        if (hadLegacy) {
            store.edit().remove("fastCommunication").apply()
            notifyChanged()
        }
        return hadLegacy
    }
    var approvalTimeoutMinutes: Int
        get() = store.getInt("approvalTimeoutMinutes", 15).coerceIn(1, 120)
        set(value) { store.edit().putInt("approvalTimeoutMinutes", value.coerceIn(1, 120)).apply(); notifyChanged() }
    var quietStartHour: Int
        get() = store.getInt("quietStartHour", 22).coerceIn(0, 23)
        set(value) { store.edit().putInt("quietStartHour", value.coerceIn(0, 23)).apply(); notifyChanged() }
    var quietEndHour: Int
        get() = store.getInt("quietEndHour", 7).coerceIn(0, 23)
        set(value) { store.edit().putInt("quietEndHour", value.coerceIn(0, 23)).apply(); notifyChanged() }
    var maxProactiveNudgesPerHour: Int
        get() = store.getInt("maxProactiveNudgesPerHour", 3).coerceIn(1, 12)
        set(value) { store.edit().putInt("maxProactiveNudgesPerHour", value.coerceIn(1, 12)).apply(); notifyChanged() }
    var networkMode: String
        get() = store.getString("networkMode", "OFFLINE_ONLY") ?: "OFFLINE_ONLY"
        set(value) {
            if (networkMode == value) return
            store.edit().putString("networkMode", value).apply()
            onNetworkPolicyChanged?.invoke()
            notifyChanged()
        }
    var allowlistedHostsRaw: String
        get() = store.getString("allowlistedHosts", "").orEmpty()
        set(value) {
            if (allowlistedHostsRaw == value) return
            store.edit().putString("allowlistedHosts", value).apply()
            onNetworkPolicyChanged?.invoke()
            notifyChanged()
        }
    var remoteLlmEndpoint: String
        get() = store.getString("remoteLlmEndpoint", "").orEmpty()
        set(value) = synchronized(credentialLock) {
            val endpoint = runCatching { java.net.URI(value.trim()) }.getOrNull()
            val safe = endpoint?.takeIf {
                it.host != null && it.rawAuthority?.contains('@') != true && it.rawUserInfo == null &&
                    it.rawFragment == null && it.rawQuery == null && it.scheme in setOf("https", "http")
            }?.toString().orEmpty()
            if (remoteLlmEndpoint == safe) return@synchronized
            store.edit().putString("remoteLlmEndpoint", safe).apply()
            onNetworkPolicyChanged?.invoke()
            notifyChanged()
        }
    var remoteLlmModel: String
        get() = store.getString("remoteLlmModel", "llama3.2") ?: "llama3.2"
        set(value) { store.edit().putString("remoteLlmModel", value).apply(); notifyChanged() }
    private fun lanOrigin(url: String): String? {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(java.util.Locale.ROOT) ?: return null
        val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT) ?: return null
        if (scheme !in setOf("https", "http") || uri.rawUserInfo != null || uri.rawQuery != null ||
            uri.rawFragment != null || uri.port !in -1..65535 || uri.port == 0) return null
        val port = uri.port.takeIf { it != -1 } ?: if (scheme == "https") 443 else 80
        return "$scheme://$host:$port"
    }

    internal val remoteLlmCredentialStatus: ApiKeyVault.Status
        get() = synchronized(credentialLock) {
            if (legacyCleanupFailed) return@synchronized ApiKeyVault.Status.UNAVAILABLE
            val status = vault.status(lanCredential)
            val origin = lanOrigin(remoteLlmEndpoint)
            if (status == ApiKeyVault.Status.STORED &&
                (origin == null || origin != credentialPreferences.getString("lanCredentialOrigin", null))) {
                ApiKeyVault.Status.UNAVAILABLE
            } else status
        }

    internal fun readRemoteLlmApiKey(requestUrl: String): String = synchronized(credentialLock) {
        try {
            if (remoteLlmCredentialStatus == ApiKeyVault.Status.EMPTY) return@synchronized ""
            val savedOrigin = credentialPreferences.getString("lanCredentialOrigin", null)
            if (savedOrigin == null || lanOrigin(requestUrl) != savedOrigin ||
                remoteLlmCredentialStatus == ApiKeyVault.Status.UNAVAILABLE) {
                throw CredentialUnavailable()
            }
            vault.read(lanCredential)
        } catch (error: CredentialUnavailable) {
            notifyChanged()
            throw error
        }
    }
    internal fun saveRemoteLlmApiKey(key: String): Boolean = synchronized(credentialLock) {
        if (legacyCleanupFailed) return@synchronized false
        val origin = lanOrigin(remoteLlmEndpoint)
        if (key.isNotBlank() && origin?.startsWith("https://") != true) return@synchronized false
        val saved = vault.set(lanCredential, key) && credentialPreferences.edit()
            .putString("lanCredentialOrigin", origin.takeUnless { key.isBlank() }).commit()
        if (!saved && vault.status(lanCredential) == ApiKeyVault.Status.STORED) vault.set(lanCredential, "")
        onNetworkPolicyChanged?.invoke()
        notifyChanged()
        saved
    }

    internal val geminiConsent get() = store.getBoolean("geminiConsentV1", false)
    internal val geminiFallbackEnabled get() = store.getBoolean("geminiFallback", false)
    internal val geminiLearningEnabled get() = store.getBoolean("geminiLearning", false)
    internal val geminiOffline get() = store.getBoolean("geminiOffline", false)
    internal val geminiModel get() = GeminiModel.entries.firstOrNull { it.name == store.getString("geminiModel", "") }
        ?: GeminiModel.HYDROGEN
    internal val geminiReasoning get() = GeminiReasoningMode.entries.firstOrNull { it.name == store.getString("geminiReasoning", "") }
        ?: GeminiReasoningMode.ADAPTIVE
    internal val geminiDailyLimit get() = store.getInt("geminiDailyLimit", 20).coerceIn(1, 100)
    internal val geminiCredentialStatus get() = geminiVault.status(geminiCredential)

    internal fun setGeminiConsent(value: Boolean) {
        if (geminiConsent == value) return
        store.edit().putBoolean("geminiConsentV1", value).apply()
        onNetworkPolicyChanged?.invoke()
        notifyChanged()
    }

    internal fun setGeminiFallback(value: Boolean) {
        store.edit().putBoolean("geminiFallback", value).apply()
        notifyChanged()
    }

    internal fun setGeminiLearning(value: Boolean) {
        store.edit().putBoolean("geminiLearning", value).apply()
        notifyChanged()
    }

    internal fun setGeminiOffline(value: Boolean) {
        if (geminiOffline == value) return
        store.edit().putBoolean("geminiOffline", value).apply()
        onNetworkPolicyChanged?.invoke()
        notifyChanged()
    }

    internal fun setGeminiModel(value: GeminiModel) {
        if (geminiModel == value) return
        store.edit().putString("geminiModel", value.name).apply()
        onNetworkPolicyChanged?.invoke()
        notifyChanged()
    }

    internal fun setGeminiReasoning(value: GeminiReasoningMode) {
        store.edit().putString("geminiReasoning", value.name).apply()
        notifyChanged()
    }

    internal fun setGeminiDailyLimit(value: Int) {
        store.edit().putInt("geminiDailyLimit", value.coerceIn(1, 100)).apply()
        notifyChanged()
    }

    internal fun geminiUsageSummary() = GeminiUsageSummary.decode(store.getString("geminiUsageV1", "").orEmpty())

    internal fun saveGeminiUsageSummary(summary: GeminiUsageSummary, durable: Boolean): Boolean {
        val editor = store.edit().putString("geminiUsageV1", summary.encode())
        if (durable) return editor.commit()
        editor.apply()
        return true
    }

    internal fun readGeminiApiKey(): String = try {
        geminiVault.read(geminiCredential)
    } catch (error: CredentialUnavailable) {
        notifyChanged()
        throw error
    }

    internal fun saveGeminiApiKey(key: String): Boolean {
        if (key.trim().let { it.length > 160 || it.any { ch -> ch.code !in 33..126 } }) return false
        val saved = geminiVault.set(geminiCredential, key)
        onNetworkPolicyChanged?.invoke()
        notifyChanged()
        return saved
    }
    var cloudSyncEnabled: Boolean
        get() = store.getBoolean("cloudSyncEnabled", false)
        set(value) {
            if (cloudSyncEnabled == value) return
            store.edit().putBoolean("cloudSyncEnabled", value).apply()
            onNetworkPolicyChanged?.invoke()
            notifyChanged()
        }
    var backendUrl: String
        get() = store.getString("backendUrl", DEFAULT_BACKEND_URL)?.ifBlank { DEFAULT_BACKEND_URL } ?: DEFAULT_BACKEND_URL
        set(value) {
            val clean = value.trim().trimEnd('/')
            if (backendUrl == clean) return
            store.edit().putString("backendUrl", clean).apply()
            onNetworkPolicyChanged?.invoke()
            notifyChanged()
        }

    companion object {
        const val DEFAULT_BACKEND_URL = "https://mate-agent-api.onrender.com"
    }
    var groqFailoverEnabled: Boolean
        get() = store.getBoolean("groqFailoverEnabled", true)
        set(value) { store.edit().putBoolean("groqFailoverEnabled", value).apply(); notifyChanged() }
    var groqModel: String
        get() = store.getString("groqModel", dev.mate.tools.GroqFailoverClient.DEFAULT_MODEL) ?: dev.mate.tools.GroqFailoverClient.DEFAULT_MODEL
        set(value) { store.edit().putString("groqModel", value.trim().ifEmpty { dev.mate.tools.GroqFailoverClient.DEFAULT_MODEL }).apply(); notifyChanged() }
    internal val groqCredentialStatus get() = geminiVault.status(groqCredential)
    internal fun readGroqApiKey(): String = try {
        geminiVault.read(groqCredential)
    } catch (error: CredentialUnavailable) {
        notifyChanged()
        throw error
    }
    internal fun saveGroqApiKey(key: String): Boolean {
        if (key.trim().let { it.length > 160 || it.any { ch -> ch.code !in 33..126 } }) return false
        val saved = geminiVault.set(groqCredential, key)
        onNetworkPolicyChanged?.invoke()
        notifyChanged()
        return saved
    }
    var remoteLlmTimeoutSec: Int
        get() = store.getInt("remoteLlmTimeoutSec", 15).coerceIn(5, 60)
        set(value) { store.edit().putInt("remoteLlmTimeoutSec", value.coerceIn(5, 60)).apply(); notifyChanged() }
    var mcpServersRaw: String
        get() = store.getString("mcpServersRaw", "").orEmpty()
        set(value) { store.edit().putString("mcpServersRaw", value).apply(); notifyChanged() }
    var defaultMessagingApp: String
        get() = store.getString("defaultMessagingApp", dev.mate.commands.CommunicationPolicy.whatsappPackage).orEmpty()
        set(value) { store.edit().putString("defaultMessagingApp", value).apply(); notifyChanged() }
    var contactMatchThreshold: Float
        get() = store.getFloat("contactMatchThreshold", .75f).coerceIn(.75f, 1f)
        set(value) { store.edit().putFloat("contactMatchThreshold", value.coerceIn(.75f, 1f)).apply(); notifyChanged() }
    var voiceDiagnostics: Boolean
        get() = store.getBoolean("voiceDiagnostics", false)
        set(value) { store.edit().putBoolean("voiceDiagnostics", value).apply(); notifyChanged() }
    var commandStartMs: Long
        get() = VoiceTurnPolicy.commandStart(store.getLong("commandStartMs", VoiceTurnPolicy.DEFAULT_COMMAND_START_MS))
        set(value) { store.edit().putLong("commandStartMs", VoiceTurnPolicy.commandStart(value)).apply(); notifyChanged() }

    internal var clarificationStartMs: Long
        get() = VoiceTurnPolicy.clarificationStart(store.getLong("clarificationStartMs", VoiceTurnPolicy.DEFAULT_CLARIFICATION_START_MS))
        set(value) { store.edit().putLong("clarificationStartMs", VoiceTurnPolicy.clarificationStart(value)).apply(); notifyChanged() }

    internal fun voiceStartWindow(awaitingClarification: Boolean): Long =
        VoiceTurnPolicy.window(commandStartMs, clarificationStartMs, awaitingClarification)
    var fuzzyEnabled: Boolean
        get() = store.getBoolean("fuzzyEnabled", true)
        set(value) { store.edit().putBoolean("fuzzyEnabled", value).apply(); notifyChanged() }
    var matchThreshold: Float
        get() = store.getFloat("matchThreshold", .75f).coerceIn(.75f, 1f)
        set(value) { store.edit().putFloat("matchThreshold", value.coerceIn(.75f, 1f)).apply(); notifyChanged() }
    var matchMargin: Float
        get() = store.getFloat("matchMargin", .10f).coerceIn(.05f, .30f)
        set(value) { store.edit().putFloat("matchMargin", value.coerceIn(.05f, .30f)).apply(); notifyChanged() }
    var clarifyAmbiguous: Boolean
        get() = store.getBoolean("clarifyAmbiguous", true)
        set(value) { store.edit().putBoolean("clarifyAmbiguous", value).apply(); notifyChanged() }
    var announceMatch: Boolean
        get() = store.getBoolean("announceMatch", true)
        set(value) { store.edit().putBoolean("announceMatch", value).apply(); notifyChanged() }
    var floatingExplorer: Boolean
        get() = store.getBoolean("floatingExplorer", false)
        set(value) { store.edit().putBoolean("floatingExplorer", value).apply(); notifyChanged() }
    var autoSubmit: Boolean
        get() = store.getBoolean("autoSubmit", true)
        set(value) { store.edit().putBoolean("autoSubmit", value).apply(); notifyChanged() }
    var silenceMs: Long
        get() = store.getLong("silenceMs", 1200).coerceIn(800, 3000)
        set(value) { store.edit().putLong("silenceMs", value.coerceIn(800, 3000)).apply(); notifyChanged() }
    var lines: Int
        get() = store.getInt("lines", 3).coerceIn(1, 10)
        set(value) { store.edit().putInt("lines", value.coerceIn(1, 10)).apply(); notifyChanged() }
    var speed: Float
        get() = store.getFloat("speechRateV2", 1f).coerceIn(.7f, 1.5f)
        set(value) { store.edit().putFloat("speechRateV2", value.coerceIn(.7f, 1.5f)).apply(); notifyChanged() }
    var voice: String
        get() = store.getString("voice", "").orEmpty()
        set(value) { store.edit().putString("voice", value).apply(); notifyChanged() }
    var screenshotFallback: Boolean
        get() = store.getBoolean("screenshotFallback", false)
        set(value) { store.edit().putBoolean("screenshotFallback", value).apply(); notifyChanged() }
    var browserFallback: Boolean
        get() = store.getBoolean("browserFallback", false)
        set(value) { store.edit().putBoolean("browserFallback", value).apply(); notifyChanged() }
    var agentPaused: Boolean
        get() = store.getBoolean("agentPaused", false)
        set(value) { store.edit().putBoolean("agentPaused", value).apply(); notifyChanged() }
    var defaultAutonomyTier: String
        get() = store.getString("defaultAutonomyTier", "T1") ?: "T1"
        set(value) { store.edit().putString("defaultAutonomyTier", value).apply(); notifyChanged() }
    var spendingAlertThreshold: Float
        get() = store.getFloat("spendingAlertThreshold", 0f)
        set(value) { store.edit().putFloat("spendingAlertThreshold", value.coerceAtLeast(0f)).apply(); notifyChanged() }
    var focusUntilMs: Long
        get() = store.getLong("focusUntilMs", 0L)
        set(value) { store.edit().putLong("focusUntilMs", value).apply(); notifyChanged() }
    var dndRestoreUntilMs: Long
        get() = store.getLong("dndRestoreUntilMs", 0L)
        set(value) { store.edit().putLong("dndRestoreUntilMs", value).apply(); notifyChanged() }
    var dndPriorFilter: Int
        get() = store.getInt("dndPriorFilter", -1)
        set(value) { store.edit().putInt("dndPriorFilter", value).apply() }
    var liveLocationUntilMs: Long
        get() = store.getLong("liveLocationUntilMs", 0L)
        set(value) { store.edit().putLong("liveLocationUntilMs", value).apply(); notifyChanged() }
    var liveLocationContact: String
        get() = store.getString("liveLocationContact", "").orEmpty()
        set(value) { store.edit().putString("liveLocationContact", value).apply() }
}
