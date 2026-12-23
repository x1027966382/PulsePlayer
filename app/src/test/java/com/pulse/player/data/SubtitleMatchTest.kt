package com.pulse.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleMatchTest {

    private fun cand(name: String) = SubtitleCandidate(name, "uri://$name")

    @Test fun exactSameName() {
        val picked = SubtitleMatch.pick(
            listOf("movie.mkv"),
            listOf(cand("other.srt"), cand("movie.srt"), cand("movie2.srt"))
        )
        assertEquals("movie.srt", picked?.name)
    }

    @Test fun chineseSuffixBeatsExactAndEnglish() {
        val picked = SubtitleMatch.pick(
            listOf("Movie.2024.mkv"),
            listOf(
                cand("Movie.2024.eng.srt"),
                cand("Movie.2024.srt"),
                cand("Movie.2024.cht.ass"),
                cand("Movie.2024.chs.srt")
            )
        )
        assertEquals("Movie.2024.chs.srt", picked?.name)
    }

    @Test fun traditionalBeatsEnglishAndForcedLast() {
        val picked = SubtitleMatch.pick(
            listOf("a.mp4"),
            listOf(cand("a.forced.srt"), cand("a.eng.srt"), cand("a.zh-TW.vtt"))
        )
        assertEquals("a.zh-TW.vtt", picked?.name)
    }

    @Test fun bracketAndChineseSuffix() {
        assertEquals(
            "b[简体].ass",
            SubtitleMatch.pick(listOf("b.mkv"), listOf(cand("b.eng.srt"), cand("b[简体].ass")))?.name
        )
    }

    @Test fun assBeatsSrtWithinSameLanguage() {
        val picked = SubtitleMatch.pick(
            listOf("c.mkv"),
            listOf(cand("c.chs.srt"), cand("c.chs.ass"), cand("c.chs.vtt"))
        )
        assertEquals("c.chs.ass", picked?.name)
    }

    @Test fun noMatchReturnsNull() {
        assertNull(SubtitleMatch.pick(listOf("d.mkv"), listOf(cand("e.srt"), cand("d.nfo"))))
        assertNull(SubtitleMatch.pick(emptyList(), listOf(cand("d.srt"))))
        // 主名是前缀但没有分隔符不算同名（movie2 不是 movie 的字幕）
        assertNull(SubtitleMatch.pick(listOf("movie.mkv"), listOf(cand("movie2.srt"))))
    }

    @Test fun caseInsensitiveAndSecondVideoName() {
        val picked = SubtitleMatch.pick(
            listOf("标题", "Real.Name.mkv"),
            listOf(cand("real.name.CHS.SRT"))
        )
        assertEquals("real.name.CHS.SRT", picked?.name)
    }

    @Test fun mimeAndBaseName() {
        assertEquals("text/x-ssa", SubtitleMatch.mimeOf("a.ass"))
        assertEquals("text/vtt", SubtitleMatch.mimeOf("a.vtt"))
        assertEquals("application/x-subrip", SubtitleMatch.mimeOf("a.srt"))
        assertEquals("movie.2024", SubtitleMatch.baseName("movie.2024.mkv"))
    }

    @Test fun filePrefValues() {
        assertEquals("content://x", FilePrefValues.externalUri(FilePrefValues.external("content://x")))
        assertEquals("zh|a", FilePrefValues.trackDescriptor(FilePrefValues.track("zh|a")))
        assertNull(FilePrefValues.externalUri(FilePrefValues.OFF))
        assertNull(FilePrefValues.trackDescriptor(FilePrefValues.AUTO))
    }

    @Test fun trackMemoryMatch() {
        val descriptors = listOf(
            TrackMemoryLogic.descriptor("en", "English", "audio/aac", 2),
            TrackMemoryLogic.descriptor("zh", "中文", "audio/ac3", 6)
        )
        assertEquals(1, TrackMemoryLogic.matchIndex(descriptors, descriptors[1]))
        // 标签变了但语言+编码唯一，仍能找回
        val relabeled = TrackMemoryLogic.descriptor("zh", "国语", "audio/ac3", 2)
        assertEquals(1, TrackMemoryLogic.matchIndex(descriptors, relabeled))
        assertEquals(-1, TrackMemoryLogic.matchIndex(descriptors, null))
        assertEquals(
            -1,
            TrackMemoryLogic.matchIndex(
                descriptors,
                TrackMemoryLogic.descriptor("ja", "日语", "audio/aac", 2)
            )
        )
    }
}
