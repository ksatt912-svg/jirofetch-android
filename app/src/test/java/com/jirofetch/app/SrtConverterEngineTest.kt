package com.jirofetch.app

import com.jirofetch.app.engine.srt.CaptionInputFormat
import com.jirofetch.app.engine.srt.SrtCleanOptions
import com.jirofetch.app.engine.srt.SrtConverterEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SrtConverterEngineTest {

    @Test
    fun `converts YouTube json3 timedtext and strips Music tags`() {
        val json3 = """
            {
              "events": [
                { "tStartMs": 1000, "dDurationMs": 2000, "segs": [ { "utf8": "[Music]" } ] },
                { "tStartMs": 3200, "dDurationMs": 1500, "segs": [ { "utf8": "The contract marriage" } ] },
                { "tStartMs": 4700, "dDurationMs": 1800, "segs": [ { "utf8": "was just the beginning." } ] }
              ]
            }
        """.trimIndent()

        val result = SrtConverterEngine.convert(json3, SrtCleanOptions(stripSoundTags = true, smartMergeFragments = true))
        assertEquals(CaptionInputFormat.YOUTUBE_JSON3, result.detectedFormat)
        assertEquals(1, result.cues.size)
        assertEquals("The contract marriage was just the beginning.", result.cues.first().text)
        assertTrue(result.srtText.contains("00:00:03,200 --> 00:00:06,500"))
    }

    @Test
    fun `converts YouTube XML srv3 captions cleanly without overlap`() {
        val xml = """
            <?xml version="1.0" encoding="utf-8" ?>
            <timedtext format="3">
              <body>
                <p t="500" d="3000"><s>Hello </s><s>everyone!</s></p>
                <p t="2000" d="2500">Wait for me &amp; stay.</p>
              </body>
            </timedtext>
        """.trimIndent()

        val result = SrtConverterEngine.convert(xml)
        assertEquals(CaptionInputFormat.YOUTUBE_XML, result.detectedFormat)
        assertEquals(2, result.cues.size)
        assertEquals("Hello everyone!", result.cues[0].text)
        assertEquals("Wait for me & stay.", result.cues[1].text)
        // Cue 0 clamped before cue 1 starts (<= 1990ms)
        assertTrue(result.cues[0].endMs <= result.cues[1].startMs - 10L)
    }

    @Test
    fun `deduplicates rolling YouTube WebVTT lines and strips inline tags`() {
        val vtt = """
            WEBVTT
            Kind: captions
            Language: en

            00:00:01.000 --> 00:00:03.000
            First line<00:00:01.500><c> spoken here</c>

            00:00:03.000 --> 00:00:05.000
            First line spoken here
            Second line continues
        """.trimIndent()

        val result = SrtConverterEngine.convert(vtt)
        assertEquals(CaptionInputFormat.WEBVTT, result.detectedFormat)
        assertEquals(2, result.cues.size)
        assertEquals("First line spoken here", result.cues[0].text)
        assertEquals("Second line continues", result.cues[1].text)
        assertFalse(result.srtText.contains("<c>"))
    }

    @Test
    fun `smart merges fragmented YouTube transcript lines using prevStart step gap`() {
        val transcript = """
            [00:00:02] Even though we signed
            [00:00:05] this contract today,
            [00:00:09] nobody knows he is the CEO.
            [00:00:13] What happens next?
        """.trimIndent()

        val result = SrtConverterEngine.convert(transcript)
        assertEquals(CaptionInputFormat.YOUTUBE_TRANSCRIPT, result.detectedFormat)
        assertEquals(2, result.cues.size)
        assertEquals(
            "Even though we signed this contract today, nobody knows he is the CEO.",
            result.cues[0].text
        )
        assertEquals("What happens next?", result.cues[1].text)
    }
}
