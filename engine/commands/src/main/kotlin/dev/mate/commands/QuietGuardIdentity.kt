package dev.mate.commands

/** Exact identity comparisons for automatic Quiet Guard actions. */
object QuietGuardIdentity {
    fun dialable(raw: String): String? = CommunicationPolicy.dialNumber(raw.trim())

    fun <T> byNumber(number: String?, candidates: List<T>, key: (T) -> String?): T? =
        number?.let { resolved -> candidates.singleOrNull { key(it) == resolved } }

    fun <T> byVerifiedLabel(
        label: String,
        candidates: List<T>,
        contactNumbers: Set<String>,
        displayName: (T) -> String,
        number: (T) -> String?
    ): T? {
        val name = CommunicationPolicy.recipientKey(label)
        val verified = contactNumbers.singleOrNull() ?: return null
        if (name.isBlank()) return null
        return candidates.singleOrNull { CommunicationPolicy.recipientKey(displayName(it)) == name && number(it) == verified }
    }

    fun canRestoreAudio(prior: Int, current: Int?, applied: Int): Boolean = prior >= 0 && current == applied
}
