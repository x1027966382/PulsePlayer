package com.pulse.player.player

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Typeface
import android.media.AudioDeviceCallback
import android.media.MediaMetadata
import android.media.audiofx.LoudnessEnhancer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoSize
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerNotificationManager
import androidx.media3.ui.PlayerView
import com.pulse.player.R
import com.pulse.player.audio.AudioOutputInfo
import com.pulse.player.audio.AudioRoute
import com.pulse.player.audio.OutputKind
import com.pulse.player.data.DebugLog
import com.pulse.player.data.PlaybackStore
import com.pulse.player.data.ServerStore
import com.pulse.player.data.SettingsStore
import com.pulse.player.databinding.ActivityPlayerBinding
import com.pulse.player.playback.FlvIndex
import com.pulse.player.playback.SoftDecodeLogic
import com.pulse.player.playback.FlvRemuxEngine
import com.pulse.player.playback.FlvSession
import com.pulse.player.playback.FlvStart
import com.pulse.player.playback.PulseExtractorsFactory
import com.pulse.player.playback.SchemeDispatchDataSource
import com.pulse.player.net.CastProxyServer
import com.pulse.player.net.DlnaControl
import com.pulse.player.net.DlnaDiscovery
import com.pulse.player.net.Renderer
import com.pulse.player.util.TextFormat
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 全屏视频播放页。
 *
 * - 本地 content:// / SMB smb:// / WebDAV http(s):// 统一走 SchemeDispatchDataSource
 * - 手势：单击=控制栏；双击左右=快进；横向拖=快进快退；左侧竖拖=亮度；右侧竖拖=音量；长按=2 倍速
 * - 支持断点续播、画中画、手势锁定、外挂字幕
 * - 顶栏「参数」按钮打开实时播放信息面板；倍速改成面板多选
 * - 播放列表：首页带进来的当前列表，支持点选、上一个/下一个、播完自动连播
 * - 无索引 FLV 通过 FlvSession 按需建关键帧表，快进不再回到起点
 */
@UnstableApi
class PlayerActivity : AppCompatActivity() {

    lateinit var binding: ActivityPlayerBinding
        private set

    var player: Player? = null
        private set

    private lateinit var settings: SettingsStore
    private lateinit var playbackStore: PlaybackStore

    // ServerStore 构造要开 EncryptedSharedPreferences + Keystore 主密钥，
    // 不能每次用都新建（此前 initPlayer/kickerText/投屏各建一次，都在主线程）
    private val serverStore by lazy { ServerStore(this) }

    private var videoUri: String = ""
    private var videoTitle: String = ""
    private var serverId: String? = null

    private var currentSpeed = DEFAULT_SPEED
    private var seekDragBase = 0L
    private var seekDragTarget = 0L
    private var gestures: PlayerGestures? = null
    private var locked = false
    private var resumePosition = 0L

    /** 面板（倍速 / 参数）是否展开，控制栏联动时要跳过 */
    private var panelsOpen = false
    private var topBarShown = true

    /** 实时读取速率与丢帧统计，由 AnalyticsListener 更新 */
    private var readBps = 0L
    private var droppedFrames = 0

    /** 当前声音输出设备（本机扬声器 / 蓝牙 / 有线…） */
    private var audioOutput: AudioOutputInfo? = null
    private var audioCallback: AudioDeviceCallback? = null

    /** 原生模式下无索引 FLV 的按需关键帧索引 */
    private var flvSession: FlvSession? = null

    /** 转码兼容模式：实时转封装引擎 + 自建时间轴 */
    private var remux: FlvRemuxEngine? = null
    private var remuxMode = false
    private var remuxOverride: Boolean? = null
    private var remuxBaseMs = 0L
    /** 最近一次可信的绝对位置；转封装流重建期间播放器时间不可靠，用它保住断点 */
    private var lastReliablePositionMs = 0L
    private var pendingResumeMs = 0L
    private var forceResumeMs = 0L
    private var remuxSubtitle: MediaItem.SubtitleConfiguration? = null
    private var isFlvFile = false
    private var softDecodeFallbackTried = false
    private var videoPixelWidth = 0
    private var videoPixelHeight = 0
    /** 播放器当前挂的是 FlvRemuxDataSource 输出的流（首帧挂的是原生流） */
    private var remuxStreamActive = false

    /** 自定义进度条状态 */
    private var seekDragging = false
    private var seekGeneration = 0

    /** A-B 片段循环：设好 A、B 点后开启，越过 B 自动跳回 A */
    private var abLoop = false
    private var abA = -1L
    private var abB = -1L
    private var abPending = false

    /** DLNA 投屏：当前连接的渲染器控制 + 手机中转代理（远程文件用） */
    private var castControl: DlnaControl? = null
    private var castProxy: CastProxyServer? = null
    private var castDiscovered: List<Renderer> = emptyList()
    private var castRendererName: String = ""

    /** 音量增强（LoudnessEnhancer，设置开启时挂到音频会话上） */
    private var loudnessEnhancer: LoudnessEnhancer? = null

    /** 播放列表：三条平行数组 + 当前下标，切歌时逐项取 serverId */
    private var playlistUris: MutableList<String> = mutableListOf()
    private var playlistTitles: MutableList<String> = mutableListOf()
    private var playlistServers: MutableList<String> = mutableListOf()
    private var playlistIndex = 0

    /** 媒体会话 + 通知栏控制（前台 / PiP 下生效；真正的后台服务播放见后续项） */
    private var mediaSession: MediaSession? = null
    private var notificationManager: PlayerNotificationManager? = null

