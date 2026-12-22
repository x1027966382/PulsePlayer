package com.pulse.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbLogicTest {

    @Test
    fun `纯黑帧判黑`() {
        assertTrue(ThumbLogic.isNearBlack(IntArray(144) { 0xFF000000.toInt() }))
    }

    @Test
    fun `正常画面不判黑`() {
        assertFalse(ThumbLogic.isNearBlack(IntArray(144) { 0xFF808080.toInt() }))
        assertFalse(ThumbLogic.isNearBlack(intArrayOf()))
    }

    @Test
    fun `stride padding 解包不花屏`() {
        // 2x2 画面，rowStride 多 8 字节 padding（对齐到 16），填充 0xEE 哨兵
        val bytes = ByteArray(32) { 0xEE.toByte() }
        fun px(off: Int, r: Int, g: Int, b: Int) {
            bytes[off] = r.toByte(); bytes[off + 1] = g.toByte()
            bytes[off + 2] = b.toByte(); bytes[off + 3] = 0xFF.toByte()
        }
        px(0, 255, 0, 0); px(4, 0, 255, 0)       // 第一行 红 绿
        px(16, 0, 0, 255); px(20, 255, 255, 0)   // 第二行 蓝 黄（跳过 padding）
        val out = ThumbLogic.unpackRgba(bytes, 2, 2, rowStride = 16, pixelStride = 4)
        assertEquals(
            listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFFFFFF00.toInt()),
            out.toList()
        )
    }

    @Test
    fun `实际帧宽小于请求宽时按实际 stride 解包`() {
        // 回归：曾按固定 480 宽读 320 宽帧，逐行错位成噪点条纹
        val w = 4; val h = 3; val rowStride = w * 4
        val bytes = ByteArray(rowStride * h)
        for (y in 0 until h) for (x in 0 until w) {
            val o = y * rowStride + x * 4
            bytes[o] = (y * 10 + x).toByte(); bytes[o + 3] = 0xFF.toByte()
        }
        val out = ThumbLogic.unpackRgba(bytes, w, h, rowStride, 4)
        assertEquals(w * h, out.size)
        assertEquals(0xFF000000.toInt() or (21 shl 16), out[2 * w + 1])
    }

    @Test
    fun `cropRect 只取有效区域`() {
        val bytes = ByteArray(4 * 4 * 4) { 0xFF.toByte() }
        val out = ThumbLogic.unpackRgba(bytes, 4, 4, 16, 4, cropLeft = 1, cropTop = 1, cropWidth = 2, cropHeight = 2)
        assertEquals(4, out.size)
    }

    @Test
    fun `居中裁剪 16比9`() {
        // 竖版 540x960 裁上下
        assertEquals(listOf(0, 328, 540, 303), ThumbLogic.centerCrop(540, 960, 480, 270).toList())
        // 超宽 2560x1080 裁左右
        assertEquals(listOf(320, 0, 1920, 1080), ThumbLogic.centerCrop(2560, 1080, 480, 270).toList())
        // 正好 16:9 不裁
        assertEquals(listOf(0, 0, 1920, 1080), ThumbLogic.centerCrop(1920, 1080, 480, 270).toList())
    }

    @Test
    fun `4K帧采样解包不全量分配`() {
        // 3840x2160 帧采样到 <=960x540，像素数与源分辨率无关，防启动重抽 OOM
        val w = 3840; val h = 2160; val rowStride = w * 4
        val bytes = ByteArray(rowStride * h) { 0xFF.toByte() }
        val out = ThumbLogic.unpackRgbaSampled(bytes, w, h, rowStride, 4)
        assertEquals(960, out.width)
        assertEquals(540, out.height)
        assertEquals(960 * 540, out.pixels.size)
    }

    @Test
    fun `小帧采样步长为1且颜色正确`() {
        val bytes = ByteArray(2 * 2 * 4)
        bytes[0] = 255.toByte(); bytes[3] = 0xFF.toByte() // 左上红
        val out = ThumbLogic.unpackRgbaSampled(bytes, 2, 2, 8, 4)
        assertEquals(2, out.width)
        assertEquals(0xFFFF0000.toInt(), out.pixels[0])
    }

    @Test
    fun `异常crop不越界`() {
        val bytes = ByteArray(4 * 4 * 4) { 0xFF.toByte() }
        val out = ThumbLogic.unpackRgbaSampled(
            bytes, 4, 4, 16, 4, cropLeft = -2, cropTop = -1, cropWidth = 99, cropHeight = 99
        )
        assertEquals(4, out.width)
        assertEquals(4, out.height)
    }

    @Test
    fun `高危抽帧格式判定`() {
        // 扩展名 / 带 query 的网络 uri / MIME
        assertEquals(true, ThumbLogic.isRiskyThumbFormat("a/b/movie.flv"))
        assertEquals(true, ThumbLogic.isRiskyThumbFormat("https://nas/x.rmvb?token=1"))
        assertEquals(true, ThumbLogic.isRiskyThumbFormat("video/x-flv"))
        assertEquals(true, ThumbLogic.isRiskyThumbFormat("video/x-ms-wmv"))
        assertEquals(false, ThumbLogic.isRiskyThumbFormat("movie.mp4"))
        assertEquals(false, ThumbLogic.isRiskyThumbFormat("video/mp4"))
        assertEquals(false, ThumbLogic.isRiskyThumbFormat("content://media/external/video/media/123"))
        assertEquals(false, ThumbLogic.isRiskyThumbFormat(null))
    }

    @Test
    fun `远程抽帧白名单`() {
        // 白名单内主流容器（含带 query 的 WebDAV uri、大小写）
        assertEquals(true, ThumbLogic.isRemoteThumbAllowed("https://nas/dav/movie.mp4"))
        assertEquals(true, ThumbLogic.isRemoteThumbAllowed("smb://nas/share/A.MKV"))
        assertEquals(true, ThumbLogic.isRemoteThumbAllowed("https://nas/x.webm?token=1"))
        assertEquals(true, ThumbLogic.isRemoteThumbAllowed("https://nas/x.ts"))
        assertEquals(true, ThumbLogic.isRemoteThumbAllowed("https://nas/x.mov"))
        // 老容器一律占位：抖音直播 FLV 真机原生崩实证
        assertEquals(false, ThumbLogic.isRemoteThumbAllowed(
            "https://webdav.xiaoxiubo.cn:5006/bililivego/x/%5B2026-12-17%5D.flv"))
        assertEquals(false, ThumbLogic.isRemoteThumbAllowed("https://nas/x.f4v"))
        assertEquals(false, ThumbLogic.isRemoteThumbAllowed("https://nas/x.rmvb"))
        assertEquals(false, ThumbLogic.isRemoteThumbAllowed("https://nas/x.wmv"))
        assertEquals(false, ThumbLogic.isRemoteThumbAllowed("https://nas/x.avi"))
        // 未知/无扩展名占位
        assertEquals(false, ThumbLogic.isRemoteThumbAllowed("https://nas/dav/stream"))
        assertEquals(false, ThumbLogic.isRemoteThumbAllowed("https://nas/x.xyz"))
        assertEquals(false, ThumbLogic.isRemoteThumbAllowed(null))
        assertEquals(false, ThumbLogic.isRemoteThumbAllowed(""))
    }

    @Test
    fun `编号两位数`() {
        assertEquals("01", ThumbLogic.indexLabel(0))
        assertEquals("09", ThumbLogic.indexLabel(8))
        assertEquals("100", ThumbLogic.indexLabel(99))
    }
}
