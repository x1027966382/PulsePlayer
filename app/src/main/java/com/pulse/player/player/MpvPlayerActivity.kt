package com.pulse.player.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.pulse.player.data.DebugLog
import com.pulse.player.data.ServerStore
import com.pulse.player.databinding.ActivityMpvPlayerBinding
import com.pulse.player.playback.MpvDataStreamProvider
import dev.jdtech.mpv.MPVLib
import dev.jdtech.mpv.registerStreamProtocol

/**
 * libmpv 软解兜底播放页：只在 Media3 硬解不支持编码时进入
 * （VP6F/Sorenson/RMVB/WMV 等）。控件保持最小集：播放/暂停、进度、倍速、返回；
 * 播放列表/投屏/字幕等仍走主播放页，软解文件暂不支持这些。
 *
 * 数据走自定义流协议 pulse://，复用 SchemeDispatchDataSource，
 * SMB/WebDAV/本地都带原有认证与 Range 随机读。
 */
class MpvPlayerActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var binding: ActivityMpvPlayerBinding
    private var mpv: MPVLib? = null
    private var surfaceReady = false
    private var fileLoaded = false
    private var seeking = false
    private var speedIndex = 1
    private val speeds = doubleArrayOf(0.5, 1.0, 1.25, 1.5, 2.0)
    private val handler = Handler(Looper.getMainLooper())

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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val uri = intent.getStringExtra(EXTRA_URI).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val serverId = intent.getStringExtra(EXTRA_SERVER_ID)
        if (uri.isBlank()) {
            finish()
            return
        }
        binding.tvMpvTitle.text = title
        binding.btnMpvBack.setOnClickListener { finish() }
        binding.btnMpvPlayPause.setOnClickListener { togglePlayPause() }
        binding.btnMpvSpeed.setOnClickListener { cycleSpeed() }
        binding.mpvSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                seeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                seeking = false
                val duration = mpv?.getPropertyDouble("duration") ?: return
                if (duration > 0 && seekBar != null) {
                    val target = duration * seekBar.progress / 1000.0
                    mpv?.command(arrayOf("seek", target.toString(), "absolute"))
                }
            }
        })

        val server = serverId?.let { ServerStore(this).find(it) }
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
        registerStreamProtocol(
            instance, "pulse", MpvDataStreamProvider(this, server, Uri.parse(uri))
        )
        instance.init()
        DebugLog.log("MPV", "软解兜底启动：$title")

        binding.mpvSurface.holder.addCallback(this)
        handler.postDelayed(tick, 500L)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val instance = mpv ?: return
        instance.attachSurface(holder.surface)
        surfaceReady = true
        if (!fileLoaded) {
            fileLoaded = true
            instance.command(arrayOf("loadfile", "pulse://media"))
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        mpv?.detachSurface()
    }

    private fun togglePlayPause() {
        val instance = mpv ?: return
        val paused = instance.getPropertyBoolean("pause") ?: false
        instance.setPropertyBoolean("pause", !paused)
        binding.btnMpvPlayPause.text = if (paused) "❚❚" else "▶"
    }

    private fun cycleSpeed() {
        speedIndex = (speedIndex + 1) % speeds.size
        val speed = speeds[speedIndex]
        mpv?.setPropertyDouble("speed", speed)
        binding.btnMpvSpeed.text = "${speed}x"
    }

    private fun updateProgress() {
        val instance = mpv ?: return
        if (!surfaceReady) return
        val position = instance.getPropertyDouble("time-pos") ?: 0.0
        val duration = instance.getPropertyDouble("duration") ?: 0.0
        val paused = instance.getPropertyBoolean("pause") ?: false
        binding.btnMpvPlayPause.text = if (paused) "▶" else "❚❚"
        if (!seeking && duration > 0) {
            binding.mpvSeek.progress = (position / duration * 1000).toInt().coerceIn(0, 1000)
        }
        binding.tvMpvTime.text = "${formatTime(position)} / ${formatTime(duration)}"
        applyAdaptiveSurface(instance)
    }

    /** 自适应竖屏：竖屏时画面区按视频比例占满宽，控制区在下方不遮挡；横屏全屏。 */
    private var lastSurfaceHeight = -2
    private fun applyAdaptiveSurface(instance: MPVLib) {
        val portrait = resources.configuration.orientation !=
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val vw = instance.getPropertyLong("width")?.toInt() ?: 0
        val vh = instance.getPropertyLong("height")?.toInt() ?: 0
        val metrics = resources.displayMetrics
        val height = AdaptiveLayoutLogic.videoAreaHeight(
            metrics.widthPixels, metrics.heightPixels, vw, vh, portrait, true,
            (200 * metrics.density).toInt()
        )
        if (height == lastSurfaceHeight) return
        lastSurfaceHeight = height
        val params = binding.mpvSurface.layoutParams as android.widget.FrameLayout.LayoutParams
        params.height = if (height > 0) height else android.widget.FrameLayout.LayoutParams.MATCH_PARENT
        params.gravity = android.view.Gravity.TOP
        binding.mpvSurface.layoutParams = params
    }

    private fun formatTime(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0)
        return "%d:%02d".format(total / 60, total % 60)
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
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

        fun intent(context: Context, uri: String, title: String, serverId: String?): Intent =
            Intent(context, MpvPlayerActivity::class.java).apply {
                putExtra(EXTRA_URI, uri)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SERVER_ID, serverId)
            }
    }
}
