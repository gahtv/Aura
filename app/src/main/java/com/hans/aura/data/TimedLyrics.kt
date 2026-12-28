package com.hans.aura.data

/**
 * One word inside a word-timed lyric line.
 *
 * [startMs] and optional source-provided [endMs] are on the playback clock.
 */
data class TimedWord(
    val startMs: Long,
    val text: String,
    val endMs: Long? = null
)

/**
 * A lyric line a backend was able to time down to individual words.
 *
 * Neutral on purpose: this is not a backend-specific JSON DTO and not the LRC parser's
 * [LyricLine] — an implementation maps its own payload onto this shape, and a
 * source that cannot time words simply never produces one (see
 * [MusicSource.lyricsTimed]).
 *
 * [adlib] is optional background-vocal text with independent timing.
 */
data class TimedLyricLine(
    val startMs: Long,
    val text: String,
    val translation: LyricAdlib? = null,
    val romanization: LyricAdlib? = null,
    val words: List<TimedWord> = emptyList(),
    val voice: LyricVoice? = null,
    val adlib: LyricAdlib? = null,
    val credits: LyricCredits = LyricCredits(),
    val part: Int = 0,
    val endMs: Long? = null
)

internal fun LyricLine.toTimedLyricLine() =
    TimedLyricLine(
        startMs, text, translation = translation, romanization = romanization, words = words, voice = voice,
        adlib = adlib, credits = credits, part = part, endMs = endMs
    )

internal fun TimedLyricLine.toLyricLine() =
    LyricLine(
        startMs, text, isSynced = true, words = words, voice = voice, adlib = adlib, credits = credits,
        part = part, translation = translation, romanization = romanization, endMs = endMs
    )

/** Exact display text (including spacing), optionally timed to the playback clock. */
/** The latest end of any word, known only when the last word has one; overlapping words may end out of order. */
internal fun List<TimedWord>.sungEnd(): Long? =
    lastOrNull()?.endMs?.let { last -> maxOf(last, maxOf { it.endMs ?: last }) }

/**
 * Latest known end of anything sung on a line: its explicit [LyricLine.endMs] or any word's own end,
 * even when the final word has none (a held syllable can outlast later open-ended words), or null
 * when nothing on the line has an end. Allocation-free so it can run per playback frame.
 */
internal fun LyricLine.effectiveEndMs(): Long? {
    var latest = endMs
    for (word in words) {
        val wordEnd = word.endMs ?: continue
        if (latest == null || wordEnd > latest) latest = wordEnd
    }
    return latest
}

data class AdlibSegment(val text: String, val startMs: Long? = null, val endMs: Long? = null)

/** Any lyric sub-line (adlib, translation or romanization), with optional independent timing. */
/**
 * [endMs] is the latest known end of the sub-line. [openEnded] marks a timed segment that has no end
 * even after container limits, so the sub-line as a whole has no bounded window.
 */
data class LyricAdlib(val segments: List<AdlibSegment>, val endMs: Long? = null, val openEnded: Boolean = false) {
    val text: String = segments.joinToString("") { it.text }
    internal val startMs = segments.mapNotNull { it.startMs }.minOrNull()
    val isTimed: Boolean get() = startMs != null

    /** End of this sub-line's own window, or null when some timed segment is open-ended. */
    private val boundedEndMs: Long? = when {
        openEnded -> null
        endMs != null -> endMs
        else -> segments.filter { it.startMs != null }
            .takeIf { timed -> timed.isNotEmpty() && timed.all { it.endMs != null } }
            ?.maxOf { it.endMs!! }
    }

    /** Whether [positionMs] is inside this sub-line's own timing, whatever its lead is doing. */
    internal fun isSungAt(positionMs: Long): Boolean =
        endMs != null && startMs != null && positionMs in startMs until endMs

    /**
     * [leadIsCurrent] keeps every timed segment live while the lead is the followed line. While the
     * lead only overlaps a newer line ([leadIsOverlapping]), a sub-line whose timed segments are all
     * bounded follows just its own window, and one with an open-ended segment keeps following the lead.
     */
    internal fun karaokeFills(
        positionMs: Long,
        leadIsCurrent: Boolean,
        leadIsOverlapping: Boolean = false
    ): List<KaraokeFill> {
        val ownEnd = boundedEndMs
        val active = leadIsCurrent || isSungAt(positionMs) || (leadIsOverlapping && (ownEnd == null || positionMs < ownEnd))
        var offset = 0
        return segments.flatMap { segment ->
            val start = segment.startMs
            val fills = if (active && start != null) {
                val next = segments.mapNotNull { it.startMs }.filter { it > start }.minOrNull()
                karaokeFills(TimedLyricLine(start, segment.text,
                    words = listOf(TimedWord(start, segment.text, segment.endMs ?: next))), positionMs, endMs)
            } else listOf(KaraokeFill(0, segment.text.length, 0f))
            fills.map { it.copy(start = it.start + offset, end = it.end + offset) }
                .also { offset += segment.text.length }
        }
    }
}

data class KaraokeFill(val start: Int, val end: Int, val fraction: Float)

fun wordFillFraction(word: TimedWord, endMs: Long, positionMs: Long): Float = when {
    positionMs < word.startMs -> 0f
    endMs <= word.startMs -> 1f
    else -> ((positionMs.toDouble() - word.startMs) / (endMs.toDouble() - word.startMs)).toFloat().coerceIn(0f, 1f)
}

/**
 * Ends use explicit word end, then next word start, then the line's own end, then the earlier of
 * next line start and a one-second cap. A next line start at or before the word start is ignored.
 */
fun karaokeFills(line: TimedLyricLine, positionMs: Long, nextLineStartMs: Long? = null): List<KaraokeFill> {
    val words = line.words.filter { it.text.isNotBlank() }
    fun fallback() = listOf(KaraokeFill(0, line.text.length,
        if (positionMs >= (words.firstOrNull()?.startMs ?: line.startMs)) 1f else 0f))
    if (words.isEmpty()) return fallback()
    val offsets = line.text.indices.filter { !line.text[it].isWhitespace() }
    val rebuilt = words.joinToString("") { it.text }.filterNot { it.isWhitespace() }
    if (!rebuilt.equals(offsets.map { line.text[it] }.joinToString(""), ignoreCase = true)) return fallback()
    var cursor = 0
    return words.mapIndexed { index, word ->
        val length = word.text.count { !it.isWhitespace() }
        val start = offsets[cursor]
        cursor += length
        val cap = word.startMs + 1000L
        val lineEnd = line.endMs?.takeIf { it > word.startMs }
        val nextStart = nextLineStartMs?.takeIf { it > word.startMs }
        val end = word.endMs ?: words.getOrNull(index + 1)?.startMs ?: lineEnd ?: minOf(nextStart ?: cap, cap)
        KaraokeFill(start, offsets[cursor - 1] + 1, wordFillFraction(word, end, positionMs))
    }
}
