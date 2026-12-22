package com.pulse.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pulse.player.data.DebugLog
import com.pulse.player.data.PlaybackStore
import com.pulse.player.data.SettingsStore
import com.pulse.player.data.UpdateChecker
import com.pulse.player.databinding.ActivitySettingsBinding
import com.pulse.player.ui.UpdateDialog

/**
 * 设置页：外观 / 播放 / 手势 / 数据 / 关于。
 *
 * 用简单的行式布局而不是 PreferenceFragment —— 依赖更少，样式完全跟着主题走。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settings: SettingsStore

    private val speedOptions = arrayOf(
        "0.25x", "0.50x", "0.75x", "1.00x", "1.25x", "1.50x", "1.75x", "2.00x", "2.50x", "3.00x"
    )
    private val speedValues = floatArrayOf(
        0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f
    )
    private val seekOptions = arrayOf("5 秒", "10 秒", "15 秒", "30 秒")
    private val seekValues = intArrayOf(5, 10, 15, 30)
    private val bufferOptions = arrayOf("标准（省内存）", "大（推荐）", "极大（弱网/高码率）")
    private val repeatOptions = arrayOf(
        R.string.repeat_off, R.string.repeat_all, R.string.repeat_one, R.string.repeat_shuffle
    )
    private val resizeOptions = arrayOf(
        R.string.resize_fit, R.string.resize_zoom, R.string.resize_fill
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settings = SettingsStore(this)
        binding.btnBackSettings.setOnClickListener { finish() }

        bindRows()
        bindSwitches()
        refresh()
    }

    private fun bindRows() {
        binding.rowTheme.setOnClickListener {
            val labels = arrayOf("跟随系统", "浅色", "深色")
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.setting_theme)
                .setSingleChoiceItems(labels, settings.themeMode) { dialog, which ->
                    settings.themeMode = which
                    settings.applyTheme()
                    refresh()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.rowSpeed.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.setting_default_speed)
                .setSingleChoiceItems(speedOptions, indexOfSpeed(settings.defaultSpeed)) { dialog, which ->
                    settings.defaultSpeed = speedValues[which]
                    refresh()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.rowSeekStep.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.setting_seek_step)
                .setSingleChoiceItems(seekOptions, seekValues.indexOf(settings.seekStepSeconds)) { dialog, which ->
                    settings.seekStepSeconds = seekValues[which]
                    refresh()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.rowBuffer.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.setting_buffer)
                .setSingleChoiceItems(bufferOptions, settings.bufferLevel) { dialog, which ->
                    settings.bufferLevel = which
                    refresh()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.rowClearHistory.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.setting_clear_history)
                .setMessage("会清空所有断点位置和最近播放列表，视频文件不受影响。")
                .setPositiveButton("清空") { _, _ ->
                    PlaybackStore(this).clearAll()
                    Toast.makeText(this, "播放记录已清空", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.rowRepeat.setOnClickListener {
            val labels = repeatOptions.map { getString(it) }.toTypedArray()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.setting_repeat)
                .setSingleChoiceItems(labels, settings.repeatMode) { dialog, which ->
                    settings.repeatMode = which
                    refresh()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.rowDefaultResize.setOnClickListener {
            val labels = resizeOptions.map { getString(it) }.toTypedArray()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.setting_default_resize)
                .setSingleChoiceItems(labels, settings.defaultResize) { dialog, which ->
                    settings.defaultResize = which
                    refresh()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.rowDebug.setOnClickListener { showDebugLog() }
        binding.rowCheckUpdate.setOnClickListener { checkUpdateManually() }

        binding.tvVersion.text = versionLabel()
    }

    private fun bindSwitches() {
        binding.swResume.setOnCheckedChangeListener { _, checked -> settings.resumeEnabled = checked }
        binding.swKeepOn.setOnCheckedChangeListener { _, checked -> settings.keepScreenOn = checked }
        binding.swAutoFinish.setOnCheckedChangeListener { _, checked -> settings.autoFinishOnEnd = checked }
        binding.swAutoNext.setOnCheckedChangeListener { _, checked -> settings.autoPlayNext = checked }
        binding.swGesture.setOnCheckedChangeListener { _, checked -> settings.gestureEnabled = checked }
        binding.swDoubleTap.setOnCheckedChangeListener { _, checked -> settings.doubleTapSeekEnabled = checked }
        binding.swLongPress.setOnCheckedChangeListener { _, checked -> settings.longPressSpeed = checked }
        binding.swFlvRemux.setOnCheckedChangeListener { _, checked -> settings.flvRemux = checked }
        binding.swFlvLowData.setOnCheckedChangeListener { _, checked -> settings.flvLowData = checked }
        binding.swFlvSeekFix.setOnCheckedChangeListener { _, checked -> settings.flvSeekFix = checked }
        binding.swNetworkThumbs.setOnCheckedChangeListener { _, checked -> settings.networkThumbnails = checked }
        binding.swVolumeBoost.setOnCheckedChangeListener { _, checked -> settings.volumeBoost = checked }
        binding.swSkipSilence.setOnCheckedChangeListener { _, checked -> settings.skipSilence = checked }
        binding.swAutoUpdate.setOnCheckedChangeListener { _, checked -> settings.autoUpdateCheck = checked }
    }

    private fun refresh() {
        binding.tvThemeValue.text = arrayOf("跟随系统", "浅色", "深色")[settings.themeMode]
        binding.tvSpeedValue.text = formatSpeed(settings.defaultSpeed)
        binding.tvSeekStepValue.text = "${settings.seekStepSeconds} 秒"
        binding.tvBufferValue.text = arrayOf("标准", "大", "极大")[settings.bufferLevel]
        binding.tvRepeatValue.text = getString(repeatOptions[settings.repeatMode])
        binding.tvDefaultResizeValue.text = getString(resizeOptions[settings.defaultResize])

        binding.swResume.isChecked = settings.resumeEnabled
        binding.swKeepOn.isChecked = settings.keepScreenOn
        binding.swAutoFinish.isChecked = settings.autoFinishOnEnd
        binding.swAutoNext.isChecked = settings.autoPlayNext
        binding.swGesture.isChecked = settings.gestureEnabled
        binding.swDoubleTap.isChecked = settings.doubleTapSeekEnabled
        binding.swLongPress.isChecked = settings.longPressSpeed
        binding.swFlvRemux.isChecked = settings.flvRemux
        binding.swFlvLowData.isChecked = settings.flvLowData
        binding.swFlvSeekFix.isChecked = settings.flvSeekFix
        binding.swNetworkThumbs.isChecked = settings.networkThumbnails
        binding.swVolumeBoost.isChecked = settings.volumeBoost
        binding.swSkipSilence.isChecked = settings.skipSilence
        binding.swAutoUpdate.isChecked = settings.autoUpdateCheck
    }

    private var updateChecking = false

    /** 手动检查：结果必有交代（新版弹窗 / 已是最新 / 失败原因），不受忽略版本影响 */
    private fun checkUpdateManually() {
        if (updateChecking) return
        updateChecking = true
        binding.tvUpdateValue.text = "检查中…"
        val current = currentVersionName()
        Thread {
            val outcome = UpdateChecker.check(current)
            settings.lastUpdateCheckAt = System.currentTimeMillis()
            runOnUiThread {
                updateChecking = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (outcome) {
                    is UpdateChecker.Outcome.UpdateAvailable -> {
                        binding.tvUpdateValue.text = "有新版 ${outcome.release.displayVersion}"
                        UpdateDialog.show(this, outcome.release, settings, current)
                    }
                    is UpdateChecker.Outcome.Latest -> {
                        binding.tvUpdateValue.text = "已是最新"
                        Toast.makeText(
                            this, "已是最新版本 v$current", Toast.LENGTH_SHORT
                        ).show()
                    }
                    is UpdateChecker.Outcome.Failed -> {
                        binding.tvUpdateValue.text = "检查失败"
                        Toast.makeText(
                            this, "检查更新失败：${outcome.reason}，请检查网络后重试",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }.start()
    }

    private fun currentVersionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    }.getOrDefault("")

    private fun indexOfSpeed(value: Float): Int =
        speedValues.indexOfFirst { kotlin.math.abs(it - value) < 0.01f }.takeIf { it >= 0 } ?: 3

    private fun formatSpeed(value: Float): String =
        if (value == value.toLong().toFloat()) "${value.toLong()}.0x" else "${value}x"

    private fun versionLabel(): String = runCatching {
        val info = packageManager.getPackageInfo(packageName, 0)
        "v${info.versionName} (${info.longVersionCode})"
    }.getOrDefault("")

    private fun showDebugLog() {
        val scroll = android.widget.ScrollView(this)
        val text = TextView(this).apply {
            text = DebugLog.dump()
            textSize = 11f
            setTextColor(0xFF9A968E.toInt())
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(40, 32, 40, 32)
            setTextIsSelectable(true)
        }
        scroll.addView(text)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.debug_log)
            .setView(scroll)
            .setPositiveButton("复制全部") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("PulseVideo", DebugLog.dump()))
                Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("清空") { _, _ -> DebugLog.clear() }
            .setNegativeButton("关闭", null)
            .show()
    }
}
