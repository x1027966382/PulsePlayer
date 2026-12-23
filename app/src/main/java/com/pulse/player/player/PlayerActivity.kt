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
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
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
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pulse.player.R
import com.pulse.player.audio.AudioOutputInfo
import com.pulse.player.audio.AudioRoute
import com.pulse.player.audio.OutputKind
import com.pulse.player.data.DebugLog
import com.pulse.player.data.FilePrefKeys
import com.pulse.player.data.FilePrefValues
import com.pulse.player.data.PlaybackStore
import com.pulse.player.data.SubtitleCandidate
import com.pulse.player.data.SubtitleFinder
import com.pulse.player.data.SubtitleMatch
import com.pulse.player.data.TrackMemoryLogic
import com.pulse.player.data.ServerStore
import com.pulse.player.data.SettingsStore
import com.pulse.player.net.CastProxyServer
import com.pulse.player.net.DlnaControl
import com.pulse.player.net.DlnaDiscovery
import com.pulse.player.net.Renderer
import com.pulse.player.playback.FlvIndex
import com.pulse.player.playback.FlvRemuxEngine
import com.pulse.player.playback.FlvSession
import com.pulse.player.playback.FlvStart
import com.pulse.player.playback.PulseExtractorsFactory
import com.pulse.player.playback.PulseRenderersFactory
import com.pulse.player.playback.SchemeDispatchDataSource
import com.pulse.player.playback.SoftDecodeLogic
import com.pulse.player.ui.theme.PulseColors
import com.pulse.player.ui.theme.PulseTheme
import com.pulse.player.util.TextFormat
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.launch

/**
 * 全屏视频播放页。
 *
 * - 本地 content:// / SMB smb:// / WebDAV http(s):// 统一走 SchemeDispatchDataSource
 * - 手势：单击=控制栏；双击左右=快进；横向拖=快进快退；左侧竖拖=亮度；右侧竖拖=音量；长按=2 倍速
 * - 支持断点续播、画中画、手势锁定、外挂字幕
 * - 顶栏「参数」按钮打开实时播放信息面板；倍速改成面板多选
 * - 播放列表：首页带进来的当前列表，支持点选、上一个/下一个、播完自动连播
 * - 无索引 FLV 通过 FlvSession 按需建关键帧表，快进不再回到起点
 *
 * Compose 版（阶段4）：AndroidView 嵌入现有 PlayerView（useController=false，
 * 缓冲转圈/字幕层仍是 PlayerView 子 View），控制层全 Compose 浮层；
 * 播放器实例仍归 Activity onStart/onStop 生命周期，update 判 !== 才重设
 * player，onRelease 解绑。不用 media3-ui-compose。业务逻辑不动。
 */
@UnstableApi
class PlayerActivity : AppCompatActivity() {

    /** snapshot state：AndroidView update 靠它感知实例变化并解绑/重绑 */
    var player: Player? by mutableStateOf(null)
        private set

    private var playerViewRef: PlayerView? = null

    private lateinit var settings: SettingsStore
    private lateinit var playbackStore: PlaybackStore

    // ServerStore 构造要开 EncryptedSharedPreferences + Keystore 主密钥，
    // 不能每次用都新建（此前 initPlayer/kickerText/投屏各建一次，都在主线程）
    private val serverStore by lazy { ServerStore(this) }

    private var videoUri: String = ""
    private var videoTitle: String = ""
    private var serverId: String? = null

    private var currentSpeed by mutableFloatStateOf(DEFAULT_SPEED)
    private var seekDragBase = 0L
    private var seekDragTarget = 0L
    private var gestures: PlayerGestures? = null
    private var screenLocked by mutableStateOf(false)
    private var resumePosition = 0L

    private var immersive = true // 默认沉浸式全屏，横竖屏一致

    // ---- UI 状态（旧版 View 可见性/文案/图标的等价物）----
    private enum class Panel { NONE, SPEED, STATS, PLAYLIST, CAST, MORE, SUBTITLE }

