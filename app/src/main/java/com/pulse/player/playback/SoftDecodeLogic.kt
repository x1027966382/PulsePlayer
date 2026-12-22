package com.pulse.player.playback

/**
 * 软解兜底判定（纯逻辑，可单测）。
 *
 * 背景：VP6/VP6F/Sorenson 等 Flash 时代编码，Android 系统与 Media3 都没有解码器，
 * NextLib/Jellyfin 的 FFmpeg 扩展也不带 VP6，只能靠完整 libmpv 软解。
 * 策略：硬解优先，Media3 报「格式/解码不支持」类错误时自动切 libmpv。
 */
object SoftDecodeLogic {

    // Media3 PlaybackException errorCode（避免纯逻辑层依赖 media3 常量值漂移，
    // 这里写死数值并在 PlayerActivity 侧用常量对照，见 SoftDecodeLogicTest 注释）
    const val ERROR_CODE_DECODER_INIT_FAILED = 4001
    const val ERROR_CODE_DECODER_QUERY_FAILED = 4002
    const val ERROR_CODE_DECODING_FAILED = 4003
    const val ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES = 4004
    const val ERROR_CODE_DECODING_FORMAT_UNSUPPORTED = 4005
    const val ERROR_CODE_PARSING_CONTAINER_MALFORMED = 3001
    const val ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED = 3003
    const val ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED = 3004

    /** 这些错误切软解有意义；网络/IO 类错误切了也一样失败，不切。 */
    fun shouldFallbackToSoftDecode(errorCode: Int): Boolean = when (errorCode) {
        ERROR_CODE_DECODER_INIT_FAILED,
        ERROR_CODE_DECODER_QUERY_FAILED,
        ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> true
        // 解码中途失败可能是码流损坏，也可能是硬解不支持的 profile，值得软解试一次
        ERROR_CODE_DECODING_FAILED -> true
        else -> false
    }

    // ---- FLV 视频编码探测 ----
    // FLV 头 9 字节 + PreviousTagSize0(4) + Tag 头 11 字节，
    // 视频 Tag 数据首字节高 4 位帧类型、低 4 位 CodecID：
    // 2=Sorenson H.263, 4=VP6, 5=VP6 Alpha, 7=AVC, 12=HEVC(非标准扩展)
    const val FLV_CODEC_SORENSON = 2
    const val FLV_CODEC_VP6 = 4
    const val FLV_CODEC_VP6_ALPHA = 5
    const val FLV_CODEC_AVC = 7

    /** 硬解必然播不了的 FLV 编码（VP6 家族 + Sorenson）。 */
    fun isSoftDecodeOnlyFlvCodec(codecId: Int): Boolean =
        codecId == FLV_CODEC_VP6 || codecId == FLV_CODEC_VP6_ALPHA || codecId == FLV_CODEC_SORENSON

    /**
     * 从 FLV 头部字节里找第一个视频 Tag 的 CodecID，找不到返回 -1。
     * 只扫描前若干个 Tag（脚本/音频 Tag 跳过），纯字节解析无 IO。
     */
    fun flvVideoCodecId(bytes: ByteArray): Int {
        if (bytes.size < 13) return -1
        if (bytes[0] != 'F'.code.toByte() || bytes[1] != 'L'.code.toByte() ||
            bytes[2] != 'V'.code.toByte()
        ) return -1
        val headerSize = readU32(bytes, 5)
        var pos = headerSize + 4 // 跳过 PreviousTagSize0
        var scanned = 0
        while (pos + 11 <= bytes.size && scanned < 32) {
            val tagType = bytes[pos].toInt() and 0x1F
            val dataSize = readU24(bytes, pos + 1)
            val dataStart = pos + 11
            if (tagType == 9 && dataStart < bytes.size) {
                return bytes[dataStart].toInt() and 0x0F
            }
            if (dataSize < 0) return -1
            pos = dataStart + dataSize + 4 // 数据 + PreviousTagSize
            scanned++
        }
        return -1
    }

    private fun readU32(b: ByteArray, off: Int): Int {
        if (off + 4 > b.size) return 9
        return ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
    }

    private fun readU24(b: ByteArray, off: Int): Int {
        if (off + 3 > b.size) return -1
        return ((b[off].toInt() and 0xFF) shl 16) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            (b[off + 2].toInt() and 0xFF)
    }
}
