package com.example.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Real HTTPS web search, Wikipedia summary, and SSRF-safe webpage reader with zero API keys.
 */
object WebTools {

    private val json = Json { ignoreUnknownKeys = true }
    private const val USER_AGENT = "BotBridgeAgent/4.0 (Android; local desk assistant)"
    private const val MAX_FETCH_BYTES = 512 * 1024

    fun webSearch(query: String, maxResults: Int = 5): Pair<JsonObject, String> {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            val err = buildJsonObject { put("error", "Search query is empty") }
            return err to "Empty search query."
        }
        val limit = maxResults.coerceIn(1, 8)
        val results = mutableListOf<JsonObject>()
        var sourceUsed = "none"

        // 1. DuckDuckGo Instant Answer API (fast, structured JSON, no key)
        runCatching {
            val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
            val body = httpGetSafe("https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1")
            val root = json.parseToJsonElement(body).jsonObject
            val abstractText = root["AbstractText"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val abstractUrl = root["AbstractURL"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val heading = root["Heading"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            if (abstractText.isNotEmpty()) {
                results.add(buildJsonObject {
                    put("title", heading.ifBlank { cleanQuery })
                    put("snippet", abstractText.take(360))
                    put("url", abstractUrl)
                    put("source", "duckduckgo_instant")
                })
                sourceUsed = "duckduckgo"
            }
            val topics = root["RelatedTopics"]?.jsonArray
            if (topics != null) {
                for (item in topics) {
                    if (results.size >= limit) break
                    val obj = item as? JsonObject ?: continue
                    val text = obj["Text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val firstUrl = obj["FirstURL"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (text.isNotEmpty() && firstUrl.isNotEmpty()) {
                        results.add(buildJsonObject {
                            put("title", text.substringBefore(" - ").take(80))
                            put("snippet", text.take(260))
                            put("url", firstUrl)
                            put("source", "duckduckgo_instant")
                        })
                        sourceUsed = "duckduckgo"
                    }
                }
            }
        }

        // 2. DuckDuckGo HTML Lite (real web search results when Instant Answer is sparse)
        if (results.size < limit) {
            runCatching {
                val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
                val html = httpGetSafe("https://lite.duckduckgo.com/lite/?q=$encoded")
                val linkRegex = Regex(
                    """<a[^>]*class=["']result-link["'][^>]*href=["']([^"']+)["'][^>]*>(.*?)</a>""",
                    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
                )
                val snippetRegex = Regex(
                    """<td[^>]*class=["']result-snippet["'][^>]*>(.*?)</td>""",
                    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
                )
                val links = linkRegex.findAll(html).toList()
                val snippets = snippetRegex.findAll(html).toList()
                for (i in links.indices) {
                    if (results.size >= limit) break
                    val rawHref = decodeHtmlEntities(links[i].groupValues[1])
                    val resolvedUrl = unwrapDuckDuckGoRedirect(rawHref)
                    val title = stripHtml(links[i].groupValues[2]).take(120)
                    val snippet = snippets.getOrNull(i)?.groupValues?.get(1)?.let { stripHtml(it) }?.take(280).orEmpty()
                    if (title.isNotBlank() && resolvedUrl.startsWith("http") &&
                        results.none { it["url"]?.jsonPrimitive?.contentOrNull == resolvedUrl }
                    ) {
                        results.add(buildJsonObject {
                            put("title", title)
                            put("snippet", snippet)
                            put("url", resolvedUrl)
                            put("source", "duckduckgo_web")
                        })
                        sourceUsed = if (sourceUsed == "none") "duckduckgo_web" else "$sourceUsed+web"
                    }
                }
            }
        }

        // 3. Wikipedia MediaWiki search fallback for factual queries
        if (results.size < limit) {
            runCatching {
                val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
                val wikiJson = httpGetSafe(
                    "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=$limit&format=json"
                )
                val searchArr = json.parseToJsonElement(wikiJson).jsonObject["query"]
                    ?.jsonObject?.get("search")?.jsonArray ?: JsonArray(emptyList())
                for (el in searchArr) {
                    if (results.size >= limit) break
                    val obj = el.jsonObject
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val snippet = obj["snippet"]?.jsonPrimitive?.contentOrNull?.let { stripHtml(it) }.orEmpty()
                    if (title.isNotBlank()) {
                        val pageUrl = "https://en.wikipedia.org/wiki/${URLEncoder.encode(title.replace(' ', '_'), "UTF-8")}"
                        if (results.none { it["url"]?.jsonPrimitive?.contentOrNull == pageUrl }) {
                            results.add(buildJsonObject {
                                put("title", title)
                                put("snippet", snippet.take(280))
                                put("url", pageUrl)
                                put("source", "wikipedia")
                            })
                            sourceUsed = if (sourceUsed == "none") "wikipedia" else "$sourceUsed+wiki"
                        }
                    }
                }
            }
        }

        val payload = buildJsonObject {
            put("query", cleanQuery)
            put("source", sourceUsed)
            put("count", results.size)
            put("results", buildJsonArray { results.forEach { add(it) } })
        }
        val summary = if (results.isEmpty()) {
            "No web results found for \"$cleanQuery\" (offline or blocked)."
        } else {
            val top = results.first()["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
            "${results.size} result(s) for \"$cleanQuery\"; top: $top"
        }
        return payload to summary
    }

    fun wikipediaSummary(topic: String): Pair<JsonObject, String> {
        val clean = topic.trim()
        if (clean.isEmpty()) {
            return buildJsonObject { put("error", "Topic is empty") } to "Empty topic."
        }
        return try {
            val slug = URLEncoder.encode(clean.replace(' ', '_'), "UTF-8")
            val body = httpGetSafe("https://en.wikipedia.org/api/rest_v1/page/summary/$slug")
            val root = json.parseToJsonElement(body).jsonObject
            val title = root["title"]?.jsonPrimitive?.contentOrNull ?: clean
            val extract = root["extract"]?.jsonPrimitive?.contentOrNull.orEmpty().take(900)
            val description = root["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val pageUrl = root["content_urls"]?.jsonObject?.get("desktop")?.jsonObject?.get("page")?.jsonPrimitive?.contentOrNull.orEmpty()
            val out = buildJsonObject {
                put("title", title)
                put("description", description)
                put("summary", extract)
                put("url", pageUrl)
            }
            out to "$title: ${extract.take(120)}"
        } catch (t: Throwable) {
            val err = buildJsonObject {
                put("error", "Wikipedia lookup failed for \"$clean\": ${t.localizedMessage ?: "offline"}")
            }
            err to "Wikipedia lookup failed for \"$clean\""
        }
    }

    /**
     * Fetches readable text from a public HTTPS URL with strict SSRF protection
     * (blocks non-HTTPS, localhost, RFC1918 private ranges, link-local, loopback, multicast).
     */
    fun fetchWebpage(rawUrl: String, maxChars: Int = 2200): Pair<JsonObject, String> {
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return buildJsonObject { put("error", "Invalid URL: $trimmed") } to "Invalid URL"

        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "https") {
            return buildJsonObject { put("error", "Only https:// URLs are allowed for safety") } to "Blocked non-HTTPS URL"
        }

        val host = uri.host?.lowercase().orEmpty()
        if (!isPublicSafeHost(host)) {
            return buildJsonObject { put("error", "Blocked private or local host: $host") } to "Blocked unsafe host"
        }

        return try {
            val raw = httpGetSafe(trimmed, maxBytes = MAX_FETCH_BYTES)
            val titleMatch = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(raw)
            val title = titleMatch?.groupValues?.get(1)?.let { stripHtml(it) }?.take(140).orEmpty()
            val text = stripHtml(raw).take(maxChars.coerceIn(200, 4000))
            val out = buildJsonObject {
                put("url", trimmed)
                put("title", title)
                put("content", text)
                put("truncated", text.length >= maxChars.coerceIn(200, 4000))
            }
            out to "Fetched ${title.ifBlank { host }} (${text.length} chars)"
        } catch (t: Throwable) {
            val err = buildJsonObject {
                put("error", "Failed to fetch $trimmed: ${t.localizedMessage ?: "network error"}")
            }
            err to "Fetch failed for $host"
        }
    }

    fun isPublicSafeHost(host: String): Boolean {
        if (host.isBlank()) return false
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return false
        return try {
            val addrs = InetAddress.getAllByName(host)
            addrs.isNotEmpty() && addrs.all { addr ->
                !addr.isLoopbackAddress &&
                    !addr.isAnyLocalAddress &&
                    !addr.isLinkLocalAddress &&
                    !addr.isSiteLocalAddress &&
                    !addr.isMulticastAddress &&
                    !isCarrierGradeNat(addr)
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isCarrierGradeNat(addr: InetAddress): Boolean {
        val bytes = addr.address
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 100 && b1 in 64..127) return true
        }
        return false
    }

    private fun unwrapDuckDuckGoRedirect(rawHref: String): String {
        val href = if (rawHref.startsWith("//")) "https:$rawHref" else rawHref
        val uddg = Regex("[?&]uddg=([^&]+)").find(href)?.groupValues?.get(1)
        return if (uddg != null) {
            runCatching { java.net.URLDecoder.decode(uddg, "UTF-8") }.getOrDefault(href)
        } else {
            href
        }
    }

    internal fun httpGetSafe(urlString: String, maxBytes: Int = MAX_FETCH_BYTES): String {
        var currentUrl = urlString
        var redirects = 0
        while (redirects < 4) {
            val uri = URI(currentUrl)
            if (uri.scheme?.lowercase() != "https") error("Non-HTTPS redirect blocked")
            if (!isPublicSafeHost(uri.host?.lowercase().orEmpty())) error("Private/local host blocked")

            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 6000
                readTimeout = 7000
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json,text/html,text/plain,*/*")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: error("Redirect missing Location header")
                    currentUrl = URI(currentUrl).resolve(loc).toString()
                    redirects++
                    continue
                }
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    ?: error("HTTP $code")
                val bytes = stream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (total < maxBytes) {
                        val read = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        total += read
                    }
                    out.toByteArray()
                }
                val text = String(bytes, StandardCharsets.UTF_8)
                if (code !in 200..299) error("HTTP $code: ${text.take(120)}")
                return text
            } finally {
                conn.disconnect()
            }
        }
        error("Too many redirects")
    }

    internal fun stripHtml(html: String): String {
        return html
            .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("<[^>]+>"), " ")
            .let(::decodeHtmlEntities)
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
            .replace("&#x27;", "'")
            .replace("&#x2F;", "/")
            .replace(Regex("&#(\\d+);")) { m ->
                m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
            }
    }
}
