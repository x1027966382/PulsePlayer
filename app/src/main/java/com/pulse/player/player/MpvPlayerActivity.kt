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
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.pulse.player.R
import com.pulse.player.data.DebugLog
import com.pulse.player.data.PlaybackStore
import com.pulse.player.data.ServerStore
import com.pulse.player.data.SettingsStore
import com.pulse.player.databinding.ActivityMpvPlayerBinding
import com.pulse.player.net.CastProxyServer
import com.pulse.player.net.DlnaControl
import com.pulse.player.net.DlnaDiscovery
import com.pulse.player.net.Renderer
import com.pulse.player.playback.MpvDataStreamProvider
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
 */
class MpvPlayerActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var binding: ActivityMpvPlayerBinding
    private lateinit var settings: SettingsStore
    private lateinit var serverStore: ServerStore
    private lateinit var playbackStore: PlaybackStore
    private var mpv: MPVLib? = null
    private var provider: MpvDataStreamProvider? = null
    private var surfaceReady = false
    private var fileLoaded = false
    private var seeking = false
    private var locked = false
    private var immersive = true // 默认沉浸式全屏，横竖屏一致
    private var controlsShown = true
    private var speedIndex = 1
    private val speeds = doubleArrayOf(0.5, 1.0, 1.25, 1.5, 2.0)
    private val handler = Handler(Looper.getMainLooper())

    private var playlistUris: List<String> = emptyList()
    private var playlistTitles: List<String> = emptyList()
    private var playlistServers: List<String> = emptyList()
    private var playlistIndex = 0
    private var videoUri = ""
    private var videoTitle = ""
    private var serverId: String? = null

    private var resizeMode = 0 // 0 适应 1 填充 2 拉伸
    private var sleepMinutes = 0
    private var sleepDeadlineMs = 0L
    private var abA = -1.0
    private var abB = -1.0
    private var abLoop = false
    private var endedHandled = false
    private var castControl: DlnaControl? = null
    private var castProxy: CastProxyServer? = null

    private val subtitlePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            mpv?.command(arrayOf("sub-add", uri.toString(), "select"))
            showIndicator("字幕已加载")
            binding.tvMpvSubtitleValue.text = "外挂"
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
        binding = ActivityMpvPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        settings = SettingsStore(this)
        serverStore = ServerStore(this)
        playbackStore = PlaybackStore(this)
        if (settings.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ImmersiveFullscreen.apply(this, binding.root, true)
        applyCutoutPadding()
        // 点画面切换控制浮层显隐（与主播放页一致），显示后自动隐藏
        binding.mpvSurface.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP && !locked && !panelsOpen()) {
                if (controlsShown) hideControls() else showControls()
            }
            true
        }
        scheduleHideControls()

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
        setupControls()
        updateRepeatButton()
        updateStepButtons()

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

        binding.mpvSurface.holder.addCallback(this)
        handler.postDelayed(tick, 500L)
    }

    private fun applyPlaylistFields() {
        val i = playlistIndex.coerceIn(0, playlistUris.lastIndex)
        videoUri = playlistUris[i]
        videoTitle = playlistTitles.getOrElse(i) { "未命名" }.ifBlank { "未命名" }
        serverId = playlistServers.getOrNull(i)?.takeIf { it.isNotBlank() }
        binding.tvMpvTitle.text = videoTitle
        binding.tvMpvKicker.text =
            if (playlistUris.size > 1) "软解 · ${i + 1}/${playlistUris.size}" else "软解"
    }

    private fun setupControls() {
        binding.btnMpvBack.setOnClickListener { finish() }
        binding.btnMpvPlayPause.setOnClickListener { togglePlayPause() }
        binding.btnMpvSpeed.setOnClickListener { cycleSpeed() }
        binding.btnMpvSeekBack.setOnClickListener { seekBy(-10.0) }
        binding.btnMpvSeekForward.setOnClickListener { seekBy(10.0) }
        binding.btnMpvPrev.setOnClickListener { step(-1) }
        binding.btnMpvNext.setOnClickListener { step(1) }
        binding.btnMpvPlaylist.setOnClickListener { togglePlaylistPanel() }
        binding.btnMpvMore.setOnClickListener { toggleMorePanel() }
        binding.btnMpvCast.setOnClickListener { openCast() }
        binding.btnMpvSubtitle.setOnClickListener { pickSubtitle() }
        binding.btnMpvRepeat.setOnClickListener { cycleRepeat() }
        binding.btnMpvLock.setOnClickListener { setLocked(true) }
        binding.btnMpvUnlock.setOnClickListener { setLocked(false) }
        binding.btnMpvPip.setOnClickListener { enterPip() }
        // 全屏键：点按切换沉浸式全屏（竖屏也生效）；长按旋转横竖屏
        binding.btnMpvRotate.setOnClickListener { toggleFullscreen() }
        binding.btnMpvRotate.setOnLongClickListener {
            toggleOrientation()
            showIndicator(
                if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                    "已转到竖屏" else "已转到横屏"
            )
            true
        }
        binding.mpvPanelsScrim.setOnClickListener { closePanels() }
        binding.btnMpvStats.setOnClickListener { showStats() }
        binding.btnMpvAb.setOnClickListener { toggleAbLoop() }
        binding.rowMpvResize.setOnClickListener { cycleResize() }
        binding.rowMpvSleep.setOnClickListener { cycleSleep() }
        binding.rowMpvAudio.setOnClickListener { cycleTrack("aid", "音轨") }
        binding.rowMpvSubtitle.setOnClickListener { cycleTrack("sid", "字幕轨") }
        binding.btnMpvSetA.setOnClickListener {
            abA = mpv?.getPropertyDouble("time-pos") ?: -1.0
            mpv?.setPropertyDouble("ab-loop-a", abA)
            updateAbStatus()
        }
        binding.btnMpvSetB.setOnClickListener {
            abB = mpv?.getPropertyDouble("time-pos") ?: -1.0
            mpv?.setPropertyDouble("ab-loop-b", abB)
            updateAbStatus()
        }
        binding.btnMpvAbLoop.setOnClickListener { toggleAbLoop() }
        binding.mpvSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
            override fun onStartTrackingTouch(seekBar: SeekBar?) { seeking = true; cancelHideControls() }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                seeking = false
                scheduleHideControls()
                val duration = mpv?.getPropertyDouble("duration") ?: return
                if (duration > 0 && seekBar != null) {
                    mpv?.command(arrayOf("seek", (duration * seekBar.progress / 1000.0).toString(), "absolute"))
                }
            }
        })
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
        lastSurfaceKey = ""
        val prov = provider ?: return
        prov.server = serverId?.let { serverStore.find(it) }
        prov.uri = Uri.parse(videoUri)
        mpv?.command(arrayOf("loadfile", "pulse://media"))
        mpv?.setPropertyBoolean("pause", false)
        updateStepButtons()
        showIndicator("${playlistIndex + 1}/${playlistUris.size} · $videoTitle")
        DebugLog.log("MPV", "软解切歌：$videoTitle")
    }

    private fun updateStepButtons() {
        binding.btnMpvPrev.alpha = if (playlistIndex > 0) 1f else 0.35f
        binding.btnMpvNext.alpha = if (playlistIndex < playlistUris.lastIndex) 1f else 0.35f
    }

    private fun togglePlaylistPanel() {
        if (binding.mpvPlaylistPanel.visibility == View.VISIBLE) { closePanels(); return }
        closePanels()
        binding.tvMpvPlaylistCount.text =
            getString(R.string.playlist_count, playlistUris.size, playlistIndex + 1)
        val rows = binding.mpvPlaylistRows
        rows.removeAllViews()
        playlistUris.forEachIndexed { index, _ ->
            val current = index == playlistIndex
            val row = TextView(this).apply {
                text = "%02d  %s".format(index + 1, playlistTitles.getOrElse(index) { "未命名" })
                textSize = 13f
                setTextColor(if (current) 0xFFC8803C.toInt() else 0xFFFFFFFF.toInt())
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(12, 18, 12, 18)
                setBackgroundResource(if (current) R.drawable.bg_playlist_selected else R.drawable.bg_playlist_normal)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 6 }
                setOnClickListener { if (index != playlistIndex) playAt(index) else closePanels() }
            }
            rows.addView(row)
        }
        binding.mpvPanelsScrim.visibility = View.VISIBLE
        binding.mpvPlaylistPanel.visibility = View.VISIBLE
        cancelHideControls()
    }

    private fun toggleMorePanel() {
        if (binding.mpvMorePanel.visibility == View.VISIBLE) { closePanels(); return }
        closePanels()
        binding.mpvPanelsScrim.visibility = View.VISIBLE
        binding.mpvMorePanel.visibility = View.VISIBLE
        cancelHideControls()
    }

    private fun panelsOpen(): Boolean =
        binding.mpvPlaylistPanel.visibility == View.VISIBLE ||
            binding.mpvMorePanel.visibility == View.VISIBLE

    private fun closePanels() {
        binding.mpvPlaylistPanel.visibility = View.GONE
        binding.mpvMorePanel.visibility = View.GONE
        binding.mpvPanelsScrim.visibility = View.GONE
        scheduleHideControls()
    }

    // ------------------------------------------------------------ 播放控制

    private fun togglePlayPause() {
        val instance = mpv ?: return
        val paused = instance.getPropertyBoolean("pause") ?: false
        instance.setPropertyBoolean("pause", !paused)
        binding.btnMpvPlayPause.setImageResource(if (paused) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun cycleSpeed() {
        speedIndex = (speedIndex + 1) % speeds.size
        val speed = speeds[speedIndex]
        mpv?.setPropertyDouble("speed", speed)
        binding.btnMpvSpeed.setColorFilter(
            if (speed != 1.0) 0xFFC8803C.toInt() else 0xFFFFFFFF.toInt()
        )
        showIndicator("${speed}x")
    }

    private fun seekBy(deltaSec: Double) {
        mpv?.command(arrayOf("seek", deltaSec.toString(), "relative"))
        showIndicator(if (deltaSec < 0) "-10s" else "+10s")
    }

    private fun cycleRepeat() {
        settings.repeatMode = (settings.repeatMode + 1) % 4
        updateRepeatButton()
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

    private fun updateRepeatButton() {
        binding.btnMpvRepeat.setImageResource(
            when (settings.repeatMode) {
                2 -> R.drawable.ic_repeat_one
                3 -> R.drawable.ic_shuffle
                else -> R.drawable.ic_repeat
            }
        )
        binding.btnMpvRepeat.setColorFilter(
            if (settings.repeatMode != 0) 0xFFC8803C.toInt() else 0xFFFFFFFF.toInt()
        )
        binding.btnMpvRepeat.alpha = if (settings.repeatMode != 0) 1f else 0.75f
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
                binding.tvMpvResizeValue.text = getString(R.string.resize_fit)
            }
            1 -> { // 填充：裁切填满
                instance.setPropertyString("keepaspect", "yes")
                instance.setPropertyDouble("panscan", 1.0)
                binding.tvMpvResizeValue.text = getString(R.string.resize_zoom)
            }
            else -> { // 拉伸
                instance.setPropertyString("keepaspect", "no")
                instance.setPropertyDouble("panscan", 0.0)
                binding.tvMpvResizeValue.text = getString(R.string.resize_fill)
            }
        }
        lastSurfaceKey = ""
        applyAdaptiveSurface(instance)
        showIndicator(binding.tvMpvResizeValue.text.toString())
    }

    private fun cycleSleep() {
        val options = intArrayOf(0, 15, 30, 45, 60, 90)
        val idx = options.indexOf(sleepMinutes)
        sleepMinutes = options[(idx + 1) % options.size]
        sleepDeadlineMs = if (sleepMinutes > 0) System.currentTimeMillis() + sleepMinutes * 60_000L else 0L
        binding.tvMpvSleepValue.text =
            if (sleepMinutes > 0) "${sleepMinutes}分" else getString(R.string.sleep_off)
        showIndicator(binding.tvMpvSleepValue.text.toString())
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
            if (prop == "sid") binding.tvMpvSubtitleValue.text = getString(R.string.subtitle_off)
            if (prop == "aid") binding.tvMpvAudioValue.text = "关"
        } else {
            instance.setPropertyInt(prop, ids[nextIdx].toInt())
            showIndicator("$label ${ids[nextIdx]}")
            if (prop == "sid") binding.tvMpvSubtitleValue.text = "轨${ids[nextIdx]}"
            if (prop == "aid") binding.tvMpvAudioValue.text = "轨${ids[nextIdx]}"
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
        binding.ivMpvAb.setColorFilter(if (abLoop) 0xFFC8803C.toInt() else 0xFFFFFFFF.toInt())
        binding.tvMpvAbStatus.text = when {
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
        if (locked) return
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
        locked = value
        binding.mpvLockOverlay.visibility = if (value) View.VISIBLE else View.GONE
        if (value) {
            cancelHideControls()
            controlsShown = false
            binding.mpvTopBar.visibility = View.GONE
            binding.mpvControls.visibility = View.GONE
            binding.mpvScrimTop.visibility = View.GONE
            binding.mpvScrimBottom.visibility = View.GONE
            closePanels()
        } else {
            showControls()
        }
    }

    // ------------------------------------------------------------ 控制浮层 / 全屏

    private val hideControlsRunnable = Runnable { if (!locked && !panelsOpen() && !seeking) hideControls() }

    private fun scheduleHideControls() {
        cancelHideControls()
        if (controlsShown && !locked && !panelsOpen()) {
            handler.postDelayed(hideControlsRunnable, 3500L)
        }
    }

    private fun cancelHideControls() = handler.removeCallbacks(hideControlsRunnable)

    private fun showControls() {
        controlsShown = true
        binding.mpvTopBar.visibility = View.VISIBLE
        binding.mpvControls.visibility = View.VISIBLE
        binding.mpvScrimTop.visibility = View.VISIBLE
        binding.mpvScrimBottom.visibility = View.VISIBLE
        scheduleHideControls()
    }

    private fun hideControls() {
        controlsShown = false
        cancelHideControls()
        binding.mpvTopBar.visibility = View.GONE
        binding.mpvControls.visibility = View.GONE
        binding.mpvScrimTop.visibility = View.GONE
        binding.mpvScrimBottom.visibility = View.GONE
    }

    /** 任意触摸都重置自动隐藏计时（拖进度/开面板时除外，由各自逻辑接管）。 */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && controlsShown) scheduleHideControls()
        return super.dispatchTouchEvent(ev)
    }

    /** 全屏键：切换沉浸式（隐藏/显示状态栏与导航栏），竖屏同样生效。 */
    private fun toggleFullscreen() {
        immersive = !immersive
        ImmersiveFullscreen.apply(this, binding.root, immersive)
        showIndicator(if (immersive) "全屏" else "退出全屏")
        showControls()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && immersive) ImmersiveFullscreen.apply(this, binding.root, true)
    }

    /** 刘海屏上把顶栏往下让一点，别压在摄像头下面 */
    private fun applyCutoutPadding() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.mpvTopBar) { view, insets ->
            val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val density = resources.displayMetrics.density
            view.setPadding(
                (10 * density).toInt() + cut.left,
                (10 * density).toInt() + cut.top,
                (12 * density).toInt() + cut.right,
                view.paddingBottom
            )
            insets
        }
    }

    override fun onPictureInPictureModeChanged(isInPiP: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPiP, newConfig)
        if (isInPiP) {
            closePanels()
            hideControls()
        } else if (!locked) {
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        lastSurfaceKey = ""
        mpv?.let { applyAdaptiveSurface(it) }
    }

    // ------------------------------------------------------------ Surface / 自适应

    override fun surfaceCreated(holder: SurfaceHolder) {
        val instance = mpv ?: return
        instance.attachSurface(holder.surface)
        surfaceReady = true
        lastSurfaceKey = ""
        applyAdaptiveSurface(instance)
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

    /**
     * 全屏布局（横竖屏一致）：surface 占满整个屏幕，画面由 mpv keepaspect
     * 按宽高比完整适配居中（竖版占满、横版占满宽垂直居中，不拉伸不裁切）；
     * 控制区浮层叠加在画面下方并自动隐藏，不再预留高度把画面压小留黑。
     * surface 尺寸变化由 surfaceChanged 通知 mpv（android-surface-size）。
     */
    private var lastPausedIcon: Boolean? = null
    private var lastPosText: String? = null
    private var lastDurText: String? = null
    private var lastSurfaceKey = ""
    private fun applyAdaptiveSurface(instance: MPVLib) {
        if (lastSurfaceKey == "full") return
        lastSurfaceKey = "full"
        val metrics = resources.displayMetrics
        val params = binding.mpvSurface.layoutParams as FrameLayout.LayoutParams
        params.width = FrameLayout.LayoutParams.MATCH_PARENT
        params.height = FrameLayout.LayoutParams.MATCH_PARENT
        params.gravity = Gravity.CENTER
        params.topMargin = 0
        binding.mpvSurface.layoutParams = params
        val ctrlParams = binding.mpvControls.layoutParams as FrameLayout.LayoutParams
        ctrlParams.gravity = Gravity.BOTTOM
        ctrlParams.topMargin = 0
        ctrlParams.bottomMargin = (14 * metrics.density).toInt()
        binding.mpvControls.layoutParams = ctrlParams
    }

    // ------------------------------------------------------------ 进度/状态

    private fun updateProgress() {
        val instance = mpv ?: return
        if (!surfaceReady) return
        val position = instance.getPropertyDouble("time-pos") ?: 0.0
        val duration = instance.getPropertyDouble("duration") ?: 0.0
        val paused = instance.getPropertyBoolean("pause") ?: false
        val eof = instance.getPropertyBoolean("eof-reached") ?: false
        if (paused != lastPausedIcon) {
            lastPausedIcon = paused
            binding.btnMpvPlayPause.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        }
        if (!seeking && duration > 0) {
            binding.mpvSeek.progress = (position / duration * 1000).toInt().coerceIn(0, 1000)
        }
        val posText = formatTime(position)
        if (posText != lastPosText) {
            lastPosText = posText
            binding.tvMpvPosition.text = posText
        }
        val durText = if (duration > 0) formatTime(duration) else "--:--"
        if (durText != lastDurText) {
            lastDurText = durText
            binding.tvMpvDuration.text = durText
        }
        if (sleepDeadlineMs > 0 && System.currentTimeMillis() >= sleepDeadlineMs) {
            sleepDeadlineMs = 0L
            sleepMinutes = 0
            binding.tvMpvSleepValue.text = getString(R.string.sleep_off)
            instance.setPropertyBoolean("pause", true)
            showIndicator(getString(R.string.sleep_done))
        }
        if (eof || (duration > 0 && position >= duration - 0.5 && paused)) onPlaybackEnded()
        applyAdaptiveSurface(instance)
    }

    private var indicatorRunnable: Runnable? = null
    private fun showIndicator(text: String) {
        binding.tvMpvIndicator.text = text
        binding.tvMpvIndicator.visibility = View.VISIBLE
        indicatorRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable { binding.tvMpvIndicator.visibility = View.GONE }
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
        runCatching { binding.mpvSurface.holder.removeCallback(this) }
        castControl?.stop()
        castProxy?.stop()
        mpv?.let { instance ->
            runCatching { instance.command(arrayOf("stop")) }
            runCatching { instance.destroy() }
        }
        mpv = null
        super.onDestroy()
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
