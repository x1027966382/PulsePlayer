package com.pulse.player.data

import android.content.Context

/**
 * 用户设置。用 SharedPreferences 存，读写都很轻，不需要协程。
 *
 * 纯黑是固定界面身份，不提供主题切换；旧版存下的 theme_mode 键
 * 留在偏好文件里不再读取，不影响其它偏好。
 */
class SettingsStore(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("pulse_settings", Context.MODE_PRIVATE)

    init {
        // 名称排序方向修正迁移（一次性）：旧版名称升/降与时间/大小相反，
        // 当前按名称排序时翻转已存偏好，修正后顺序与修正前一致
        if (!sp.getBoolean(KEY_SORT_DIR_MIGRATED, false)) {
            val migrated = EntryListLogic.migratedAscending(sortMode, sortAscending)
            sp.edit()
                .putBoolean(KEY_SORT_ASC, migrated)
                .putBoolean(KEY_SORT_DIR_MIGRATED, true)
                .apply()
        }
    }

    /** 默认倍速，对应 SPEEDS 数组下标 */
    var defaultSpeed: Float
        get() = sp.getFloat(KEY_SPEED, 1.0f)
        set(value) = sp.edit().putFloat(KEY_SPEED, value).apply()

    /** 双击快进/快退的秒数 */
    var seekStepSeconds: Int
        get() = sp.getInt(KEY_SEEK_STEP, 10)
        set(value) = sp.edit().putInt(KEY_SEEK_STEP, value).apply()

    /** 记住播放进度，下次从断点继续 */
    var resumeEnabled: Boolean
        get() = sp.getBoolean(KEY_RESUME, true)
        set(value) = sp.edit().putBoolean(KEY_RESUME, value).apply()

    var keepScreenOn: Boolean
        get() = sp.getBoolean(KEY_KEEP_ON, true)
        set(value) = sp.edit().putBoolean(KEY_KEEP_ON, value).apply()

    /** 播放结束自动退出播放页 */
    var autoFinishOnEnd: Boolean
        get() = sp.getBoolean(KEY_AUTO_FINISH, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_FINISH, value).apply()

    /** 有播放列表时，播完自动接下一个（优先于「播完自动退出」） */
    var autoPlayNext: Boolean
        get() = sp.getBoolean(KEY_AUTO_NEXT, false)
        set(value) = sp.edit().putBoolean(KEY_AUTO_NEXT, value).apply()

    /**
     * 列表循环模式：
     * 0 顺序播放（到尾即停）/ 1 列表循环 / 2 单曲循环 / 3 随机播放
     */
    var repeatMode: Int
        get() = sp.getInt(KEY_REPEAT, 0)
        set(value) = sp.edit().putInt(KEY_REPEAT, value).apply()

    /** 竖滑调亮度/音量 */
    var gestureEnabled: Boolean
        get() = sp.getBoolean(KEY_GESTURE, true)
        set(value) = sp.edit().putBoolean(KEY_GESTURE, value).apply()

    /** 双击左右快进 */
    var doubleTapSeekEnabled: Boolean
        get() = sp.getBoolean(KEY_DOUBLE_TAP, true)
        set(value) = sp.edit().putBoolean(KEY_DOUBLE_TAP, value).apply()

    /** 长按画面 2 倍速 */
    var longPressSpeed: Boolean
        get() = sp.getBoolean(KEY_LONG_PRESS, true)
        set(value) = sp.edit().putBoolean(KEY_LONG_PRESS, value).apply()

    /**
     * FLV 播放转码兼容：实时转封装一条「从关键帧开始、时间戳归零」的流，
     * 配合自建时间轴，彻底绕开系统 SeekMap 对无索引 FLV 的限制。默认开。
     */
    var flvRemux: Boolean
        get() = sp.getBoolean(KEY_FLV_REMUX, true)
        set(value) = sp.edit().putBoolean(KEY_FLV_REMUX, value).apply()

    /**
     * 远程省流索引：建索引只读一次小 Range 头，拖动时只拉一个小窗口，
     * 不扫文件尾、不做稀疏采样。移动流量 / 远程 NAS 强烈建议开着（默认开）。
     */
    var flvLowData: Boolean
        get() = sp.getBoolean(KEY_FLV_LOW_DATA, true)
        set(value) = sp.edit().putBoolean(KEY_FLV_LOW_DATA, value).apply()

    /** 原生模式下，无关键帧索引的 FLV 快进时按需扫描关键帧 */
    var flvSeekFix: Boolean
        get() = sp.getBoolean(KEY_FLV_SEEK_FIX, true)
        set(value) = sp.edit().putBoolean(KEY_FLV_SEEK_FIX, value).apply()

    /** 网络视频是否抽帧生成缩略图（会拉流，弱网可关） */
    var networkThumbnails: Boolean
        get() = sp.getBoolean(KEY_NETWORK_THUMBS, true)
        set(value) = sp.edit().putBoolean(KEY_NETWORK_THUMBS, value).apply()

    /** 0 标准 / 1 大 / 2 极大。网络源缓冲越大越抗卡顿 */
    var bufferLevel: Int
        get() = sp.getInt(KEY_BUFFER, 1)
        set(value) = sp.edit().putInt(KEY_BUFFER, value).apply()

    /** 列表默认网格视图 */
    var gridView: Boolean
        get() = sp.getBoolean(KEY_GRID, false)
        set(value) = sp.edit().putBoolean(KEY_GRID, value).apply()

    /** 列表排序：0 名称 / 1 时间 / 2 大小（持久化，跨启动保持） */
    var sortMode: Int
        get() = sp.getInt(KEY_SORT_MODE, 0)
        set(value) = sp.edit().putInt(KEY_SORT_MODE, value).apply()

    /** 列表排序升序；false = 降序（默认，与旧行为一致） */
    var sortAscending: Boolean
        get() = sp.getBoolean(KEY_SORT_ASC, false)
        set(value) = sp.edit().putBoolean(KEY_SORT_ASC, value).apply()

    /** 默认画面比例：0 适应 / 1 裁剪 / 2 拉伸 */
    var defaultResize: Int
        get() = sp.getInt(KEY_DEFAULT_RESIZE, 0)
        set(value) = sp.edit().putInt(KEY_DEFAULT_RESIZE, value).apply()

    /** 音量增强：LoudnessEnhancer +6dB，小音量片源救星 */
    var volumeBoost: Boolean
        get() = sp.getBoolean(KEY_VOLUME_BOOST, false)
        set(value) = sp.edit().putBoolean(KEY_VOLUME_BOOST, value).apply()

    /** 跳过静音段：对白间隙的静音自动压缩，视频不缩短 */
    var skipSilence: Boolean
        get() = sp.getBoolean(KEY_SKIP_SILENCE, false)
        set(value) = sp.edit().putBoolean(KEY_SKIP_SILENCE, value).apply()

    /** 启动时静默检查更新（每天最多一次），默认开 */
    var autoUpdateCheck: Boolean
        get() = sp.getBoolean(KEY_AUTO_UPDATE, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_UPDATE, value).apply()

    /** 上次检查更新的时间戳（尝试即记，失败也算，避免反复打扰/请求） */
    var lastUpdateCheckAt: Long
        get() = sp.getLong(KEY_LAST_UPDATE_CHECK, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_UPDATE_CHECK, value).apply()

    /** 字幕延迟（毫秒）：正数字幕晚出、负数早出，主/软解两页共用 */
    var subtitleDelayMs: Int
        get() = sp.getInt(KEY_SUB_DELAY, 0)
        set(value) = sp.edit().putInt(KEY_SUB_DELAY, value.coerceIn(-10_000, 10_000)).apply()

    /** 字幕字号倍率（1.0 = 默认），主/软解两页共用 */
    var subtitleFontScale: Float
        get() = sp.getFloat(KEY_SUB_FONT_SCALE, 1.0f)
        set(value) = sp.edit()
            .putFloat(KEY_SUB_FONT_SCALE, value.coerceIn(0.6f, 2.0f)).apply()

    /** 跳片头秒数（播放页「跳片头」按钮），默认 85 */
    var skipIntroSeconds: Int
        get() = sp.getInt(KEY_SKIP_INTRO, 85)
        set(value) = sp.edit().putInt(KEY_SKIP_INTRO, value.coerceIn(5, 600)).apply()

    /** 用户点「忽略此版本」的 tag，静默检查不再弹这一版；手动检查不受影响 */
    var skippedUpdateTag: String
        get() = sp.getString(KEY_SKIPPED_UPDATE, "") ?: ""
        set(value) = sp.edit().putString(KEY_SKIPPED_UPDATE, value).apply()

    companion object {
        private const val KEY_SPEED = "default_speed"
        private const val KEY_SEEK_STEP = "seek_step"
        private const val KEY_RESUME = "resume"
        private const val KEY_KEEP_ON = "keep_screen_on"
        private const val KEY_AUTO_FINISH = "auto_finish"
        private const val KEY_AUTO_NEXT = "auto_next"
        private const val KEY_REPEAT = "repeat_mode"
        private const val KEY_GESTURE = "gesture"
        private const val KEY_DOUBLE_TAP = "double_tap"
        private const val KEY_LONG_PRESS = "long_press"
        private const val KEY_BUFFER = "buffer_level"
        private const val KEY_GRID = "grid_view"
        private const val KEY_FLV_REMUX = "flv_remux"
        private const val KEY_FLV_LOW_DATA = "flv_low_data"
        private const val KEY_FLV_SEEK_FIX = "flv_seek_fix"
        private const val KEY_NETWORK_THUMBS = "network_thumbnails"
        private const val KEY_SORT_MODE = "sort_mode"
        private const val KEY_SORT_ASC = "sort_ascending"
        private const val KEY_SORT_DIR_MIGRATED = "sort_dir_migrated_v1"
        private const val KEY_DEFAULT_RESIZE = "default_resize"
        private const val KEY_VOLUME_BOOST = "volume_boost"
        private const val KEY_SKIP_SILENCE = "skip_silence"
        private const val KEY_AUTO_UPDATE = "auto_update_check"
        private const val KEY_LAST_UPDATE_CHECK = "last_update_check_at"
        private const val KEY_SKIPPED_UPDATE = "skipped_update_tag"
        private const val KEY_SUB_DELAY = "subtitle_delay_ms"
        private const val KEY_SUB_FONT_SCALE = "subtitle_font_scale"
        private const val KEY_SKIP_INTRO = "skip_intro_seconds"
    }
}
