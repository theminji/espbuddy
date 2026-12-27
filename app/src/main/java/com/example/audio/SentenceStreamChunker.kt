package com.example.audio

/**
 * Incrementally splits streamed LLM text into natural speech clauses/sentences so TTS can begin
 * synthesizing and playing before the full response finishes generating.
 */
class SentenceStreamChunker(
    private val minFirstClauseChars: Int = 22,
    private val maxBufferChars: Int = 110
) {
    private var emittedCount = 0
    private var hasEmittedAny = false
    private var lastFullText = ""

    companion object {
        private val ABBREVIATIONS = setOf(
            "dr.", "mr.", "mrs.", "ms.", "st.", "vs.", "etc.", "e.g.", "i.e.", "u.s.", "a.m.", "p.m."
        )

        /**
         * Splits a complete string into natural chunks for fast first-audio direct TTS playback.
         */
        fun splitComplete(text: String, minFirstClauseChars: Int = 22): List<String> {
            val chunker = SentenceStreamChunker(minFirstClauseChars = minFirstClauseChars)
            val out = mutableListOf<String>()
            out.addAll(chunker.push(text))
            chunker.flush()?.let { out.add(it) }
            return out
        }
    }

    /**
     * Feeds the latest cumulative text from a streaming generator and returns any newly ready
     * speech chunks (never emits a chunk that looks like a pending `TOOL:` directive).
     */
    fun push(accumulatedText: String): List<String> {
        lastFullText = accumulatedText
        if (accumulatedText.length <= emittedCount) return emptyList()

        // Wait until we are certain the model is not emitting a TOOL: command line.
        val leading = accumulatedText.trimStart()
        if (leading.isEmpty()) return emptyList()
        if (!hasEmittedAny) {
            val upper = leading.uppercase()
            if (upper.startsWith("TOOL:") ||
                (upper.length < 5 && "TOOL:".startsWith(upper)) ||
                leading.startsWith("{") ||
                leading.startsWith("```") ||
                (leading.length < 3 && "```".startsWith(leading))
            ) {
                return emptyList()
            }
        }

        val ready = mutableListOf<String>()
        while (true) {
            val pending = accumulatedText.substring(emittedCount)
            val splitLen = findEmitLength(pending) ?: break
            val chunk = pending.substring(0, splitLen).trim()
            emittedCount += splitLen
            if (chunk.isNotEmpty()) {
                hasEmittedAny = true
                ready.add(chunk)
            }
        }
        return ready
    }

    /**
     * Emits any remaining trailing text once generation finishes.
     */
    fun flush(): String? {
        if (emittedCount >= lastFullText.length) return null
        val tail = lastFullText.substring(emittedCount).trim()
        emittedCount = lastFullText.length
        return tail.takeIf { it.isNotEmpty() }?.also { hasEmittedAny = true }
    }

    private fun findEmitLength(pending: String): Int? {
        val trimmedStartOffset = pending.indexOfFirst { !it.isWhitespace() }
        if (trimmedStartOffset < 0) return null

        // 1. Always split on finished sentences or newlines.
        for (i in trimmedStartOffset until pending.length) {
            val ch = pending[i]
            if (ch == '\n') {
                val candidate = pending.substring(trimmedStartOffset, i).trim()
                if (candidate.isNotEmpty()) return i + 1
            }
            if ((ch == '.' || ch == '!' || ch == '?') && i + 1 < pending.length) {
                val next = pending[i + 1]
                if (!next.isWhitespace()) continue
                if (ch == '.' && isNonBreakingDot(pending, i)) continue
                val candidate = pending.substring(trimmedStartOffset, i + 1).trim()
                if (candidate.length >= 2) return i + 2
            }
        }

        // 2. For ultra-low time-to-first-audio, split the very first clause on comma/colon/semicolon/dash.
        val minClause = if (!hasEmittedAny) minFirstClauseChars else 52
        for (i in trimmedStartOffset until pending.length) {
            val ch = pending[i]
            if ((ch == ',' || ch == ';' || ch == ':' || ch == '—') && i + 1 < pending.length && pending[i + 1].isWhitespace()) {
                val candidate = pending.substring(trimmedStartOffset, i + 1).trim()
                if (candidate.length >= minClause && !isNumberComma(pending, i)) {
                    return i + 2
                }
            }
        }

        // 3. Hard ceiling so long unpunctuated output still starts speaking promptly.
        if (pending.length - trimmedStartOffset >= maxBufferChars) {
            val limit = (trimmedStartOffset + maxBufferChars).coerceAtMost(pending.length)
            val spaceIdx = pending.lastIndexOf(' ', limit)
            if (spaceIdx > trimmedStartOffset + 12) {
                return spaceIdx + 1
            }
        }

        return null
    }

    private fun isNonBreakingDot(text: String, dotIndex: Int): Boolean {
        val prev = if (dotIndex > 0) text[dotIndex - 1] else return true
        // Single-letter initials or decimals like "3." before whitespace
        if (prev.isDigit() && dotIndex + 1 < text.length && text[dotIndex + 1].isDigit()) return true
        // Extract preceding token including this dot
        var start = dotIndex
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        val token = text.substring(start, dotIndex + 1).lowercase()
        if (token in ABBREVIATIONS) return true
        if (token.length == 2 && token[0].isLetter()) return true // e.g., "A."
        return false
    }

    private fun isNumberComma(text: String, commaIndex: Int): Boolean {
        val prev = if (commaIndex > 0) text[commaIndex - 1] else return false
        val next = if (commaIndex + 1 < text.length) text[commaIndex + 1] else return false
        return prev.isDigit() && next.isDigit()
    }
}
