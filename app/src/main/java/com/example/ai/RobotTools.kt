package com.example.ai

import android.content.Context
import android.os.BatteryManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

sealed interface RobotToolCall {
    data class Weather(val city: String?) : RobotToolCall
    data object Time : RobotToolCall
    data object Battery : RobotToolCall
    data class Calculate(val expression: String) : RobotToolCall
    data object FlipCoin : RobotToolCall
    data class RollDice(val sides: Int = 6) : RobotToolCall
    data class SetTimer(val seconds: Int, val label: String = "Timer") : RobotToolCall
}

data class RobotToolResult(
    val toolName: String,
    val spokenReply: String,
    val timerSeconds: Int? = null,
    val timerLabel: String? = null
)

/**
 * Very small, reliable tool suite built for tiny on-device LLMs (Gemini Nano).
 * Includes real live weather via Open-Meteo (no API key needed), real phone battery level,
 * current time/date, safe arithmetic evaluation, coin flip, dice roll, and simple timers.
 */
object RobotTools {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Parses a tiny-LLM tool line like "TOOL: weather Seattle".
     */
    fun parseToolLine(modelOutput: String): RobotToolCall? {
        val line = modelOutput.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("TOOL:", ignoreCase = true) }
            ?: return null

        val rest = line.substringAfter(":").trim()
        val cmd = rest.substringBefore(" ").lowercase(Locale.US)
        val arg = rest.substringAfter(" ", "").trim()
        return when (cmd) {
            "weather" -> RobotToolCall.Weather(arg.ifBlank { null })
            "time", "date" -> RobotToolCall.Time
            "battery" -> RobotToolCall.Battery
            "calc", "calculate", "math" -> arg.takeIf { it.isNotBlank() }?.let { RobotToolCall.Calculate(it) }
            "coin", "flip" -> RobotToolCall.FlipCoin
            "dice", "roll" -> RobotToolCall.RollDice(arg.toIntOrNull()?.coerceIn(2, 1000) ?: 6)
            "timer" -> {
                val secs = arg.substringBefore(" ").toIntOrNull()?.coerceIn(1, 86400) ?: return null
                val label = arg.substringAfter(" ", "Timer").ifBlank { "Timer" }
                RobotToolCall.SetTimer(secs, label)
            }
            else -> null
        }
    }

    /**
     * Lightweight deterministic matcher so explicit requests work instantaneously even
     * on small quantized models or when Gemini Nano is unavailable.
     */
    fun detectDirectTool(userText: String): RobotToolCall? {
        val lower = userText.trim().lowercase(Locale.US)

        if (lower.contains("weather") || lower.contains("forecast") || lower.contains("temperature outside")) {
            val cityMatch = Regex("(?:in|for|at)\\s+([a-zA-Z\\s,.-]{2,40})\\??$").find(userText.trim())
            val city = cityMatch?.groupValues?.get(1)?.trim()?.trimEnd('?', '.', '!')?.takeIf {
                it.isNotBlank() && !it.equals("today", true) && !it.equals("outside", true)
            }
            return RobotToolCall.Weather(city)
        }

        if (lower.contains("what time") || lower.contains("current time") || lower == "time" ||
            lower.contains("what date") || lower.contains("what day is it") || lower.contains("today's date")
        ) {
            return RobotToolCall.Time
        }

        if (lower.contains("battery") || lower.contains("charge level")) {
            return RobotToolCall.Battery
        }

        if (lower.contains("flip a coin") || lower.contains("coin flip") || lower.contains("heads or tails")) {
            return RobotToolCall.FlipCoin
        }

        if (lower.contains("roll a d") || lower.contains("roll a dice") || lower.contains("roll a die") || lower.contains("roll dice")) {
            val dMatch = Regex("d(\\d{1,3})").find(lower)
            val sides = dMatch?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(2, 1000) ?: 6
            return RobotToolCall.RollDice(sides)
        }

        if (lower.contains("set a timer") || lower.startsWith("timer ")) {
            val m = Regex("(\\d+)\\s*(second|seconds|sec|s|minute|minutes|min|m|hour|hours|hr|h)?").find(lower)
            if (m != null) {
                val n = m.groupValues[1].toIntOrNull() ?: return null
                val unit = m.groupValues[2]
                val multiplier = when {
                    unit.startsWith("m") -> 60
                    unit.startsWith("h") -> 3600
                    else -> 1
                }
                val label = Regex("(?:for|named|called)\\s+([a-zA-Z ]{2,20})$").find(lower)
                    ?.groupValues?.get(1)?.trim() ?: "Timer"
                return RobotToolCall.SetTimer((n * multiplier).coerceIn(1, 86400), label)
            }
        }

        val calcPrefix = Regex("^(?:calculate|calc|what is|what's|solve|compute)\\s+(.+)$").find(lower)
        val candidateExpr = (calcPrefix?.groupValues?.get(1) ?: lower).trimEnd('?', '=', ' ')
        val cleanedExpr = candidateExpr
            .replace("times", "*")
            .replace("multiplied by", "*")
            .replace("x", "*")
            .replace("divided by", "/")
            .replace("plus", "+")
            .replace("minus", "-")
        if (cleanedExpr.any { it.isDigit() } && cleanedExpr.any { it in "+-*/^" } &&
            cleanedExpr.all { it.isDigit() || it in "+-*/^(). " }
        ) {
            return RobotToolCall.Calculate(cleanedExpr)
        }

        return null
    }

    suspend fun execute(
        context: Context,
        call: RobotToolCall,
        defaultCity: String
    ): RobotToolResult = withContext(Dispatchers.IO) {
        when (call) {
            is RobotToolCall.Time -> {
                val now = ZonedDateTime.now()
                val fmt = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy 'at' h:mm a", Locale.US)
                RobotToolResult("time", "It is ${now.format(fmt)}.")
            }

            is RobotToolCall.Battery -> {
                val bm = context.getSystemService(BatteryManager::class.java)
                val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                val charging = bm?.isCharging == true
                if (pct in 0..100) {
                    val state = if (charging) "and charging" else "on battery"
                    RobotToolResult("battery", "Phone battery is at $pct% $state.")
                } else {
                    RobotToolResult("battery", "Battery level is unavailable on this device.")
                }
            }

            is RobotToolCall.FlipCoin -> {
                val side = if (Random.nextBoolean()) "heads" else "tails"
                RobotToolResult("coin", "It landed on $side.")
            }

            is RobotToolCall.RollDice -> {
                val roll = Random.nextInt(1, call.sides + 1)
                RobotToolResult("dice", "Rolled a $roll on a ${call.sides}-sided die.")
            }

            is RobotToolCall.SetTimer -> {
                val desc = formatSeconds(call.seconds)
                RobotToolResult(
                    toolName = "timer",
                    spokenReply = "Timer set for $desc.",
                    timerSeconds = call.seconds,
                    timerLabel = call.label
                )
            }

            is RobotToolCall.Calculate -> {
                val value = evaluateMath(call.expression)
                if (value != null && value.isFinite()) {
                    val formatted = if (value == value.roundToInt().toDouble() && kotlin.math.abs(value) < 1e9) {
                        value.roundToInt().toString()
                    } else {
                        String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
                    }
                    RobotToolResult("calc", "The answer is $formatted.")
                } else {
                    RobotToolResult("calc", "Could not calculate ${call.expression}.")
                }
            }

            is RobotToolCall.Weather -> {
                val cityQuery = (call.city?.takeIf { it.isNotBlank() } ?: defaultCity.ifBlank { "Seattle" }).trim()
                fetchOpenMeteoWeather(cityQuery)
            }
        }
    }

    private fun fetchOpenMeteoWeather(city: String): RobotToolResult {
        return try {
            val encoded = URLEncoder.encode(city, "UTF-8")
            val geoJson = httpGet("https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&format=json")
            val results = json.parseToJsonElement(geoJson).jsonObject["results"]?.jsonArray
            val first = results?.firstOrNull()?.jsonObject
                ?: return RobotToolResult("weather", "Could not find weather for $city.")

            val name = first["name"]?.jsonPrimitive?.content ?: city
            val lat = first["latitude"]?.jsonPrimitive?.doubleOrNull ?: return RobotToolResult("weather", "Invalid coordinates for $city.")
            val lon = first["longitude"]?.jsonPrimitive?.doubleOrNull ?: return RobotToolResult("weather", "Invalid coordinates for $city.")

            val forecastUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code,wind_speed_10m" +
                "&daily=temperature_2m_max,temperature_2m_min&temperature_unit=fahrenheit&wind_speed_unit=mph&forecast_days=1"
            val weatherJson = httpGet(forecastUrl)
            val root = json.parseToJsonElement(weatherJson).jsonObject
            val current = root["current"]?.jsonObject
            val daily = root["daily"]?.jsonObject

            val temp = current?.get("temperature_2m")?.jsonPrimitive?.doubleOrNull?.roundToInt()
            val code = current?.get("weather_code")?.jsonPrimitive?.intOrNull ?: 0
            val wind = current?.get("wind_speed_10m")?.jsonPrimitive?.doubleOrNull?.roundToInt()
            val high = daily?.get("temperature_2m_max")?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull?.roundToInt()
            val low = daily?.get("temperature_2m_min")?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull?.roundToInt()
            val cond = wmoCodeLabel(code)

            val summary = buildString {
                append("In $name, it is ")
                if (temp != null) append("$temp°F and ")
                append("$cond.")
                if (high != null && low != null) append(" High $high°F, low $low°F.")
                if (wind != null && wind >= 5) append(" Wind $wind mph.")
            }
            RobotToolResult("weather", summary)
        } catch (t: Throwable) {
            RobotToolResult("weather", "Weather lookup failed for $city: ${t.localizedMessage ?: "offline"}.")
        }
    }

    private fun httpGet(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 6000
            readTimeout = 6000
        }
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun wmoCodeLabel(code: Int): String = when (code) {
        0 -> "clear"
        1, 2 -> "partly cloudy"
        3 -> "overcast"
        45, 48 -> "foggy"
        51, 53, 55 -> "drizzling"
        61, 63, 65 -> "raining"
        71, 73, 75 -> "snowing"
        80, 81, 82 -> "rain showers"
        95, 96, 99 -> "thunderstorms"
        else -> "fair"
    }

    private fun formatSeconds(totalSeconds: Int): String {
        val hrs = totalSeconds / 3600
        val mins = (totalSeconds % 3600) / 60
        val secs = totalSeconds % 60
        return buildList {
            if (hrs > 0) add("$hrs ${if (hrs == 1) "hour" else "hours"}")
            if (mins > 0) add("$mins ${if (mins == 1) "minute" else "minutes"}")
            if (secs > 0 || isEmpty()) add("$secs ${if (secs == 1) "second" else "seconds"}")
        }.joinToString(" ")
    }

    /**
     * Safe recursive-descent arithmetic evaluator (+, -, *, /, ^, parentheses).
     */
    fun evaluateMath(input: String): Double? {
        return runCatching {
            val expr = input.replace(" ", "")
            var pos = -1
            var ch = -1
            fun nextChar() { ch = if (++pos < expr.length) expr[pos].code else -1 }
            fun eat(charToEat: Int): Boolean {
                if (ch == charToEat) { nextChar(); return true }
                return false
            }
            fun parseExpression(): Double {
                fun parseTerm(): Double {
                    fun parseFactor(): Double {
                        if (eat('+'.code)) return parseFactor()
                        if (eat('-'.code)) return -parseFactor()
                        var x: Double
                        val startPos = pos
                        if (eat('('.code)) {
                            x = parseExpression()
                            if (!eat(')'.code)) error("Missing closing parenthesis")
                        } else if (ch in '0'.code..'9'.code || ch == '.'.code) {
                            while (ch in '0'.code..'9'.code || ch == '.'.code) nextChar()
                            x = expr.substring(startPos, pos).toDouble()
                        } else {
                            error("Unexpected char")
                        }
                        if (eat('^'.code)) x = x.pow(parseFactor())
                        return x
                    }
                    var x = parseFactor()
                    while (true) {
                        x = when {
                            eat('*'.code) -> x * parseFactor()
                            eat('/'.code) -> x / parseFactor()
                            else -> return x
                        }
                    }
                }
                var x = parseTerm()
                while (true) {
                    x = when {
                        eat('+'.code) -> x + parseTerm()
                        eat('-'.code) -> x - parseTerm()
                        else -> return x
                    }
                }
            }
            nextChar()
            val result = parseExpression()
            if (pos < expr.length) null else result
        }.getOrNull()
    }
}
