package dev.mate.commands

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.pow

/** Deterministic offline calculator and unit converter. */
object OfflineCalculator {
    private val percentOf = Regex("^(?:what is |calculate )?(-?\\d+(?:\\.\\d+)?)\\s*%\\s*of\\s*(-?\\d+(?:\\.\\d+)?)$", RegexOption.IGNORE_CASE)
    private val convert = Regex("^(?:convert\\s+)?(-?\\d+(?:\\.\\d+)?)\\s+([a-z°]+)\\s+(?:to|in|into)\\s+([a-z°]+)$", RegexOption.IGNORE_CASE)
    private val exprPrefix = Regex("^(?:what is |what's |whats |calculate |compute |eval(?:uate)? )(.+)$", RegexOption.IGNORE_CASE)

    fun evaluate(raw: String): String? {
        val cleaned = raw.trim().trimEnd('?', '.', '!')
        percentOf.matchEntire(cleaned)?.let { m ->
            val pct = m.groupValues[1].toDoubleOrNull() ?: return null
            val base = m.groupValues[2].toDoubleOrNull() ?: return null
            return "${format(pct)}% of ${format(base)} is ${format(pct / 100.0 * base)}."
        }
        convert.matchEntire(cleaned)?.let { m ->
            val amount = m.groupValues[1].toDoubleOrNull() ?: return null
            val from = normalizeUnit(m.groupValues[2])
            val to = normalizeUnit(m.groupValues[3])
            val out = convertUnits(amount, from, to) ?: return null
            return "${format(amount)} $from is ${format(out)} $to."
        }
        val candidate = exprPrefix.matchEntire(cleaned)?.groupValues?.get(1)?.trim() ?: cleaned
        val normalized = candidate
            .replace(Regex("\\bplus\\b", RegexOption.IGNORE_CASE), "+")
            .replace(Regex("\\bminus\\b", RegexOption.IGNORE_CASE), "-")
            .replace(Regex("\\b(?:times|multiplied by)\\b", RegexOption.IGNORE_CASE), "*")
            .replace(Regex("\\bdivided by\\b", RegexOption.IGNORE_CASE), "/")
            .replace('×', '*').replace('÷', '/')
        if (!normalized.any(Char::isDigit)) return null
        if (!normalized.matches(Regex("[0-9.+\\-*/^()%\\s]+"))) return null
        if (!normalized.any { it in "+-*/^%" }) return null
        val value = runCatching { Parser(normalized).parseAll() }.getOrNull() ?: return null
        if (value.isNaN() || value.isInfinite()) return null
        return "${format(value)}."
    }

    private fun normalizeUnit(u: String): String = when (u.lowercase(Locale.ROOT).trimEnd('s')) {
        "km", "kilometer", "kilometre" -> "km"
        "mi", "mile" -> "miles"
        "m", "meter", "metre" -> "m"
        "ft", "foot", "feet" -> "ft"
        "cm", "centimeter", "centimetre" -> "cm"
        "in", "inch", "inche" -> "in"
        "kg", "kilogram" -> "kg"
        "lb", "pound" -> "lbs"
        "g", "gram" -> "g"
        "oz", "ounce" -> "oz"
        "c", "°c", "celsiu" -> "°C"
        "f", "°f", "fahrenheit" -> "°F"
        "hr", "hour" -> "hours"
        "min", "minute" -> "minutes"
        "sec", "second" -> "seconds"
        "mb", "megabyte" -> "MB"
        "gb", "gigabyte" -> "GB"
        else -> u.lowercase(Locale.ROOT)
    }

    private fun convertUnits(value: Double, from: String, to: String): Double? = when (from to to) {
        "km" to "miles" -> value * 0.621371
        "miles" to "km" -> value * 1.609344
        "m" to "ft" -> value * 3.28084
        "ft" to "m" -> value * 0.3048
        "cm" to "in" -> value / 2.54
        "in" to "cm" -> value * 2.54
        "kg" to "lbs" -> value * 2.2046226
        "lbs" to "kg" -> value / 2.2046226
        "g" to "oz" -> value * 0.035274
        "oz" to "g" -> value * 28.349523
        "°C" to "°F" -> value * 9.0 / 5.0 + 32.0
        "°F" to "°C" -> (value - 32.0) * 5.0 / 9.0
        "hours" to "minutes" -> value * 60.0
        "minutes" to "hours" -> value / 60.0
        "minutes" to "seconds" -> value * 60.0
        "seconds" to "minutes" -> value / 60.0
        "GB" to "MB" -> value * 1024.0
        "MB" to "GB" -> value / 1024.0
        else -> null
    }

    private fun format(value: Double): String {
        val bd = BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros()
        return bd.toPlainString()
    }

    private class Parser(private val src: String) {
        private var pos = 0
        fun parseAll(): Double {
            val v = parseExpr()
            skip()
            require(pos == src.length) { "Unexpected token" }
            return v
        }
        private fun skip() { while (pos < src.length && src[pos].isWhitespace()) pos++ }
        private fun eat(c: Char): Boolean {
            skip()
            if (pos < src.length && src[pos] == c) { pos++; return true }
            return false
        }
        private fun parseExpr(): Double {
            var x = parseTerm()
            while (true) {
                x = when {
                    eat('+') -> x + parseTerm()
                    eat('-') -> x - parseTerm()
                    else -> return x
                }
            }
        }
        private fun parseTerm(): Double {
            var x = parsePower()
            while (true) {
                x = when {
                    eat('*') -> x * parsePower()
                    eat('/') -> { val d = parsePower(); require(d != 0.0); x / d }
                    eat('%') -> { val d = parsePower(); require(d != 0.0); x % d }
                    else -> return x
                }
            }
        }
        private fun parsePower(): Double {
            val base = parseFactor()
            return if (eat('^')) base.pow(parsePower()) else base
        }
        private fun parseFactor(): Double {
            if (eat('+')) return parseFactor()
            if (eat('-')) return -parseFactor()
            skip()
            val start = pos
            if (eat('(')) {
                val inner = parseExpr()
                require(eat(')'))
                return inner
            }
            while (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) pos++
            require(pos > start)
            return src.substring(start, pos).toDouble()
        }
    }
}
