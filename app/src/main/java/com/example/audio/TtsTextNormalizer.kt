package com.example.audio

import kotlin.math.abs

/**
 * Normalizes raw LLM/user text into clean, speakable English for real-time TTS engines.
 * Handles dates, times, currency, temperatures, units, ordinals, percentages, numbers,
 * decimals, common abbreviations, and hardware acronyms.
 */
object TtsTextNormalizer {

    private val ONES = arrayOf(
        "", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen"
    )
    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
    )
    private val MONTHS = arrayOf(
        "", "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )

    private val UNIT_EXPANSIONS = listOf(
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*°\\s*f\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} degrees Fahrenheit"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*°\\s*c\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} degrees Celsius"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*°") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} degrees"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*%") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} percent"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*kHz\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} kilohertz"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*MHz\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} megahertz"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*Hz\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} hertz"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*ms\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} milliseconds"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*mph\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} miles per hour"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*km/h\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} kilometers per hour"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*km\\b") to { m: MatchResult ->
            val v = m.groupValues[1]
            "${decimalToWords(v)} ${if (v == "1") "kilometer" else "kilometers"}"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*GB\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} gigabytes"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*MB\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} megabytes"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*KB\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} kilobytes"
        },
        Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*dB\\b") to { m: MatchResult ->
            "${decimalToWords(m.groupValues[1])} decibels"
        }
    )

    fun normalize(raw: String): String {
        var text = raw
            .replace(Regex("[*_#`~]"), " ")
            .replace(Regex("https?://[^\\s]+"), " link ")
            .replace("&", " and ")
            .replace("—", ", ")
            .replace("–", " to ")
            .replace("…", "...")

        // 1. ISO Dates: 2026-12-23
        text = Regex("\\b(\\d{4})-(\\d{1,2})-(\\d{1,2})\\b").replace(text) { m ->
            val year = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull()
            val day = m.groupValues[3].toIntOrNull()
            if (year != null && month in 1..12 && day in 1..31) {
                "${MONTHS[month!!]} ${numberToOrdinal(day!!)}, ${yearToWords(year)}"
            } else m.value
        }

        // 2. Slash Dates: 12/23/2026 or 12/23/26
        text = Regex("\\b(\\d{1,2})/(\\d{1,2})/(\\d{2,4})\\b").replace(text) { m ->
            val month = m.groupValues[1].toIntOrNull()
            val day = m.groupValues[2].toIntOrNull()
            val rawYear = m.groupValues[3].toIntOrNull()
            if (month in 1..12 && day in 1..31 && rawYear != null) {
                val fullYear = if (rawYear < 100) 2000 + rawYear else rawYear
                "${MONTHS[month!!]} ${numberToOrdinal(day!!)}, ${yearToWords(fullYear)}"
            } else m.value
        }

        // 3. Short Slash Dates: 12/23
        text = Regex("\\b(\\d{1,2})/(\\d{1,2})\\b").replace(text) { m ->
            val month = m.groupValues[1].toIntOrNull()
            val day = m.groupValues[2].toIntOrNull()
            if (month in 1..12 && day in 1..31) {
                "${MONTHS[month!!]} ${numberToOrdinal(day!!)}"
            } else m.value
        }

        // 4. Times: 14:30, 9:05 AM, 12:00 pm
        text = Regex("(?i)\\b(\\d{1,2}):(\\d{2})(?:\\s*([ap]\\.?m\\.?))?\\b").replace(text) { m ->
            val hourRaw = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val min = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            val amPmRaw = m.groupValues[3].replace(".", "").lowercase()
            if (hourRaw > 23 || min > 59) return@replace m.value

            val suffix = when {
                amPmRaw == "am" -> " A M"
                amPmRaw == "pm" -> " P M"
                hourRaw >= 12 && amPmRaw.isEmpty() -> " P M"
                else -> ""
            }
            val hour12 = when {
                hourRaw == 0 -> 12
                hourRaw > 12 -> hourRaw - 12
                else -> hourRaw
            }
            val minWords = when {
                min == 0 -> if (suffix.isEmpty()) " o'clock" else ""
                min < 10 -> " oh ${intToWords(min)}"
                else -> " ${intToWords(min)}"
            }
            "${intToWords(hour12)}$minWords$suffix"
        }

        // 5. Currency: $12.50, $45
        text = Regex("\\$(\\d{1,3}(?:,\\d{3})*|\\d+)(?:\\.(\\d{2}))?\\b").replace(text) { m ->
            val dollars = m.groupValues[1].replace(",", "").toLongOrNull() ?: return@replace m.value
            val centsStr = m.groupValues[2]
            val dollarLabel = if (dollars == 1L) "dollar" else "dollars"
            val base = "${longToWords(dollars)} $dollarLabel"
            if (centsStr.isNotEmpty()) {
                val cents = centsStr.toIntOrNull() ?: 0
                if (cents > 0) {
                    val centLabel = if (cents == 1) "cent" else "cents"
                    "$base and ${intToWords(cents)} $centLabel"
                } else base
            } else base
        }

        // 6. Temperatures, percentages, and hardware units
        for ((regex, handler) in UNIT_EXPANSIONS) {
            text = regex.replace(text, handler)
        }

        // 7. Common abbreviations & acronyms
        text = text
            .replace(Regex("\\bESP32\\b", RegexOption.IGNORE_CASE), "E S P thirty two")
            .replace(Regex("\\bAPI\\b"), "A P I")
            .replace(Regex("\\bTTS\\b"), "T T S")
            .replace(Regex("\\bSTT\\b"), "S T T")
            .replace(Regex("\\bLLM\\b"), "L L M")
            .replace(Regex("\\bCPU\\b"), "C P U")
            .replace(Regex("\\bJSON\\b"), "jason")
            .replace(Regex("\\bOLED\\b"), "oh led")
            .replace(Regex("\\bTFT\\b"), "T F T")
            .replace(Regex("\\bI2S\\b"), "I two S")
            .replace(Regex("\\bvs\\.\\b", RegexOption.IGNORE_CASE), "versus")
            .replace(Regex("\\betc\\.\\b", RegexOption.IGNORE_CASE), "etcetera")
            .replace(Regex("\\be\\.g\\.\\s*", RegexOption.IGNORE_CASE), "for example ")
            .replace(Regex("\\bi\\.e\\.\\s*", RegexOption.IGNORE_CASE), "that is ")
            .replace(Regex("\\bDr\\.\\s+"), "Doctor ")
            .replace(Regex("\\bMr\\.\\s+"), "Mister ")
            .replace(Regex("\\bMrs\\.\\s+"), "Missus ")
            .replace(Regex("\\bMs\\.\\s+"), "Miss ")

        // 8. Standalone ordinals: 1st, 2nd, 3rd, 23rd
        text = Regex("(?i)\\b(\\d+)(st|nd|rd|th)\\b").replace(text) { m ->
            val n = m.groupValues[1].toIntOrNull()
            if (n != null && n in 0..999) numberToOrdinal(n) else m.value
        }

        // 9. Comma-formatted integers: 1,250
        text = Regex("\\b\\d{1,3}(?:,\\d{3})+\\b").replace(text) { m ->
            val n = m.value.replace(",", "").toLongOrNull()
            if (n != null) longToWords(n) else m.value
        }

        // 10. Negative/positive decimals & plain numbers
        text = Regex("(?<![A-Za-z])-?\\d+(?:\\.\\d+)?(?![A-Za-z])").replace(text) { m ->
            decimalToWords(m.value)
        }

        // 11. Math operator spacing / reading
        text = text
            .replace(" = ", " equals ")
            .replace(" + ", " plus ")

        return text.replace(Regex("\\s+"), " ").trim()
    }

    fun decimalToWords(token: String): String {
        val negative = token.startsWith("-")
        val clean = if (negative) token.drop(1) else token
        val parts = clean.split(".")
        val intVal = parts[0].toLongOrNull() ?: return token
        val prefix = if (negative) "minus " else ""
        val intWords = longToWords(intVal)
        return if (parts.size == 2 && parts[1].isNotEmpty()) {
            val fracDigits = parts[1].map { ch ->
                when (ch) {
                    '0' -> "zero"
                    in '1'..'9' -> ONES[ch - '0']
                    else -> ch.toString()
                }
            }.joinToString(" ")
            "$prefix$intWords point $fracDigits"
        } else {
            "$prefix$intWords"
        }
    }

    fun yearToWords(year: Int): String {
        return when {
            year == 2000 -> "two thousand"
            year in 2001..2009 -> "two thousand ${intToWords(year - 2000)}"
            year in 1900..1999 || year in 2010..2099 -> {
                val hi = year / 100
                val lo = year % 100
                when {
                    lo == 0 -> "${intToWords(hi)} hundred"
                    lo < 10 -> "${intToWords(hi)} oh ${intToWords(lo)}"
                    else -> "${intToWords(hi)} ${intToWords(lo)}"
                }
            }
            else -> intToWords(year)
        }
    }

    fun numberToOrdinal(n: Int): String {
        val special = mapOf(
            1 to "first", 2 to "second", 3 to "third", 5 to "fifth",
            8 to "eighth", 9 to "ninth", 12 to "twelfth"
        )
        if (n in special) return special[n]!!
        val word = intToWords(n)
        val lastIdx = word.lastIndexOfAny(charArrayOf(' ', '-'))
        val prefix = if (lastIdx >= 0) word.substring(0, lastIdx + 1) else ""
        val last = if (lastIdx >= 0) word.substring(lastIdx + 1) else word
        val ordLast = when (last) {
            "one" -> "first"
            "two" -> "second"
            "three" -> "third"
            "five" -> "fifth"
            "eight" -> "eighth"
            "nine" -> "ninth"
            "twelve" -> "twelfth"
            else -> when {
                last.endsWith("y") -> last.dropLast(1) + "ieth"
                else -> last + "th"
            }
        }
        return prefix + ordLast
    }

    fun intToWords(value: Int): String = longToWords(value.toLong())

    fun longToWords(value: Long): String {
        if (value == 0L) return "zero"
        if (value < 0L) return "minus ${longToWords(abs(value))}"
        if (value > 999_999_999_999L) return value.toString()

        val scales = listOf(
            1_000_000_000L to "billion",
            1_000_000L to "million",
            1_000L to "thousand"
        )
        var remainder = value
        val parts = mutableListOf<String>()
        for ((scale, name) in scales) {
            if (remainder >= scale) {
                val chunk = (remainder / scale).toInt()
                parts.add("${underThousand(chunk)} $name")
                remainder %= scale
            }
        }
        if (remainder > 0L) {
            parts.add(underThousand(remainder.toInt()))
        }
        return parts.joinToString(" ")
    }

    private fun underThousand(n: Int): String {
        return when {
            n < 20 -> ONES[n]
            n < 100 -> {
                val ten = TENS[n / 10]
                val rem = n % 10
                if (rem == 0) ten else "$ten ${ONES[rem]}"
            }
            else -> {
                val hundred = "${ONES[n / 100]} hundred"
                val rem = n % 100
                if (rem == 0) hundred else "$hundred ${underThousand(rem)}"
            }
        }
    }
}
