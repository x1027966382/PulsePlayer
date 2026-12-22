package com.pulse.player.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextFormatTest {
    @Test fun duration() {
        assertEquals("0:00", TextFormat.formatDuration(0))
        assertEquals("0:00", TextFormat.formatDuration(-5_000))
        assertEquals("1:05", TextFormat.formatDuration(65_000))
        assertEquals("1:02:03", TextFormat.formatDuration(3_723_000))
    }

    @Test fun clockPadded() {
        assertEquals("00:00", TextFormat.formatClockPadded(0))
        assertEquals("01:05", TextFormat.formatClockPadded(65_000))
        assertEquals("1:02:03", TextFormat.formatClockPadded(3_723_000))
    }

    @Test fun hmsPadded() {
        assertEquals("00:00:00", TextFormat.formatHmsPadded(0))
        assertEquals("01:02:03", TextFormat.formatHmsPadded(3_723_000))
        assertEquals("12:00:00", TextFormat.formatHmsPadded(43_200_000))
    }

    @Test fun size() {
        assertEquals("未知大小", TextFormat.formatSize(0))
        assertEquals("512 KB", TextFormat.formatSize(512L * 1024))
        assertEquals("1.5 MB", TextFormat.formatSize(1_572_864))
        assertEquals("2.00 GB", TextFormat.formatSize(2L shl 30))
    }

    @Test fun urlDecode() {
        assertEquals("中文 名", TextFormat.urlDecodeOrSelf("%E4%B8%AD%E6%96%87+%E5%90%8D"))
        assertEquals("%zz", TextFormat.urlDecodeOrSelf("%zz"))
        assertEquals("plain", TextFormat.urlDecodeOrSelf("plain"))
    }

    @Test fun extensionAndMime() {
        assertEquals("mkv", TextFormat.extensionOf("http://nas:5005/a/B.MKV?token=x.y"))
        assertEquals("", TextFormat.extensionOf("http://192.168.1.1/video"))
        assertEquals("flv", TextFormat.extensionOf("smb://nas/share/movie.flv#t=3"))
        assertTrue(TextFormat.isFlvUri("http://nas/a.FLV?sign=abc"))
        assertFalse(TextFormat.isFlvUri("http://nas/a.flv.mp4"))
        assertEquals("video/x-matroska", TextFormat.mimeOfUri("http://nas/a.mkv?x=1", "video/mp4"))
        assertEquals("application/vnd.apple.mpegurl",
            TextFormat.mimeOfUri("http://nas/a.m3u8", "application/octet-stream"))
        assertEquals("application/octet-stream",
            TextFormat.mimeOfUri("http://nas/a.xyz", "application/octet-stream"))
        assertEquals("video/mp4", TextFormat.mimeOfUri("content://media/123", "video/mp4"))
    }
}
