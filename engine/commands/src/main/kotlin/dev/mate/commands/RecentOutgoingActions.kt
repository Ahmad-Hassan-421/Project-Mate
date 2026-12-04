package dev.mate.commands

import java.security.MessageDigest
import java.security.SecureRandom

/** Stores only salted request digests for a short, in-memory dispatch cooldown. */
class RecentOutgoingActions(private val cooldownMs: Long = 30_000) {
    private val salt = ByteArray(32).also(SecureRandom()::nextBytes)
    private val entries = linkedMapOf<String, Long>()

    @Synchronized
    fun reserve(request: AgentCommand.Communicate, now: Long, executionId: String? = null): Boolean {
        if (request.kind !in listOf(CommunicationKind.Message, CommunicationKind.VoiceCall) ||
            !CommunicationPolicy.validRequest(request)) return false
        entries.entries.removeAll { now - it.value >= cooldownMs }
        val digest = MessageDigest.getInstance("SHA-256").apply { update(salt) }
        val key = digest.digest("${executionId.orEmpty()}\u0000${request.kind}\u0000${CommunicationPolicy.recipientKey(request.recipient)}\u0000${request.message.orEmpty()}".toByteArray())
            .joinToString("") { "%02x".format(it) }
        if (key in entries || entries.size >= 100) return false
        entries[key] = now
        return true
    }
}