    private var panel by mutableStateOf(Panel.NONE)
    private var controlsShown by mutableStateOf(true)
    private var inPip by mutableStateOf(false)
    private var indicatorText by mutableStateOf<String?>(null)
    private var errorText by mutableStateOf<String?>(null)
    private var currentTitle by mutableStateOf("")
    private var currentKicker by mutableStateOf("")
    private var repeatModeState by mutableIntStateOf(0)
    private var resizeModeState by mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT)
    private var sleepValueText by mutableStateOf("")
    private var audioValueText by mutableStateOf("")
    private var subtitleValueText by mutableStateOf("")
    private var abStatusText by mutableStateOf("")
    private var castStatusText by mutableStateOf("")
    private var castStopVisible by mutableStateOf(false)
    private var castSearchEnabled by mutableStateOf(true)
    private var castDiagEnabled by mutableStateOf(true)
    private var castDevices by mutableStateOf<List<Renderer>>(emptyList())
    private var statsRows by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var playlistProgress by mutableStateOf<Map<String, Float>>(emptyMap())

    // ---- 字幕（同名自动 / 外挂 / 延迟字号）与音频输出选择 ----
    private var subtitleDelayMsState by mutableIntStateOf(0)
    /** 解码线程读的延迟值（与 state 同步更新，避免跨线程读 snapshot state） */
    @Volatile private var subtitleDelayMsVolatile = 0L
    private var subtitleFontScaleState by mutableFloatStateOf(1.0f)
    /** 当前挂载的外挂字幕（同名自动或手动选的）；null = 没挂外挂 */
    private var externalSubtitle by mutableStateOf<SubtitleCandidate?>(null)
    /** 同目录找到的同名字幕（字幕抽屉里展示/可重新启用） */
    private var autoSubtitle by mutableStateOf<SubtitleCandidate?>(null)
    private var autoSubtitleSearchedFor: String? = null
    private var subtitleSearching by mutableStateOf(false)
    /** 用户已为当前文件手动选过字幕后，同名查找结果不再自动覆盖 */
    private var subtitleChoiceMadeFor: String? = null
    /** 待恢复的每文件轨道记忆（等轨道表就绪后应用一次） */
    private var pendingTrackRestoreFor: String? = null
    private var subtitleTrackOptions by mutableStateOf<List<TrackOption>>(emptyList())
    private var preferredAudioDeviceId: Int? = null
    private var audioOutputValueText by mutableStateOf("")

    private class TrackOption(
        val label: String,
        val descriptor: String,
        val group: Tracks.Group,
        val index: Int,
        val isExternal: Boolean,
        val selected: Boolean
    )

    /**
     * 进度轮询状态单独隔离：只有进度行读 position/duration/buffered、
     * 播放键读 playing，250ms tick 只重组这两处，不牵动顶栏/面板/快捷行。
     */
    private class ProgressState {
        var positionMs by mutableLongStateOf(0L)
        var durationMs by mutableLongStateOf(0L)
        var bufferedMs by mutableLongStateOf(0L)
        var playing by mutableStateOf(false)
        var dragFraction by mutableStateOf<Float?>(null)
    }

    private val progress = ProgressState()

    private fun panelsOpen(): Boolean = panel != Panel.NONE

    /** 实时读取速率与丢帧统计，由 AnalyticsListener 更新 */
    private var readBps = 0L
    private var droppedFrames = 0

    /** 当前声音输出设备（本机扬声器 / 蓝牙 / 有线…） */
    private var audioOutput by mutableStateOf<AudioOutputInfo?>(null)
    private var audioCallback: AudioDeviceCallback? = null

    /** 原生模式下无索引 FLV 的按需关键帧索引 */
    private var flvSession: FlvSession? = null

    /** 转码兼容模式：实时转封装引擎 + 自建时间轴 */
    private var remux: FlvRemuxEngine? = null
    private var remuxMode by mutableStateOf(false)
    private var remuxOverride: Boolean? = null
    private var remuxBaseMs = 0L
    /** 最近一次可信的绝对位置；转封装流重建期间播放器时间不可靠，用它保住断点 */
    private var lastReliablePositionMs = 0L
    private var pendingResumeMs = 0L
    private var forceResumeMs = 0L
    private var remuxSubtitle: MediaItem.SubtitleConfiguration? = null
    private var isFlvFile by mutableStateOf(false)
    private var softDecodeFallbackTried = false
    /** 播放器当前挂的是 FlvRemuxDataSource 输出的流（首帧挂的是原生流） */
    private var remuxStreamActive = false

    /** 自定义进度条状态 */
    private var seekDragging = false
    private var seekGeneration = 0

    /** A-B 片段循环：设好 A、B 点后开启，越过 B 自动跳回 A */
    private var abLoop by mutableStateOf(false)
    private var abA = -1L
    private var abB = -1L
    private var abPending = false

    /** DLNA 投屏：当前连接的渲染器控制 + 手机中转代理（远程文件用） */
    private var castControl: DlnaControl? = null
    private var castProxy: CastProxyServer? = null
    private var castRendererName: String = ""

    /** 音量增强（LoudnessEnhancer，设置开启时挂到音频会话上） */
    private var loudnessEnhancer: LoudnessEnhancer? = null

    /** 播放列表：三条平行数组 + 当前下标，切歌时逐项取 serverId */
    private var playlistUris: MutableList<String> = mutableListOf()
    private var playlistTitles: MutableList<String> = mutableListOf()
    private var playlistServers: MutableList<String> = mutableListOf()
    private var playlistIndex by mutableIntStateOf(0)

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

    private val statsHandler = Handler(Looper.getMainLooper())
    private val hideIndicator = Runnable { indicatorText = null }
    private val refreshStats = object : Runnable {
        override fun run() {
            if (panel != Panel.STATS) return
            renderStats()
            statsHandler.postDelayed(this, 900)
        }
    }
    private val hideControlsRunnable = Runnable {
        if (!screenLocked && !panelsOpen() && !seekDragging && !inPip) hideControls()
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
        subtitleDelayMsState = settings.subtitleDelayMs
        subtitleDelayMsVolatile = settings.subtitleDelayMs.toLong()
        subtitleFontScaleState = settings.subtitleFontScale
        // 软解页切回时带过来的进度优先于断点
        intent.getLongExtra(EXTRA_START_MS, 0L).takeIf { it > 0 }?.let { forceResumeMs = it }
        applyFileSpeed()
        prepareSubtitleForCurrentFile()
        // 旧版布局默认值 / 初始同步
        syncTitleKicker()
        updateRepeatButton()
        resizeModeState = when (settings.defaultResize) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        sleepValueText = getString(R.string.sleep_off)
        audioValueText = getString(R.string.track_auto)
        subtitleValueText = getString(R.string.subtitle_off)
        castStatusText = getString(R.string.cast_hint)
        updateAbStatus()
        applyAudioOutput(AudioRoute.read(this))

        setContent {
            PulseTheme {
                PlayerScreen()
            }
        }
        hideSystemBars()
        controlsShown = true
        scheduleHideControls()
        maybeRequestNotificationPermission()
        // 手势层在 AndroidView factory 里挂到 PlayerView 上
    }

    private fun syncTitleKicker() {
        currentTitle = videoTitle
        currentKicker = kickerText()
    }

    /** 任意触摸都重置自动隐藏计时（拖进度/开面板时除外，由各自逻辑接管）。 */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && controlsShown) {
            scheduleHideControls()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        indicatorHandler.removeCallbacks(hideIndicator)
        indicatorHandler.removeCallbacks(hideControlsRunnable)
        statsHandler.removeCallbacks(refreshStats)
        super.onDestroy()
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
        inPip = isInPiP
        if (isInPiP) {
            // 画中画时只留视频画面：隐藏全部 overlay，不移除 PlayerView
            closePanels()
            cancelHideControls()
            indicatorText = null
        } else if (!screenLocked) {
            showControls()
        } else {
            controlsShown = false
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
            .setRenderersFactory(PulseRenderersFactory(this) { subtitleDelayMsVolatile })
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
        exo.setMediaItem(mediaItemForCurrent())
        preferredAudioDeviceId?.let { id ->
            AudioRoute.deviceById(this, id)?.let { exo.setPreferredAudioDevice(it) }
        }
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
                            playlistUris, playlistTitles, playlistServers, playlistIndex,
                            startMs = absolutePosition()
                        )
                    )
                    finish()
                } else {
                    DebugLog.log("UI", "播放错误 code=${error.errorCode}：${error.message}")
                    errorText = "播放失败"
                    showIndicator("播放失败")
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                refreshTrackValues()
                refreshSubtitleTrackOptions()
                restoreTracksOnce()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) errorText = null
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

        // player 状态已在上面赋值，AndroidView update 会把 exo 绑到 PlayerView
        // 应用「播放」组的新设置：默认画面比例 / 跳过静音（音量增强等 READY 后挂音频会话）
        resizeModeState = when (settings.defaultResize) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        errorText = null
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
        sleepValueText = getString(R.string.sleep_off)
        teardownPlaybackSession()
        // 先解绑再 release（与旧版顺序一致）；player 置 null 后
        // AndroidView update 也会再判 !== 解绑一次，双保险
        playerViewRef?.player = null
        player?.release()
        player = null
        errorText = null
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

    private fun updateSeekBar() {
        if (seekDragging) return
        val duration = absoluteDuration()
        progress.durationMs = duration
        progress.positionMs = absolutePosition()
        progress.bufferedMs = (player?.bufferedPosition ?: 0L).coerceAtLeast(0L) +
            if (remuxMode) remuxBaseMs else 0L
        progress.playing = isPlaying()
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
                if (start == null) {
                    // 定位失败保持原位继续播，不重建流、不退回开头
                    showIndicator(getString(R.string.seek_failed_keep))
                    return@post
                }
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

    private var lastMetaTitle: String? = null
    private var lastMetaDuration: Long = -1L

    private fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.play()
        updatePlayPauseIcon()
        showControls()
    }

    private fun updatePlayPauseIcon() {
        progress.playing = isPlaying()
    }

    /** 错误重试：重新 prepare 当前流并播放（软解兜底路径不走这里） */
    private fun retryPlayback() {
        val p = player ?: return
        errorText = null
        p.prepare()
        p.playWhenReady = true
        showControls()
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
        if (screenLocked) return
        if (panel == Panel.PLAYLIST) {
            closePanels()
            return
        }
        closePanels()
        refreshPlaylistProgress()
        panel = Panel.PLAYLIST
        cancelHideControls()
    }

    /** 当前项高亮、其它项带已看进度由组合派生；打开面板时刷新一次进度快照 */
    private fun refreshPlaylistProgress() {
        playlistProgress = playbackStore.recents().associate { it.uri to it.progress }
    }

    private fun stepPlaylist(delta: Int) {
        if (screenLocked) return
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
        applyFileSpeed()
        prepareSubtitleForCurrentFile()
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

        syncTitleKicker()
        errorText = null
        droppedFrames = 0
        readBps = 0L

        // 只要涉及转码模式（进或出）就必须重建：引擎绑定了具体 URI，不能只换 MediaItem
        val canReuse = p != null && !nextRemuxMode && !remuxMode && oldServer == serverId
        if (canReuse && p != null) {
            // 换视频后旧的关键帧表、文件长度都失效
            flvSession?.reset(videoUri)
            resumePosition = if (settings.resumeEnabled) {
                playbackStore.positionOf(videoUri).takeIf { it > 5_000 } ?: 0L
            } else 0L
            p.setMediaItem(mediaItemForCurrent())
            p.setPlaybackSpeed(currentSpeed)
            p.prepare()
            p.playWhenReady = true
            updateSeekBar()
        } else if (p != null) {
            // 转码引擎绑定了具体 URI 和服务器凭据，换片/换 NAS 一律重建
            releasePlayer()
            initPlayer()
        }
        showIndicator("${playlistIndex + 1}/${playlistUris.size} · $videoTitle")
    }

    // ------------------------------------------------------------ 倍速（面板多选）

    private fun normalizeSpeed(value: Float): Float =
        PlayerLogic.normalizeSpeed(value, speedOptions, DEFAULT_SPEED)

    private fun formatSpeed(value: Float): String = PlayerFormat.formatSpeed(value)

    private fun toggleSpeedPanel() {
        if (screenLocked) return
        if (panel == Panel.SPEED) {
            closePanels()
            return
        }
        closePanels()
        panel = Panel.SPEED
        cancelHideControls()
    }

    private fun applySpeed(value: Float) {
        currentSpeed = value
        playbackStore.setPrefSpeed(videoUri, value)
        player?.setPlaybackSpeed(value)
        closePanels()
        showIndicator("倍速 ${formatSpeed(value)}")
    }

    // ------------------------------------------------------------ 播放信息面板

    private fun toggleStatsPanel() {
        if (screenLocked) return
        if (panel == Panel.STATS) {
            closePanels()
            return
        }
        closePanels()
        panel = Panel.STATS
        cancelHideControls()
        renderStats()
        statsHandler.removeCallbacks(refreshStats)
        statsHandler.postDelayed(refreshStats, 900)
    }

    private fun closePanels() {
        statsHandler.removeCallbacks(refreshStats)
        panel = Panel.NONE
        // 关掉面板后把控制栏带回来，3.5 秒后一起自动隐藏
        showControls()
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
        statsRows = rows
    }

    private fun codecLabel(format: Format): String = PlayerLabels.codecLabel(format)

    private fun audioCodecLabel(format: Format): String = PlayerLabels.audioCodecLabel(format)

    private fun containerLabel(mime: String): String = PlayerFormat.containerLabel(mime)

    private fun colorLabel(format: Format): String = PlayerLabels.colorLabel(format)

    private fun channelLabel(count: Int): String = PlayerFormat.channelLabel(count)

    private fun bitrateLabel(bps: Int): String = PlayerFormat.bitrateLabel(bps)

    // ------------------------------------------------------------ 控制浮层 / 系统栏动画

    private fun showControls() {
        controlsShown = true
        scheduleHideControls()
    }

    private fun hideControls() {
        controlsShown = false
        cancelHideControls()
    }

    private fun scheduleHideControls() {
        cancelHideControls()
        if (controlsShown && !screenLocked && !panelsOpen() && !inPip) {
            indicatorHandler.postDelayed(hideControlsRunnable, 3500L)
        }
    }

    private fun cancelHideControls() =
        indicatorHandler.removeCallbacks(hideControlsRunnable)

    private fun toggleOrientation() {
        requestedOrientation =
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
    }



    /** 全屏键：切换沉浸式（隐藏/显示状态栏与导航栏），竖屏同样生效。 */
    private fun toggleFullscreen() {
        immersive = !immersive
        ImmersiveFullscreen.apply(this, window.decorView, immersive)
        showIndicator(if (immersive) "全屏" else "退出全屏")
        showControls()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 对话框/系统手势后焦点回来，恢复沉浸式，避免系统栏赖着不走
        if (hasFocus && immersive) ImmersiveFullscreen.apply(this, window.decorView, true)
    }

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** 顶栏胶囊：一眼看出声音是从本机还是蓝牙出来（图标由组合按 kind 派生） */
    private fun applyAudioOutput(info: AudioOutputInfo) {
        audioOutput = info
    }

    private fun pickSubtitle() {
        runCatching { subtitlePicker.launch(arrayOf("application/x-subrip", "text/*", "*/*")) }
            .onFailure { Toast.makeText(this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show() }
    }

    /** 每文件倍速记忆优先，没有才用全局默认倍速 */
    private fun applyFileSpeed() {
        currentSpeed = normalizeSpeed(playbackStore.prefSpeed(videoUri) ?: settings.defaultSpeed)
    }

    /**
     * 进播放/切集时准备字幕：先按每文件记忆决定外挂字幕（手动选过的直接挂），
     * 再异步找同目录同名字幕——记忆是「关闭/内嵌轨」时不自动挂，只把结果
     * 留给字幕抽屉展示；没有记忆或记忆是「自动」时找到就挂。
     */
    private fun prepareSubtitleForCurrentFile() {
        val uri = videoUri
        autoSubtitle = null
        autoSubtitleSearchedFor = null
        subtitleChoiceMadeFor = null
        pendingTrackRestoreFor = uri
        val pref = playbackStore.filePref(uri, FilePrefKeys.SUBTITLE)
        val rememberedExternal = FilePrefValues.externalUri(pref)
        externalSubtitle = rememberedExternal?.let {
            SubtitleCandidate(nameFromUri(it), it)
        }
        remuxSubtitle = externalSubtitle?.let { subtitleConfig(it) }
        subtitleSearching = true
        val server = serverId?.let { serverStore.find(it) }
        lifecycleScope.launch {
            val found = SubtitleFinder.find(this@PlayerActivity, server, uri, videoTitle)
            if (uri != videoUri) return@launch
            autoSubtitleSearchedFor = uri
            autoSubtitle = found
            subtitleSearching = false
            val currentPref = playbackStore.filePref(uri, FilePrefKeys.SUBTITLE)
            val shouldAutoApply = found != null &&
                subtitleChoiceMadeFor != uri &&
                (currentPref == null || currentPref == FilePrefValues.AUTO)
            if (shouldAutoApply && externalSubtitle?.uri != found!!.uri) {
                applyExternalSubtitle(found, savePref = false, indicator = "已加载同名字幕")
            } else {
                // 查找结束也要再试一次轨道恢复（此前可能在等查找结果）
                restoreTracksOnce()
            }
        }
    }

    private fun nameFromUri(uri: String): String =
        uri.substringBefore('?').substringBefore('#').substringAfterLast('/')
            .ifBlank { "外挂字幕" }

    private fun subtitleConfig(candidate: SubtitleCandidate): MediaItem.SubtitleConfiguration {
        val mime = if (SubtitleMatch.isSubtitleFile(candidate.name)) {
            SubtitleMatch.mimeOf(candidate.name)
        } else {
            runCatching { contentResolver.getType(Uri.parse(candidate.uri)) }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: "application/x-subrip"
        }
        return MediaItem.SubtitleConfiguration.Builder(Uri.parse(candidate.uri))
            .setId(EXTERNAL_SUB_ID)
            .setLabel(candidate.name)
            .setMimeType(mime)
            .setLanguage("zh")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
    }

    /** 当前文件的 MediaItem：挂了外挂字幕就一并带上（转码模式同步 remuxSubtitle） */
    private fun mediaItemForCurrent(): MediaItem {
        val builder = MediaItem.Builder().setUri(videoUri)
        val external = externalSubtitle
        if (external != null) {
            val config = subtitleConfig(external)
            remuxSubtitle = config
            builder.setSubtitleConfigurations(listOf(config))
        }
        return builder.build()
    }

    /** 外挂字幕挂载：换带字幕的 MediaItem，保持进度与播放状态 */
    private fun applyExternalSubtitle(
        candidate: SubtitleCandidate,
        savePref: Boolean,
        indicator: String?
    ) {
        externalSubtitle = candidate
        subtitleChoiceMadeFor = videoUri
        if (savePref) {
            playbackStore.setFilePref(
                videoUri, FilePrefKeys.SUBTITLE, FilePrefValues.external(candidate.uri)
            )
        }
        // 挂上后等轨道表刷新时强制选中外挂轨（内嵌默认轨可能抢先）
        pendingTrackRestoreFor = videoUri
        val p = player
        if (p == null) {
            if (indicator != null) showIndicator(indicator)
            return
        }
        if (remuxMode) {
            remuxSubtitle = subtitleConfig(candidate)
            performSeek(absolutePosition())
            if (indicator != null) showIndicator(indicator)
            return
        }
        val position = p.currentPosition
        val wasPlaying = p.isPlaying
        p.setMediaItem(mediaItemForCurrent())
        p.prepare()
        p.seekTo(position)
        p.setPlaybackSpeed(currentSpeed)
        if (wasPlaying) p.play()
        if (indicator != null) showIndicator(indicator)
    }

    /** 文件选择器选的外挂字幕：手动选择覆盖自动，并记为每文件记忆 */
    private fun applySubtitle(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val name = queryDisplayName(uri) ?: nameFromUri(uri.toString())
        applyExternalSubtitle(SubtitleCandidate(name, uri.toString()), true, "字幕已加载")
        refreshTrackValues()
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** 关闭字幕（记为每文件记忆，下次进来仍关闭；抽屉里可重新开） */
    private fun disableSubtitle() {
        subtitleChoiceMadeFor = videoUri
        pendingTrackRestoreFor = null
        playbackStore.setFilePref(videoUri, FilePrefKeys.SUBTITLE, FilePrefValues.OFF)
        player?.let { p ->
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        }
        refreshTrackValues()
        refreshSubtitleTrackOptions()
        showIndicator("字幕已关闭")
    }

    /** 字幕抽屉选「同名自动」：记为自动并立即挂上找到的那份 */
    private fun applyAutoSubtitle() {
        playbackStore.setFilePref(videoUri, FilePrefKeys.SUBTITLE, FilePrefValues.AUTO)
        val found = autoSubtitle
        if (found != null) {
            applyExternalSubtitle(found, savePref = false, indicator = "已加载同名字幕")
        } else if (subtitleSearching) {
            showIndicator("正在查找同名字幕…")
        } else {
            showIndicator("同目录没有同名字幕")
        }
        refreshTrackValues()
    }

    /** 字幕抽屉选一条轨道（内嵌或已挂的外挂） */
    private fun selectSubtitleTrack(option: TrackOption) {
        val p = player ?: return
        subtitleChoiceMadeFor = videoUri
        pendingTrackRestoreFor = null
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(option.group.mediaTrackGroup, option.index))
            .build()
        val external = externalSubtitle
        playbackStore.setFilePref(
            videoUri, FilePrefKeys.SUBTITLE,
            if (option.isExternal && external != null) {
                FilePrefValues.external(external.uri)
            } else {
                FilePrefValues.track(option.descriptor)
            }
        )
        refreshTrackValues()
        refreshSubtitleTrackOptions()
    }

    private fun descriptorOf(format: Format): String = TrackMemoryLogic.descriptor(
        format.language, format.label, format.sampleMimeType, format.channelCount
    )

    private fun refreshSubtitleTrackOptions() {
        val p = player
        if (p == null) {
            subtitleTrackOptions = emptyList()
            return
        }
        val options = mutableListOf<TrackOption>()
        var idx = 1
        for (g in p.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val format = g.getTrackFormat(i)
                val isExternal = format.id == EXTERNAL_SUB_ID ||
                    (externalSubtitle != null && format.label == externalSubtitle!!.name)
                options += TrackOption(
                    label = if (isExternal) {
                        "外挂 · ${externalSubtitle?.name ?: format.label ?: "字幕"}"
                    } else {
                        trackLabel(format, idx)
                    },
                    descriptor = descriptorOf(format),
                    group = g,
                    index = i,
                    isExternal = isExternal,
                    selected = g.isTrackSelected(i)
                )
                idx++
            }
        }
        subtitleTrackOptions = options
    }

    /**
     * 应用每文件轨道记忆（音轨/字幕），轨道表就绪后只做一次。
     * 字幕记忆是自动/外挂且同名查找还没结束时先等着，查找回来再应用；
     * 用户手动选过之后 pending 已清，不会再被覆盖。
     */
    private fun restoreTracksOnce() {
        if (pendingTrackRestoreFor != videoUri) return
        val p = player ?: return
        if (p.currentTracks.groups.isEmpty()) return

        val audioPref = playbackStore.filePref(videoUri, FilePrefKeys.AUDIO)
        val subtitlePref = playbackStore.filePref(videoUri, FilePrefKeys.SUBTITLE)
        val waitingForAutoSearch = subtitleSearching &&
            (subtitlePref == null || subtitlePref == FilePrefValues.AUTO) &&
            externalSubtitle == null
        if (waitingForAutoSearch) return
        pendingTrackRestoreFor = null

        var params = p.trackSelectionParameters.buildUpon()
        var changed = false

        val audioDescriptor = FilePrefValues.trackDescriptor(audioPref)
        if (audioDescriptor != null) {
            val options = mutableListOf<Pair<Tracks.Group, Int>>()
            val descriptors = mutableListOf<String>()
            for (g in p.currentTracks.groups) {
                if (g.type != C.TRACK_TYPE_AUDIO) continue
                for (i in 0 until g.length) {
                    if (!g.isTrackSupported(i)) continue
                    options += g to i
                    descriptors += descriptorOf(g.getTrackFormat(i))
                }
            }
            val match = TrackMemoryLogic.matchIndex(descriptors, audioDescriptor)
            if (match >= 0) {
                params = params.setOverrideForType(
                    TrackSelectionOverride(options[match].first.mediaTrackGroup, options[match].second)
                )
                changed = true
            }
        }

        when {
            subtitlePref == FilePrefValues.OFF -> {
                params = params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                changed = true
            }
            FilePrefValues.trackDescriptor(subtitlePref) != null -> {
                refreshSubtitleTrackOptions()
                val match = TrackMemoryLogic.matchIndex(
                    subtitleTrackOptions.map { it.descriptor },
                    FilePrefValues.trackDescriptor(subtitlePref)
                )
                if (match >= 0) {
                    val option = subtitleTrackOptions[match]
                    params = params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(
                            TrackSelectionOverride(option.group.mediaTrackGroup, option.index)
                        )
                    changed = true
                }
            }
            externalSubtitle != null -> {
                // 自动/手动外挂：强制选中外挂轨，别让内嵌默认轨抢先
                refreshSubtitleTrackOptions()
                val externalOption = subtitleTrackOptions.firstOrNull { it.isExternal }
                if (externalOption != null) {
                    params = params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(
                            TrackSelectionOverride(
                                externalOption.group.mediaTrackGroup, externalOption.index
                            )
                        )
                    changed = true
                }
            }
        }
        if (changed) p.trackSelectionParameters = params.build()
        refreshTrackValues()
        refreshSubtitleTrackOptions()
    }

    private val applySubtitleDelayRunnable = Runnable {
        // 已解码的字幕缓冲不会 retro 平移，seek 当前位触发重新解码
        val p = player ?: return@Runnable
        if (remuxMode) {
            performSeek(absolutePosition())
        } else if (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING) {
            p.seekTo(p.currentPosition)
        }
    }

    /** 字幕延迟调节（抽屉步进）：立即持久化，停手 600ms 后 seek 生效 */
    private fun adjustSubtitleDelay(deltaMs: Int) {
        val next = (subtitleDelayMsState + deltaMs).coerceIn(-10_000, 10_000)
        subtitleDelayMsState = next
        subtitleDelayMsVolatile = next.toLong()
        settings.subtitleDelayMs = next
        indicatorHandler.removeCallbacks(applySubtitleDelayRunnable)
        indicatorHandler.postDelayed(applySubtitleDelayRunnable, 600L)
    }

    private fun resetSubtitleDelay() {
        subtitleDelayMsState = 0
        subtitleDelayMsVolatile = 0L
        settings.subtitleDelayMs = 0
        indicatorHandler.removeCallbacks(applySubtitleDelayRunnable)
        indicatorHandler.postDelayed(applySubtitleDelayRunnable, 600L)
    }

    /** 字幕字号调节：PlayerView 字幕层分数大小，组合 update 里应用 */
    private fun adjustSubtitleFontScale(delta: Float) {
        val next = (subtitleFontScaleState + delta).coerceIn(0.6f, 2.0f)
        subtitleFontScaleState = next
        settings.subtitleFontScale = next
        applySubtitleFontScale()
    }

    private fun applySubtitleFontScale() {
        val subtitleView = playerViewRef?.subtitleView ?: return
        val scale = subtitleFontScaleState
        // 调过字号就关掉 ASS 内嵌字号，否则分数大小对 ASS 不生效；回到 1.0 恢复
        subtitleView.setApplyEmbeddedFontSizes(kotlin.math.abs(scale - 1.0f) < 0.01f)
        subtitleView.setFractionalTextSize(
            androidx.media3.ui.SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale
        )
    }

    /** 跳片头：按设置秒数快进（默认 85 秒） */
    private fun skipIntro() {
        val seconds = settings.skipIntroSeconds
        performSeek(absolutePosition() + seconds * 1000L)
        showIndicator("跳过片头 +${seconds}s")
    }

    /** 强制软解：带当前进度与列表切到 libmpv 页，本页结束（返回直接回首页） */
    private fun switchToSoftDecode() {
        persistProgress()
        val position = stableAbsolutePosition()
        startActivity(
            MpvPlayerActivity.intent(
                this, videoUri, videoTitle, serverId,
                playlistUris, playlistTitles, playlistServers, playlistIndex,
                startMs = position
            )
        )
        finish()
    }

    /**
     * 音频输出选择（做实）：列系统输出设备，选中走 ExoPlayer
     * setPreferredAudioDevice 指定；「自动」交回系统路由。
     * 设备被拔掉时系统会自动回退，胶囊文案随 AudioRoute 监听刷新。
     */
    private fun showAudioOutputDialog() {
        val devices = AudioRoute.outputs(this)
        val labels = mutableListOf("自动（系统路由）")
        devices.forEach { labels += AudioRoute.labelFor(this, it) }
        val checked = devices.indexOfFirst { it.id == preferredAudioDeviceId }
            .let { if (it < 0) 0 else it + 1 }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.audio_output)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                val exo = player as? ExoPlayer
                if (which == 0) {
                    preferredAudioDeviceId = null
                    exo?.setPreferredAudioDevice(null)
                    audioOutputValueText = ""
                    showIndicator("音频输出：自动")
                } else {
                    val device: AudioDeviceInfo = devices[which - 1]
                    preferredAudioDeviceId = device.id
                    exo?.setPreferredAudioDevice(device)
                    audioOutputValueText = AudioRoute.labelFor(this, device)
                    showIndicator("音频输出：${audioOutputValueText}")
                }
            }
            .show()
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
        screenLocked = value
        if (value) {
            controlsShown = false
            cancelHideControls()
        } else {
            showControls()
        }
        gestures?.isLocked = value
        showIndicator(if (value) "已锁定" else "已解锁")
    }

    // ------------------------------------------------------------ 手势回调（PlayerGestures 调用）

    fun toggleControls() {
        if (screenLocked) return
        if (panelsOpen()) {
            closePanels()
            return
        }
        if (controlsShown) hideControls() else showControls()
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
        if (!settings.longPressSpeed || screenLocked) return
        player?.setPlaybackSpeed(2f)
        showIndicator("2 倍速播放中")
    }

    fun stopLongPressSpeed() {
        if (!settings.longPressSpeed) return
        player?.setPlaybackSpeed(currentSpeed)
        hideIndicatorNow()
    }

    fun showIndicator(text: String) {
        indicatorText = text
        indicatorHandler.removeCallbacks(hideIndicator)
        indicatorHandler.postDelayed(hideIndicator, 1200)
    }

    fun hideIndicatorNow() {
        indicatorHandler.removeCallbacks(hideIndicator)
        indicatorText = null
    }

    // ------------------------------------------------------------ 系统栏 / 时间

    private fun hideSystemBars() {
        immersive = true
        ImmersiveFullscreen.apply(this, window.decorView, true)
    }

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
        abStatusText = when {
            abA >= 0 && abB > abA -> "A ${formatTime(abA)} · B ${formatTime(abB)}"
            abA >= 0 -> "A ${formatTime(abA)}"
            else -> ""
        }
        // AB 图标/按钮亮铜与否由组合按 abLoop 派生
    }

    // ------------------------------------------------------------ 列表循环模式

    /** 播完按循环模式决定下一步；单曲循环原地重播，随机播放挑别的项 */
    private fun onPlaybackEnded() {
        playbackStore.setWatched(videoUri, true)
        playbackStore.saveProgress(videoUri, videoTitle, serverId, 0L, absoluteDuration())
        if (sleepOnEnd) {
            sleepOnEnd = false
            sleepValueText = getString(R.string.sleep_off)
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
        // 循环图标/文案/亮铜由组合按 repeatModeState 派生
        repeatModeState = settings.repeatMode
    }

    // ------------------------------------------------------------ DLNA 投屏

    private fun openCastPanel() {
        if (screenLocked) return
        closePanels()
        castDevices = emptyList()
        if (castControl != null) {
            castStatusText = getString(R.string.cast_playing, castRendererName)
            castStopVisible = true
        } else {
            castStatusText = getString(R.string.cast_hint)
            castStopVisible = false
        }
        panel = Panel.CAST
        cancelHideControls()
    }

    private fun searchRenderers() {
        castStatusText = getString(R.string.cast_searching)
        castSearchEnabled = false
        Thread {
            val list = DlnaDiscovery.discover()
            runOnUiThread {
                castSearchEnabled = true
                castStatusText = if (list.isEmpty())
                    getString(R.string.cast_none) else "找到 ${list.size} 台设备"
                castDevices = list
            }
        }.start()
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
        castStatusText = getString(R.string.cast_playing, renderer.name)
        castStopVisible = true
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
        castStopVisible = false
        castStatusText = getString(R.string.cast_disconnected)
        showIndicator(getString(R.string.cast_disconnected))
        player?.play()
    }

    /** 一键自检：网络 / 组播 / 设备发现，结果弹窗展示，方便真机联调 */
    private fun runCastDiag() {
        castDiagEnabled = false
        castStatusText = getString(R.string.cast_diag_running)
        Thread {
            val report = DlnaDiscovery.diagnose()
            runOnUiThread {
                castDiagEnabled = true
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
        if (screenLocked) return
        if (panel == Panel.MORE) {
            closePanels()
            return
        }
        closePanels()
        refreshTrackValues()
        panel = Panel.MORE
        cancelHideControls()
    }

    private fun resizeLabel(mode: Int): String = when (mode) {
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> getString(R.string.resize_zoom)
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> getString(R.string.resize_fill)
        else -> getString(R.string.resize_fit)
    }

    private fun cycleResize() {
        val next = when (resizeModeState) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        resizeModeState = next
        playerViewRef?.resizeMode = next
        showIndicator(getString(R.string.resize_now, resizeLabel(next)))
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
                sleepValueText = getString(R.string.sleep_off)
                showIndicator(getString(R.string.sleep_disabled))
                return
            }
            6 -> {
                sleepOnEnd = true
                sleepValueText = getString(R.string.sleep_end_current)
                showIndicator(getString(R.string.sleep_end_hint))
                return
            }
        }
        val minutes = PlayerLogic.sleepMinutes(which) ?: return
        val r = Runnable {
            player?.pause()
            sleepValueText = getString(R.string.sleep_off)
            sleepRunnable = null
            showIndicator(getString(R.string.sleep_done))
        }
        sleepRunnable = r
        seekHandler.postDelayed(r, minutes * 60_000L)
        sleepValueText = getString(R.string.sleep_minutes, minutes)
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
                playbackStore.setFilePref(
                    videoUri, FilePrefKeys.AUDIO,
                    if (sel == null) FilePrefValues.AUTO
                    else FilePrefValues.track(
                        descriptorOf(sel.first.getTrackFormat(sel.second))
                    )
                )
                d.dismiss()
                refreshTrackValues()
            }
            .show()
    }

    /** 字幕入口合并：快捷行与更多抽屉的字幕都先开字幕抽屉，不再直跳文件选择器 */
    private fun openSubtitlePanel() {
        if (screenLocked) return
        if (panel == Panel.SUBTITLE) {
            closePanels()
            return
        }
        closePanels()
        refreshTrackValues()
        refreshSubtitleTrackOptions()
        panel = Panel.SUBTITLE
        cancelHideControls()
    }

    private fun refreshTrackValues() {
        val p = player
        audioValueText =
            if (p == null) getString(R.string.track_auto) else currentAudioLabel(p)
        subtitleValueText =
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

    // ------------------------------------------------------------ Compose UI
    // 纯黑 + 铜色，纯图标复用 ic_*.xml；尺寸/颜色对齐旧 activity_player.xml
    // 与 bg_player_* / bg_scrim_* drawable（阶段4 收尾时已删，数值内联在此）。

    @Composable
    private fun PlayerScreen() {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            // player / resizeMode 是 snapshot state：读在这里，变化时 update
            // lambda 捕获值随之变化，AndroidView 才会重跑 update 解绑/重绑。
            val currentPlayer = player
            val currentResizeMode = resizeModeState
            val currentFontScale = subtitleFontScaleState
            AndroidView(
                factory = { context ->
                    PlayerView(context).also { view ->
                        playerViewRef = view
                        // 控制层全 Compose：关掉 PlayerView 自带控制器
                        // （旧版只借它驱动顶栏/进度浮层显隐，按钮从未真正可用，
                        // 触摸被 PlayerGestures 接管）。缓冲转圈与字幕层是
                        // PlayerView 的独立子 View，不受 useController 影响。
                        view.useController = false
                        view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        applySubtitleFontScale()
                        view.resizeMode = currentResizeMode
                        hideLegacyViews(view)
                        gestures = PlayerGestures(this@PlayerActivity, view).also {
                            it.isLocked = screenLocked
                            it.attach()
                        }
                    }
                },
                update = { view ->
                    if (view.player !== currentPlayer) view.player = currentPlayer
                    if (view.resizeMode != currentResizeMode) {
                        view.resizeMode = currentResizeMode
                    }
                    // 字号变化时重设字幕层大小（读 state 保证 update 被触发）
                    if (currentFontScale > 0f) applySubtitleFontScale()
                },
                onRelease = { view ->
                    view.player = null
                    if (playerViewRef === view) playerViewRef = null
                },
                modifier = Modifier.fillMaxSize(),
            )
            // 下方控制区 + 顶/底渐变遮罩（bg_scrim_top / bg_scrim_bottom）。
            // PiP 时整层 overlay 隐藏，只留 PlayerView 画面（不移除它）。
            AnimatedVisibility(
                visible = controlsShown && !inPip,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(200)),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color(0xB3000000), Color.Transparent)
                                )
                            )
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(230.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color(0xCC000000))
                                )
                            )
                    )
                    Controls(modifier = Modifier.align(Alignment.BottomCenter))
                }
            }
            // 面板遮罩，点空白关闭（旧 panelsScrim 在 seekOverlay 之上、
            // topGroup 之下：顶栏按钮开面板时仍可点，故顶栏单独一层放它上面）
            AnimatedVisibility(
                visible = panel != Panel.NONE && !inPip,
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(160)),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x66000000))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { closePanels() }
                )
            }
            AnimatedVisibility(
                visible = controlsShown && !inPip,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(200)),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                TopBar()
            }
            // 面板统一底部抽屉：贴底全宽、上滑入，拇指区内操作
            AnimatedVisibility(
                visible = panel == Panel.PLAYLIST && !inPip,
                enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 6 },
                exit = fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.72f)
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            ) {
                PlaylistPanel(modifier = Modifier.fillMaxSize())
            }
            AnimatedVisibility(
                visible = panel == Panel.CAST && !inPip,
                enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 6 },
                exit = fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.72f)
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            ) {
                CastPanel(modifier = Modifier.fillMaxSize())
            }
            AnimatedVisibility(
                visible = panel == Panel.MORE && !inPip,
                enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 6 },
                exit = fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            ) {
                MorePanel()
            }
            AnimatedVisibility(
                visible = panel == Panel.STATS && !inPip,
                enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 6 },
                exit = fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            ) {
                StatsPanel()
            }
            AnimatedVisibility(
                visible = panel == Panel.SPEED && !inPip,
                enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 6 },
                exit = fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            ) {
                SpeedPanel()
            }
            AnimatedVisibility(
                visible = panel == Panel.SUBTITLE && !inPip,
                enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 6 },
                exit = fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            ) {
                SubtitlePanel()
            }
            if (errorText != null && !inPip) {
                ErrorOverlay(modifier = Modifier.align(Alignment.Center))
            }
            if (errorText == null && !inPip) {
                indicatorText?.let { text ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .offset(y = (-28).dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xF20D0D0D))
                            .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(12.dp))
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = text,
                            color = PulseColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            if (screenLocked && !inPip) {
                LockOverlay()
            }
        }
    }

    /** 顶栏只留返回 + 标题 + 更多；投屏收进更多抽屉 */
    @Composable
    private fun TopBar() {
        val shadow = TextStyle(
            shadow = Shadow(Color(0x99000000), Offset(0f, 1f), 6f)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                // 刘海屏上把顶栏往下让一点，别压在摄像头下面（旧 applyCutoutPadding）
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(start = 8.dp, top = 8.dp, end = 8.dp)
        ) {
            PlayerIconButton(
                iconRes = R.drawable.ic_back,
                cd = stringResource(R.string.cd_back),
                size = 48.dp,
                iconSize = 22.dp,
            ) { finish() }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 6.dp)
            ) {
                Text(
                    text = currentTitle,
                    color = PulseColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = shadow,
                )
                Text(
                    text = currentKicker,
                    color = Color(0xB3FFFFFF),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = shadow,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            PlayerIconButton(
                iconRes = R.drawable.ic_more,
                cd = stringResource(R.string.cd_more),
                size = 48.dp,
                iconSize = 20.dp,
            ) { openMorePanel() }
        }
    }

    @Composable
    private fun Controls(modifier: Modifier = Modifier) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 14.dp)
        ) {
            SeekRow()
            // 主控制行：上一个 / -10s / 播放暂停 / +10s / 下一个
            // （播放列表进更多抽屉，倍速数值常显在进度行右侧）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.padding(top = 6.dp)
            ) {
                PlayerIconButton(
                    iconRes = R.drawable.ic_prev,
                    cd = stringResource(R.string.cd_prev),
                    size = 48.dp,
                    iconSize = 26.dp,
                    alpha = if (playlistIndex > 0) 1f else 0.35f,
                ) { stepPlaylist(-1) }
                PlayerIconButton(
                    iconRes = R.drawable.ic_replay10,
                    cd = stringResource(R.string.cd_seek_back),
                    size = 48.dp,
                    iconSize = 24.dp,
                ) { performSeek(absolutePosition() - 10_000L) }
                PlayPauseButton()
                PlayerIconButton(
                    iconRes = R.drawable.ic_forward10,
                    cd = stringResource(R.string.cd_seek_forward),
                    size = 48.dp,
                    iconSize = 24.dp,
                ) { performSeek(absolutePosition() + 10_000L) }
                PlayerIconButton(
                    iconRes = R.drawable.ic_next,
                    cd = stringResource(R.string.cd_next),
                    size = 48.dp,
                    iconSize = 26.dp,
                    alpha = if (playlistIndex < playlistUris.lastIndex) 1f else 0.35f,
                ) { stepPlaylist(1) }
            }
            // 快捷行精简 5 键 + 独立旋转键，不横滑、等距排满：
            // 字幕 / 比例 / 锁定 / 小窗 / 横竖屏 / 全屏。
            // 全屏只管沉浸式隐藏系统栏，旋转单独切换横竖屏（不再藏长按）。
            // 循环/睡眠/音轨/AB/信息/投屏/列表只在更多抽屉出现一次。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x14FFFFFF))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                PlayerIconButton(
                    iconRes = R.drawable.ic_subtitle,
                    cd = stringResource(R.string.subtitle_pick),
                    size = 48.dp,
                    iconSize = 22.dp,
                ) { openSubtitlePanel() }
                PlayerIconButton(
                    iconRes = R.drawable.ic_resize,
                    cd = stringResource(R.string.row_resize),
                    size = 48.dp,
                    iconSize = 22.dp,
                ) { cycleResize() }
                PlayerIconButton(
                    iconRes = R.drawable.ic_unlock,
                    cd = stringResource(R.string.lock_screen),
                    size = 48.dp,
                    iconSize = 20.dp,
                ) { setLocked(true) }
                PlayerIconButton(
                    iconRes = R.drawable.ic_pip,
                    cd = stringResource(R.string.pip_enter),
                    size = 48.dp,
                    iconSize = 20.dp,
                ) { enterPip() }
                PlayerIconButton(
                    iconRes = R.drawable.ic_rotate,
                    cd = stringResource(R.string.cd_rotate),
                    size = 48.dp,
                    iconSize = 22.dp,
                ) {
                    val toLandscape = !isLandscape()
                    toggleOrientation()
                    showIndicator(if (toLandscape) "已转到横屏" else "已转到竖屏")
                }
                PlayerIconButton(
                    iconRes = R.drawable.ic_fullscreen,
                    cd = stringResource(R.string.cd_fullscreen),
                    size = 48.dp,
                    iconSize = 22.dp,
                ) { toggleFullscreen() }
            }
        }
    }

    /** 只读 progress.playing，250ms tick 变化时不牵动整行控制按钮。 */
    @Composable
    private fun PlayPauseButton() {
        PlayerIconButton(
            iconRes = if (progress.playing) R.drawable.ic_pause else R.drawable.ic_play,
            cd = stringResource(R.string.cd_play_pause),
            size = 64.dp,
            iconSize = 32.dp,
        ) { togglePlayPause() }
    }

    /**
     * 进度行：唯一读 progress.positionMs/durationMs/bufferedMs 的地方，
     * 250ms tick 只重组这一行。拖动时用 dragFraction 显示目标位置，
     * 松手才 performSeek（与旧 SeekBar onStopTrackingTouch 一致）；
     * 自定义 track 画缓冲段（旧 seek_track 的 secondaryProgress）。
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SeekRow() {
        val duration = progress.durationMs
        val drag = progress.dragFraction
        val fraction = drag
            ?: if (duration > 0) {
                (progress.positionMs.toDouble() / duration).toFloat().coerceIn(0f, 1f)
            } else {
                0f
            }
        val bufferedFraction = if (duration > 0) {
            (progress.bufferedMs.toDouble() / duration).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        // 按住进度条期间不自动隐藏控制层（旧 onStartTrackingTouch 的等价物）
        LaunchedEffect(pressed) {
            if (pressed) cancelHideControls() else scheduleHideControls()
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Text(
                text = if (drag != null && duration > 0) {
                    formatTime((drag * duration).toLong())
                } else {
                    formatTime(progress.positionMs)
                },
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.widthIn(min = 44.dp),
            )
            Slider(
                value = fraction,
                onValueChange = { value ->
                    seekDragging = true
                    cancelHideControls()
                    progress.dragFraction = value
                    val dur = absoluteDuration()
                    if (dur > 0) {
                        showIndicator(
                            "${formatTime((value * dur).toLong())} / ${formatTime(dur)}"
                        )
                    }
                },
                onValueChangeFinished = {
                    seekDragging = false
                    val target = progress.dragFraction
                    progress.dragFraction = null
                    val dur = absoluteDuration()
                    if (dur > 0 && target != null) {
                        performSeek((target * dur).toLong())
                    }
                    scheduleHideControls()
                },
                enabled = duration > 0,
                interactionSource = interaction,
                colors = SliderDefaults.colors(
                    thumbColor = PulseColors.TextPrimary,
                    activeTrackColor = PulseColors.Accent,
                    inactiveTrackColor = Color(0x59FFFFFF),
                    disabledThumbColor = PulseColors.TextPrimary,
                    disabledActiveTrackColor = PulseColors.Accent,
                    disabledInactiveTrackColor = Color(0x59FFFFFF),
                ),
                thumb = {
                    Box(
                        modifier = Modifier
                            .size(13.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF5F2EB))
                    )
                },
                track = { sliderState ->
                    val range = sliderState.valueRange
                    val active = if (range.endInclusive > range.start) {
                        ((sliderState.value - range.start) /
                            (range.endInclusive - range.start)).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(0x59FFFFFF))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(bufferedFraction)
                                .fillMaxHeight()
                                .background(Color(0x99FFFFFF))
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(active)
                                .fillMaxHeight()
                                .background(PulseColors.Accent)
                        )
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp),
            )
            Text(
                text = when {
                    duration > 0 -> formatTime(duration)
                    remuxMode -> stringResource(R.string.seek_building)
                    else -> "--:--"
                },
                color = Color(0xCCFFFFFF),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 44.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            // 跳片头胶囊：秒数在设置里改（默认 85），与软解页同位置
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x26FFFFFF))
                    .clickable { skipIntro() }
                    .semantics {
                        contentDescription = "跳过片头 ${settings.skipIntroSeconds} 秒"
                    }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "+${settings.skipIntroSeconds}s",
                    color = PulseColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            // 倍速数值常显角标，点开倍速抽屉（非 1.0 亮铜）
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x26FFFFFF))
                    .clickable { toggleSpeedPanel() }
                    .semantics {
                        contentDescription = "播放倍速，当前${formatSpeed(currentSpeed)}"
                    }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = formatSpeed(currentSpeed),
                    color = if (abs(currentSpeed - 1.0f) < 0.001f) {
                        PulseColors.TextPrimary
                    } else {
                        PulseColors.Accent
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }

    @Composable
    private fun PlaylistPanel(modifier: Modifier = Modifier) {
        PanelBox(
            modifier = modifier,
            padding = PaddingValues(start = 14.dp, top = 10.dp, end = 14.dp, bottom = 14.dp),
        ) {
            PanelHandle()
            PanelHeader(title = stringResource(R.string.playlist_title))
            Text(
                text = stringResource(
                    R.string.playlist_count, playlistUris.size, playlistIndex + 1
                ),
                color = Color(0xB3FFFFFF),
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            val listState = rememberLazyListState()
            // 打开时滚到当前项（旧 playlistScroll.smoothScrollTo(selected.top)）
            LaunchedEffect(Unit) {
                if (playlistIndex > 0) listState.scrollToItem(playlistIndex)
            }
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(top = 10.dp)
            ) {
                // key 不含 index（重排/切歌不重建条目）；同 uri 重复出现时
                // 用出现序号区分，保证 key 唯一不崩（O(n) 预计算）
                val playlistKeys = run {
                    val seen = HashMap<String, Int>()
                    playlistUris.map { uri ->
                        val n = seen.getOrDefault(uri, 0)
                        seen[uri] = n + 1
                        "$uri#$n"
                    }
                }
                itemsIndexed(
                    playlistUris,
                    key = { index, _ -> playlistKeys[index] },
                    contentType = { _, _ -> "playlist" }
                ) { index, uri ->
                    val selected = index == playlistIndex
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (selected) Color(0x1AC8803C) else Color.Transparent
                            )
                            .clickable { playAt(index) }
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "%02d".format(index + 1),
                            color = if (selected) PulseColors.Accent else Color(0x66FFFFFF),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.width(26.dp),
                        )
                        Text(
                            text = playlistTitles.getOrElse(index) { "未命名" }
                                .ifBlank { "未命名" },
                            color = if (selected) Color.White else Color(0xD9FFFFFF),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (selected) {
                                stringResource(R.string.playlist_now)
                            } else {
                                playlistProgress[uri]
                                    ?.takeIf { it > 0.01f }
                                    ?.let { "${(it * 100).toInt()}%" }
                                    .orEmpty()
                            },
                            color = if (selected) PulseColors.Accent else Color(0x66FFFFFF),
                            fontSize = 10.sp,
                        )
                    }
                }
            }
            if (playlistUris.size <= 1) {
                Text(
                    text = stringResource(R.string.playlist_hint_single),
                    color = Color(0x80FFFFFF),
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
            ) {
                PillButton(
                    text = stringResource(R.string.prev_video),
                    textColor = Color.White,
                    height = 48.dp,
                    alpha = if (playlistIndex > 0) 1f else 0.4f,
                    modifier = Modifier.weight(1f),
                ) { stepPlaylist(-1) }
                Spacer(modifier = Modifier.width(8.dp))
                PillButton(
                    text = stringResource(R.string.next_video),
                    textColor = Color.White,
                    height = 48.dp,
                    alpha = if (playlistIndex < playlistUris.lastIndex) 1f else 0.4f,
                    modifier = Modifier.weight(1f),
                ) { stepPlaylist(1) }
            }
        }
    }

    @Composable
    private fun CastPanel(modifier: Modifier = Modifier) {
        PanelBox(
            modifier = modifier,
            padding = PaddingValues(start = 14.dp, top = 10.dp, end = 14.dp, bottom = 14.dp),
        ) {
            PanelHandle()
            PanelHeader(title = stringResource(R.string.cast_title))
            Text(
                text = castStatusText,
                color = Color(0xB3FFFFFF),
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
            PillButton(
                text = stringResource(R.string.cast_search),
                textColor = Color.White,
                height = 48.dp,
                enabled = castSearchEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
            ) { searchRenderers() }
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(top = 10.dp)
            ) {
                items(
                    castDevices,
                    key = { it.controlUrl.ifBlank { it.ip } },
                    contentType = { "cast" }
                ) { renderer ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { startCast(renderer) }
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = renderer.name.ifBlank { renderer.ip },
                            color = Color.White,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = renderer.ip,
                            color = Color(0x66FFFFFF),
                            fontSize = 10.sp,
                        )
                    }
                }
            }
            Text(
                text = stringResource(R.string.cast_hint),
                color = Color(0x80FFFFFF),
                fontSize = 10.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (castStopVisible) {
                PillButton(
                    text = stringResource(R.string.cast_stop),
                    textColor = Color(0xFFFF9E9E),
                    height = 48.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                ) { stopCast() }
            }
            PillButton(
                text = stringResource(R.string.cast_diag),
                textColor = Color.White,
                height = 48.dp,
                enabled = castDiagEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            ) { runCastDiag() }
        }
    }

    /**
     * 更多抽屉（底部）：低频功能只在这里出现一次——
     * 播放列表 / 投屏 / 音轨 / 字幕轨 / 循环 / 睡眠 / 信息 / 音频输出 /
     * FLV 转码模式 / AB 设点。字幕文件与比例在快捷行，不重复。
     */
    @Composable
    private fun MorePanel() {
        val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp
        PanelBox(
            modifier = Modifier.heightIn(max = maxHeight),
            padding = PaddingValues(start = 16.dp, top = 10.dp, end = 16.dp, bottom = 16.dp),
        ) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                PanelHandle()
                PanelHeader(title = stringResource(R.string.more_title))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    MoreCell(
                        iconRes = R.drawable.ic_playlist,
                        label = stringResource(R.string.playlist_title),
                        valueText = "${playlistIndex + 1}/${playlistUris.size}",
                        modifier = Modifier.weight(1f),
                    ) { togglePlaylistPanel() }
                    MoreCell(
                        iconRes = R.drawable.ic_cast,
                        label = stringResource(R.string.cast),
                        valueText = null,
                        modifier = Modifier.weight(1f),
                    ) { openCastPanel() }
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    MoreCell(
                        iconRes = R.drawable.ic_audio_track,
                        label = stringResource(R.string.row_audio),
                        valueText = audioValueText.ifBlank { null },
                        modifier = Modifier.weight(1f),
                    ) { showAudioTrackDialog() }
                    MoreCell(
                        iconRes = R.drawable.ic_subtitle,
                        label = stringResource(R.string.row_subtitle),
                        valueText = subtitleValueText.ifBlank { null },
                        modifier = Modifier.weight(1f),
                    ) { openSubtitlePanel() }
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    MoreCell(
                        iconRes = when (repeatModeState) {
                            2 -> R.drawable.ic_repeat_one
                            3 -> R.drawable.ic_shuffle
                            else -> R.drawable.ic_repeat
                        },
                        label = stringResource(R.string.setting_repeat),
                        valueText = stringResource(
                            when (repeatModeState) {
                                1 -> R.string.repeat_all
                                2 -> R.string.repeat_one
                                3 -> R.string.repeat_shuffle
                                else -> R.string.repeat_off
                            }
                        ),
                        tint = if (repeatModeState != 0) {
                            PulseColors.Accent
                        } else {
                            PulseColors.TextPrimary
                        },
                        modifier = Modifier.weight(1f),
                    ) { cycleRepeat() }
                    MoreCell(
                        iconRes = R.drawable.ic_sleep,
                        label = stringResource(R.string.row_sleep),
                        valueText = sleepValueText.ifBlank { null },
                        modifier = Modifier.weight(1f),
                    ) { showSleepDialog() }
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    MoreCell(
                        iconRes = R.drawable.ic_stats,
                        label = stringResource(R.string.video_info),
                        valueText = null,
                        modifier = Modifier.weight(1f),
                    ) { toggleStatsPanel() }
                    MoreCell(
                        iconRes = when (audioOutput?.kind) {
                            OutputKind.BLUETOOTH -> R.drawable.ic_audio_bluetooth
                            OutputKind.WIRED, OutputKind.USB -> R.drawable.ic_audio_headset
                            else -> R.drawable.ic_audio_speaker
                        },
                        label = stringResource(R.string.audio_output),
                        valueText = audioOutputValueText.ifBlank { audioOutput?.label },
                        modifier = Modifier.weight(1f),
                    ) { showAudioOutputDialog() }
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    MoreCell(
                        iconRes = R.drawable.ic_bolt,
                        label = "FLV 转码兼容",
                        // 亮铜 = 转码模式，白 = 原生；非 FLV 淡显
                        valueText = stringResource(
                            if (remuxMode) R.string.seek_mode_remux else R.string.seek_mode_native
                        ),
                        tint = if (remuxMode) PulseColors.Accent else Color.White,
                        alpha = if (isFlvFile) 1f else 0.45f,
                        modifier = Modifier.weight(1f),
                    ) { toggleRemuxMode() }
                    MoreCell(
                        iconRes = R.drawable.ic_chip,
                        label = "软解播放",
                        valueText = "libmpv",
                        modifier = Modifier.weight(1f),
                    ) { switchToSoftDecode() }
                }
                // AB 循环设点（唯一入口）
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                ) {
                    PillButton(
                        text = stringResource(R.string.ab_set_a),
                        textColor = Color.White,
                        height = 48.dp,
                        modifier = Modifier.weight(1f),
                    ) { setAbPoint(true) }
                    Spacer(modifier = Modifier.width(8.dp))
                    PillButton(
                        text = stringResource(R.string.ab_set_b),
                        textColor = Color.White,
                        height = 48.dp,
                        modifier = Modifier.weight(1f),
                    ) { setAbPoint(false) }
                    Spacer(modifier = Modifier.width(8.dp))
                    PillButton(
                        text = stringResource(R.string.ab_loop),
                        textColor = if (abLoop) {
                            PulseColors.Accent
                        } else {
                            PulseColors.TextPrimary
                        },
                        height = 48.dp,
                        modifier = Modifier.weight(1f),
                    ) { toggleAbLoop() }
                }
                if (abStatusText.isNotBlank()) {
                    Text(
                        text = abStatusText,
                        color = Color(0xB3FFFFFF),
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                    )
                }
            }
        }
    }


    /**
     * 字幕抽屉（合并入口）：关闭 / 同目录同名自动 / 轨道列表（内嵌+外挂）/
     * 加载外挂文件 / 延迟与字号调节。快捷行与更多抽屉都进这里。
     */
    @Composable
    private fun SubtitlePanel() {
        val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp
        PanelBox(
            modifier = Modifier.heightIn(max = maxHeight),
            padding = PaddingValues(start = 16.dp, top = 10.dp, end = 16.dp, bottom = 16.dp),
        ) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                PanelHandle()
                PanelHeader(title = stringResource(R.string.row_subtitle))
                val anyTrackSelected = subtitleTrackOptions.any { it.selected }
                SubtitleOptionRow(
                    label = stringResource(R.string.subtitle_off),
                    subLabel = null,
                    selected = !anyTrackSelected,
                ) { disableSubtitle() }
                val auto = autoSubtitle
                SubtitleOptionRow(
                    label = "同目录同名字幕",
                    subLabel = when {
                        subtitleSearching -> "查找中…"
                        auto != null -> auto.name
                        else -> "未找到同名字幕"
                    },
                    selected = auto != null && externalSubtitle?.uri == auto.uri &&
                        subtitleTrackOptions.any { it.isExternal && it.selected },
                    enabled = auto != null,
                ) { applyAutoSubtitle() }
                subtitleTrackOptions.forEach { option ->
                    SubtitleOptionRow(
                        label = option.label,
                        subLabel = null,
                        selected = option.selected,
                    ) { selectSubtitleTrack(option) }
                }
                SubtitleOptionRow(
                    label = stringResource(R.string.subtitle_load),
                    subLabel = "从文件选择器挑一份字幕",
                    selected = false,
                ) { pickSubtitle() }

                // 延迟 / 字号步进（持久化，主/软解共用同一份设置）
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp)
                ) {
                    Text(
                        text = "字幕延迟",
                        color = PulseColors.TextPrimary,
                        fontSize = 13.sp,
                        modifier = Modifier.width(64.dp),
                    )
                    PillButton(
                        text = "-0.5s",
                        textColor = Color.White,
                        height = 48.dp,
                        modifier = Modifier.weight(1f),
                    ) { adjustSubtitleDelay(-500) }
                    Text(
                        text = "%+.2fs".format(subtitleDelayMsState / 1000f),
                        color = PulseColors.Accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.width(72.dp),
                    )
                    PillButton(
                        text = "+0.5s",
                        textColor = Color.White,
                        height = 48.dp,
                        modifier = Modifier.weight(1f),
                    ) { adjustSubtitleDelay(500) }
                    Spacer(modifier = Modifier.width(8.dp))
                    PillButton(
                        text = "重置",
                        textColor = Color.White,
                        height = 48.dp,
                        modifier = Modifier.weight(1f),
                    ) { resetSubtitleDelay() }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                ) {
                    Text(
                        text = "字幕字号",
                        color = PulseColors.TextPrimary,
                        fontSize = 13.sp,
                        modifier = Modifier.width(64.dp),
                    )
                    PillButton(
                        text = "减小",
                        textColor = Color.White,
                        height = 48.dp,
                        modifier = Modifier.weight(1f),
                    ) { adjustSubtitleFontScale(-0.1f) }
                    Text(
                        text = "${(subtitleFontScaleState * 100).roundToInt()}%",
                        color = PulseColors.Accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.width(72.dp),
                    )
                    PillButton(
                        text = "增大",
                        textColor = Color.White,
                        height = 48.dp,
                        modifier = Modifier.weight(1f),
                    ) { adjustSubtitleFontScale(0.1f) }
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }

    @Composable
    private fun SubtitleOptionRow(
        label: String,
        subLabel: String?,
        selected: Boolean,
        enabled: Boolean = true,
        onClick: () -> Unit,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .alpha(if (enabled) 1f else 0.45f)
                .clip(RoundedCornerShape(8.dp))
                .background(if (selected) Color(0x1AC8803C) else Color.Transparent)
                .clickable(enabled = enabled) { onClick() }
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    color = if (selected) PulseColors.Accent else PulseColors.TextPrimary,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subLabel.isNullOrBlank()) {
                    Text(
                        text = subLabel,
                        color = Color(0xB3FFFFFF),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (selected) {
                Text(
                    text = "✓",
                    color = PulseColors.Accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }

    @Composable
    private fun StatsPanel() {
        val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp
        PanelBox(
            modifier = Modifier.heightIn(max = maxHeight),
            padding = PaddingValues(start = 16.dp, top = 14.dp, end = 12.dp, bottom = 14.dp),
        ) {
            PanelHeader(title = stringResource(R.string.video_info))
            Column(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                statsRows.forEach { (label, value) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Text(
                            text = label,
                            color = Color(0x8CFFFFFF),
                            fontSize = 11.sp,
                            modifier = Modifier.width(64.dp),
                        )
                        Text(
                            text = value,
                            color = Color(0xF2FFFFFF),
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun SpeedPanel() {
        PanelBox(
            padding = PaddingValues(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.speed_panel_title),
                    color = PulseColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "当前 ${formatSpeed(currentSpeed)}",
                    color = PulseColors.Accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 8.dp),
                )
                CloseButton()
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 12.dp)
            ) {
                speedOptions.toList().chunked(SPEED_COLUMNS).forEach { rowValues ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowValues.forEach { value ->
                            val selected = abs(value - currentSpeed) < 0.001f
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (selected) {
                                            PulseColors.Accent
                                        } else {
                                            Color(0x14FFFFFF)
                                        }
                                    )
                                    .clickable { applySpeed(value) }
                            ) {
                                Text(
                                    text = formatSpeed(value),
                                    color = if (selected) Color.Black else Color(0xD9FFFFFF),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        // 最后一排不够 5 个，用空白占位，保证每格等宽
                        repeat(SPEED_COLUMNS - rowValues.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.speed_panel_hint),
                color = Color(0x80FFFFFF),
                fontSize = 10.sp,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }

    /** 播放失败（非软解兜底路径）：给重试入口，不再只闪一下指示器。 */
    @Composable
    private fun ErrorOverlay(modifier: Modifier = Modifier) {
        PanelBox(
            modifier = modifier.width(280.dp),
            padding = PaddingValues(16.dp),
        ) {
            Text(
                text = errorText.orEmpty(),
                color = PulseColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp)
            ) {
                PillButton(
                    text = "重试",
                    textColor = PulseColors.Accent,
                    height = 48.dp,
                    modifier = Modifier.weight(1f),
                ) { retryPlayback() }
                Spacer(modifier = Modifier.width(8.dp))
                PillButton(
                    text = stringResource(R.string.close),
                    textColor = Color.White,
                    height = 48.dp,
                    modifier = Modifier.weight(1f),
                ) { errorText = null }
            }
        }
    }

    @Composable
    private fun LockOverlay() {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x33000000))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { /* 锁定中吞掉画面点按 */ }
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 18.dp)
                    .clip(CircleShape)
                    .background(Color(0x59000000))
                    .clickable { setLocked(false) }
                    .padding(16.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_lock),
                    contentDescription = stringResource(R.string.unlock_hint),
                    colorFilter = ColorFilter.tint(PulseColors.TextPrimary),
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }

    /** 面板容器（bg_player_panel 等价物：#F20D0D0D 底 + 12dp 圆角 + 细描边）。 */
    @Composable
    private fun PanelBox(
        modifier: Modifier = Modifier,
        padding: PaddingValues,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        Column(
            modifier = modifier
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xF20D0D0D))
                .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(16.dp))
                .padding(padding),
            content = content,
        )
    }

    @Composable
    private fun PanelHandle() {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x66FFFFFF))
            )
        }
    }

    @Composable
    private fun PanelHeader(title: String) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = title,
                color = PulseColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            CloseButton()
        }
    }

    @Composable
    private fun CloseButton() {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable { closePanels() }
        ) {
            Image(
                painter = painterResource(R.drawable.ic_close),
                contentDescription = stringResource(R.string.close),
                colorFilter = ColorFilter.tint(Color(0xB3FFFFFF)),
                modifier = Modifier.size(18.dp),
            )
        }
    }

    /** 更多抽屉格：图标 + 名称 + 当前值，整格 ≥56dp 高 */
    @Composable
    private fun MoreCell(
        iconRes: Int,
        label: String,
        valueText: String?,
        modifier: Modifier = Modifier,
        tint: Color = PulseColors.TextPrimary,
        alpha: Float = 1f,
        onClick: () -> Unit,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = modifier
                .heightIn(min = 56.dp)
                .alpha(alpha)
                .clip(RoundedCornerShape(8.dp))
                .clickable { onClick() }
                .semantics { contentDescription = label }
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Image(
                painter = painterResource(iconRes),
                contentDescription = null,
                colorFilter = ColorFilter.tint(tint),
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.padding(start = 10.dp)) {
                Text(
                    text = label,
                    color = PulseColors.TextPrimary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!valueText.isNullOrBlank()) {
                    Text(
                        text = valueText,
                        color = PulseColors.Accent,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
        }
    }

    /** 胶囊按钮（bg_player_pill 等价物）。 */
    @Composable
    private fun PillButton(
        text: String,
        textColor: Color,
        height: Dp,
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        alpha: Float = 1f,
        onClick: () -> Unit,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .height(height)
                .alpha(if (enabled) alpha else 0.5f)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0x26C8803C))
                .border(1.dp, Color(0x66C8803C), RoundedCornerShape(999.dp))
                .clickable(enabled = enabled) { onClick() }
        ) {
            Text(
                text = text,
                color = textColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }

    /** 圆形半透明黑底纯图标按钮（bg_player_btn 等价物）。 */
    @Composable
    private fun PlayerIconButton(
        iconRes: Int,
        cd: String,
        size: Dp,
        iconSize: Dp,
        tint: Color = PulseColors.TextPrimary,
        alpha: Float = 1f,
        onClick: () -> Unit,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .alpha(alpha)
                .clip(CircleShape)
                .background(Color(0x59000000))
                .clickable { onClick() }
        ) {
            Image(
                painter = painterResource(iconRes),
                contentDescription = cd,
                colorFilter = ColorFilter.tint(tint),
                modifier = Modifier.size(iconSize),
            )
        }
    }

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_SERVER_ID = "extra_server_id"
        const val EXTRA_URIS = "extra_playlist_uris"
        const val EXTRA_TITLES = "extra_playlist_titles"
        const val EXTRA_SERVER_IDS = "extra_playlist_server_ids"
        const val EXTRA_INDEX = "extra_playlist_index"
        const val EXTRA_START_MS = "extra_start_ms"
        private const val EXTERNAL_SUB_ID = "pulse-external-subtitle"

        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_CHANNEL_ID = "pulse_playback"

        private val LEGACY_TIME_IDS = setOf(
            "exo_progress", "exo_time", "exo_position", "exo_duration", "exo_rew", "exo_ffwd"
        )
        private const val SEEK_DRAG_FACTOR = 300f
        private const val DEFAULT_SPEED = 1.0f
        private const val PROGRESS_SAVE_INTERVAL = 5_000L
        private const val SPEED_COLUMNS = 5
    }
}
