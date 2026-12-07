package dev.mate.commands

import java.text.Normalizer
import java.util.Locale

enum class CommunicationKind { OpenContact, Message, VoiceCall, Dial }

object CommunicationPolicy {
    private fun pattern(value: String) = Regex(value, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val message = pattern("^send (.+?) (?:a )?(?:whats ?app )?message saying (.+)$")
    private const val verbs = "(?:send|message|whats ?app(?: message)?|text)"
    private const val apps = "(?:whats ?app(?: business)?|signal|telegram|sms|messages|messenger)"
    private val messageStart = pattern("^(?:(?:on|via|using) $apps,?\\s+)?$verbs(?:\\s|$)")
    private val explicitApp = pattern("^(?:on|via|using) ($apps),?\\s+(.+)$")
    private val messageOnAppColon = pattern("^$verbs\\s+([^:\"“”]+?)\\s+on\\s+([\\p{L}\\p{N}_ .-]{2,40}):\\s+(.+)$")
    private val messageColon = pattern("^$verbs\\s+([^:\"“”]+?):\\s+(.+)$")
    private val messageTo = pattern("^send (?:a )?(?:whats ?app )?message to ([^\"“”]+?)\\s+saying\\s+(.+)$")
    private val namedMessage = pattern("^$verbs\\s+([^\"“”]+?)\\s+saying\\s+(.+)$")
    private val shortMessage = pattern("^$verbs\\s+([\\p{L}\\p{N}_.-]{1,40})\\s+(.+)$")
    private val callSequence = pattern("^(?:open|launch) whats ?app(?:, ?(?:and )?| and )(?:select|open|tap) (.+?)(?:, ?(?:and )?| and )(?:voice )?call[.!?]*$")
    private val callOnApp = pattern("^(?:voice )?call\\s+(.+?)\\s+(?:on|via)\\s+([\\p{L}\\p{N}_ .-]{2,40})[.!?]*$")
    private val call = pattern("^(?:voice )?call (.+?)(?: on whats ?app)?[.!?]*$")
    private val contact = pattern("^open contact (.+?)[.!?]*$")
    private val dial = pattern("^dial (.+?)[.!?]*$")
    private val number = Regex("^\\+?[0-9][0-9 ()-]{2,23}$")

    const val whatsappPackage = "com.whatsapp"
    fun appPackage(name: String?): String? = when (recipientKey(name.orEmpty()).replace(" ", "")) {
        "whatsapp", whatsappPackage -> whatsappPackage
        else -> null
    }

    fun startsMessage(input: String) = messageStart.containsMatchIn(input)

    fun looksLikeDirectInstruction(input: String): Boolean =
        startsMessage(input) || input.contains(pattern("\\b(?:then|and)\\s+$verbs\\b"))

    fun parse(input: String): AgentCommand? {
        val appPrefix = explicitApp.matchEntire(input)
        val body = appPrefix?.groupValues?.get(2) ?: input
        if (body.matches(pattern("^send (?:a )?(?:whats ?app )?message[.!?]*$")))
            return AgentCommand.Clarify("Who should receive the message, and what should it say?", setOf("recipient", "message"))
        val colonAppMatch = if (!body.contains(" saying ", true)) messageOnAppColon.matchEntire(body) else null
        if (colonAppMatch != null) {
            val recipient = colonAppMatch.groupValues[1].trim()
            val targetApp = colonAppMatch.groupValues[2].trim()
            val literal = colonAppMatch.groupValues[3].trim()
            val pkgOrApp = appPackage(targetApp) ?: targetApp
            val cmd = AgentCommand.Communicate(CommunicationKind.Message, recipient, literal, pkgOrApp)
            return if (validRequest(cmd)) cmd else AgentCommand.Clarify("Provide a single recipient and a non-empty message of up to 600 characters.")
        }
        val colonDirectMatch = if (!body.contains(" saying ", true)) messageColon.matchEntire(body) else null
        if (colonDirectMatch != null) {
            val recipient = colonDirectMatch.groupValues[1].trim()
            val literal = colonDirectMatch.groupValues[2].trim()
            val explicit = appPrefix?.groupValues?.get(1)
            val cmd = AgentCommand.Communicate(CommunicationKind.Message, recipient, literal, explicit)
            return if (validRequest(cmd)) cmd else AgentCommand.Clarify("Provide a single recipient and a non-empty message of up to 600 characters.")
        }
        val match = messageTo.matchEntire(body) ?: message.matchEntire(body) ?: namedMessage.matchEntire(body) ?: shortMessage.matchEntire(body)
        if (match != null) {
            val recipient = match.groupValues[1].trim()
            val payload = match.groupValues[2].trim()
            if (recipient.equals("him", true) || recipient.equals("her", true) || recipient.equals("them", true))
                return AgentCommand.Clarify("Who should receive the message?", setOf("recipient"))
            if (payload.equals("saying", true) || payload.equals("a message", true))
                return AgentCommand.Clarify("What exact message should I send?", setOf("message"))
            val literal = when {
                payload.startsWith('"') && payload.endsWith('"') && payload.length >= 2 -> payload.substring(1, payload.lastIndex)
                payload.startsWith('“') && payload.endsWith('”') -> payload.substring(1, payload.lastIndex)
                payload.startsWith('"') || payload.startsWith('“') ->
                    return AgentCommand.Clarify("Close the quotes around the exact message and try again.")
                else -> payload
            }
            val explicit = appPrefix?.groupValues?.get(1)
                ?: if (body.startsWith("whatsapp ", true) || body.startsWith("whats app ", true) ||
                    Regex("\\bwhats ?app message (?:saying|to)\\b", RegexOption.IGNORE_CASE)
                        .containsMatchIn(body.substring(0, match.groups[2]!!.range.first))) whatsappPackage else null
            return AgentCommand.Communicate(CommunicationKind.Message, recipient, literal, explicit).let {
                if (validRequest(it)) it else AgentCommand.Clarify("Provide a single recipient and a non-empty message of up to 600 characters.")
            }
        }
        callSequence.matchEntire(input)?.let { return AgentCommand.Communicate(CommunicationKind.VoiceCall, it.groupValues[1].trim()) }
        callOnApp.matchEntire(input)?.let {
            val name = it.groupValues[1].trim()
            val targetApp = it.groupValues[2].trim()
            val pkg = appPackage(targetApp) ?: targetApp
            val kind = if (number.matches(name) && pkg.equals("phone", true)) CommunicationKind.Dial else CommunicationKind.VoiceCall
            return AgentCommand.Communicate(kind, name, app = pkg)
        }
        dial.matchEntire(input)?.let { return AgentCommand.Communicate(CommunicationKind.Dial, it.groupValues[1].trim()) }
        contact.matchEntire(input)?.let { return AgentCommand.Communicate(CommunicationKind.OpenContact, it.groupValues[1].trim()) }
        call.matchEntire(input)?.let {
            val name = it.groupValues[1].trim()
            return AgentCommand.Communicate(if (number.matches(name)) CommunicationKind.Dial else CommunicationKind.VoiceCall, name)
        }
        return null
    }

    fun recipientKey(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
        .replace(Regex("\\s+"), " ").trim().lowercase(Locale.ROOT)

    fun normalizePhoneKey(raw: String): String {
        val digits = raw.filter(Char::isDigit)
        return if (digits.length >= 10) digits.takeLast(10) else digits
    }

    fun normalizeWhatsAppKey(raw: String): String {
        val digits = raw.filter(Char::isDigit)
        val clean = recipientKey(raw)
        return if (digits.length >= 7 && clean.all { it.isDigit() || it in "+ ()-" }) {
            normalizePhoneKey(raw)
        } else {
            clean
        }
    }

    fun exactRecipients(requested: String, visible: List<String>): List<Int> {
        val key = recipientKey(requested)
        if (key.isEmpty()) return emptyList()
        return visible.indices.filter { recipientKey(visible[it]) == key }
    }

    /** Matches exact recipient first, then unique whole-word / prefix matches (e.g. "Mama" -> "Mama G"). */
    fun matchingRecipients(requested: String, visible: List<String>): List<Int> {
        val exact = exactRecipients(requested, visible)
        if (exact.isNotEmpty()) return exact
        val key = recipientKey(requested)
        if (key.length < 2) return emptyList()
        val reqWords = key.split(' ').filter(String::isNotBlank)
        return visible.indices.filter { idx ->
            val candidateKey = recipientKey(visible[idx])
            if (candidateKey.isEmpty()) return@filter false
            val words = candidateKey.split(' ').filter(String::isNotBlank)
            (words.size >= reqWords.size && words.take(reqWords.size) == reqWords) ||
                (reqWords.size == 1 && reqWords[0].length >= 3 && reqWords[0] in words) ||
                (key.length >= 3 && candidateKey.startsWith(key))
        }
    }

    /** Exact labels win. Every plausible match is displayed for review, including similar names. */
    fun recipientChoices(requested: String, labels: List<String>, threshold: Double, fuzzy: Boolean = true): List<Int> {
        val exact = exactRecipients(requested, labels)
        if (exact.isNotEmpty() || !fuzzy) return exact
        val key = recipientKey(requested)
        if (key.length < 3) return emptyList()
        return labels.indices.map { index ->
            val candidate = recipientKey(labels[index])
            val score = maxOf(FuzzyMatchEngine.similarity(key, candidate),
                candidate.split(' ').maxOfOrNull { FuzzyMatchEngine.similarity(key, it) } ?: 0.0)
            index to score
        }.filter { threshold < 1.0 && it.second >= threshold.coerceIn(.75, 1.0) }
            .sortedByDescending { it.second }.map { it.first }
    }

    fun permitsLearnedCommand(command: AgentCommand): Boolean = when (command) {
        is AgentCommand.Communicate, is AgentCommand.Notifications, is AgentCommand.ScheduledChain, is AgentCommand.Clarify -> false
        is AgentCommand.Compound -> command.actions.all(::permitsLearnedCommand)
        else -> true
    }

    fun requiresConfirmation(kind: CommunicationKind, optedIn: Boolean): Boolean =
        kind == CommunicationKind.Dial || (kind != CommunicationKind.OpenContact && !optedIn)

    fun dialNumber(value: String): String? = value.takeIf(number::matches)
        ?.filter { it == '+' || it.isDigit() }
        ?.takeIf { it.count(Char::isDigit) in 7..15 }

    fun validRequest(request: AgentCommand.Communicate): Boolean {
        val recipient = request.recipient
        if (recipient.isBlank() || recipient.length > 100 || recipient.any(Char::isISOControl)) return false
        if (request.kind == CommunicationKind.Dial) return dialNumber(recipient) != null
        if (recipient.matches(Regex("[+\\d ()-]+")) || recipient.contains(Regex("\\b(?:everyone|all contacts|broadcast)\\b", RegexOption.IGNORE_CASE))) return false
        return request.kind != CommunicationKind.Message || request.message?.let { it.isNotBlank() && it.length <= 600 } == true
    }
}

