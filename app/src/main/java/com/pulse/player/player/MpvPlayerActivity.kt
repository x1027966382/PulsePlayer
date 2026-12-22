package com.pulse.player.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.input.pointer.pointerInput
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
import com.pulse.player.R
import com.pulse.player.data.DebugLog
import com.pulse.player.data.PlaybackStore
import com.pulse.player.data.ServerStore
import com.pulse.player.data.SettingsStore
import com.pulse.player.net.CastProxyServer
import com.pulse.player.net.DlnaControl
import com.pulse.player.net.DlnaDiscovery
import com.pulse.player.net.Renderer
import com.pulse.player.playback.MpvDataStreamProvider
import com.pulse.player.ui.theme.PulseColors
import com.pulse.player.ui.theme.PulseTheme
import com.pulse.player.util.TextFormat
import dev.jdtech.mpv.MPVLib
import dev.jdtech.mpv.registerStreamProtocol
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * libmpv 软解兜底播放页：Media3 硬解链路进不去时进入
 * （VP6F/Sorenson/RMVB/WMV、HEVC-FLV 等容器/编码不支持）。
 *
 * 功能与主播放页对齐：列表/上下首/循环/倍速/快进快退/字幕（外挂+内嵌轨）/
 * 音轨/比例/锁定/小窗/旋转/AB 循环/睡眠/播放信息/DLNA 投屏。
 * 数据走自定义流协议 pulse://，复用 SchemeDispatchDataSource 认证与 Range。
 *
 * Compose 版（阶段3）：AndroidView 包裸 SurfaceView（不 setZOrderOnTop，
 * 控制层是窗口内普通 Compose 层叠在 surface 洞上方，与旧 FrameLayout 同理）；
 * SurfaceHolder.Callback 原样保留：surfaceCreated attach、surfaceChanged
 * 通知 android-surface-size、surfaceDestroyed 同步 detach。mpv 实例仍由
 * Activity 持有，onCreate 创建、onDestroy 按旧顺序销毁，业务逻辑不动。
 */
class MpvPlayerActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var settings: SettingsStore
    private lateinit var serverStore: ServerStore
    private lateinit var playbackStore: PlaybackStore
    private var mpv: MPVLib? = null
    private var provider: MpvDataStreamProvider? = null
    private var surfaceView: SurfaceView? = null
    private var surfaceReady = false
    private var fileLoaded = false
    private var seeking = false
    private var immersive = true // 默认沉浸式全屏，横竖屏一致
    private var speedIndex = 1
    private val speeds = doubleArrayOf(0.5, 1.0, 1.25, 1.5, 2.0)
    private val handler = Handler(Looper.getMainLooper())

    private var playlistUris: List<String> = emptyList()
    private var playlistTitles: List<String> = emptyList()
    private var playlistServers: List<String> = emptyList()
    private var videoUri = ""
    private var videoTitle = ""
    private var serverId: String? = null

    private var resizeMode = 0 // 0 适应 1 填充 2 拉伸
    private var sleepMinutes = 0
    private var sleepDeadlineMs = 0L
    private var abA = -1.0
    private var abB = -1.0
    private var endedHandled = false
    private var castControl: DlnaControl? = null
    private var castProxy: CastProxyServer? = null

    // ---- UI 状态（旧版 View 可见性/文案/图标的等价物）----
    private var playlistIndex by mutableIntStateOf(0)
    private var screenLocked by mutableStateOf(false)
    private var controlsShown by mutableStateOf(true)
    private var playlistOpen by mutableStateOf(false)
    private var moreOpen by mutableStateOf(false)
    private var indicatorText by mutableStateOf<String?>(null)
    private var repeatMode by mutableIntStateOf(0)
    private var speedValue by mutableDoubleStateOf(1.0)
    private var abLoop by mutableStateOf(false)
    private var abStatusText by mutableStateOf("")
    private var resizeValueText by mutableStateOf("")
    private var sleepValueText by mutableStateOf("")
    private var audioValueText by mutableStateOf("")
    private var subtitleValueText by mutableStateOf("")

    /**
     * 进度轮询状态单独隔离：只有进度行读 position/duration、播放键读 paused，
     * 500ms tick 只重组这两处，不牵动顶栏/面板/快捷行。
     */
    private class MpvProgressState {
        var positionSec by mutableDoubleStateOf(0.0)
        var durationSec by mutableDoubleStateOf(0.0)
        var paused by mutableStateOf(false)
        var dragFraction by mutableStateOf<Float?>(null)
    }

    private val progress = MpvProgressState()

    private val subtitlePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            mpv?.command(arrayOf("sub-add", uri.toString(), "select"))
            showIndicator("字幕已加载")
            subtitleValueText = "外挂"
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SettingsStore(this)
        serverStore = ServerStore(this)
        playbackStore = PlaybackStore(this)
        if (settings.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        playlistUris = intent.getStringArrayListExtra(EXTRA_URIS).orEmpty()
        playlistTitles = intent.getStringArrayListExtra(EXTRA_TITLES).orEmpty()
        playlistServers = intent.getStringArrayListExtra(EXTRA_SERVER_IDS).orEmpty()
        playlistIndex = intent.getIntExtra(EXTRA_INDEX, 0)
        if (playlistUris.isEmpty()) {
            val uri = intent.getStringExtra(EXTRA_URI).orEmpty()
            if (uri.isBlank()) { finish(); return }
            playlistUris = listOf(uri)
            playlistTitles = listOf(intent.getStringExtra(EXTRA_TITLE).orEmpty())
            playlistServers = listOf(intent.getStringExtra(EXTRA_SERVER_ID).orEmpty())
            playlistIndex = 0
        }
        playlistIndex = playlistIndex.coerceIn(0, playlistUris.lastIndex)
        applyPlaylistFields()
        // 旧版布局默认值 / updateRepeatButton 的初始同步
        repeatMode = settings.repeatMode
        resizeValueText = getString(R.string.resize_fit)
        sleepValueText = getString(R.string.sleep_off)
        audioValueText = getString(R.string.track_auto)
        subtitleValueText = getString(R.string.subtitle_off)

        // mpv 先于 setContent 创建：SurfaceView 在组合时注册 callback，
        // surfaceCreated 回调进来时实例必须已存在（旧版顺序同理）。
        val server = serverId?.let { serverStore.find(it) }
        val instance = MPVLib.create(this)
        if (instance == null) {
            Toast.makeText(this, "软解引擎初始化失败", Toast.LENGTH_LONG).show()
            DebugLog.log("MPV", "MPVLib.create 返回 null（ABI 不支持？）")
            finish()
            return
        }
        mpv = instance
        instance.setOptionString("vo", "gpu")
        instance.setOptionString("gpu-context", "android")
        instance.setOptionString("hwdec", "no") // 兜底页就是软解，不再试硬解
        instance.setOptionString("ao", "audiotrack")
        instance.setOptionString("cache", "yes")
        instance.setOptionString("demuxer-max-bytes", "64MiB")
        instance.setOptionString("demuxer-max-back-bytes", "16MiB")
        instance.setOptionString("keepaspect", "yes")
        val prov = MpvDataStreamProvider(this, server, Uri.parse(videoUri))
        provider = prov
        instance.registerStreamProtocol("pulse", prov)
        instance.init()
        DebugLog.log("MPV", "软解兜底启动：$videoTitle")

        setContent {
            PulseTheme {
                MpvScreen()
            }
        }
        ImmersiveFullscreen.apply(this, window.decorView, true)
        scheduleHideControls()
        handler.postDelayed(tick, 500L)
    }

    private fun applyPlaylistFields() {
        val i = playlistIndex.coerceIn(0, playlistUris.lastIndex)
        videoUri = playlistUris[i]
        videoTitle = playlistTitles.getOrElse(i) { "未命名" }.ifBlank { "未命名" }
        serverId = playlistServers.getOrNull(i)?.takeIf { it.isNotBlank() }
        // 标题/kicker 由组合按 playlistIndex 派生，不再单独写 View
    }

    // ------------------------------------------------------------ 列表/切歌

    private fun step(delta: Int) {
        val target = playlistIndex + delta
        if (target !in playlistUris.indices) {
            Toast.makeText(this, if (delta < 0) "已经是第一个" else "已经是最后一个", Toast.LENGTH_SHORT).show()
            return
        }
        playAt(target)
    }

    private fun playAt(index: Int) {
        if (index !in playlistUris.indices) return
        persistProgress()
        playlistIndex = index
        applyPlaylistFields()
        closePanels()
        abA = -1.0; abB = -1.0; abLoop = false
        mpv?.command(arrayOf("set", "ab-loop-a", "no"))
        mpv?.command(arrayOf("set", "ab-loop-b", "no"))
        updateAbStatus()
        endedHandled = false
        val prov = provider ?: return
        prov.server = serverId?.let { serverStore.find(it) }
        prov.uri = Uri.parse(videoUri)
        mpv?.command(arrayOf("loadfile", "pulse://media"))
        mpv?.setPropertyBoolean("pause", false)
        showIndicator("${playlistIndex + 1}/${playlistUris.size} · $videoTitle")
        DebugLog.log("MPV", "软解切歌：$videoTitle")
    }

    private fun togglePlaylistPanel() {
        if (playlistOpen) { closePanels(); return }
        closePanels()
        playlistOpen = true
        cancelHideControls()
    }

    private fun toggleMorePanel() {
        if (moreOpen) { closePanels(); return }
        closePanels()
        moreOpen = true
        cancelHideControls()
    }

    private fun panelsOpen(): Boolean = playlistOpen || moreOpen

    private fun closePanels() {
        playlistOpen = false
        moreOpen = false
        scheduleHideControls()
    }

    // ------------------------------------------------------------ 播放控制

    private fun togglePlayPause() {
        val instance = mpv ?: return
        val paused = instance.getPropertyBoolean("pause") ?: false
        instance.setPropertyBoolean("pause", !paused)
        progress.paused = !paused
    }

    private fun cycleSpeed() {
        speedIndex = (speedIndex + 1) % speeds.size
        val speed = speeds[speedIndex]
        mpv?.setPropertyDouble("speed", speed)
        speedValue = speed
        showIndicator("${speed}x")
    }

    private fun seekBy(deltaSec: Double) {
        mpv?.command(arrayOf("seek", deltaSec.toString(), "relative"))
        showIndicator(if (deltaSec < 0) "-10s" else "+10s")
    }

    private fun cycleRepeat() {
        settings.repeatMode = (settings.repeatMode + 1) % 4
        repeatMode = settings.repeatMode
        showIndicator(
            getString(
                when (settings.repeatMode) {
                    1 -> R.string.repeat_all
                    2 -> R.string.repeat_one
                    3 -> R.string.repeat_shuffle
                    else -> R.string.repeat_off
                }
            )
        )
    }

    private fun onPlaybackEnded() {
        if (endedHandled) return
        endedHandled = true
        playbackStore.saveProgress(videoUri, videoTitle, serverId, 0L, durationMs())
        val hasList = playlistUris.size > 1
        if (!hasList) {
            if (settings.autoFinishOnEnd) finish()
            return
        }
        if (!settings.autoPlayNext && settings.repeatMode == 0) {
            if (settings.autoFinishOnEnd) finish()
            return
        }
        when (settings.repeatMode) {
            2 -> { mpv?.command(arrayOf("seek", "0", "absolute")); mpv?.setPropertyBoolean("pause", false); endedHandled = false }
            1 -> playAt(if (playlistIndex < playlistUris.lastIndex) playlistIndex + 1 else 0)
            3 -> {
                val others = playlistUris.indices.filter { it != playlistIndex }
                if (others.isNotEmpty()) playAt(others.random(Random)) else endedHandled = false
            }
            else -> {
                if (playlistIndex < playlistUris.lastIndex) playAt(playlistIndex + 1)
                else if (settings.autoFinishOnEnd) finish()
            }
        }
    }

    private fun durationMs(): Long =
        ((mpv?.getPropertyDouble("duration") ?: 0.0) * 1000).toLong()

    private fun persistProgress() {
        val pos = ((mpv?.getPropertyDouble("time-pos") ?: 0.0) * 1000).toLong()
        if (pos > 3_000) playbackStore.saveProgress(videoUri, videoTitle, serverId, pos, durationMs())
    }

    // ------------------------------------------------------------ 更多面板功能

    private fun cycleResize() {
        resizeMode = (resizeMode + 1) % 3
        val instance = mpv ?: return
        when (resizeMode) {
            0 -> { // 适应：完整画面不裁切
                instance.setPropertyString("keepaspect", "yes")
                instance.setPropertyDouble("panscan", 0.0)
                resizeValueText = getString(R.string.resize_fit)
            }
            1 -> { // 填充：裁切填满
                instance.setPropertyString("keepaspect", "yes")
                instance.setPropertyDouble("panscan", 1.0)
                resizeValueText = getString(R.string.resize_zoom)
            }
            else -> { // 拉伸
                instance.setPropertyString("keepaspect", "no")
                instance.setPropertyDouble("panscan", 0.0)
                resizeValueText = getString(R.string.resize_fill)
            }
        }
        showIndicator(resizeValueText)
    }

    private fun cycleSleep() {
        val options = intArrayOf(0, 15, 30, 45, 60, 90)
        val idx = options.indexOf(sleepMinutes)
        sleepMinutes = options[(idx + 1) % options.size]
        sleepDeadlineMs = if (sleepMinutes > 0) System.currentTimeMillis() + sleepMinutes * 60_000L else 0L
        sleepValueText =
            if (sleepMinutes > 0) "${sleepMinutes}分" else getString(R.string.sleep_off)
        showIndicator(sleepValueText)
    }

    /** 音轨/字幕轨循环切换（mpv aid/sid 在 auto 与各轨之间轮换） */
    private fun cycleTrack(prop: String, label: String) {
        val instance = mpv ?: return
        val count = instance.getPropertyLong("track-list/count")?.toInt() ?: 0
        val type = if (prop == "aid") "audio" else "sub"
        val ids = mutableListOf<Long>()
        for (i in 0 until count) {
            if (instance.getPropertyString("track-list/$i/type") == type) {
                instance.getPropertyLong("track-list/$i/id")?.let { ids += it }
            }
        }
        if (ids.isEmpty()) {
            showIndicator("无$label")
            return
        }
        val current = instance.getPropertyLong(prop) ?: -1L
        val nextIdx = ids.indexOf(current) + 1
        if (nextIdx >= ids.size) {
            instance.command(arrayOf("set", prop, "no"))
            showIndicator("$label 关闭")
            if (prop == "sid") subtitleValueText = getString(R.string.subtitle_off)
            if (prop == "aid") audioValueText = "关"
        } else {
            instance.setPropertyInt(prop, ids[nextIdx].toInt())
            showIndicator("$label ${ids[nextIdx]}")
            if (prop == "sid") subtitleValueText = "轨${ids[nextIdx]}"
            if (prop == "aid") audioValueText = "轨${ids[nextIdx]}"
        }
    }

    private fun pickSubtitle() {
        runCatching { subtitlePicker.launch(arrayOf("application/x-subrip", "text/*", "*/*")) }
            .onFailure { Toast.makeText(this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show() }
    }

    private fun toggleAbLoop() {
        abLoop = !abLoop
        if (!abLoop) {
            mpv?.command(arrayOf("set", "ab-loop-a", "no"))
            mpv?.command(arrayOf("set", "ab-loop-b", "no"))
            abA = -1.0; abB = -1.0
        }
        updateAbStatus()
        showIndicator(if (abLoop) "AB 循环开" else "AB 循环关")
    }

    private fun updateAbStatus() {
        abStatusText = when {
            abA < 0 && abB < 0 -> ""
            else -> "A ${if (abA >= 0) formatTime(abA) else "--"} · B ${if (abB >= 0) formatTime(abB) else "--"}"
        }
    }

    private fun showStats() {
        val instance = mpv ?: return
        val w = instance.getPropertyLong("width") ?: 0
        val h = instance.getPropertyLong("height") ?: 0
        val codec = instance.getPropertyString("video-codec") ?: "-"
        val fps = instance.getPropertyDouble("container-fps") ?: 0.0
        val msg = "分辨率 $w×$h\n编码 $codec\n帧率 ${"%.2f".format(fps)}\n" +
            "时长 ${formatTime(instance.getPropertyDouble("duration") ?: 0.0)}\n模式 软解 (libmpv)"
        AlertDialog.Builder(this)
            .setTitle(R.string.video_info)
            .setMessage(msg)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ------------------------------------------------------------ 投屏

    private fun openCast() {
        if (screenLocked) return
        showIndicator("搜索投屏设备…")
        thread(name = "mpv-cast-discover") {
            val devices = runCatching { DlnaDiscovery.discover() }.getOrDefault(emptyList())
            runOnUiThread {
                if (devices.isEmpty()) {
                    Toast.makeText(this, "未发现投屏设备", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                AlertDialog.Builder(this)
                    .setTitle(R.string.cast_title)
                    .setItems(devices.map { it.name.ifBlank { it.ip } }.toTypedArray()) { _, which ->
                        startCast(devices[which])
                    }
                    .show()
            }
        }
    }

    private fun startCast(renderer: Renderer) {
        mpv?.setPropertyBoolean("pause", true)
        val scheme = Uri.parse(videoUri).scheme?.lowercase().orEmpty()
        val useProxy = scheme != "http" && scheme != "https"
        val castUrl = if (useProxy) {
            castProxy?.stop()
            val proxy = CastProxyServer(this, serverId?.let { serverStore.find(it) }, videoUri)
            proxy.start()
            castProxy = proxy
            proxy.baseUrl
        } else {
            castProxy?.stop(); castProxy = null; videoUri
        }
        thread(name = "mpv-cast-push") {
            val control = DlnaControl(renderer)
            val ok = control.setUri(castUrl, videoTitle, TextFormat.mimeOfUri(videoUri, "video/mp4"))
            if (ok) control.play()
            castControl = control
            runOnUiThread {
                showIndicator(getString(R.string.cast_connecting, renderer.name))
                if (!ok) Toast.makeText(this, getString(R.string.cast_failed, "SetAVTransportURI"), Toast.LENGTH_LONG).show()
            }
            DebugLog.log("DLNA", "软解页推送到 ${renderer.name}（${renderer.ip}）ok=$ok")
        }
    }

    // ------------------------------------------------------------ 锁定/小窗/旋转

    private fun setLocked(value: Boolean) {
        screenLocked = value
        if (value) {
            cancelHideControls()
            controlsShown = false
            closePanels()
        } else {
            showControls()
        }
    }

    // ------------------------------------------------------------ 控制浮层 / 全屏

    private val hideControlsRunnable = Runnable { if (!screenLocked && !panelsOpen() && !seeking) hideControls() }

    private fun scheduleHideControls() {
        cancelHideControls()
        if (controlsShown && !screenLocked && !panelsOpen()) {
            handler.postDelayed(hideControlsRunnable, 3500L)
        }
    }

    private fun cancelHideControls() = handler.removeCallbacks(hideControlsRunnable)

    private fun showControls() {
        controlsShown = true
        scheduleHideControls()
    }

    private fun hideControls() {
        controlsShown = false
        cancelHideControls()
    }

    /** 任意触摸都重置自动隐藏计时（拖进度/开面板时除外，由各自逻辑接管）。 */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && controlsShown) scheduleHideControls()
        return super.dispatchTouchEvent(ev)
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
        if (hasFocus && immersive) ImmersiveFullscreen.apply(this, window.decorView, true)
    }

    override fun onPictureInPictureModeChanged(isInPiP: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPiP, newConfig)
        if (isInPiP) {
            closePanels()
            hideControls()
        } else if (!screenLocked) {
            showControls()
        }
    }

    private fun enterPip() {
        val w = mpv?.getPropertyLong("width")?.toInt()?.takeIf { it > 0 } ?: 16
        val h = mpv?.getPropertyLong("height")?.toInt()?.takeIf { it > 0 } ?: 9
        runCatching {
            enterPictureInPictureMode(
                PictureInPictureParams.Builder().setAspectRatio(Rational(w, h)).build()
            )
        }.onFailure { Toast.makeText(this, "小窗不可用", Toast.LENGTH_SHORT).show() }
    }

    private fun toggleOrientation() {
        requestedOrientation =
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
    }

    // ------------------------------------------------------------ Surface
    // 横竖屏均全屏：surface 占满整个屏幕，画面由 mpv keepaspect 按宽高比
    // 完整适配居中；控制区浮层叠加自动隐藏。尺寸变化走 surfaceChanged 通知。
    // onConfigurationChanged 不再需要手动改布局：Compose 布局自适应，
    // surface 尺寸变化由回调通知 mpv。

    override fun surfaceCreated(holder: SurfaceHolder) {
        val instance = mpv ?: return
        instance.attachSurface(holder.surface)
        surfaceReady = true
        if (!fileLoaded) {
            fileLoaded = true
            instance.command(arrayOf("loadfile", "pulse://media"))
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        // 关键：surface 尺寸变了必须通知 mpv，否则视口停留在初始全屏尺寸，画面拉伸/裁切
        if (width > 0 && height > 0) {
            mpv?.setPropertyString("android-surface-size", "${width}x${height}")
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        mpv?.detachSurface()
    }

    // ------------------------------------------------------------ 进度/状态

    private fun updateProgress() {
        val instance = mpv ?: return
        if (!surfaceReady) return
        val position = instance.getPropertyDouble("time-pos") ?: 0.0
        val duration = instance.getPropertyDouble("duration") ?: 0.0
        val paused = instance.getPropertyBoolean("pause") ?: false
        val eof = instance.getPropertyBoolean("eof-reached") ?: false
        progress.paused = paused
        progress.positionSec = position
        progress.durationSec = duration
        if (sleepDeadlineMs > 0 && System.currentTimeMillis() >= sleepDeadlineMs) {
            sleepDeadlineMs = 0L
            sleepMinutes = 0
            sleepValueText = getString(R.string.sleep_off)
            instance.setPropertyBoolean("pause", true)
            showIndicator(getString(R.string.sleep_done))
        }
        if (eof || (duration > 0 && position >= duration - 0.5 && paused)) onPlaybackEnded()
    }

    private var indicatorRunnable: Runnable? = null
    private fun showIndicator(text: String) {
        indicatorText = text
        indicatorRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable { indicatorText = null }
        indicatorRunnable = r
        handler.postDelayed(r, 1400L)
    }

    private fun formatTime(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0)
        return if (total >= 3600) "%d:%02d:%02d".format(total / 3600, total % 3600 / 60, total % 60)
        else "%d:%02d".format(total / 60, total % 60)
    }

    override fun onPause() {
        super.onPause()
        persistProgress()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        cancelHideControls()
        indicatorRunnable?.let { handler.removeCallbacks(it) }
        runCatching { surfaceView?.holder?.removeCallback(this) }
        castControl?.stop()
        castProxy?.stop()
        mpv?.let { instance ->
            runCatching { instance.command(arrayOf("stop")) }
            runCatching { instance.destroy() }
        }
        mpv = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ Compose UI
    // 纯黑 + 铜色，纯图标复用 ic_*.xml；尺寸/颜色对齐旧 activity_mpv_player.xml
    // 与 bg_player_* / bg_scrim_* drawable。

    @Composable
    private fun MpvScreen() {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            // 裸 SurfaceView：不 setZOrderOnTop，mpv 直接渲染到 surface；
            // callback 注册在 factory，移除在 onDestroy（与旧版顺序一致）。
            AndroidView(
                factory = { context ->
                    SurfaceView(context).also { view ->
                        surfaceView = view
                        view.holder.addCallback(this@MpvPlayerActivity)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            // 点画面切换控制浮层显隐（与主播放页一致），显示后自动隐藏。
            // 透明层在 surface 上、控制层下：按钮/面板先吃触摸，空白处落到这里。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onTap = {
                            if (!screenLocked && !panelsOpen()) {
                                if (controlsShown) hideControls() else showControls()
                            }
                        })
                    }
            )
            if (controlsShown && !screenLocked) {
                // 顶/底渐变遮罩（bg_scrim_top / bg_scrim_bottom）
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
                TopBar(modifier = Modifier.align(Alignment.TopCenter))
                Controls(modifier = Modifier.align(Alignment.BottomCenter))
            }
            if (panelsOpen()) {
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
            if (playlistOpen) {
                PlaylistPanel(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 64.dp, end = 12.dp, bottom = 12.dp)
                        .width(300.dp)
                        .fillMaxHeight()
                )
            }
            if (moreOpen) {
                MorePanel(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 64.dp, end = 12.dp)
                        .width(300.dp)
                )
            }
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
            if (screenLocked) {
                LockOverlay()
            }
        }
    }

    @Composable
    private fun TopBar(modifier: Modifier = Modifier) {
        val shadow = TextStyle(
            shadow = Shadow(Color(0x99000000), Offset(0f, 1f), 6f)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = modifier
                .fillMaxWidth()
                // 刘海屏上把顶栏往下让一点，别压在摄像头下面（旧 applyCutoutPadding）
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(start = 10.dp, top = 10.dp, end = 12.dp)
        ) {
            PlayerIconButton(
                iconRes = R.drawable.ic_back,
                cdRes = R.string.cd_back,
                size = 40.dp,
                iconSize = 22.dp,
            ) { finish() }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp)
            ) {
                Text(
                    text = videoTitle,
                    color = PulseColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = shadow,
                )
                Text(
                    text = if (playlistUris.size > 1) {
                        "软解 · ${playlistIndex + 1}/${playlistUris.size}"
                    } else {
                        "软解"
                    },
                    color = Color(0xB3FFFFFF),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = shadow,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            PlayerIconButton(
                iconRes = R.drawable.ic_cast,
                cdRes = R.string.cd_cast,
                size = 40.dp,
                iconSize = 22.dp,
            ) { openCast() }
            Spacer(modifier = Modifier.width(4.dp))
            PlayerIconButton(
                iconRes = R.drawable.ic_more,
                cdRes = R.string.cd_more,
                size = 40.dp,
                iconSize = 20.dp,
            ) { toggleMorePanel() }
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
            // 播放控制：列表 / 上首 / 播放暂停 / 下首 / 倍速
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 10.dp)
            ) {
                PlayerIconButton(
                    iconRes = R.drawable.ic_playlist,
                    cdRes = R.string.cd_playlist,
                    size = 44.dp,
                    iconSize = 24.dp,
                ) { togglePlaylistPanel() }
                Spacer(modifier = Modifier.width(14.dp))
                PlayerIconButton(
                    iconRes = R.drawable.ic_prev,
                    cdRes = R.string.cd_prev,
                    size = 48.dp,
                    iconSize = 26.dp,
                    alpha = if (playlistIndex > 0) 1f else 0.35f,
                ) { step(-1) }
                Spacer(modifier = Modifier.width(14.dp))
                PlayPauseButton()
                Spacer(modifier = Modifier.width(14.dp))
                PlayerIconButton(
                    iconRes = R.drawable.ic_next,
                    cdRes = R.string.cd_next,
                    size = 48.dp,
                    iconSize = 26.dp,
                    alpha = if (playlistIndex < playlistUris.lastIndex) 1f else 0.35f,
                ) { step(1) }
                Spacer(modifier = Modifier.width(14.dp))
                PlayerIconButton(
                    iconRes = R.drawable.ic_speed,
                    cdRes = R.string.cd_speed,
                    size = 44.dp,
                    iconSize = 24.dp,
                    tint = if (speedValue != 1.0) PulseColors.Accent else PulseColors.TextPrimary,
                ) { cycleSpeed() }
            }
            // 图标快捷行：字幕 / 循环 / 锁定 / 小窗 / 全屏(长按旋转)，可横滑
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(top = 10.dp)
                    .horizontalScroll(rememberScrollState())
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x14FFFFFF))
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                PlayerIconButton(
                    iconRes = R.drawable.ic_subtitle,
                    cdRes = R.string.subtitle_pick,
                    size = 38.dp,
                    iconSize = 20.dp,
                ) { pickSubtitle() }
                Spacer(modifier = Modifier.width(6.dp))
                PlayerIconButton(
                    iconRes = when (repeatMode) {
                        2 -> R.drawable.ic_repeat_one
                        3 -> R.drawable.ic_shuffle
                        else -> R.drawable.ic_repeat
                    },
                    cdRes = R.string.setting_repeat,
                    size = 38.dp,
                    iconSize = 20.dp,
                    tint = if (repeatMode != 0) PulseColors.Accent else PulseColors.TextPrimary,
                    alpha = if (repeatMode != 0) 1f else 0.75f,
                ) { cycleRepeat() }
                Spacer(modifier = Modifier.width(6.dp))
                PlayerIconButton(
                    iconRes = R.drawable.ic_unlock,
                    cdRes = R.string.lock_screen,
                    size = 38.dp,
                    iconSize = 18.dp,
                ) { setLocked(true) }
                Spacer(modifier = Modifier.width(6.dp))
                PlayerIconButton(
                    iconRes = R.drawable.ic_pip,
                    cdRes = R.string.pip_enter,
                    size = 38.dp,
                    iconSize = 18.dp,
                ) { enterPip() }
                Spacer(modifier = Modifier.width(6.dp))
                // 全屏键：点按切换沉浸式全屏（竖屏也生效）；长按旋转横竖屏
                PlayerIconButton(
                    iconRes = R.drawable.ic_fullscreen,
                    cdRes = R.string.cd_fullscreen,
                    size = 38.dp,
                    iconSize = 20.dp,
                    onLongClick = {
                        toggleOrientation()
                        showIndicator(
                            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                                "已转到竖屏" else "已转到横屏"
                        )
                    },
                ) { toggleFullscreen() }
            }
        }
    }

    /** 只读 progress.paused，tick 变化时不牵动整行控制按钮。 */
    @Composable
    private fun PlayPauseButton() {
        PlayerIconButton(
            iconRes = if (progress.paused) R.drawable.ic_play else R.drawable.ic_pause,
            cdRes = R.string.cd_play_pause,
            size = 60.dp,
            iconSize = 30.dp,
        ) { togglePlayPause() }
    }

    /**
     * 进度行：唯一读 progress.positionSec/durationSec 的地方，
     * 500ms 轮询只重组这一行。拖动时用 dragFraction，松手才 seek
     * （与旧 SeekBar onStopTrackingTouch 一致）。
     */
    @Composable
    private fun SeekRow() {
        val duration = progress.durationSec
        val fraction = progress.dragFraction
            ?: if (duration > 0) (progress.positionSec / duration).toFloat().coerceIn(0f, 1f) else 0f
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Text(
                text = formatTime(progress.positionSec),
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.widthIn(min = 44.dp),
            )
            Slider(
                value = fraction,
                onValueChange = { value ->
                    seeking = true
                    cancelHideControls()
                    progress.dragFraction = value
                },
                onValueChangeFinished = {
                    seeking = false
                    scheduleHideControls()
                    val target = progress.dragFraction
                    progress.dragFraction = null
                    val dur = progress.durationSec
                    if (dur > 0 && target != null) {
                        mpv?.command(arrayOf("seek", (dur * target).toString(), "absolute"))
                    }
                },
                colors = SliderDefaults.colors(
                    thumbColor = PulseColors.TextPrimary,
                    activeTrackColor = PulseColors.Accent,
                    inactiveTrackColor = Color(0x59FFFFFF),
                ),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp),
            )
            Text(
                text = if (duration > 0) formatTime(duration) else "--:--",
                color = Color(0xCCFFFFFF),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 44.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            PlayerIconButton(
                iconRes = R.drawable.ic_replay10,
                cdRes = R.string.cd_seek_back,
                size = 34.dp,
                iconSize = 20.dp,
            ) { seekBy(-10.0) }
            Spacer(modifier = Modifier.width(4.dp))
            PlayerIconButton(
                iconRes = R.drawable.ic_forward10,
                cdRes = R.string.cd_seek_forward,
                size = 34.dp,
                iconSize = 20.dp,
            ) { seekBy(10.0) }
        }
    }

    @Composable
    private fun PlaylistPanel(modifier: Modifier = Modifier) {
        Column(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xF20D0D0D))
                .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(12.dp))
                .padding(start = 14.dp, top = 10.dp, end = 14.dp, bottom = 14.dp)
        ) {
            PanelHandle()
            Text(
                text = stringResource(R.string.playlist_title),
                color = PulseColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(
                    R.string.playlist_count, playlistUris.size, playlistIndex + 1
                ),
                color = Color(0xB3FFFFFF),
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(top = 10.dp)
            ) {
                itemsIndexed(playlistUris) { index, _ ->
                    val current = index == playlistIndex
                    Text(
                        text = "%02d  %s".format(
                            index + 1, playlistTitles.getOrElse(index) { "未命名" }
                        ),
                        color = if (current) PulseColors.Accent else Color.White,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (current) Color(0x1AC8803C) else Color.Transparent
                            )
                            .clickable {
                                if (index != playlistIndex) playAt(index) else closePanels()
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                    )
                }
            }
        }
    }

    @Composable
    private fun MorePanel(modifier: Modifier = Modifier) {
        Column(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xF20D0D0D))
                .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(12.dp))
                .padding(start = 14.dp, top = 10.dp, end = 14.dp, bottom = 12.dp)
        ) {
            PanelHandle()
            // 图标网格：信息/AB/比例/睡眠
            Row(modifier = Modifier.fillMaxWidth()) {
                MoreCell(
                    iconRes = R.drawable.ic_stats,
                    cdRes = R.string.video_info,
                    valueText = null,
                    modifier = Modifier.weight(1f),
                ) { showStats() }
                MoreCell(
                    iconRes = R.drawable.ic_ab,
                    cdRes = R.string.ab_loop,
                    valueText = null,
                    tint = if (abLoop) PulseColors.Accent else PulseColors.TextPrimary,
                    modifier = Modifier.weight(1f),
                ) { toggleAbLoop() }
                MoreCell(
                    iconRes = R.drawable.ic_resize,
                    cdRes = R.string.row_resize,
                    valueText = resizeValueText,
                    modifier = Modifier.weight(1f),
                ) { cycleResize() }
                MoreCell(
                    iconRes = R.drawable.ic_sleep,
                    cdRes = R.string.row_sleep,
                    valueText = sleepValueText,
                    modifier = Modifier.weight(1f),
                ) { cycleSleep() }
            }
            // 音轨/字幕轨（后两格留空，与旧布局一致）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
            ) {
                MoreCell(
                    iconRes = R.drawable.ic_audio_track,
                    cdRes = R.string.row_audio,
                    valueText = audioValueText,
                    modifier = Modifier.weight(1f),
                ) { cycleTrack("aid", "音轨") }
                MoreCell(
                    iconRes = R.drawable.ic_subtitle,
                    cdRes = R.string.row_subtitle,
                    valueText = subtitleValueText,
                    modifier = Modifier.weight(1f),
                ) { cycleTrack("sid", "字幕轨") }
                Spacer(modifier = Modifier.weight(1f))
                Spacer(modifier = Modifier.weight(1f))
            }
            // AB 设点
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
            ) {
                AbPill(
                    text = stringResource(R.string.ab_set_a),
                    textColor = Color.White,
                    modifier = Modifier.weight(1f),
                ) {
                    abA = mpv?.getPropertyDouble("time-pos") ?: -1.0
                    mpv?.setPropertyDouble("ab-loop-a", abA)
                    updateAbStatus()
                }
                Spacer(modifier = Modifier.width(8.dp))
                AbPill(
                    text = stringResource(R.string.ab_set_b),
                    textColor = Color.White,
                    modifier = Modifier.weight(1f),
                ) {
                    abB = mpv?.getPropertyDouble("time-pos") ?: -1.0
                    mpv?.setPropertyDouble("ab-loop-b", abB)
                    updateAbStatus()
                }
                Spacer(modifier = Modifier.width(8.dp))
                AbPill(
                    text = stringResource(R.string.ab_loop),
                    textColor = PulseColors.Accent,
                    modifier = Modifier.weight(1f),
                ) { toggleAbLoop() }
            }
            Text(
                text = abStatusText,
                color = Color(0xB3FFFFFF),
                fontSize = 10.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
            )
        }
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
    private fun MoreCell(
        iconRes: Int,
        cdRes: Int,
        valueText: String?,
        modifier: Modifier = Modifier,
        tint: Color = PulseColors.TextPrimary,
        onClick: () -> Unit,
    ) {
        val cd = stringResource(cdRes)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = modifier
                .padding(horizontal = 4.dp)
                .height(56.dp)
                .clip(RoundedCornerShape(6.dp))
                .clickable { onClick() }
                .semantics { contentDescription = cd }
        ) {
            Image(
                painter = painterResource(iconRes),
                contentDescription = null,
                colorFilter = ColorFilter.tint(tint),
                modifier = Modifier.size(22.dp),
            )
            if (valueText != null) {
                Text(
                    text = valueText,
                    color = PulseColors.Accent,
                    fontSize = 9.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }

    @Composable
    private fun AbPill(
        text: String,
        textColor: Color,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .height(36.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0x26C8803C))
                .border(1.dp, Color(0x66C8803C), RoundedCornerShape(999.dp))
                .clickable { onClick() }
        ) {
            Text(
                text = text,
                color = textColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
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

    /** 圆形半透明黑底纯图标按钮（bg_player_btn 等价物）。 */
    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun PlayerIconButton(
        iconRes: Int,
        cdRes: Int,
        size: Dp,
        iconSize: Dp,
        tint: Color = PulseColors.TextPrimary,
        alpha: Float = 1f,
        onLongClick: (() -> Unit)? = null,
        onClick: () -> Unit,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .alpha(alpha)
                .clip(CircleShape)
                .background(Color(0x59000000))
                .then(
                    if (onLongClick != null) {
                        Modifier.combinedClickable(
                            onClick = onClick,
                            onLongClick = onLongClick,
                        )
                    } else {
                        Modifier.clickable { onClick() }
                    }
                )
        ) {
            Image(
                painter = painterResource(iconRes),
                contentDescription = stringResource(cdRes),
                colorFilter = ColorFilter.tint(tint),
                modifier = Modifier.size(iconSize),
            )
        }
    }

    companion object {
        private const val EXTRA_URI = "mpv_uri"
        private const val EXTRA_TITLE = "mpv_title"
        private const val EXTRA_SERVER_ID = "mpv_server_id"
        private const val EXTRA_URIS = "mpv_playlist_uris"
        private const val EXTRA_TITLES = "mpv_playlist_titles"
        private const val EXTRA_SERVER_IDS = "mpv_playlist_server_ids"
        private const val EXTRA_INDEX = "mpv_playlist_index"

        fun intent(
            context: Context, uri: String, title: String, serverId: String?,
            uris: List<String> = emptyList(), titles: List<String> = emptyList(),
            servers: List<String> = emptyList(), index: Int = 0
        ): Intent = Intent(context, MpvPlayerActivity::class.java).apply {
            putExtra(EXTRA_URI, uri)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_SERVER_ID, serverId)
            putStringArrayListExtra(EXTRA_URIS, ArrayList(uris))
            putStringArrayListExtra(EXTRA_TITLES, ArrayList(titles))
            putStringArrayListExtra(EXTRA_SERVER_IDS, ArrayList(servers))
            putExtra(EXTRA_INDEX, index)
        }
    }
}