    /** 睡眠定时：到点暂停，或本集播完暂停 */
    private var sleepRunnable: Runnable? = null
    private var sleepOnEnd = false

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 允许与否都不阻塞播放 */ }

    private val indicatorHandler = Handler(Looper.getMainLooper())

    /** UI v3.11 动效：面板弹出用回弹插值，渐隐渐显用顺滑插值 */
    private val interpPop by lazy { PathInterpolator(0.34f, 1.4f, 0.64f, 1f) }
    private val interpSmooth by lazy { PathInterpolator(0.4f, 0f, 0.2f, 1f) }
    private val statsHandler = Handler(Looper.getMainLooper())
    private val hideIndicator = Runnable { binding.tvIndicator.visibility = View.GONE }
    private val refreshStats = object : Runnable {
        override fun run() {
            if (binding.statsPanel.visibility != View.VISIBLE) return
            renderStats()
            statsHandler.postDelayed(this, 900)
        }
    }
    private val saveProgress = object : Runnable {
        override fun run() {
            persistProgress()
            indicatorHandler.postDelayed(this, PROGRESS_SAVE_INTERVAL)
        }
    }

    private val seekHandler = Handler(Looper.getMainLooper())
    private val tickSeek = object : Runnable {
        override fun run() {
            updatePlayPauseIcon()
            updateSeekBar()
            checkAbLoop()
            updateMediaSessionState()
            seekHandler.postDelayed(this, 250L)
        }
    }
    /** 首帧出来之后再预热索引，避免索引请求和首帧缓冲抢远程链路 */
    private val warmupIndex = Runnable {
        if (remuxMode && player != null) remux?.ensureIndex()
    }
    /** 切到转封装流后迟迟不出画面，就自动退回原生，别让用户卡在黑屏里 */
    private val remuxWatchdog = Runnable {
        val p = player ?: return@Runnable
        if (!remuxMode || !remuxStreamActive) return@Runnable
        if (p.playbackState != Player.STATE_READY) {
            // 把状态打全：下次若仍不就绪，一眼就能区分「数据源没输出」、
            // 「解封装/渲染卡住」还是「播放器直接报错」。
            DebugLog.log(
                "REMUX",
                "转封装流 20s 未就绪：state=" + p.playbackState +
                    " buffered=" + p.bufferedPosition + " pos=" + p.currentPosition +
                    " loading=" + p.isLoading +
                    " error=" + (p.playerError?.message ?: "无") + "，自动回退原生播放"
            )
            // 原生链路没有 SeekMap，硬 seek 只会回到 0 并把位置写坏；
            // 记下可靠位置，用户切回「转码」时再由 toggleRemuxMode 恢复。
            lastReliablePositionMs = maxOf(remuxBaseMs, stableAbsolutePosition())
            remuxOverride = false
            forceResumeMs = 0L
            releasePlayer()
            initPlayer()
            Toast.makeText(this, R.string.toast_remux_fallback, Toast.LENGTH_LONG).show()
        }
    }

    private val speedOptions = floatArrayOf(
        0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f
    )
    private val speedChips = mutableListOf<TextView>()

    private val subtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) applySubtitle(uri)
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onBandwidthEstimate(
            eventTime: AnalyticsListener.EventTime,
            elapsedMs: Int,
            bytesTransferred: Long,
            bitrateEstimate: Long
        ) {
            if (bitrateEstimate > 0) readBps = bitrateEstimate
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            dropped: Int,
            elapsedMs: Long
        ) {
            droppedFrames += dropped
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settings = SettingsStore(this)
        playbackStore = PlaybackStore(this)

        videoUri = intent.getStringExtra(EXTRA_URI).orEmpty()
        videoTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        serverId = intent.getStringExtra(EXTRA_SERVER_ID)
        readPlaylist()
        isFlvFile = looksLikeFlv(videoUri)

        if (settings.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        hideSystemBars()
        applyCutoutPadding()
        currentSpeed = normalizeSpeed(settings.defaultSpeed)

        binding.tvTitle.text = videoTitle
        binding.tvKicker.text = kickerText()
        binding.btnBack.setOnClickListener { finish() }
        binding.btnSpeed.setOnClickListener { toggleSpeedPanel() }
        binding.btnPlayPause.setOnClickListener { togglePlayPause() }
        binding.btnStats.setOnClickListener { toggleStatsPanel() }
        binding.btnSubtitle.setOnClickListener { pickSubtitle() }
        binding.btnPip.setOnClickListener { enterPip() }
        binding.btnLock.setOnClickListener { setLocked(true) }
        binding.btnUnlock.setOnClickListener { setLocked(false) }
        binding.btnCloseSpeed.setOnClickListener { closePanels() }
        binding.btnCloseStats.setOnClickListener { closePanels() }
        binding.btnClosePlaylist.setOnClickListener { closePanels() }
        binding.btnCloseCast.setOnClickListener { closePanels() }
        binding.btnPlaylist.setOnClickListener { togglePlaylistPanel() }
        binding.btnPrev.setOnClickListener { stepPlaylist(-1) }
        binding.btnNext.setOnClickListener { stepPlaylist(1) }
        binding.btnPrevInPanel.setOnClickListener { stepPlaylist(-1) }
        binding.btnNextInPanel.setOnClickListener { stepPlaylist(1) }
        binding.btnRepeat.setOnClickListener { cycleRepeat() }
        binding.btnSetA.setOnClickListener { setAbPoint(true) }
        binding.btnSetB.setOnClickListener { setAbPoint(false) }
        binding.btnAbLoop.setOnClickListener { toggleAbLoop() }
        binding.btnCast.setOnClickListener { openCastPanel() }
        binding.btnCastSearch.setOnClickListener { searchRenderers() }
        binding.btnCastStop.setOnClickListener { stopCast() }
        binding.btnCastDiag.setOnClickListener { runCastDiag() }
        binding.btnRepeatQuick.setOnClickListener { cycleRepeat() }
        binding.btnAbQuick.setOnClickListener { toggleAbQuick() }
        binding.btnMore.setOnClickListener { openMorePanel() }
        binding.btnCloseMore.setOnClickListener { closePanels() }
        binding.btnResizeQuick.setOnClickListener { cycleResize() }
        binding.btnSleepQuick.setOnClickListener { showSleepDialog() }
        binding.btnAudioQuick.setOnClickListener { showAudioTrackDialog() }
        binding.btnAbQuickRow.setOnClickListener { toggleAbQuick() }
        binding.btnStatsQuick.setOnClickListener { toggleStatsPanel() }
        binding.rowResize.setOnClickListener { cycleResize() }
        binding.rowSleep.setOnClickListener { showSleepDialog() }
        binding.rowAudio.setOnClickListener { showAudioTrackDialog() }
        binding.rowSubtitle.setOnClickListener { showSubtitleTrackDialog() }
        binding.btnRotate.setOnClickListener {
            val toLandscape = !isLandscape()
            toggleOrientation()
            showIndicator(if (toLandscape) "已转到横屏" else "已转到竖屏")
        }
        binding.btnOutput.setOnClickListener {
            val info = AudioRoute.read(this)
            applyAudioOutput(info)
            Toast.makeText(
                this,
                getString(R.string.audio_output_toast, info.label),
                Toast.LENGTH_SHORT
            ).show()
        }
        binding.panelsScrim.setOnClickListener { closePanels() }

        hideLegacyTimeBar()
        setupSeekOverlay()

        binding.playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                if (panelsOpen) {
                    if (visibility == View.VISIBLE) showTopBar(true)
                    return@ControllerVisibilityListener
                }
                showTopBar(visibility == View.VISIBLE)
            }
        )

        updateSpeedLabel()
        updateStepButtons()
        updateRepeatButton()
        updateAbStatus()
        applyAudioOutput(AudioRoute.read(this))
        showTopBar(true)
        maybeRequestNotificationPermission()
        gestures = PlayerGestures(this).also { it.attach() }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) return
        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onStart() {
        super.onStart()
        initPlayer()
        seekHandler.removeCallbacks(tickSeek)
        seekHandler.postDelayed(tickSeek, 200L)
        // 蓝牙耳机插拔时立刻刷新胶囊，不用退出重进
        audioCallback = AudioRoute.watch(this) { applyAudioOutput(it) }
    }

    override fun onStop() {
        super.onStop()
        persistProgress()
        seekHandler.removeCallbacks(tickSeek)
        releasePlayer()
        AudioRoute.unwatch(this, audioCallback)
        audioCallback = null
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // 按 Home 时自动进画中画，符合大家对这个功能的预期
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isPlaying()) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPiP: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPiP, newConfig)
        if (isInPiP) closePanels()
        // 画中画时只留视频画面
        binding.topGroup.visibility = if (isInPiP) View.GONE else View.VISIBLE
        binding.scrimTop.visibility = if (isInPiP) View.GONE else View.VISIBLE
        binding.tvIndicator.visibility = View.GONE
        binding.lockOverlay.visibility = View.GONE
        if (isInPiP) binding.seekOverlay.visibility = View.GONE
        if (!isInPiP) {
            showTopBar(true)
            if (locked) binding.lockOverlay.visibility = View.VISIBLE
        }
    }

    // ------------------------------------------------------------ 播放器

    private fun initPlayer() {
        if (player != null) return
        if (videoUri.isBlank()) {
            finish()
            return
        }
        val server = serverId?.let { serverStore.find(it) }

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                when (settings.bufferLevel) {
                    0 -> 15_000
                    2 -> 60_000
                    else -> 30_000
                },
                when (settings.bufferLevel) {
                    0 -> 60_000
                    2 -> 300_000
                    else -> 120_000
                },
                1_500,
                4_000
            )
            .build()

        remuxMode = isFlvFile && (remuxOverride ?: settings.flvRemux)
        remuxBaseMs = 0L
        remuxStreamActive = false
        resumePosition = 0L
        seekGeneration++

        // 原生模式才用 v3.4 的按需索引；转码模式的时间轴完全由 FlvRemuxEngine 提供
        val session = flvSession ?: FlvSession(
            this, server, videoUri, settings.flvSeekFix
        ).also { flvSession = it }
        session.enabled = settings.flvSeekFix && !remuxMode
        session.onIndexReady = if (remuxMode) null else { targetUs ->
            indicatorHandler.post {
                val p = player ?: return@post
                val targetMs = targetUs / 1000L
                if (abs(p.currentPosition - targetMs) > 2_000) {
                    p.seekTo(targetMs)
                    val sec = targetMs / 1000
                    showIndicator("已定位到 ${sec / 60}:%02d".format(sec % 60))
                }
            }
        }

        if (remuxMode) {
            val engine = FlvRemuxEngine(this, server, videoUri, settings.flvLowData)
            engine.onIndexReady = { idx -> seekHandler.post { onRemuxIndexReady(idx) } }
            engine.onIndexFailed = {
                seekHandler.post {
                    if (remuxMode && remux === engine) {
                        showIndicator(getString(R.string.remux_index_retry))
                    }
                }
            }
            remux = engine
            // 注意：这里不建索引。首帧先走原生播放路径，等 STATE_READY 之后再预热，
            // 否则弱网下索引的 Range 请求会抢光首帧缓冲，画面一直出不来。
        }

        val dataSourceFactory = SchemeDispatchDataSource.factory(
            this, server, if (remuxMode) null else session
        )
        val exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(dataSourceFactory, PulseExtractorsFactory(session))
            )
            .build()
            .apply {
                // 音频焦点交给 ExoPlayer 内部 AudioFocusManager：来电 / 其他 App 播放时自动暂停，
                // 短暂打断结束后自动续播（Just Player 同款做法，比手写 AudioFocusRequest 稳）
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    /* handleAudioFocus = */ true
                )
                // 耳机拔出自动暂停（内置 AudioBecomingNoisyReceiver）
                setHandleAudioBecomingNoisy(true)
            }
        player = exo

        exo.addAnalyticsListener(analyticsListener)
        // 转码模式首帧也走原生流：和「原生」模式完全一样的解码链路，弱网下一定能出画面。
        // 只有用户第一次拖动 / 断点续播时才切换到 FlvRemuxDataSource 输出的新流。
        exo.setMediaItem(MediaItem.fromUri(videoUri))
        exo.playWhenReady = true
        exo.prepare()
        exo.setPlaybackSpeed(currentSpeed)

        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // 硬解不支持的编码（VP6F 等）自动切 libmpv 软解兜底，只切一次防循环
                if (!softDecodeFallbackTried &&
                    SoftDecodeLogic.shouldFallbackToSoftDecode(error.errorCode, absolutePosition())
                ) {
                    softDecodeFallbackTried = true
                    DebugLog.log(
                        "MPV",
                        "硬解失败 code=${error.errorCode} cause=${error.cause?.javaClass?.simpleName}" +
                            ":${error.cause?.message}，切软解兜底：$videoTitle"
                    )
                    startActivity(
                        MpvPlayerActivity.intent(
                            this@PlayerActivity, videoUri, videoTitle, serverId,
                            playlistUris, playlistTitles, playlistServers, playlistIndex
                        )
                    )
                    finish()
                } else {
                    DebugLog.log("UI", "播放错误 code=${error.errorCode}：${error.message}")
                    showIndicator("播放失败")
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                // 旋转 90/270 的视频宽高互换；非方形像素按 pixelWidthHeightRatio 折算显示宽
                val rotated = videoSize.unappliedRotationDegrees % 180 != 0
                val ratio = if (videoSize.pixelWidthHeightRatio > 0f) videoSize.pixelWidthHeightRatio else 1f
                if (rotated) {
                    videoPixelWidth = videoSize.height
                    videoPixelHeight = (videoSize.width * ratio).toInt()
                } else {
                    videoPixelWidth = (videoSize.width * ratio).toInt()
                    videoPixelHeight = videoSize.height
                }
                applyAdaptiveLayout()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) attachVolumeBoostOnce(exo)
                if (playbackState == Player.STATE_READY && remuxMode) {
                    if (remuxStreamActive) {
                        seekHandler.removeCallbacks(remuxWatchdog)
                        DebugLog.log(
                            "REMUX",
                            "转封装流已就绪：pos=" + exo.currentPosition +
                                " buffered=" + exo.bufferedPosition
                        )
                    }
                    seekHandler.removeCallbacks(warmupIndex)
                    seekHandler.postDelayed(warmupIndex, 1_200L)
                }
                if (!remuxMode && playbackState == Player.STATE_READY && resumePosition > 0) {
                    exo.seekTo(resumePosition)
                    resumePosition = 0
                }
                if (playbackState == Player.STATE_ENDED) {
                    onPlaybackEnded()
                }
            }
        })

        binding.playerView.player = exo
        // 应用「播放」组的新设置：默认画面比例 / 跳过静音（音量增强等 READY 后挂音频会话）
        binding.playerView.resizeMode = when (settings.defaultResize) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        binding.tvResizeValue.text = resizeLabel(binding.playerView.resizeMode)
        applyAdaptiveLayout()
        runCatching { exo.skipSilenceEnabled = settings.skipSilence }
            .onFailure { DebugLog.log("UI", "跳过静音不可用：${it.message}") }
        setupPlaybackSession()

        if (settings.resumeEnabled || forceResumeMs > 0L) {
            val forced = forceResumeMs > 0L
            val saved = if (forced) forceResumeMs else playbackStore.positionOf(videoUri)
            forceResumeMs = 0L
            if (saved > 3_000L) {
                if (remuxMode) pendingResumeMs = saved else resumePosition = saved
                showIndicator(getString(R.string.resume_toast))
            }
        }
        updateModeBadge()
        updateSeekBar()
        indicatorHandler.postDelayed(saveProgress, PROGRESS_SAVE_INTERVAL)
    }

    /**
     * 音量增强：音频会话 READY 后才挂（初始化前 sessionId=0 挂了无效）。
     * 只试一次，失败不重试，避免每个视频都白跑一遍。
     */
    private fun attachVolumeBoostOnce(exo: ExoPlayer) {
        if (loudnessEnhancer != null || !settings.volumeBoost) return
        runCatching {
            val sessionId = exo.audioSessionId
            if (sessionId == 0) return
            val enhancer = LoudnessEnhancer(sessionId)
            enhancer.setTargetGain(600) // +6dB ≈ 2 倍响度
            enhancer.enabled = true
            loudnessEnhancer = enhancer
            DebugLog.log("UI", "音量增强已挂载（session=$sessionId，+6dB）")
        }.onFailure { DebugLog.log("UI", "音量增强挂载失败：${it.message}") }
    }

    private fun releasePlayer() {
        indicatorHandler.removeCallbacks(saveProgress)
        indicatorHandler.removeCallbacks(hideIndicator)
        statsHandler.removeCallbacks(refreshStats)
        seekHandler.removeCallbacks(warmupIndex)
        seekHandler.removeCallbacks(remuxWatchdog)
        castControl?.stop()
        castControl = null
        castProxy?.stop()
        castProxy = null
        castRendererName = ""
        loudnessEnhancer?.let { enhancer ->
            runCatching {
                enhancer.enabled = false
                enhancer.release()
            }
        }
        loudnessEnhancer = null
        sleepRunnable?.let { seekHandler.removeCallbacks(it) }
        sleepRunnable = null
        sleepOnEnd = false
        teardownPlaybackSession()
        binding.playerView.player = null
        player?.release()
        player = null
        flvSession?.shutdown()
        flvSession = null
        remux?.shutdown()
        remux = null
    }

    private fun persistProgress() {
        val p = player ?: return
        val duration = absoluteDuration()
        if (duration <= 0) return
        // 刚 setMediaSource 还没 READY 时 currentPosition 可能仍是旧流的残值，
        // 存进播放记录会让下次续播跳到错误位置甚至 0:00。
        if (remuxStreamActive && p.playbackState != Player.STATE_READY) return
        val position = absolutePosition()
        if (remuxMode && remuxStreamActive && position > 0L) {
            lastReliablePositionMs = position
        }
        playbackStore.saveProgress(videoUri, videoTitle, serverId, position, duration)
    }

    /** 绝对时间轴：转码模式下播放器内部永远从 0 开始，要加上起点偏移 */
    fun absolutePosition(): Long {
        val p = player ?: return 0L
        // 转封装流重建期间 currentPosition 是旧流的残值，不能拿来叠加新起点
        if (remuxStreamActive && p.playbackState != Player.STATE_READY) return remuxBaseMs
        val local = p.currentPosition.coerceAtLeast(0L)
        return if (remuxMode) remuxBaseMs + local else local
    }

    /** 重建 / 回退 / 切换模式时取位置：优先用可靠值，别把 0 当断点 */
    private fun stableAbsolutePosition(): Long {
        val p = player ?: return lastReliablePositionMs
        if (remuxStreamActive && p.playbackState != Player.STATE_READY) {
            return maxOf(remuxBaseMs, lastReliablePositionMs)
        }
        val pos = absolutePosition()
        return if (pos > 0L) pos else lastReliablePositionMs
    }

    private fun absoluteDuration(): Long =
        if (remuxMode) remux?.durationMs() ?: 0L
        else (player?.duration ?: C.TIME_UNSET).takeIf { it > 0 } ?: 0L

    // ------------------------------------------------------------ 自建时间轴 / 转码兼容模式

    private fun looksLikeFlv(uriString: String): Boolean = TextFormat.isFlvUri(uriString)

    /**
     * 系统 TimeBar 依赖 player.duration 与 SeekMap，遇到无索引 FLV 会被直接禁用。
     * 把这几个控件藏掉，统一用自建进度条，避免两条时间轴互相打架。
     */
    private fun hideLegacyTimeBar() {
        hideLegacyViews(binding.playerView)
    }

    /** 按资源名遍历，不依赖库包名，避免 nonTransitiveRClass 下查不到 id */
    private fun hideLegacyViews(view: View) {
        val name = runCatching {
            if (view.id != View.NO_ID) resources.getResourceEntryName(view.id) else ""
        }.getOrDefault("")
        if (name in LEGACY_TIME_IDS) view.visibility = View.GONE
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) hideLegacyViews(view.getChildAt(i))
        }
    }

    private fun setupSeekOverlay() {
        binding.btnSeekBack.setOnClickListener { performSeek(absolutePosition() - 10_000L) }
        binding.btnSeekForward.setOnClickListener { performSeek(absolutePosition() + 10_000L) }
        binding.btnRemuxMode.setOnClickListener { toggleRemuxMode() }
        // 进度条刻度固定为千分比，不随 duration 变化：v3.6 在索引完成的瞬间把 max
        // 从 100 改成 2612，若此时用户正在拖（updateSeekBar 因 seekDragging 直接 return），
        // 拖到一半会被当成几十秒，表现为「拖了又跳回开头」。
        binding.seekProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser || !seekDragging) return
                val duration = absoluteDuration()
                if (duration <= 0L) return
                val target = progress.toLong() * duration / SEEK_SCALE
                binding.tvSeekPosition.text = formatTime(target)
                showIndicator("${formatTime(target)} / ${formatTime(duration)}")
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                seekDragging = true
                binding.playerView.showController()
                showTopBar(true)
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                seekDragging = false
                val duration = absoluteDuration()
                if (duration > 0L) performSeek(sb.progress.toLong() * duration / SEEK_SCALE)
            }
        })
    }

    private fun updateSeekBar() {
        if (binding.seekProgress.max != SEEK_SCALE) binding.seekProgress.max = SEEK_SCALE
        if (seekDragging) return
        val duration = absoluteDuration()
        binding.seekProgress.isEnabled = duration > 0L
        val posText = formatTime(absolutePosition())
        if (posText != lastSeekPosText) {
            lastSeekPosText = posText
            binding.tvSeekPosition.text = posText
        }
        if (duration > 0L) {
            binding.seekProgress.progress =
                (absolutePosition().toDouble() / duration * SEEK_SCALE).toInt().coerceIn(0, SEEK_SCALE)
            val buffered = (player?.bufferedPosition ?: 0L).coerceAtLeast(0L) +
                if (remuxMode) remuxBaseMs else 0L
            binding.seekProgress.secondaryProgress =
                (buffered.toDouble() / duration * SEEK_SCALE).toInt().coerceIn(0, SEEK_SCALE)
            val durText = formatTime(duration)
            if (durText != lastSeekDurText) {
                lastSeekDurText = durText
                binding.tvSeekDuration.text = durText
            }
        } else {
            binding.seekProgress.progress = 0
            binding.seekProgress.secondaryProgress = 0
            binding.tvSeekDuration.text =
                if (remuxMode) getString(R.string.seek_building) else "--:--"
        }
    }

    /** 所有入口（进度条 / 双击 / 横向拖 / ±10 秒）都走这里，统一换算成绝对时间 */
    fun performSeek(rawTargetMs: Long) {
        val p = player ?: return
        val duration = absoluteDuration()
        val target = rawTargetMs.coerceAtLeast(0L)
            .coerceAtMost(if (duration > 0L) (duration - 1_000L).coerceAtLeast(0L) else Long.MAX_VALUE)
        if (!remuxMode) {
            p.seekTo(target)
            showIndicator(formatTime(target))
            return
        }
        val engine = remux ?: return
        DebugLog.log(
            "REMUX",
            "请求定位 " + target / 1000 + "s / 时长 " + duration / 1000 + "s"
        )
        val generation = ++seekGeneration
        showIndicator(getString(R.string.seek_locating))
        engine.locateAsync(target) { start ->
            seekHandler.post {
                if (generation != seekGeneration || remux !== engine || player == null) return@post
                applyRemuxStart(start)
                showIndicator(getString(R.string.seek_located, formatTime(start.timeMs)))
            }
        }
    }

    /** 从新的关键帧重建一条 FLV 流，播放器重新从 0 开始，页面补上绝对时间偏移 */
    private fun applyRemuxStart(start: FlvStart) {
        val exo = player as? ExoPlayer ?: return
        val engine = remux ?: return
        remuxBaseMs = start.timeMs
        lastReliablePositionMs = start.timeMs
        val source: MediaSource = engine.createMediaSource(start, remuxSubtitle)
        DebugLog.log(
            "REMUX",
            "重建播放流：起点 " + start.offset + " 字节 / " + formatTime(start.timeMs)
        )
        runCatching {
            exo.setMediaSource(source)
            exo.setPlaybackSpeed(currentSpeed)
            exo.prepare()
            exo.playWhenReady = true
            remuxStreamActive = true
            abPending = false
            seekHandler.removeCallbacks(remuxWatchdog)
            // 流量连远程时重建流要重新缓冲，给足 20 秒，避免误杀
            seekHandler.postDelayed(remuxWatchdog, 20_000L)
        }
        updateSeekBar()
    }

    private fun onRemuxIndexReady(idx: FlvIndex) {
        if (!remuxMode || player == null) return
        binding.tvSeekDuration.text = formatTime(idx.durationMs)
        updateSeekBar()
        // 断点续播：索引出来后才能把「上次看到第 30 分钟」换算成关键帧位置
        // 3 秒以内的续播没有意义：locate(≈0) 只会落到文件第一个 tag，
        // 重建一次流还白白缓冲，日志里就表现为「又跳回 0:00」。
        if (pendingResumeMs > 3_000L) {
            val target = pendingResumeMs
            pendingResumeMs = 0L
            performSeek(target)
        } else {
            pendingResumeMs = 0L
        }
    }

    private fun updateModeBadge() {
        // 图标格：亮铜 = 转码模式，白 = 原生；非 FLV 淡显
        binding.ivRemuxMode.setColorFilter(
            if (remuxMode) 0xFFC8803C.toInt() else 0xFFFFFFFF.toInt()
        )
        binding.btnRemuxMode.alpha = if (isFlvFile) 1f else 0.45f
        binding.btnRemuxMode.contentDescription = getString(
            if (remuxMode) R.string.seek_mode_remux else R.string.seek_mode_native
        )
    }

    /** 播放页右下角的小胶囊：FLV 可以随时在「转码 / 原生」之间切换，出问题有退路 */
    private fun toggleRemuxMode() {
        if (!isFlvFile) {
            Toast.makeText(this, R.string.toast_not_flv, Toast.LENGTH_SHORT).show()
            return
        }
        // 从原生切回转码时，优先用回退前记下的可靠位置恢复
        val position = if (!remuxMode && lastReliablePositionMs > 3_000L) {
            lastReliablePositionMs
        } else {
            stableAbsolutePosition()
        }
        remuxOverride = !remuxMode
        forceResumeMs = position
        releasePlayer()
        initPlayer()
        Toast.makeText(
            this,
            if (remuxMode) R.string.toast_mode_remux else R.string.toast_mode_native,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun isPlaying(): Boolean = player?.isPlaying == true

    private var lastPlayIconPlaying: Boolean? = null
    private var lastMetaTitle: String? = null
    private var lastMetaDuration: Long = -1L
    private var lastSeekPosText: String? = null
    private var lastSeekDurText: String? = null

    private fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.play()
        updatePlayPauseIcon()
        binding.playerView.showController()
    }

    private fun updatePlayPauseIcon() {
        val playing = isPlaying()
        if (lastPlayIconPlaying == playing) return
        lastPlayIconPlaying = playing
        binding.btnPlayPause.setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    private fun kickerText(): String {
        val base = serverId?.let { serverStore.find(it) }
            ?.let { "${it.type.name} · ${it.name}" }
            ?: getString(R.string.local_library)
        return if (playlistUris.size > 1) {
            "$base · ${playlistIndex + 1}/${playlistUris.size}"
        } else base
    }

    // ------------------------------------------------------------ 播放列表

    /** 首页把当前列表的三条平行数组传进来；从别处进来就退化成单条 */
    private fun readPlaylist() {
        val playlist = PlayerLogic.normalizePlaylist(
            uris = intent.getStringArrayListExtra(EXTRA_URIS),
            titles = intent.getStringArrayListExtra(EXTRA_TITLES),
            servers = intent.getStringArrayListExtra(EXTRA_SERVER_IDS),
            index = intent.getIntExtra(EXTRA_INDEX, 0),
            fallbackUri = videoUri,
            fallbackTitle = videoTitle,
            fallbackServer = serverId
        )
        playlistUris = playlist.uris.toMutableList()
        playlistTitles = playlist.titles.toMutableList()
        playlistServers = playlist.servers.toMutableList()
        playlistIndex = playlist.index
        applyPlaylistFields()
    }

    /** 把当前播放的三个字段与列表下标对齐 */
    private fun applyPlaylistFields() {
        val i = playlistIndex.coerceIn(0, playlistUris.lastIndex)
        videoUri = playlistUris[i]
        videoTitle = playlistTitles.getOrElse(i) { "未命名" }.ifBlank { "未命名" }
        serverId = playlistServers.getOrNull(i)?.takeIf { it.isNotBlank() }
    }

    private fun togglePlaylistPanel() {
        if (locked) return
        if (binding.playlistPanel.visibility == View.VISIBLE) {
            closePanels()
            return
        }
        closePanels()
        renderPlaylist()
        panelsOpen = true
        binding.panelsScrim.alpha = 0f
        binding.panelsScrim.visibility = View.VISIBLE
        binding.panelsScrim.animate().alpha(1f).setDuration(160).setInterpolator(interpSmooth).start()

        binding.playlistPanel.visibility = View.VISIBLE
        binding.playlistPanel.alpha = 0f
        binding.playlistPanel.translationX = dpf(24f)
        binding.playlistPanel.animate().alpha(1f).translationX(0f).setDuration(220).setInterpolator(interpPop).start()

        binding.playerView.hideController()
        showTopBar(true)
    }

    /** 动态铺行：当前项高亮，其它项带已看进度，点一条就切过去 */
    private fun renderPlaylist() {
        val container = binding.playlistRows
        container.removeAllViews()
        val progress = playbackStore.recents().associate { it.uri to it.progress }
        var selectedView: View? = null

        playlistUris.forEachIndexed { index, uri ->
            val selected = index == playlistIndex
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(2f)
                    bottomMargin = dp(2f)
                }
                background = ContextCompat.getDrawable(
                    this@PlayerActivity,
                    if (selected) R.drawable.bg_playlist_selected else R.drawable.bg_playlist_normal
                )
                setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
                isClickable = true
            }

            row.addView(TextView(this).apply {
                text = "%02d".format(index + 1)
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(if (selected) 0xFFC8803C.toInt() else 0x66FFFFFF.toInt())
                layoutParams = LinearLayout.LayoutParams(
                    dp(26f), LinearLayout.LayoutParams.WRAP_CONTENT
                )
            })

            row.addView(TextView(this).apply {
                text = playlistTitles.getOrElse(index) { "未命名" }.ifBlank { "未命名" }
                textSize = 12f
                if (selected) setTypeface(null, Typeface.BOLD)
                setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xD9FFFFFF.toInt())
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
            })

            val badge = if (selected) {
                getString(R.string.playlist_now)
            } else {
                progress[uri]?.takeIf { it > 0.01f }?.let { "${(it * 100).toInt()}%" }.orEmpty()
            }
            row.addView(TextView(this).apply {
                text = badge
                textSize = 10f
                setTextColor(if (selected) 0xFFC8803C.toInt() else 0x66FFFFFF.toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            })

            row.setOnClickListener { playAt(index) }
            container.addView(row)
            if (selected) selectedView = row
        }

        binding.tvPlaylistCount.text = getString(
            R.string.playlist_count, playlistUris.size, playlistIndex + 1
        )
        binding.tvPlaylistHint.visibility =
            if (playlistUris.size <= 1) View.VISIBLE else View.GONE
        updateStepButtons()
        selectedView?.let { view ->
            binding.playlistScroll.post {
                binding.playlistScroll.smoothScrollTo(0, view.top)
            }
        }
    }

    private fun stepPlaylist(delta: Int) {
        if (locked) return
        val target = playlistIndex + delta
        if (target !in playlistUris.indices) {
            Toast.makeText(
                this,
                if (delta < 0) getString(R.string.playlist_first) else getString(R.string.playlist_last),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        playAt(target)
    }

    /** 切到列表里的某一项：同服务器只换 MediaItem，跨服务器才重建播放器 */
    private fun playAt(index: Int) {
        if (index !in playlistUris.indices) return
        if (index == playlistIndex) {
            closePanels()
            return
        }

        val p = player
        if (p != null) persistProgress()
        val oldServer = serverId
        playlistIndex = index
        applyPlaylistFields()
        closePanels()

        // 换视频：格式可能从 FLV 变成 MP4，索引 / 转码引擎 / 模式都要重新判定
        isFlvFile = looksLikeFlv(videoUri)
        remuxOverride = null
        remuxSubtitle = null
        remuxBaseMs = 0L
        lastReliablePositionMs = 0L
        pendingResumeMs = 0L
        seekGeneration++
        abLoop = false
        abA = -1L
        abB = -1L
        abPending = false
        updateAbStatus()
        updateRepeatButton()
        val nextRemuxMode = isFlvFile && (remuxOverride ?: settings.flvRemux)

        binding.tvTitle.text = videoTitle
        binding.tvKicker.text = kickerText()
        droppedFrames = 0
        readBps = 0L
        updateStepButtons()

        // 只要涉及转码模式（进或出）就必须重建：引擎绑定了具体 URI，不能只换 MediaItem
        val canReuse = p != null && !nextRemuxMode && !remuxMode && oldServer == serverId
        if (canReuse && p != null) {
            // 换视频后旧的关键帧表、文件长度都失效
            flvSession?.reset(videoUri)
            resumePosition = if (settings.resumeEnabled) {
                playbackStore.positionOf(videoUri).takeIf { it > 5_000 } ?: 0L
            } else 0L
            p.setMediaItem(MediaItem.fromUri(videoUri))
            p.setPlaybackSpeed(currentSpeed)
            p.prepare()
            p.playWhenReady = true
            updateModeBadge()
            updateSeekBar()
        } else if (p != null) {
            // 转码引擎绑定了具体 URI 和服务器凭据，换片/换 NAS 一律重建
            releasePlayer()
            initPlayer()
        }
        showIndicator("${playlistIndex + 1}/${playlistUris.size} · $videoTitle")
    }

    private fun updateStepButtons() {
        val canPrev = playlistIndex > 0
        val canNext = playlistIndex < playlistUris.lastIndex
        binding.btnPrev.alpha = if (canPrev) 1f else 0.35f
        binding.btnNext.alpha = if (canNext) 1f else 0.35f
        binding.btnPrevInPanel.alpha = if (canPrev) 1f else 0.4f
        binding.btnNextInPanel.alpha = if (canNext) 1f else 0.4f
    }

    // ------------------------------------------------------------ 倍速（面板多选）

    private fun normalizeSpeed(value: Float): Float =
        PlayerLogic.normalizeSpeed(value, speedOptions, DEFAULT_SPEED)

    private fun formatSpeed(value: Float): String = PlayerFormat.formatSpeed(value)

    private fun toggleSpeedPanel() {
        if (locked) return
        if (binding.speedPanel.visibility == View.VISIBLE) {
            closePanels()
            return
        }
        closePanels()
        buildSpeedGrid()
        panelsOpen = true
        binding.panelsScrim.alpha = 0f
        binding.panelsScrim.visibility = View.VISIBLE
        binding.panelsScrim.animate().alpha(1f).setDuration(160).setInterpolator(interpSmooth).start()

        binding.speedPanel.visibility = View.VISIBLE
        binding.speedPanel.alpha = 0f
        binding.speedPanel.translationY = dpf(28f)
        binding.speedPanel.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(interpPop).start()

        binding.playerView.hideController()
        showTopBar(true)
    }

    private fun buildSpeedGrid() {
        val grid = binding.speedGrid
        grid.removeAllViews()
        speedChips.clear()
        speedOptions.toList().chunked(SPEED_COLUMNS).forEach { rowValues ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            rowValues.forEach { row.addView(makeSpeedChip(it)) }
            // 最后一排不够 5 个，用空白占位，保证每格等宽
            repeat(SPEED_COLUMNS - rowValues.size) {
                row.addView(Space(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, dp(1f), 1f)
                })
            }
            grid.addView(row)
        }
        binding.tvSpeedCurrent.text = "当前 ${formatSpeed(currentSpeed)}"
    }

    private fun makeSpeedChip(value: Float): TextView = TextView(this).apply {
        text = formatSpeed(value)
        gravity = Gravity.CENTER
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ContextCompat.getColorStateList(this@PlayerActivity, R.color.speed_chip_text))
        background = ContextCompat.getDrawable(this@PlayerActivity, R.drawable.bg_speed_chip)
        isSelected = abs(value - currentSpeed) < 0.001f
        layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).apply {
            marginStart = dp(3f)
            marginEnd = dp(3f)
            topMargin = dp(3f)
            bottomMargin = dp(3f)
        }
        setOnClickListener { applySpeed(value) }
        speedChips += this
    }

    private fun applySpeed(value: Float) {
        currentSpeed = value
        player?.setPlaybackSpeed(value)
        updateSpeedLabel()
        closePanels()
        showIndicator("倍速 ${formatSpeed(value)}")
    }

    private fun updateSpeedLabel() {
        // 倍速纯图标：非 1.0 时亮铜提示，数值在倍速面板/指示器看
        binding.btnSpeed.setColorFilter(
            if (abs(currentSpeed - 1.0f) < 0.001f) 0xFFFFFFFF.toInt() else 0xFFC8803C.toInt()
        )
        binding.btnSpeed.contentDescription = formatSpeed(currentSpeed)
        speedChips.forEachIndexed { index, chip ->
            chip.isSelected = abs(speedOptions[index] - currentSpeed) < 0.001f
        }
    }

    // ------------------------------------------------------------ 播放信息面板

    private fun toggleStatsPanel() {
        if (locked) return
        if (binding.statsPanel.visibility == View.VISIBLE) {
            closePanels()
            return
        }
        closePanels()
        panelsOpen = true
        binding.panelsScrim.alpha = 0f
        binding.panelsScrim.visibility = View.VISIBLE
        binding.panelsScrim.animate().alpha(1f).setDuration(160).setInterpolator(interpSmooth).start()

        binding.statsPanel.visibility = View.VISIBLE
        binding.statsPanel.alpha = 0f
        binding.statsPanel.translationY = -dpf(12f)
        binding.statsPanel.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(interpPop).start()

        binding.playerView.hideController()
        showTopBar(true)
        renderStats()
        statsHandler.removeCallbacks(refreshStats)
        statsHandler.postDelayed(refreshStats, 900)
    }

    private fun closePanels() {
        statsHandler.removeCallbacks(refreshStats)
        binding.statsPanel.visibility = View.GONE
        binding.statsPanel.alpha = 1f
        binding.speedPanel.visibility = View.GONE
        binding.speedPanel.alpha = 1f
        binding.playlistPanel.visibility = View.GONE
        binding.playlistPanel.alpha = 1f
        binding.playlistPanel.translationX = 0f
        binding.castPanel.visibility = View.GONE
        binding.castPanel.alpha = 1f
        binding.morePanel.visibility = View.GONE
        binding.morePanel.alpha = 1f
        binding.panelsScrim.visibility = View.GONE
        panelsOpen = false
        // 关掉面板后把控制栏带回来，3.5 秒后一起自动隐藏
        binding.playerView.showController()
    }

    /** 把当前播放器的真实状态铺成一张参数表 */
    private fun renderStats() {
        val p = player
        val exo = p as? ExoPlayer
        if (p == null) {
            fillStats(listOf("状态" to "未就绪"))
            return
        }
        val rows = mutableListOf<Pair<String, String>>()

        val state = when (p.playbackState) {
            Player.STATE_BUFFERING -> "缓冲中"
            Player.STATE_READY -> if (p.isPlaying) "播放中" else "已暂停"
            Player.STATE_ENDED -> "已结束"
            else -> "待机"
        }
        rows += "状态" to "$state · ${formatSpeed(p.playbackParameters.speed)}"
        rows += "音频输出" to (audioOutput ?: AudioRoute.read(this)).label
        rows += getString(R.string.stats_play_mode) to getString(
            if (remuxMode) R.string.stats_mode_remux else R.string.stats_mode_native
        )
        rows += getString(R.string.stats_timeline) to getString(
            if (remuxMode) R.string.stats_timeline_self else R.string.stats_timeline_system
        )

        val video = exo?.videoFormat
        if (video != null) {
            var width = video.width
            var height = video.height
            if (video.rotationDegrees % 180 != 0) {
                val tmp = width
                width = height
                height = tmp
            }
            rows += "分辨率" to if (width > 0 && height > 0) "$width × $height" else "未知"
            if (video.frameRate > 0f) rows += "帧率" to "%.2f fps".format(video.frameRate)
            rows += "视频编码" to codecLabel(video)
            video.containerMimeType?.let { rows += "封装格式" to containerLabel(it) }
            if (video.bitrate != Format.NO_VALUE) rows += "视频码率" to bitrateLabel(video.bitrate)
            rows += "色彩" to colorLabel(video)
            if (video.rotationDegrees != 0) rows += "画面旋转" to "${video.rotationDegrees}°"
        }

        val audio = exo?.audioFormat
        if (audio != null) {
            rows += "音频编码" to audioCodecLabel(audio)
            val audioBits = mutableListOf<String>()
            if (audio.channelCount > 0) audioBits += channelLabel(audio.channelCount)
            if (audio.sampleRate > 0) audioBits += "%.1f kHz".format(audio.sampleRate / 1000f)
            if (audio.bitrate != Format.NO_VALUE) audioBits += bitrateLabel(audio.bitrate)
            if (audioBits.isNotEmpty()) rows += "音频参数" to audioBits.joinToString(" · ")
        }

        val duration = absoluteDuration()
        if (duration > 0) {
            val position = absolutePosition()
            rows += "时长" to formatTime(duration)
            val percent = (position * 100 / duration).coerceIn(0, 100)
            rows += "已播" to "${formatTime(position)} · $percent%"
            rows += "已缓冲" to formatTime((p.bufferedPosition - p.currentPosition).coerceAtLeast(0))
            if (remuxMode) rows += "转码起点" to formatTime(remuxBaseMs)
        }

        val videoTracks = p.currentTracks.groups.count { it.type == C.TRACK_TYPE_VIDEO }
        val audioTracks = p.currentTracks.groups.count { it.type == C.TRACK_TYPE_AUDIO }
        rows += "轨道" to "视频 $videoTracks 路 · 音频 $audioTracks 路"
        if (readBps > 0) rows += "读取速率" to bitrateLabel(readBps.toInt())
        rows += "丢帧" to "$droppedFrames 帧"

        fillStats(rows)
    }

    private fun fillStats(rows: List<Pair<String, String>>) {
        val container = binding.statsRows
        container.removeAllViews()
        rows.forEach { (label, value) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setPadding(0, dp(4f), 0, dp(4f))
            }
            row.addView(TextView(this).apply {
                text = label
                textSize = 11f
                setTextColor(0x8CFFFFFF.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(64f), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            row.addView(TextView(this).apply {
                text = value
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                setTextColor(0xF2FFFFFF.toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            container.addView(row)
        }
    }

    private fun codecLabel(format: Format): String = PlayerLabels.codecLabel(format)

    private fun audioCodecLabel(format: Format): String = PlayerLabels.audioCodecLabel(format)

    private fun containerLabel(mime: String): String = PlayerFormat.containerLabel(mime)

    private fun colorLabel(format: Format): String = PlayerLabels.colorLabel(format)

    private fun channelLabel(count: Int): String = PlayerFormat.channelLabel(count)

    private fun bitrateLabel(bps: Int): String = PlayerFormat.bitrateLabel(bps)

    // ------------------------------------------------------------ 顶栏 / 系统栏动画

    private fun showTopBar(show: Boolean) {
        // 顶栏 + 音频/旋转快捷行一起动，避免一半留一半走
        val bar = binding.topGroup
        topBarShown = show
        bar.animate().cancel()
        binding.scrimTop.animate().cancel()
        binding.scrimBottom.animate().cancel()
        if (show) {
            bar.visibility = View.VISIBLE
            bar.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(interpSmooth).start()
            binding.scrimTop.animate().alpha(1f).setDuration(160).setInterpolator(interpSmooth).start()
            binding.scrimBottom.animate().alpha(1f).setDuration(160).setInterpolator(interpSmooth).start()
            if (!locked) binding.seekOverlay.visibility = View.VISIBLE
        } else {
            bar.animate().alpha(0f).translationY(-dpf(16f)).setDuration(200).setInterpolator(interpSmooth)
                .withEndAction { if (!topBarShown) bar.visibility = View.GONE }
                .start()
            binding.scrimTop.animate().alpha(0f).setDuration(160).setInterpolator(interpSmooth).start()
            binding.scrimBottom.animate().alpha(0f).setDuration(160).setInterpolator(interpSmooth).start()
            // 正在拖进度条时别把条收走
            if (!seekDragging) binding.seekOverlay.visibility = View.GONE
        }
    }

    private fun toggleOrientation() {
        requestedOrientation =
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
    }


    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // manifest 已声明 configChanges，旋转不重建 Activity/播放器，只重算布局
        applyAdaptiveLayout()
    }

    /**
     * 自适应竖屏：竖屏+适应模式时视频区按宽度适配、控制区移到视频下方不遮挡；
     * 横屏或填充/拉伸时全屏叠加（原行为）。比例模式与自适应不冲突。
     */
    private fun applyAdaptiveLayout() {
        val portrait = !isLandscape()
        val fit = binding.playerView.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT
        val metrics = resources.displayMetrics
        val pvParams = binding.playerView.layoutParams as FrameLayout.LayoutParams
        val seekParams = binding.seekOverlay.layoutParams as FrameLayout.LayoutParams
        if (portrait && fit) {
            // 竖屏自适应：视频区按宽高比完整适配（不拉伸不裁切），
            // 在「顶栏下沿 ~ 控制区上沿」之间居中，控制区紧贴视频下方，
            // 不再沉到屏幕底部与画面脱节留大片黑。
            val reserve = (220 * metrics.density).toInt()
            val availH = (metrics.heightPixels - reserve).coerceAtLeast(metrics.heightPixels / 3)
            val (w, h) = AdaptiveLayoutLogic.fitSize(
                metrics.widthPixels, availH, videoPixelWidth, videoPixelHeight
            )
            pvParams.width = w
            pvParams.height = h
            pvParams.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            pvParams.topMargin = ((availH - h) / 2).coerceAtLeast(0)
            seekParams.gravity = Gravity.TOP
            seekParams.topMargin = pvParams.topMargin + h + (12 * metrics.density).toInt()
            seekParams.bottomMargin = 0
            binding.scrimBottom.visibility = View.GONE
        } else {
            pvParams.width = FrameLayout.LayoutParams.MATCH_PARENT
            pvParams.height = FrameLayout.LayoutParams.MATCH_PARENT
            pvParams.gravity = Gravity.TOP
            pvParams.topMargin = 0
            seekParams.gravity = Gravity.BOTTOM
            seekParams.topMargin = 0
            seekParams.bottomMargin = (14 * metrics.density).toInt()
            binding.scrimBottom.visibility = View.VISIBLE
        }
        binding.playerView.layoutParams = pvParams
        binding.seekOverlay.layoutParams = seekParams
    }

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** 顶栏胶囊：一眼看出声音是从本机还是蓝牙出来 */
    private fun applyAudioOutput(info: AudioOutputInfo) {
        audioOutput = info
        binding.btnOutput.contentDescription = info.label
        binding.ivOutput.setImageResource(
            when (info.kind) {
                OutputKind.BLUETOOTH -> R.drawable.ic_audio_bluetooth
                OutputKind.WIRED, OutputKind.USB -> R.drawable.ic_audio_headset
                else -> R.drawable.ic_audio_speaker
            }
        )
        binding.ivOutput.setColorFilter(
            if (info.isBluetooth) 0xFFF5F2EB.toInt() else 0xFFFFFFFF.toInt()
        )
    }

    private fun pickSubtitle() {
        runCatching { subtitlePicker.launch(arrayOf("application/x-subrip", "text/*", "*/*")) }
            .onFailure { Toast.makeText(this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show() }
    }

    /** 外挂字幕：换一个带 SubtitleConfiguration 的 MediaItem，保持当前进度与播放状态 */
    private fun applySubtitle(uri: Uri) {
        val p = player ?: return
        val mime = contentResolver.getType(uri).takeUnless { it.isNullOrBlank() }
            ?: "application/x-subrip"

        val subtitle = MediaItem.SubtitleConfiguration.Builder(uri)
            .setMimeType(mime)
            .setLanguage("zh")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()

        if (remuxMode) {
            // 转码模式不能用 seekTo 恢复进度，重建一条带字幕的合并流
            remuxSubtitle = subtitle
            performSeek(absolutePosition())
            showIndicator("字幕已加载")
            return
        }

        val position = p.currentPosition
        val wasPlaying = p.isPlaying
        val item = MediaItem.Builder()
            .setUri(videoUri)
            .setSubtitleConfigurations(listOf(subtitle))
            .build()

        p.setMediaItem(item)
        p.prepare()
        p.seekTo(position)
        p.setPlaybackSpeed(currentSpeed)
        if (wasPlaying) p.play()
        showIndicator("字幕已加载")
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, "系统版本太低，不支持画中画", Toast.LENGTH_SHORT).show()
            return
        }
        closePanels()
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .build()
        val ok = runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)
        if (!ok) Toast.makeText(this, "画中画启动失败", Toast.LENGTH_SHORT).show()
    }

    /** 锁定后屏蔽手势和控制栏，只留一个解锁小按钮 */
    private fun setLocked(value: Boolean) {
        if (value) closePanels()
        locked = value
        binding.lockOverlay.visibility = if (value) View.VISIBLE else View.GONE
        binding.playerView.useController = !value
        if (value) {
            binding.playerView.hideController()
            showTopBar(false)
            binding.seekOverlay.visibility = View.GONE
        } else {
            binding.playerView.showController()
            showTopBar(true)
        }
        gestures?.isLocked = value
        showIndicator(if (value) "已锁定" else "已解锁")
    }

    // ------------------------------------------------------------ 手势回调（PlayerGestures 调用）

    fun toggleControls() {
        if (locked) return
        if (panelsOpen) {
            closePanels()
            return
        }
        val view = binding.playerView
        if (view.isControllerFullyVisible) view.hideController() else view.showController()
    }

    fun onSeekDragStart() {
        seekDragBase = absolutePosition()
        seekDragTarget = seekDragBase
    }

    fun onSeekDrag(deltaX: Float) {
        val duration = absoluteDuration()
        if (duration <= 0) return
        seekDragTarget = (seekDragBase + (deltaX * SEEK_DRAG_FACTOR).toLong())
            .coerceIn(0L, duration)
        showIndicator("${formatTime(seekDragTarget)} / ${formatTime(duration)}")
    }

    fun onSeekDragCommit() {
        performSeek(seekDragTarget)
    }

    fun adjustBrightness(delta: Float) {
        val attrs = window.attributes
        val current = if (attrs.screenBrightness < 0f) 0.5f else attrs.screenBrightness
        val next = (current + delta).coerceIn(0.01f, 1f)
        attrs.screenBrightness = next
        window.attributes = attrs
        showIndicator("亮度 ${(next * 100).roundToInt()}%")
    }

    fun adjustVolume(delta: Float) {
        val audio = getSystemService(Context.AUDIO_SERVICE)
            as android.media.AudioManager
        val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        val current = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        val next = (current + (max * delta).roundToInt()).coerceIn(0, max)
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, next, 0)
        showIndicator("音量 $next / $max")
    }

    /** 长按画面临时 2 倍速 */
    fun startLongPressSpeed() {
        if (!settings.longPressSpeed || locked) return
        player?.setPlaybackSpeed(2f)
        showIndicator("2 倍速播放中")
    }

    fun stopLongPressSpeed() {
        if (!settings.longPressSpeed) return
        player?.setPlaybackSpeed(currentSpeed)
        hideIndicatorNow()
    }

    fun showIndicator(text: String) {
        binding.tvIndicator.text = text
        binding.tvIndicator.visibility = View.VISIBLE
        binding.tvIndicator.animate().cancel()
        binding.tvIndicator.alpha = 0f
        binding.tvIndicator.animate().alpha(1f).setDuration(120).start()
        indicatorHandler.removeCallbacks(hideIndicator)
        indicatorHandler.postDelayed(hideIndicator, 1200)
    }

    fun hideIndicatorNow() {
        indicatorHandler.removeCallbacks(hideIndicator)
        binding.tvIndicator.visibility = View.GONE
    }

    // ------------------------------------------------------------ 系统栏 / 时间

    /** 刘海屏上把顶栏往下让一点，别压在摄像头下面 */
    private fun applyCutoutPadding() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.topBar) { view, insets ->
            val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            view.setPadding(
                dp(10f) + cut.left,
                dp(10f) + cut.top,
                dp(12f) + cut.right,
                view.paddingBottom
            )
            insets
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()

    private fun dpf(value: Float): Float = value * resources.displayMetrics.density

    private fun formatTime(ms: Long): String = PlayerFormat.formatTime(ms)

    // ------------------------------------------------------------ A-B 片段循环

    /** 越过 B 点就跳回 A；用 abPending 防抖，等真正回到 A 之前不再触发 */
    private fun checkAbLoop() {
        if (!abLoop || abA < 0 || abB <= abA) return
        val pos = absolutePosition()
        if (pos >= abB && !abPending && !seekDragging) {
            abPending = true
            performSeek(abA)
        }
        if (abPending && pos < abB) abPending = false
    }

    private fun setAbPoint(isA: Boolean) {
        val pos = absolutePosition()
        if (isA) {
            abA = pos
            showIndicator(getString(R.string.ab_a_set, formatTime(pos)))
        } else {
            if (abA < 0) {
                Toast.makeText(this, R.string.ab_need_a, Toast.LENGTH_SHORT).show()
                return
            }
            if (pos <= abA) {
                Toast.makeText(this, R.string.ab_b_early, Toast.LENGTH_SHORT).show()
                return
            }
            abB = pos
            showIndicator(getString(R.string.ab_b_set, formatTime(pos)))
        }
        updateAbStatus()
    }

    private fun toggleAbLoop() {
        if (!abLoop) {
            if (abA < 0 || abB <= abA) {
                Toast.makeText(this, R.string.ab_need_a, Toast.LENGTH_SHORT).show()
                return
            }
            abLoop = true
            showIndicator(getString(R.string.ab_on, formatTime(abA), formatTime(abB)))
        } else {
            abLoop = false
            showIndicator(getString(R.string.ab_off))
        }
        updateAbStatus()
    }

    private fun updateAbStatus() {
        binding.tvAbStatus.text = when {
            abA >= 0 && abB > abA -> "A ${formatTime(abA)} · B ${formatTime(abB)}"
            abA >= 0 -> "A ${formatTime(abA)}"
            else -> ""
        }
        binding.btnAbLoop.setTextColor(if (abLoop) 0xFFC8803C.toInt() else 0xFFF5F2EB.toInt())
        updateAbQuick()
    }

    /** 同步更多面板的 AB 图标（亮铜 = 正在循环） */
    private fun updateAbQuick() {
        binding.ivAbQuick.setColorFilter(
            if (abLoop) 0xFFC8803C.toInt() else 0xFFFFFFFF.toInt()
        )
    }

    /** 快捷栏 AB 按钮：已设 A/B 直接开关循环；没设则引导去进度条上设点 */
    private fun toggleAbQuick() {
        if (abLoop) {
            toggleAbLoop()
            return
        }
        if (abA >= 0 && abB > abA) {
            toggleAbLoop()
            return
        }
        // 没设点就留在更多面板里引导用下方 A/B 设点，不再跳回进度条
        showIndicator(getString(R.string.ab_quick_hint))
    }

    // ------------------------------------------------------------ 列表循环模式

    /** 播完按循环模式决定下一步；单曲循环原地重播，随机播放挑别的项 */
    private fun onPlaybackEnded() {
        playbackStore.saveProgress(videoUri, videoTitle, serverId, 0L, absoluteDuration())
        if (sleepOnEnd) {
            sleepOnEnd = false
            binding.tvSleepValue.text = getString(R.string.sleep_off)
            showIndicator(getString(R.string.sleep_done))
            if (settings.autoFinishOnEnd) finish()
            return
        }
        val hasList = playlistUris.size > 1
        if (!hasList) {
            if (settings.autoFinishOnEnd) finish()
            return
        }
        val doAdvance = settings.autoPlayNext || settings.repeatMode != 0
        if (!doAdvance) {
            if (settings.autoFinishOnEnd) finish()
            return
        }
        when (settings.repeatMode) {
            2 -> replayCurrent()
            1 -> playAt(if (playlistIndex < playlistUris.lastIndex) playlistIndex + 1 else 0)
            3 -> {
                val others = playlistUris.indices.filter { it != playlistIndex }
                if (others.isNotEmpty()) playAt(others.random(Random)) else replayCurrent()
            }
            else -> {
                if (playlistIndex < playlistUris.lastIndex) playAt(playlistIndex + 1)
                else if (settings.autoFinishOnEnd) finish()
            }
        }
    }

    private fun replayCurrent() {
        if (remuxMode) performSeek(0L) else player?.seekTo(0L)
        player?.playWhenReady = true
        showIndicator(getString(R.string.repeat_one))
    }

    private fun cycleRepeat() {
        val next = (settings.repeatMode + 1) % 4
        settings.repeatMode = next
        updateRepeatButton()
        val label = when (next) {
            1 -> R.string.repeat_all
            2 -> R.string.repeat_one
            3 -> R.string.repeat_shuffle
            else -> R.string.repeat_off
        }
        showIndicator(getString(label))
    }

    private fun updateRepeatButton() {
        val label = when (settings.repeatMode) {
            1 -> R.string.repeat_all
            2 -> R.string.repeat_one
            3 -> R.string.repeat_shuffle
            else -> R.string.repeat_off
        }
        binding.btnRepeat.setText(label)
        binding.btnRepeat.setTextColor(
            if (settings.repeatMode != 0) 0xFFC8803C.toInt() else 0xFFFFFFFF.toInt()
        )
        // 快捷行循环纯图标：模式靠图标形态 + 亮铜区分，切换时指示器报名称
        binding.btnRepeatQuick.setImageResource(
            when (settings.repeatMode) {
                2 -> R.drawable.ic_repeat_one
                3 -> R.drawable.ic_shuffle
                else -> R.drawable.ic_repeat
            }
        )
        binding.btnRepeatQuick.setColorFilter(
            if (settings.repeatMode != 0) 0xFFC8803C.toInt() else 0xFFFFFFFF.toInt()
        )
        binding.btnRepeatQuick.alpha = if (settings.repeatMode != 0) 1f else 0.75f
    }

    // ------------------------------------------------------------ DLNA 投屏

    private fun openCastPanel() {
        if (locked) return
        if (binding.playlistPanel.visibility == View.VISIBLE) closePanels()
        closePanels()
        binding.castDevices.removeAllViews()
        if (castControl != null) {
            binding.tvCastStatus.text = getString(R.string.cast_playing, castRendererName)
            binding.btnCastStop.visibility = View.VISIBLE
        } else {
            binding.tvCastStatus.text = getString(R.string.cast_hint)
            binding.btnCastStop.visibility = View.GONE
        }
        panelsOpen = true
        binding.panelsScrim.alpha = 0f
        binding.panelsScrim.visibility = View.VISIBLE
        binding.panelsScrim.animate().alpha(1f).setDuration(160).setInterpolator(interpSmooth).start()

        binding.castPanel.visibility = View.VISIBLE
        binding.castPanel.alpha = 0f
        binding.castPanel.translationX = dpf(24f)
        binding.castPanel.animate().alpha(1f).translationX(0f).setDuration(220).setInterpolator(interpPop).start()

        binding.playerView.hideController()
        showTopBar(true)
    }

    private fun searchRenderers() {
        binding.tvCastStatus.text = getString(R.string.cast_searching)
        binding.btnCastSearch.isEnabled = false
        Thread {
            val list = DlnaDiscovery.discover()
            runOnUiThread {
                binding.btnCastSearch.isEnabled = true
                castDiscovered = list
                binding.tvCastStatus.text = if (list.isEmpty())
                    getString(R.string.cast_none) else "找到 ${list.size} 台设备"
                renderCastDevices(list)
            }
        }.start()
    }

    private fun renderCastDevices(list: List<Renderer>) {
        val container = binding.castDevices
        container.removeAllViews()
        list.forEach { r ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4f); bottomMargin = dp(4f) }
                background = ContextCompat.getDrawable(
                    this@PlayerActivity, R.drawable.bg_playlist_normal
                )
                setPadding(dp(10f), dp(12f), dp(10f), dp(12f))
                isClickable = true
            }
            row.addView(TextView(this).apply {
                text = r.name.ifBlank { r.ip }
                textSize = 13f
                setTextColor(0xFFFFFFFF.toInt())
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = r.ip
                textSize = 10f
                setTextColor(0x66FFFFFF.toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
            })
            row.setOnClickListener { startCast(r) }
            container.addView(row)
        }
    }

    private fun startCast(renderer: Renderer) {
        player?.pause()
        val scheme = Uri.parse(videoUri).scheme?.lowercase().orEmpty()
        val useProxy = scheme != "http" && scheme != "https"
        val castUrl = if (useProxy) {
            castProxy?.stop()
            val proxy = CastProxyServer(this, serverId?.let { serverStore.find(it) }, videoUri)
            proxy.start()
            castProxy = proxy
            proxy.baseUrl
        } else {
            castProxy?.stop()
            castProxy = null
            videoUri
        }
        val control = DlnaControl(renderer)
        val ok = control.setUri(castUrl, videoTitle, mimeOf(videoUri))
        if (ok) control.play()
        castControl = control
        castRendererName = renderer.name
        binding.tvCastStatus.text = getString(R.string.cast_playing, renderer.name)
        binding.btnCastStop.visibility = View.VISIBLE
        showIndicator(getString(R.string.cast_connecting, renderer.name))
        DebugLog.log(
            "DLNA",
            "推送到 ${renderer.name}（${renderer.ip}）：" +
                if (useProxy) "手机代理 $castUrl" else "直链 $castUrl"
        )
        if (!ok) {
            Toast.makeText(this, getString(R.string.cast_failed, "SetAVTransportURI"), Toast.LENGTH_LONG).show()
        }
        closePanels()
    }

    private fun stopCast() {
        castControl?.stop()
        castControl = null
        castProxy?.stop()
        castProxy = null
        castRendererName = ""
        binding.btnCastStop.visibility = View.GONE
        binding.tvCastStatus.text = getString(R.string.cast_disconnected)
        showIndicator(getString(R.string.cast_disconnected))
        player?.play()
    }

    /** 一键自检：网络 / 组播 / 设备发现，结果弹窗展示，方便真机联调 */
    private fun runCastDiag() {
        binding.btnCastDiag.isEnabled = false
        binding.tvCastStatus.text = getString(R.string.cast_diag_running)
        Thread {
            val report = DlnaDiscovery.diagnose()
            runOnUiThread {
                binding.btnCastDiag.isEnabled = true
                MaterialAlertDialogBuilder(this@PlayerActivity)
                    .setTitle(R.string.cast_diag_title)
                    .setMessage(report)
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }.start()
    }

    // ------------------------------------------------------------ 播放会话 / 通知栏

    /** 建立系统媒体会话 + 通知栏控制（前台 / PiP 下生效） */
    private fun setupPlaybackSession() {
        if (mediaSession != null) return
        val session = MediaSession(this, "PulsePlayer").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { player?.play() }
                override fun onPause() { player?.pause() }
                override fun onStop() { player?.pause() }
                override fun onSkipToNext() { stepPlaylist(1) }
                override fun onSkipToPrevious() { stepPlaylist(-1) }
                override fun onSeekTo(pos: Long) { performSeek(pos) }
            })
            isActive = true
        }
        mediaSession = session

        val nm = PlayerNotificationManager.Builder(
            this, NOTIFICATION_ID, NOTIFICATION_CHANNEL_ID
        )
            .setChannelNameResourceId(R.string.notif_channel_name)
            .setChannelDescriptionResourceId(R.string.notif_channel_desc)
            .setSmallIconResourceId(R.drawable.ic_notification)
            .setMediaDescriptionAdapter(object : PlayerNotificationManager.MediaDescriptionAdapter {
                override fun getCurrentContentTitle(player: Player): CharSequence =
                    videoTitle.ifBlank { "声影" }

                override fun createCurrentContentIntent(player: Player): PendingIntent =
                    buildSelfPendingIntent()

                override fun getCurrentContentText(player: Player): CharSequence =
                    if (playlistUris.size > 1) "${playlistIndex + 1}/${playlistUris.size}"
                    else kickerText()

                override fun getCurrentLargeIcon(
                    player: Player,
                    callback: PlayerNotificationManager.BitmapCallback
                ): Bitmap? = null
            })
            .build()
        nm.setPlayer(player)
        nm.setMediaSessionToken(session.sessionToken)
        nm.setUsePlayPauseActions(true)
        nm.setUseNextAction(playlistUris.size > 1)
        nm.setUsePreviousAction(playlistUris.size > 1)
        nm.setUseNextActionInCompactView(playlistUris.size > 1)
        nm.setUsePreviousActionInCompactView(false)
        nm.setUseStopAction(false)
        nm.setPriority(NotificationCompat.PRIORITY_LOW)
        nm.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        notificationManager = nm
        updateMediaSessionState()
    }

    private fun teardownPlaybackSession() {
        notificationManager?.setPlayer(null)
        notificationManager = null
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
    }

    private fun buildSelfPendingIntent(): PendingIntent {
        val i = Intent(this, PlayerActivity::class.java).apply {
            putExtra(EXTRA_URI, videoUri)
            putExtra(EXTRA_TITLE, videoTitle)
            serverId?.let { putExtra(EXTRA_SERVER_ID, it) }
            putStringArrayListExtra(EXTRA_URIS, ArrayList(playlistUris))
            putStringArrayListExtra(EXTRA_TITLES, ArrayList(playlistTitles))
            putStringArrayListExtra(EXTRA_SERVER_IDS, ArrayList(playlistServers))
            putExtra(EXTRA_INDEX, playlistIndex)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this, 1, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 把当前播放状态同步给系统媒体会话（锁屏 / 蓝牙 / 媒体键） */
    private fun updateMediaSessionState() {
        val session = mediaSession ?: return
        val p = player ?: return
        val state = when {
            p.playbackState == Player.STATE_BUFFERING -> PlaybackState.STATE_BUFFERING
            p.playbackState == Player.STATE_ENDED -> PlaybackState.STATE_STOPPED
            p.isPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        var actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SEEK_TO
        if (playlistUris.size > 1) {
            actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(state, absolutePosition(), if (p.isPlaying) 1f else 0f)
                .build()
        )
        // tick 每 250ms 跑一次，metadata 只在标题/时长真变时重建下发
        val metaTitle = videoTitle.ifBlank { "声影" }
        val metaDuration = absoluteDuration()
        if (metaTitle != lastMetaTitle || metaDuration != lastMetaDuration) {
            lastMetaTitle = metaTitle
            lastMetaDuration = metaDuration
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, metaTitle)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, metaDuration)
                    .build()
            )
        }
    }

    // ------------------------------------------------------------ 更多面板：画面 / 睡眠 / 轨道

    private fun openMorePanel() {
        if (locked) return
        if (binding.morePanel.visibility == View.VISIBLE) {
            closePanels()
            return
        }
        closePanels()
        refreshTrackValues()
        binding.tvResizeValue.text = resizeLabel(binding.playerView.resizeMode)
        panelsOpen = true
        binding.panelsScrim.alpha = 0f
        binding.panelsScrim.visibility = View.VISIBLE
        binding.panelsScrim.animate().alpha(1f).setDuration(160).setInterpolator(interpSmooth).start()
        binding.morePanel.visibility = View.VISIBLE
        binding.morePanel.alpha = 0f
        binding.morePanel.translationX = dpf(24f)
        binding.morePanel.animate().alpha(1f).translationX(0f).setDuration(220).setInterpolator(interpPop).start()
        binding.playerView.hideController()
        showTopBar(true)
    }

    private fun resizeLabel(mode: Int): String = when (mode) {
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> getString(R.string.resize_zoom)
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> getString(R.string.resize_fill)
        else -> getString(R.string.resize_fit)
    }

    private fun cycleResize() {
        val pv = binding.playerView
        val next = when (pv.resizeMode) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        pv.resizeMode = next
        applyAdaptiveLayout()
        val label = resizeLabel(next)
        binding.tvResizeValue.text = label
        showIndicator(getString(R.string.resize_now, label))
    }

    private fun showSleepDialog() {
        val items = arrayOf(
            getString(R.string.sleep_off),
            getString(R.string.sleep_minutes, 15),
            getString(R.string.sleep_minutes, 30),
            getString(R.string.sleep_minutes, 45),
            getString(R.string.sleep_minutes, 60),
            getString(R.string.sleep_minutes, 90),
            getString(R.string.sleep_end_current)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.row_sleep)
            .setItems(items) { d, which ->
                applySleepTimer(which)
                d.dismiss()
            }
            .show()
    }

    private fun applySleepTimer(which: Int) {
        sleepRunnable?.let { seekHandler.removeCallbacks(it) }
        sleepRunnable = null
        sleepOnEnd = false
        when (which) {
            0 -> {
                binding.tvSleepValue.text = getString(R.string.sleep_off)
                showIndicator(getString(R.string.sleep_disabled))
                return
            }
            6 -> {
                sleepOnEnd = true
                binding.tvSleepValue.text = getString(R.string.sleep_end_current)
                showIndicator(getString(R.string.sleep_end_hint))
                return
            }
        }
        val minutes = PlayerLogic.sleepMinutes(which) ?: return
        val r = Runnable {
            player?.pause()
            binding.tvSleepValue.text = getString(R.string.sleep_off)
            sleepRunnable = null
            showIndicator(getString(R.string.sleep_done))
        }
        sleepRunnable = r
        seekHandler.postDelayed(r, minutes * 60_000L)
        binding.tvSleepValue.text = getString(R.string.sleep_minutes, minutes)
        showIndicator(getString(R.string.sleep_set, minutes))
    }

    private fun showAudioTrackDialog() {
        val p = player ?: return
        val groups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (groups.isEmpty()) {
            Toast.makeText(this, R.string.no_audio_tracks, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = mutableListOf(getString(R.string.track_auto))
        val picks = mutableListOf<Pair<Tracks.Group, Int>?>(null)
        groups.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                labels += trackLabel(g.getTrackFormat(i), labels.size)
                picks += g to i
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.row_audio)
            .setItems(labels.toTypedArray()) { d, which ->
                val sel = picks[which]
                p.trackSelectionParameters = if (sel == null) {
                    p.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .build()
                } else {
                    p.trackSelectionParameters.buildUpon()
                        .setOverrideForType(
                            TrackSelectionOverride(sel.first.mediaTrackGroup, sel.second)
                        )
                        .build()
                }
                d.dismiss()
                refreshTrackValues()
            }
            .show()
    }

    private fun showSubtitleTrackDialog() {
        val p = player ?: return
        val groups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        val labels = mutableListOf(getString(R.string.subtitle_off))
        val picks = mutableListOf<Pair<Tracks.Group, Int>?>(null)
        groups.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                labels += trackLabel(g.getTrackFormat(i), labels.size)
                picks += g to i
            }
        }
        labels += getString(R.string.subtitle_load)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.row_subtitle)
            .setItems(labels.toTypedArray()) { d, which ->
                d.dismiss()
                if (which == labels.lastIndex) {
                    pickSubtitle()
                    return@setItems
                }
                val sel = picks[which]
                p.trackSelectionParameters = if (sel == null) {
                    p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                } else {
                    p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(
                            TrackSelectionOverride(sel.first.mediaTrackGroup, sel.second)
                        )
                        .build()
                }
                refreshTrackValues()
            }
            .show()
    }

    private fun refreshTrackValues() {
        val p = player
        binding.tvAudioValue.text =
            if (p == null) getString(R.string.track_auto) else currentAudioLabel(p)
        binding.tvSubtitleValue.text =
            if (p == null) getString(R.string.subtitle_off) else currentSubtitleLabel(p)
    }

    private fun currentAudioLabel(p: Player): String {
        val tracks = p.currentTracks
        var idx = 1
        for (g in tracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                if (g.isTrackSelected(i)) return trackLabel(f, idx)
                idx++
            }
        }
        return getString(R.string.track_auto)
    }

    private fun currentSubtitleLabel(p: Player): String {
        val tracks = p.currentTracks
        if (!tracks.isTypeSelected(C.TRACK_TYPE_TEXT)) return getString(R.string.subtitle_off)
        var idx = 1
        for (g in tracks.groups) {
            if (g.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                if (g.isTrackSelected(i)) return trackLabel(f, idx)
                idx++
            }
        }
        return getString(R.string.subtitle_off)
    }

    private fun trackLabel(f: Format, index: Int): String = PlayerLabels.trackLabel(f, index)

    private fun mimeOf(uri: String): String = TextFormat.mimeOfUri(uri, "video/mp4")

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_SERVER_ID = "extra_server_id"
        const val EXTRA_URIS = "extra_playlist_uris"
        const val EXTRA_TITLES = "extra_playlist_titles"
        const val EXTRA_SERVER_IDS = "extra_playlist_server_ids"
        const val EXTRA_INDEX = "extra_playlist_index"

        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_CHANNEL_ID = "pulse_playback"

        private val LEGACY_TIME_IDS = setOf(
            "exo_progress", "exo_time", "exo_position", "exo_duration", "exo_rew", "exo_ffwd"
        )
        private const val SEEK_DRAG_FACTOR = 300f
        /** 自建进度条固定用千分比刻度，不随 duration 变化 */
        private const val SEEK_SCALE = 1000
        private const val DEFAULT_SPEED = 1.0f
        private const val PROGRESS_SAVE_INTERVAL = 5_000L
        private const val SPEED_COLUMNS = 5
    }
}
