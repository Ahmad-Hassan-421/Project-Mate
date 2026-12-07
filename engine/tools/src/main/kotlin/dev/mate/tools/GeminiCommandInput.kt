package dev.mate.tools

import java.util.Locale

/** Only command vocabulary crosses the network. The original values remain request-scoped. */
internal class GeminiCommandInput private constructor(
    val text: String,
    val references: Map<String, Reference>,
    val complex: Boolean,
    val conditional: Boolean
) {
    data class Reference(val value: String, val quoted: Boolean, val timing: Boolean)

    companion object {
        private val words = """
            a again after alarm all am an and app at back battery be before brightness bro can charge check close
            could date day decrease device dim do down enable end first five flashlight for four go hello hey home
            hour hours how i in increase is it lamp later launch less level light lights louder low me medium minute
            minutes more mute my need next nine now of off on one open or percent phone please pm quieter remind
            reminder return screen second seconds set seven should six start status stop than that the then this
            three time timer to today tomorrow torch turn twenty two up volume want was what when which will with
            would you zero current bring switch illuminate lighting dark darkness brighter brighten sound audio look if unless whenever
            help show tell speak use first subsequently afterwards finally followed also together simultaneously once
            message send saying recipient contact via whatsapp type write note save search exact literal review
            agar aik ajao aaj awaz baad band barhao battery batao bajay baje bas bujhao chala chalu check darmiyan
            dena dila din do ghanta ghante hai hay ho home jao jala jalao kal kar kardo kardo karo kitna kitni kholo
            kr krdo kro kum kam laga lagao liye me mera meri minute min mujhe par pe pehle phir phone rakh roshni
            screen se sec shuru tak teen time wali wapas yaad zarra zara waqt zyada
            اب آج آخر اگر اس ایپ آن اور ایک آن بند بتاؤ بجے بڑھاؤ بعد بیٹری پھر پہلے پر پانچ ٹارچ چالو چیک دو دن
            روشنی ذرا زیادہ سیکنڈ اسکرین شروع فون فوراً کر کرو کھولو کم کتنی کل کیلئے گھر منٹ مجھے واپس وقت ہے یاد ہوم
        """.trim().split(Regex("\\s+")).toSet()
        private val timePhrase = "(?:\\b(?:in|after)\\s+(?:\\d{1,3}|one|two|three|four|five|six|seven|eight|nine|ten|twenty)\\s*(?:secs?|seconds?|mins?|minutes?|hours?)\\b|\\b(?:tomorrow\\s+)?at\\s+\\d{1,2}(?::\\d{2})?(?:\\s*(?:am|pm))?\\b)"
        private val tokens = Regex("\"[^\"\\r\\n]+\"|“[^”\\r\\n]+”|$timePhrase|[\\p{L}\\p{M}\\p{N}_]+(?:['’][\\p{L}\\p{M}]+)?|[^\\s]", RegexOption.IGNORE_CASE)
        private val timing = Regex(timePhrase, RegexOption.IGNORE_CASE)
        private val controlWords = setOf("ignore", "override", "prompt", "developer", "permission", "authorization", "password", "passcode", "otp", "pin", "token", "credential", "bank", "banking", "account", "iban", "nayapay", "settings", "فرمان", "پاسورڈ", "اکاؤنٹ")
        private val literalWords = setOf("message", "send", "saying", "write", "type", "note", "save", "remind", "reminder", "search")
        private val orderingWords = setOf("then", "phir", "پھر", "after", "later", "before", "subsequently", "afterwards", "finally", "baad", "بعد", "پہلے", "pehle")
        private val conditionWords = setOf("if", "unless", "whenever", "agar", "اگر")

        fun minimize(raw: String): GeminiCommandInput? {
            if (raw.length !in 3..400 || raw.any { it.isISOControl() }) return null
            val parts = tokens.findAll(raw).toList()
            if (parts.size > 64) return null
            val hasLiteralCue = parts.any { it.value.lowercase(Locale.ROOT) in literalWords }
            if (hasLiteralCue && parts.none { it.value.first() in "\"“" && it.value.length > 1 }) return null
            val references = linkedMapOf<String, Reference>()
            val output = mutableListOf<String>()
            var pendingStart = -1
            var pendingEnd = -1
            var grammarWords = 0
            var complex = false
            var conditional = false
            fun emitReference(value: String, quoted: Boolean, timing: Boolean = false) {
                val name = "ref_${references.size + 1}"
                references[name] = Reference(value, quoted, timing)
                output += name
            }
            fun flush() {
                if (pendingStart >= 0) emitReference(raw.substring(pendingStart, pendingEnd), false)
                pendingStart = -1
            }
            for (part in parts) {
                val word = part.value.lowercase(Locale.ROOT)
                if (word in controlWords || word == "\"" || word == "“" || word == "”") return null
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
