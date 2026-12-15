package com.jirofetch.app.engine.srt

import com.google.gson.JsonParser
import java.util.Locale
import kotlin.math.max

enum class CaptionInputFormat {
    YOUTUBE_JSON3,
    YOUTUBE_XML,
    WEBVTT,
    SRT,
    YOUTUBE_TRANSCRIPT,
    UNKNOWN
}

data class SrtCue(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class SrtCleanOptions(
    val stripSoundTags: Boolean = true,
    val smartMergeFragments: Boolean = true,
    val preventOverlaps: Boolean = true,
    val minCueDurationMs: Long = 500L,
    val maxMergedChars: Int = 145
)

data class SrtConversionResult(
    val detectedFormat: CaptionInputFormat,
    val cues: List<SrtCue>,
    val srtText: String
)

/**
 * Converts YouTube JSON3, XML timedtext, WebVTT, raw SRT, and YouTube Transcript
 * text into clean, deduplicated, zero-overlap `.srt` files.
 */
object SrtConverterEngine {

    private val srtTimeRegex = Regex("""(\d+):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d+):(\d{2}):(\d{2})[,.](\d{1,3})""")
    private val vttTimeRegex = Regex("""(?:(\d+):)?(\d{2}):(\d{2})[.,](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{2}):(\d{2})[.,](\d{1,3})""")
    private val ytInlineLineRegex = Regex("""^\s*\[?(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?:[,.](\d{1,3}))?\]?\s*(.*)$""")
    private val ytBareTimeRegex = Regex("""^\s*\[?(?:(\d+):)?(\d{1,2}):(\d{2})(?:[,.](\d{1,3}))?\]?\s*$""")
    private val htmlOrVttTagRegex = Regex("""<[^>]+>""")
    private val numericEntityRegex = Regex("""&#(\d+);""")
    private val bracketSoundTagRegex = Regex("""\[(?:music|applause|laughter|cheering|singing|sound|sfx|inaudible|foreign|noise)[^\]]*\]|\((?:music|applause|laughter|singing|inaudible)[^)]*\)|♪+""", RegexOption.IGNORE_CASE)
    private val xmlPRegex = Regex("""<p\b([^>]*)>(.*?)</p>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val xmlTextRegex = Regex("""<text\b([^>]*)>(.*?)</text>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val noSpaceJoinSuffixes = setOf("n't", "'ll", "'re", "'ve", "'m", "'s", "'d")

    fun detectFormat(rawContent: String): CaptionInputFormat {
        val trimmed = rawContent.replace("\uFEFF", "").trim()
        if (trimmed.isEmpty()) return CaptionInputFormat.UNKNOWN
        if (trimmed.startsWith("{") && trimmed.contains("\"events\"")) return CaptionInputFormat.YOUTUBE_JSON3
        if ((trimmed.startsWith("<?xml", ignoreCase = true) || trimmed.startsWith("<timedtext", ignoreCase = true) || trimmed.startsWith("<transcript", ignoreCase = true)) &&
            (trimmed.contains("<p ") || trimmed.contains("<text "))
        ) {
            return CaptionInputFormat.YOUTUBE_XML
        }
        if (trimmed.startsWith("WEBVTT", ignoreCase = true)) return CaptionInputFormat.WEBVTT
        if (srtTimeRegex.containsMatchIn(trimmed)) return CaptionInputFormat.SRT
        if (vttTimeRegex.containsMatchIn(trimmed)) return CaptionInputFormat.WEBVTT
        if (trimmed.lines().any { ytBareTimeRegex.matches(it) || ytInlineLineRegex.matches(it) }) {
            return CaptionInputFormat.YOUTUBE_TRANSCRIPT
        }
        return CaptionInputFormat.UNKNOWN
    }

    fun convert(rawContent: String, options: SrtCleanOptions = SrtCleanOptions()): SrtConversionResult {
        val normalized = rawContent.replace("\uFEFF", "").replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) {
            return SrtConversionResult(CaptionInputFormat.UNKNOWN, emptyList(), "")
        }
        val format = detectFormat(normalized)
        val rawCues = when (format) {
            CaptionInputFormat.YOUTUBE_JSON3 -> parseJson3(normalized, options)
            CaptionInputFormat.YOUTUBE_XML -> parseTimedTextXml(normalized, options)
            CaptionInputFormat.WEBVTT -> parseWebVtt(normalized, options)
            CaptionInputFormat.SRT -> parseStandardSrt(normalized, options)
            CaptionInputFormat.YOUTUBE_TRANSCRIPT -> parseTimestampedTranscript(normalized, options)
            CaptionInputFormat.UNKNOWN -> emptyList()
        }

        val postProcessed = finalizeCues(rawCues, options, isDiscreteFragmentSource = format in setOf(
            CaptionInputFormat.YOUTUBE_JSON3,
            CaptionInputFormat.YOUTUBE_XML,
            CaptionInputFormat.YOUTUBE_TRANSCRIPT
        ))
        return SrtConversionResult(
            detectedFormat = format,
            cues = postProcessed,
            srtText = formatAsSrt(postProcessed)
        )
    }

    private fun parseJson3(jsonRaw: String, options: SrtCleanOptions): List<SrtCue> {
        val root = runCatching { JsonParser.parseString(jsonRaw).asJsonObject }.getOrNull() ?: return emptyList()
        val events = root.getAsJsonArray("events") ?: return emptyList()
        val out = mutableListOf<SrtCue>()

        for (i in 0 until events.size()) {
            val ev = events[i].asJsonObject
            val startMs = ev.get("tStartMs")?.asLong ?: continue
            val segs = ev.getAsJsonArray("segs") ?: continue
            val rawText = buildString {
                for (s in segs) {
                    append(s.asJsonObject.get("utf8")?.asString.orEmpty())
                }
            }
            val cleaned = cleanText(rawText, options.stripSoundTags)
            if (cleaned.isBlank()) continue
            val durMs = ev.get("dDurationMs")?.asLong?.takeIf { it > 0L } ?: 2_500L
            out += SrtCue(index = out.size + 1, startMs = startMs, endMs = startMs + durMs, text = cleaned)
        }
        return out
    }

    private fun parseTimedTextXml(xmlRaw: String, options: SrtCleanOptions): List<SrtCue> {
        val out = mutableListOf<SrtCue>()
        val pMatches = xmlPRegex.findAll(xmlRaw).toList()
        if (pMatches.isNotEmpty()) {
            for (m in pMatches) {
                val attrs = m.groupValues[1]
                val tMs = extractXmlAttr(attrs, "t")?.toLongOrNull() ?: continue
                val dMs = extractXmlAttr(attrs, "d")?.toLongOrNull()?.takeIf { it > 0L } ?: 2_200L
                val text = cleanText(m.groupValues[2], options.stripSoundTags)
                if (text.isBlank()) continue
                out += SrtCue(index = out.size + 1, startMs = tMs, endMs = tMs + dMs, text = text)
            }
            return out
        }

        for (m in xmlTextRegex.findAll(xmlRaw)) {
            val attrs = m.groupValues[1]
            val startSec = extractXmlAttr(attrs, "start")?.toDoubleOrNull() ?: continue
            val durSec = extractXmlAttr(attrs, "dur")?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 2.2
            val text = cleanText(m.groupValues[2], options.stripSoundTags)
            if (text.isBlank()) continue
            val startMs = (startSec * 1000.0).toLong()
            val endMs = ((startSec + durSec) * 1000.0).toLong()
            out += SrtCue(index = out.size + 1, startMs = startMs, endMs = endMs, text = text)
        }
        return out
    }

    private fun parseWebVtt(vttContent: String, options: SrtCleanOptions): List<SrtCue> {
        val blocks = vttContent.split(Regex("""\n\s*\n"""))
        val out = mutableListOf<SrtCue>()
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val head = lines.first()
            if (head.startsWith("WEBVTT", ignoreCase = true) ||
                head.startsWith("NOTE", ignoreCase = true) ||
                head.startsWith("STYLE", ignoreCase = true) ||
                head.startsWith("REGION", ignoreCase = true)
            ) {
                continue
            }
            val timeIdx = lines.indexOfFirst { vttTimeRegex.containsMatchIn(it) }
            if (timeIdx < 0) continue
            val m = vttTimeRegex.find(lines[timeIdx]) ?: continue
            val startMs = toMs(m.groupValues[1].ifBlank { "0" }, m.groupValues[2], m.groupValues[3], m.groupValues[4])
            val endMs = toMs(m.groupValues[5].ifBlank { "0" }, m.groupValues[6], m.groupValues[7], m.groupValues[8])
            val cleanedLines = lines.drop(timeIdx + 1)
                .map { cleanText(it, options.stripSoundTags) }
                .filter { it.isNotBlank() }
            if (cleanedLines.isEmpty()) continue

            val prevText = out.lastOrNull()?.text.orEmpty()
            val deduped = if (cleanedLines.size >= 2 && prevText.endsWith(cleanedLines.first())) {
                cleanedLines.drop(1).joinToString(" ")
            } else {
                cleanedLines.joinToString(" ")
            }.trim()
            if (deduped.isBlank() || deduped == prevText) continue
            out += SrtCue(index = out.size + 1, startMs = startMs, endMs = endMs.coerceAtLeast(startMs + 300L), text = deduped)
        }
        return out
    }

    private fun parseStandardSrt(srtContent: String, options: SrtCleanOptions): List<SrtCue> {
        val blocks = srtContent.split(Regex("""\n\s*\n"""))
        val out = mutableListOf<SrtCue>()
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val timeIdx = lines.indexOfFirst { srtTimeRegex.containsMatchIn(it) }
            if (timeIdx < 0) continue
            val m = srtTimeRegex.find(lines[timeIdx]) ?: continue
            val startMs = toMs(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4])
            val endMs = toMs(m.groupValues[5], m.groupValues[6], m.groupValues[7], m.groupValues[8])
            val text = cleanText(lines.drop(timeIdx + 1).joinToString(" "), options.stripSoundTags)
            if (text.isBlank()) continue
            out += SrtCue(index = out.size + 1, startMs = startMs, endMs = endMs.coerceAtLeast(startMs + 300L), text = text)
        }
        return out
    }

    private fun parseTimestampedTranscript(raw: String, options: SrtCleanOptions): List<SrtCue> {
        val lines = raw.lines()
        val entries = mutableListOf<SrtCue>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.isEmpty()) {
                i++
                continue
            }
            val bare = ytBareTimeRegex.matchEntire(line)
            if (bare != null) {
                val tsMs = toMs(bare.groupValues[1].ifBlank { "0" }, bare.groupValues[2], bare.groupValues[3], bare.groupValues[4].ifBlank { "0" })
                val parts = mutableListOf<String>()
                var j = i + 1
                while (j < lines.size) {
                    val nextLine = lines[j].trim()
                    if (nextLine.isEmpty()) {
                        j++
                        continue
                    }
                    if (ytBareTimeRegex.matches(nextLine) || ytInlineLineRegex.matches(nextLine)) break
                    parts += nextLine
                    j++
                }
                val combined = cleanText(parts.joinToString(" "), options.stripSoundTags)
                if (combined.isNotBlank()) {
                    entries += SrtCue(index = entries.size + 1, startMs = tsMs, endMs = tsMs + 2_500L, text = combined)
                }
                i = j
                continue
            }

            val inline = ytInlineLineRegex.matchEntire(line)
            if (inline != null) {
                val tsMs = toMs(inline.groupValues[1].ifBlank { "0" }, inline.groupValues[2], inline.groupValues[3], inline.groupValues[4].ifBlank { "0" })
                val text = cleanText(inline.groupValues[5], options.stripSoundTags)
                if (text.isNotBlank()) {
                    entries += SrtCue(index = entries.size + 1, startMs = tsMs, endMs = tsMs + 2_500L, text = text)
                }
            }
            i++
        }
        return entries
    }

    private fun finalizeCues(
        cues: List<SrtCue>,
        options: SrtCleanOptions,
        isDiscreteFragmentSource: Boolean
    ): List<SrtCue> {
        if (cues.isEmpty()) return emptyList()
        val working = if (options.smartMergeFragments && isDiscreteFragmentSource) {
            mergeCueFragments(cues, options.maxMergedChars)
        } else {
            cues
        }

        // Deduplicate consecutive identical lines
        val deduped = mutableListOf<SrtCue>()
        for (cue in working) {
            val prev = deduped.lastOrNull()
            if (prev != null && prev.text == cue.text && cue.startMs <= prev.endMs + 250L) {
                deduped[deduped.lastIndex] = prev.copy(endMs = max(prev.endMs, cue.endMs))
            } else {
                deduped += cue
            }
        }

        if (!options.preventOverlaps) {
            return deduped.mapIndexed { idx, cue -> cue.copy(index = idx + 1) }
        }

        val resolved = deduped.toMutableList()
        for (idx in resolved.indices) {
            val cur = resolved[idx]
            val next = resolved.getOrNull(idx + 1)
            val wordCount = cur.text.split(Regex("""\s+""")).count { it.isNotBlank() }
            val estDur = max(1_400L, wordCount * 380L).coerceAtMost(9_000L)
            var endMs = max(cur.endMs, cur.startMs + options.minCueDurationMs)
            if (isDiscreteFragmentSource && cur.endMs - cur.startMs > 9_000L) {
                endMs = cur.startMs + estDur
            }
            if (next != null && endMs > next.startMs - 10L) {
                val gapTight = next.startMs - 10L
                endMs = if (gapTight > cur.startMs + 250L) gapTight else max(cur.startMs + 250L, next.startMs)
            }
            resolved[idx] = cur.copy(index = idx + 1, endMs = max(endMs, cur.startMs + 250L))
        }
        return resolved
    }

    internal fun mergeCueFragments(cues: List<SrtCue>, maxMergedChars: Int = 145): List<SrtCue> {
        if (cues.isEmpty()) return emptyList()
        val out = mutableListOf<SrtCue>()
        var curStart = cues.first().startMs
        var prevStart = curStart
        var curEnd = cues.first().endMs
        var curText = cues.first().text.trim()

        for (i in 1 until cues.size) {
            val next = cues[i]
            val nextText = next.text.trim()
            if (nextText.isEmpty()) continue

            val stepGapMs = (next.startMs - prevStart).coerceAtLeast(0L)
            val totalSpanMs = (next.startMs - curStart).coerceAtLeast(0L)
            val isPunctOrContraction = startsWithPunctuationOrContraction(nextText)
            val isMidWord = looksLikeMidWordSplit(curText, nextText)
            val curEndsSentence = endsSentence(curText)

            val shouldAttachNoSpace = isPunctOrContraction || isMidWord
            val shouldMergeWithSpace = !curEndsSentence &&
                stepGapMs <= 7_000L &&
                totalSpanMs <= 16_000L &&
                (curText.length + nextText.length + 1) <= maxMergedChars

            if (shouldAttachNoSpace) {
                curText += nextText
                prevStart = next.startMs
                curEnd = max(curEnd, next.endMs)
            } else if (shouldMergeWithSpace) {
                curText = "$curText $nextText"
                prevStart = next.startMs
                curEnd = max(curEnd, next.endMs)
            } else {
                out += SrtCue(index = out.size + 1, startMs = curStart, endMs = max(curEnd, prevStart + 500L), text = curText.trim())
                curStart = next.startMs
                prevStart = next.startMs
                curEnd = next.endMs
                curText = nextText
            }
        }
        if (curText.isNotBlank()) {
            out += SrtCue(index = out.size + 1, startMs = curStart, endMs = max(curEnd, prevStart + 500L), text = curText.trim())
        }
        return out
    }

    fun formatAsSrt(cues: List<SrtCue>): String = buildString {
        cues.forEachIndexed { idx, cue ->
            if (idx > 0) append("\n")
            append(idx + 1).append('\n')
            append(formatSrtTimestamp(cue.startMs))
                .append(" --> ")
                .append(formatSrtTimestamp(cue.endMs))
                .append('\n')
            append(cue.text.trim()).append('\n')
        }
    }

    fun formatSrtTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val mins = (safe % 3_600_000L) / 60_000L
        val secs = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, mins, secs, millis)
    }

    internal fun cleanText(raw: String, stripSoundTags: Boolean): String {
        var s = raw
            .replace(htmlOrVttTagRegex, " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
        s = numericEntityRegex.replace(s) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null && code in 32..0x10FFFF) String(Character.toChars(code)) else ""
        }
        if (stripSoundTags) {
            s = s.replace(bracketSoundTagRegex, " ")
        }
        return s.replace(Regex("""\s+"""), " ").trim()
    }

    private fun extractXmlAttr(attrs: String, name: String): String? {
        val m = Regex("""\b$name\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(attrs)
        return m?.groupValues?.getOrNull(1)
    }

    private fun startsWithPunctuationOrContraction(next: String): Boolean {
        val first = next.firstOrNull() ?: return false
        if (first in setOf('.', ',', '!', '?', ';', ':', ')', ']', '”', '’', '။', '…')) return true
        return noSpaceJoinSuffixes.any {
            next.startsWith(it, ignoreCase = true) && (next.length == it.length || !next[it.length].isLetter())
        }
    }

    private fun looksLikeMidWordSplit(prev: String, next: String): Boolean {
        val lastToken = prev.substringAfterLast(' ')
        if (lastToken.isEmpty() || !lastToken.last().isLetter()) return false
        return lastToken.equals("ca", ignoreCase = true) && next.startsWith("n't", ignoreCase = true)
    }

    private fun endsSentence(text: String): Boolean {
        val trimmed = text.trimEnd('"', '\'', '”', '’', ')', ']')
        val last = trimmed.lastOrNull() ?: return false
        return last == '.' || last == '!' || last == '?' || last == '။' || last == '…' || last == '。' || last == '！' || last == '？'
    }

    private fun toMs(h: String, m: String, s: String, ms: String): Long {
        val paddedMs = ms.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return (h.toLongOrNull() ?: 0L) * 3_600_000L +
            (m.toLongOrNull() ?: 0L) * 60_000L +
            (s.toLongOrNull() ?: 0L) * 1_000L +
            paddedMs
    }
}
