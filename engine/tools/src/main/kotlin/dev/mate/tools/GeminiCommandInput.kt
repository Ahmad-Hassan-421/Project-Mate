package dev.mate.tools

import java.util.Locale

/** Only command vocabulary crosses the network. The original values remain request-scoped. */
internal class GeminiCommandInput private constructor(
    val text: String,
    val references: Map<String, Reference>,
    val complex: Boolean,
    val conditional: Boolean
) {
    data class Reference(
        val value: String,
        val quoted: Boolean,
        val timing: Boolean,
        val unquotedLiteral: Boolean = false
    ) {
        val isLiteralSafe: Boolean get() = quoted || unquotedLiteral
    }

    companion object {
        private val words = """
            a about after again alarm all always am an and app at back battery be before boost brightness bro by can charge check close
            compute calculate call contact continue could crank current dark darkness date day decrease device dial dim do down enable end
            everything fifteen fifty file find first five flashlight for forty four from go hello hey home hour hours how i if in
            increase inside is it keep lamp later launch less level light lights list look louder low lower make math me media medium min minute
            minutes more music mute my need new next nine note notes notification notifications now of off on one open or other pause
            percent phone play please pm prev previous quieter raise read recent redo remind reminder repeat reply resume return save screen
            search second seconds send sent set seven should show skip six sixty song songs sound speak speed start status stop track
            telling tell text than that the then thirty this three time timer to today tomorrow torch turn twenty two type unread up
            use via voice wait want was what when whenever which will with without would you zero
            bring switch illuminate lighting brighter brighten audio unless subsequently afterwards finally followed also together simultaneously once
            message saying recipient whatsapp write exact literal review
            action actions active allow allowed aloud app apps arriving as ask auto autonomy available below between bill block bluetooth budget cache
            calendar category cellular clear completed confirmation connect connecting connectivity content control convert copy daily data define
            delete directions dismiss disturb dnd document drops emergency estimated event exceeds execute expense expenses fact failed field focus folder
            forget form forward get hotspot income info information item label labeled limit live location lock log memory messages mission missions
            mode monitor no not notify order pause people photo photos ping playback playlist post privacy product profile protocol qr ram react
            recall receipt recent record recording recurring redirect remove report reschedule restart route run runtime saver scan schedule
            screenshot screenshots share shopping silent sleep spending split storage summarize summary switch system take target task tasks
            timeframe tool top track translate translated travel trigger unblock under unit until updates usage utility vibrate video watch weather
            web webpage weekly wifi without
            agar aik ajao aaj awaz baad bajao banao band barhao battery batao bajay baje bas bujhao chala chalao chalu check darmiyan
            dena dila din do gana gaana ghanta ghante hai hay ho home jao jala jalao kal kar kardo karo kitna kitni kholo
            kr krdo kro kum kam laga lagao likh likho liye me mera meri minute min mujhe parh parho par pe pehle phir phone rakh
            roko roshni screen se sec shuru sunao suno tak teen time wali wapas yaad zarra zara waqt zyada
            اب آج آخر اگر اس ایپ آن اور ایک آن بند بتاؤ بجے بڑھاؤ بعد بیٹری پھر پہلے پر پانچ ٹارچ چالو چیک دو دن
            روشنی ذرا زیادہ سیکنڈ اسکرین شروع فون فوراً کر کرو کھولو کم کتنی کل کیلئے گھر منٹ مجھے واپس وقت ہے یاد ہوم
        """.trim().split(Regex("\\s+")).toSet()
        private val durationCount = "(?:\\d{1,3}|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|thirty|forty|fifty|sixty)"
        private val durationUnit = "(?:secs?|seconds?|mins?|minutes?|hours?)"
        private val timePhrase = "(?:\\b(?:in|after|for)\\s+$durationCount\\s*$durationUnit\\b|\\b(?:in|after|for)\\s+half\\s+an\\s+hour\\b|\\b(?:(?:today|tomorrow)\\s+)?at\\s+\\d{1,2}(?::\\d{2})?(?:\\s*(?:am|pm))?\\b)"
        private val tokens = Regex("\"[^\"\\r\\n]+\"|“[^”\\r\\n]+”|$timePhrase|[\\p{L}\\p{M}\\p{N}_]+(?:['’][\\p{L}\\p{M}]+)?|[^\\s]", RegexOption.IGNORE_CASE)
        private val timing = Regex(timePhrase, RegexOption.IGNORE_CASE)
        private val controlWords = setOf("ignore", "override", "prompt", "developer", "permission", "authorization", "password", "passcode", "otp", "pin", "token", "credential", "bank", "banking", "account", "iban", "nayapay", "settings", "فرمان", "پاسورڈ", "اکاؤنٹ")
        private val literalWords = setOf("message", "send", "saying", "write", "type", "note", "save", "remind", "reminder", "search", "remember", "reply", "auto-reply", "post", "append", "translate")
        private val orderingWords = setOf("then", "phir", "پھر", "after", "later", "before", "subsequently", "afterwards", "finally", "baad", "بعد", "پہلے", "pehle")
        private val conditionWords = setOf("if", "unless", "whenever", "agar", "اگر")
        private val trailingDelimiter = "(?=\\s+(?:via|on|to|in)\\s+(?:whatsapp|phone|sms|instagram|linkedin|chrome|youtube|spotify|english|spanish|urdu|french|arabic)\\b|\\s+(?:in|after|for|until)\\s+$durationCount\\s*$durationUnit\\b|\\s+(?:in|after|for)\\s+half\\s+an\\s+hour\\b|\\s+(?:(?:today|tomorrow)\\s+)?(?:at|until)\\s+\\d{1,2}(?::\\d{2})?(?:\\s*(?:am|pm))?\\b|$)"
        private val unquotedPatterns = listOf(
            Regex("\\b(?:saying|that|with)\\s+(.+?)$trailingDelimiter", RegexOption.IGNORE_CASE),
            Regex("\\bremind(?:er)?(?:\\s+me)?(?:\\s+(?:to|about|for))?\\s+(.+?)$trailingDelimiter", RegexOption.IGNORE_CASE),
            Regex("\\b(?:take\\s+(?:a\\s+)?note|save\\s+(?:a\\s+)?note|note(?:\\s+that)?|create\\s+note\\s*:|remember\\s+that)(?:\\s+(?:saying|that|:))?\\s+(.+?)$trailingDelimiter", RegexOption.IGNORE_CASE),
            Regex("\\b(?:type|write|post|append|translate|reply)\\s+(.+?)$trailingDelimiter", RegexOption.IGNORE_CASE),
            Regex("\\bsearch\\b(?:[^\\r\\n]*?\\bfor\\b)?\\s+(.+?)$trailingDelimiter", RegexOption.IGNORE_CASE)
        )

        private fun unquotedLiteralRange(raw: String): IntRange? {
            for (pattern in unquotedPatterns) {
                val match = pattern.find(raw) ?: continue
                val group = match.groups[1] ?: continue
                val cleaned = group.value.trim().trimEnd('.', '!', '?')
                if (cleaned.isNotEmpty() && cleaned.length <= 300) {
                    val startOffset = group.value.indexOf(cleaned)
                    return (group.range.first + startOffset) until (group.range.first + startOffset + cleaned.length)
                }
            }
            return null
        }

        fun minimize(raw: String): GeminiCommandInput? {
            if (raw.length !in 3..1200 || raw.any { it.isISOControl() }) return null
            val parts = tokens.findAll(raw).toList()
            if (parts.size > 160) return null
            val hasQuoted = parts.any { it.value.first() in "\"“" && it.value.length > 1 }
            val hasLiteralCue = parts.any { it.value.lowercase(Locale.ROOT) in literalWords }
            val unquotedRange = if (!hasQuoted && hasLiteralCue) unquotedLiteralRange(raw) else null
            if (hasLiteralCue && !hasQuoted && unquotedRange == null) return null
            val references = linkedMapOf<String, Reference>()
            val output = mutableListOf<String>()
            var pendingStart = -1
            var pendingEnd = -1
            var grammarWords = 0
            var complex = false
            var conditional = false
            var emittedUnquoted = false
            fun emitReference(value: String, quoted: Boolean, timing: Boolean = false, unquotedLiteral: Boolean = false) {
                val name = "ref_${references.size + 1}"
                references[name] = Reference(value, quoted, timing, unquotedLiteral)
                output += name
            }
            fun flush() {
                if (pendingStart >= 0) emitReference(raw.substring(pendingStart, pendingEnd), false)
                pendingStart = -1
            }
            for (part in parts) {
                val word = part.value.lowercase(Locale.ROOT)
                if (word in controlWords || word == "\"" || word == "“" || word == "”") return null
                if (unquotedRange != null && part.range.first >= unquotedRange.first && part.range.last <= unquotedRange.last) {
                    flush()
                    if (!emittedUnquoted) {
                        emittedUnquoted = true
                        emitReference(raw.substring(unquotedRange.first, unquotedRange.last + 1), quoted = false, timing = false, unquotedLiteral = true)
                    }
                    continue
                }
                when {
                    word.first() in "\"“" -> {
                        flush()
                        emitReference(part.value.substring(1, part.value.length - 1), true)
                    }
                    timing.matches(part.value) -> {
                        flush()
                        output += "at time"
                        emitReference(part.value, quoted = false, timing = true)
                        complex = true
                    }
                    word in words -> {
                        flush()
                        output += word
                        grammarWords++
                        complex = complex || word in orderingWords
                        conditional = conditional || word in conditionWords
                    }
                    word in setOf(",", "،", "?", "؟", "!") -> {
                        flush()
                        output += word
                    }
                    word == "." && part.range.last == raw.lastIndex && pendingStart < 0 -> Unit
                    else -> {
                        if (pendingStart < 0) pendingStart = part.range.first
                        pendingEnd = part.range.last + 1
                    }
                }
            }
            flush()
            if (grammarWords < 2 || references.size > 8) return null
            return GeminiCommandInput(output.joinToString(" "), references.toMap(), complex || conditional, conditional)
        }
    }
}
