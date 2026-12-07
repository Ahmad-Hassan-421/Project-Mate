package dev.mate.commands

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.pow

/** Deterministic offline calculator and unit converter. */
object OfflineCalculator {
    private val percentOf = Regex("^(?:what is |calculate )?(-?\\d+(?:\\.\\d+)?)\\s*%\\s*of\\s*(-?\\d+(?:\\.\\d+)?)$", RegexOption.IGNORE_CASE)
    private val splitBill = Regex("^split\\s+[$€£₹]?(-?\\d+(?:\\.\\d+)?)\\s+(?:between|among|by)\\s+(\\d+)(?:\\s+(?:people|persons|friends|ways))?$", RegexOption.IGNORE_CASE)
    private val convert = Regex("^(?:convert\\s+)?(-?\\d+(?:\\.\\d+)?)\\s+([a-z°/]+)\\s+(?:to|in|into)\\s+([a-z°/]+)$", RegexOption.IGNORE_CASE)
    private val exprPrefix = Regex("^(?:what is |what's |whats |calculate |compute |eval(?:uate)? )(.+)$", RegexOption.IGNORE_CASE)

    fun evaluate(raw: String): String? {
        val cleaned = raw.trim().trimEnd('?', '.', '!')
        percentOf.matchEntire(cleaned)?.let { m ->
            val pct = m.groupValues[1].toDoubleOrNull() ?: return null
            val base = m.groupValues[2].toDoubleOrNull() ?: return null
            return "${format(pct)}% of ${format(base)} is ${format(pct / 100.0 * base)}."
        }
        splitBill.matchEntire(cleaned)?.let { m ->
            val total = m.groupValues[1].toDoubleOrNull() ?: return null
            val count = m.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
            return "${format(total)} split $count ways is ${format(total / count)} each."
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
        "mm", "millimeter", "millimetre" -> "mm"
        "in", "inch", "inche" -> "in"
        "kg", "kilogram" -> "kg"
        "lb", "pound" -> "lbs"
        "g", "gram" -> "g"
        "oz", "ounce" -> "oz"
        "l", "liter", "litre" -> "L"
        "ml", "milliliter", "millilitre" -> "ml"
        "gal", "gallon" -> "gal"
        "c", "°c", "celsiu" -> "°C"
        "f", "°f", "fahrenheit" -> "°F"
        "k", "kelvin" -> "K"
        "km/h", "kmh", "kph" -> "km/h"
        "mph" -> "mph"
        "day", "d" -> "days"
        "hr", "hour" -> "hours"
        "min", "minute" -> "minutes"
        "sec", "second" -> "seconds"
        "kb", "kilobyte" -> "KB"
        "mb", "megabyte" -> "MB"
        "gb", "gigabyte" -> "GB"
        "tb", "terabyte" -> "TB"
        else -> u.lowercase(Locale.ROOT)
    }

    private fun convertUnits(value: Double, from: String, to: String): Double? = when (from to to) {
        "km" to "miles" -> value * 0.621371
        "miles" to "km" -> value * 1.609344
        "km" to "m" -> value * 1000.0
        "m" to "km" -> value / 1000.0
        "m" to "cm" -> value * 100.0
        "cm" to "m" -> value / 100.0
        "cm" to "mm" -> value * 10.0
        "mm" to "cm" -> value / 10.0
        "m" to "ft" -> value * 3.28084
        "ft" to "m" -> value * 0.3048
        "cm" to "in" -> value / 2.54
        "in" to "cm" -> value * 2.54
        "kg" to "g" -> value * 1000.0
        "g" to "kg" -> value / 1000.0
        "kg" to "lbs" -> value * 2.2046226
        "lbs" to "kg" -> value / 2.2046226
        "g" to "oz" -> value * 0.035274
        "oz" to "g" -> value * 28.349523
        "L" to "ml" -> value * 1000.0
        "ml" to "L" -> value / 1000.0
        "gal" to "L" -> value * 3.78541
        "L" to "gal" -> value / 3.78541
        "°C" to "°F" -> value * 9.0 / 5.0 + 32.0
        "°F" to "°C" -> (value - 32.0) * 5.0 / 9.0
        "°C" to "K" -> value + 273.15
        "K" to "°C" -> value - 273.15
        "km/h" to "mph" -> value * 0.621371
        "mph" to "km/h" -> value * 1.609344
        "days" to "hours" -> value * 24.0
        "hours" to "days" -> value / 24.0
        "hours" to "minutes" -> value * 60.0
        "minutes" to "hours" -> value / 60.0
        "minutes" to "seconds" -> value * 60.0
        "seconds" to "minutes" -> value / 60.0
        "TB" to "GB" -> value * 1024.0
        "GB" to "TB" -> value / 1024.0
        "GB" to "MB" -> value * 1024.0
        "MB" to "GB" -> value / 1024.0
        "MB" to "KB" -> value * 1024.0
        "KB" to "MB" -> value / 1024.0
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
