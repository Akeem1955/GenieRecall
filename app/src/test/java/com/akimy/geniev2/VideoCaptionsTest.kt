package com.akimy.geniev2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VideoCaptionsTest {
    @Test fun videoFoldersKeepIdenticalNamesSeparateAcrossPathsAndStorageVolumes() {
        val first = videoFolder("external_primary", "Camera/Clips/", "42", "Clips")
        val sameFolder = videoFolder("external_primary", "Camera/Clips", "99", "Another label")
        val otherFolder = videoFolder("external_primary", "Movies/Clips/", "42", "Clips")
        val otherVolume = videoFolder("removable", "Camera/Clips/", "42", "Clips")

        assertEquals("Clips", first.title)
        assertEquals(first, sameFolder)
        assertNotEquals(first.key, otherFolder.key)
        assertNotEquals(first.key, otherVolume.key)
        assertEquals("Other videos", videoFolder("external_primary", null, null, null).title)
    }

    @Test fun narrationRestartsAtTheCaptionCoveringASeekAndSkipsEndedCaptions() {
        val cues = listOf(VideoCue(500, 1000, "First"), VideoCue(2500, 3500, "Second"))
        assertEquals(0, cues.narrationStartIndex(0))
        assertEquals(0, cues.narrationStartIndex(750))
        assertEquals(1, cues.narrationStartIndex(1000))
        assertEquals(1, cues.narrationStartIndex(2600))
        assertEquals(2, cues.narrationStartIndex(3500))
        assertEquals(0, emptyList<VideoCue>().narrationStartIndex(0))
    }

    @Test fun cloudAudioUsesTheExpectedWaveHeaderAndOnlyTheSelectedSamples() {
        val bytes = captionWaveFile(shortArrayOf(100, -200, 300), 2)
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", bytes.copyOfRange(0, 4).decodeToString())
        assertEquals(16_000, pcm.getInt(24))
        assertEquals(4, pcm.getInt(40))
        assertEquals(100, pcm.getShort(44).toInt())
        assertEquals(-200, pcm.getShort(46).toInt())
        assertEquals(48, bytes.size)
        val retry = ByteBuffer.wrap(captionWaveFile(shortArrayOf(100, -200, 300), 1, offset = 2))
            .order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, retry.getInt(40))
        assertEquals(300, retry.getShort(44).toInt())
    }

    @Test fun geminiCueTimingStaysWithinTheAudioExcerpt() {
        assertEquals(VideoCue(500, 2000, "hello"), validateGeminiCue(500, 2300, " hello ", 2000))
        assertNull(validateGeminiCue(2000, 2300, "outside", 2000))
        assertNull(validateGeminiCue(1200, 1000, "backward", 2000))
        assertNull(validateGeminiCue(500, 1000, "", 2000))
    }

    @Test fun androidResultsWithoutWordTimestampsStayWithinTheirAudioChunk() {
        val cues = androidCaptionCues(captionWords("one two three four five six seven eight nine ten"), 5000)
        assertEquals(listOf(VideoCue(0, 4000, "one two three four five six seven eight"),
            VideoCue(4000, 5000, "nine ten")), cues)
        assertEquals(emptyList<VideoCue>(), androidCaptionCues(captionWords(" "), 5000))
    }

    @Test fun keepsEarlierSegmentsAndDeduplicatesTheFinalResult() {
        val early = captionWords("Welcome back today we are")
        assertEquals("Welcome back today we are recording a test.",
            mergeAndroidCaptionWords(early, captionWords("We are recording a test.")).joinToString(" ") { it.text })
        assertEquals("Welcome back today we are",
            mergeAndroidCaptionWords(early, captionWords("Welcome back today we are")).joinToString(" ") { it.text })
        assertEquals("Welcome back today we are recording",
            mergeAndroidCaptionWords(early, captionWords("recording")).joinToString(" ") { it.text })
    }

    @Test fun preservesRecognizedWordsThatAreMissingTimestamps() {
        val words = listOf(AndroidCaptionWord("Hello", 1000), AndroidCaptionWord("there"),
            AndroidCaptionWord("everyone", 1600))
        assertEquals(VideoCue(1000, 2450, "Hello there everyone"), androidCaptionCues(words, 4000).single())
    }

    @Test fun prefersAQuietCutNearTheChunkEnd() {
        val speech = ShortArray(160_000) { 3000 }
        assertEquals(speech.size, findQuietCaptionCut(speech))
        speech.fill(0, 144_000, 147_200)
        val cut = findQuietCaptionCut(speech)
        assertEquals(true, cut in 144_000..147_200)
    }

    @Test fun selectsTheCaptionAtTheCurrentPlaybackTimeAfterSeeking() {
        val first = VideoCue(500, 1000, "First line")
        val second = VideoCue(2500, 3000, "Second line")
        val cues = listOf(first, second)

        assertNull(cues.atPosition(0))
        assertEquals(second, cues.atPosition(2500))
        assertEquals(first, cues.atPosition(800))
        assertNull(cues.atPosition(1500))
        assertNull(cues.atPosition(3500))
    }
}
