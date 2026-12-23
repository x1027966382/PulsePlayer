package com.pulse.player.data

/** 同目录里找到的一份外挂字幕候选（名称用于匹配/展示，uri 用于挂载） */
data class SubtitleCandidate(val name: String, val uri: String)

/**
 * 同目录同名字幕匹配（纯逻辑，可单测）。
 *
 * 规则：字幕文件名去掉字幕扩展名后，要么与视频主名完全一致
 * （movie.mkv ↔ movie.srt），要么是「主名 + 分隔符 + 后缀」
 * （movie.chs.ass / movie.zh-CN.srt / movie.eng.vtt / movie[chs].srt）。
 * 多份候选时中文后缀优先（简体 > 繁体 > 泛中文），其次无后缀的同名，
 * 再其次英文/其它已知语言，forced/sdh 与未知后缀垫底；
 * 同语言再按扩展名 ass > srt > vtt > ssa（ass 样式最完整，srt 兼容最好）。
 */
object SubtitleMatch {

    val EXTS = listOf("ass", "srt", "vtt", "ssa")

    fun isSubtitleFile(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in EXTS

    /** Media3 SubtitleConfiguration 用的 MIME */
    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "ass", "ssa" -> "text/x-ssa"
        "vtt" -> "text/vtt"
        else -> "application/x-subrip"
    }

    /** 去掉最后一个扩展名的主名：movie.2024.mkv → movie.2024 */
    fun baseName(fileName: String): String {
        val name = fileName.trim().substringAfterLast('/').substringAfterLast('\\')
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    /**
     * 从同目录候选里挑最合适的一份。[videoNames] 可给多个名字
     * （条目标题、URI 最后一段），任一主名命中即可。
     */
    fun pick(videoNames: List<String>, candidates: List<SubtitleCandidate>): SubtitleCandidate? {
        val bases = videoNames.map { baseName(it) }.filter { it.isNotBlank() }.distinct()
        if (bases.isEmpty()) return null
        return candidates
            .filter { isSubtitleFile(it.name) }
            .mapNotNull { candidate ->
                val stem = baseName(candidate.name)
                val suffix = bases.firstNotNullOfOrNull { suffixOf(stem, it) }
                    ?: return@mapNotNull null
                candidate to (languageRank(suffix) * 10 + extRank(candidate.name))
            }
            .minWithOrNull(
                compareBy<Pair<SubtitleCandidate, Int>> { it.second }
                    .thenBy { it.first.name.length }
                    .thenBy { it.first.name.lowercase() }
            )
            ?.first
    }

    /**
     * 字幕主名相对视频主名的后缀：完全一致返回 ""，是「主名+分隔符+后缀」
     * 返回后缀（小写），不匹配返回 null。大小写不敏感。
     */
    private fun suffixOf(stem: String, base: String): String? {
        if (stem.equals(base, ignoreCase = true)) return ""
        if (!stem.startsWith(base, ignoreCase = true)) return null
        val rest = stem.substring(base.length)
        if (rest.isEmpty()) return ""
        val first = rest.first()
        if (first !in ".-_ [({") return null
        return rest.trim(' ', '.', '-', '_', '[', ']', '(', ')', '{', '}').lowercase()
    }

    /** 数字越小越优先 */
    private fun languageRank(suffix: String): Int {
        if (suffix.isBlank()) return 3 // 无后缀同名，排在中文之后、英文之前
        val tokens = suffix.split(Regex("[^a-z0-9\\u4e00-\\u9fff]+")).filter { it.isNotBlank() }
        fun has(vararg words: String) = tokens.any { it in words } ||
            words.any { suffix.contains(it) }
        return when {
            has("chs", "sc", "zh-cn", "zh_cn", "cn", "简体", "简中", "中文简体") -> 0
            has("cht", "tc", "zh-tw", "zh_tw", "tw", "hk", "繁体", "繁中", "中文繁体") -> 1
            has("zh", "zho", "chi", "中文", "国语", "国配") -> 2
            has("default", "full") -> 4
            has("eng", "en") -> 5
            has("jpn", "ja", "kor", "ko", "fra", "fre", "deu", "ger", "spa", "rus", "ara", "tha", "vie", "ind", "por", "ita") -> 6
            has("forced", "sdh", "cc", "signs") -> 7
            else -> 8
        }
    }

    private fun extRank(name: String): Int =
        EXTS.indexOf(name.substringAfterLast('.', "").lowercase()).takeIf { it >= 0 } ?: EXTS.size
}

/** 每文件字幕/音轨记忆的取值约定（纯逻辑，可单测） */
object FilePrefValues {
    const val OFF = "off"
    const val AUTO = "auto"
    private const val EXTERNAL_PREFIX = "external:"
    private const val TRACK_PREFIX = "track:"

    fun external(uri: String): String = EXTERNAL_PREFIX + uri
    fun track(descriptor: String): String = TRACK_PREFIX + descriptor

    fun isExternal(value: String?): Boolean = value?.startsWith(EXTERNAL_PREFIX) == true
    fun externalUri(value: String?): String? =
        value?.takeIf { it.startsWith(EXTERNAL_PREFIX) }?.removePrefix(EXTERNAL_PREFIX)
            ?.takeIf { it.isNotBlank() }

    fun trackDescriptor(value: String?): String? =
        value?.takeIf { it.startsWith(TRACK_PREFIX) }?.removePrefix(TRACK_PREFIX)
            ?.takeIf { it.isNotBlank() }
}

/**
 * 轨道记忆的匹配（纯逻辑，可单测）：用「语言|标签|编码|声道」描述一条轨道，
 * 下次打开同一文件时在当前轨道表里找回来。轨道下标本身不稳定（外挂字幕
 * 增减就会错位），描述符才是跨次打开还成立的身份。
 */
object TrackMemoryLogic {

    fun descriptor(language: String?, label: String?, mime: String?, channels: Int): String =
        listOf(
            language.orEmpty().lowercase(),
            label.orEmpty().trim().lowercase(),
            mime.orEmpty().lowercase(),
            if (channels > 0) channels.toString() else ""
        ).joinToString("|")

    /**
     * 在 [descriptors] 里找 [saved]：先精确匹配；找不到再退到
     * 「语言+编码」相同且唯一的一条（标签偶尔会变，如外挂字幕改名）；
     * 仍没有返回 -1，调用方退回自动选择。
     */
    fun matchIndex(descriptors: List<String>, saved: String?): Int {
        if (saved.isNullOrBlank()) return -1
        val exact = descriptors.indexOf(saved)
        if (exact >= 0) return exact
        val savedParts = saved.split("|")
        if (savedParts.size < 3 || savedParts[0].isBlank()) return -1
        val loose = descriptors.indices.filter { i ->
            val parts = descriptors[i].split("|")
            parts.size >= 3 && parts[0] == savedParts[0] && parts[2] == savedParts[2]
        }
        return if (loose.size == 1) loose[0] else -1
    }
}
