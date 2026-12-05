package dev.mate.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private object ApiKeyVault {
    private const val KEY_ALIAS = "mate_lan_api_key_v1"
    private const val PREFIX = "KS1:"

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            gen.generateKey()
        }
    }.getOrNull()

    fun seal(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return ""
        val key = getOrCreateKey() ?: return clean
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val cipherText = cipher.doFinal(clean.toByteArray(Charsets.UTF_8))
            val packed = ByteArray(cipher.iv.size + cipherText.size)
            System.arraycopy(cipher.iv, 0, packed, 0, cipher.iv.size)
            System.arraycopy(cipherText, 0, packed, cipher.iv.size, cipherText.size)
            PREFIX + Base64.encodeToString(packed, Base64.NO_WRAP)
        }.getOrDefault(clean)
    }

    fun unseal(stored: String): String {
        if (stored.isBlank()) return ""
        if (!stored.startsWith(PREFIX)) return stored
        val key = getOrCreateKey() ?: return ""
        return runCatching {
            val packed = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            if (packed.size <= 12) return ""
            val iv = packed.copyOfRange(0, 12)
            val body = packed.copyOfRange(12, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(body).toString(Charsets.UTF_8)
        }.getOrDefault("")
    }
}

class AgentPreferences(context: Context) {
    private val store = context.getSharedPreferences("agent", Context.MODE_PRIVATE)
    val revision = MutableStateFlow(0)
    private fun notifyChanged() { revision.value = revision.value + 1 }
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
        set(value) { store.edit().putBoolean("privacyMode", value).apply(); notifyChanged() }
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
        set(value) { store.edit().putString("networkMode", value).apply(); notifyChanged() }
    var allowlistedHostsRaw: String
        get() = store.getString("allowlistedHosts", "").orEmpty()
        set(value) { store.edit().putString("allowlistedHosts", value).apply(); notifyChanged() }
    var remoteLlmEndpoint: String
        get() = store.getString("remoteLlmEndpoint", "").orEmpty()
        set(value) { store.edit().putString("remoteLlmEndpoint", value).apply(); notifyChanged() }
    var remoteLlmModel: String
        get() = store.getString("remoteLlmModel", "llama3.2") ?: "llama3.2"
        set(value) { store.edit().putString("remoteLlmModel", value).apply(); notifyChanged() }
    var remoteLlmApiKey: String
        get() = ApiKeyVault.unseal(store.getString("remoteLlmApiKey", "").orEmpty())
        set(value) { store.edit().putString("remoteLlmApiKey", ApiKeyVault.seal(value)).apply(); notifyChanged() }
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
        get() = store.getLong("commandStartMs", 10000).coerceIn(5000, 20000)
        set(value) { store.edit().putLong("commandStartMs", value.coerceIn(5000, 20000)).apply(); notifyChanged() }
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
}
