package com.pulse.player

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulse.player.data.PlaybackStore
import com.pulse.player.data.SettingsStore
import com.pulse.player.data.UpdateChecker
import com.pulse.player.ui.DebugLogDialog
import com.pulse.player.ui.UpdateDialog
import com.pulse.player.ui.theme.PulseColors
import com.pulse.player.ui.theme.PulseTheme

/**
 * 设置页（Compose 版）：按用途分组——播放 / 网络与缓冲 / FLV 兼容（高级）/
 * 手势 / 数据与关于。难懂的工程项补一行人话说明；纯黑是固定身份，
 * 不再提供浅/深假主题开关。选项、默认值与写入时机不变。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var settings: SettingsStore

    private val speedOptions = arrayOf(
        "0.25x", "0.50x", "0.75x", "1.00x", "1.25x", "1.50x", "1.75x", "2.00x", "2.50x", "3.00x"
    )
    private val speedValues = floatArrayOf(
        0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f
    )
    private val seekOptions = arrayOf("5 秒", "10 秒", "15 秒", "30 秒")
    private val seekValues = intArrayOf(5, 10, 15, 30)
    private val skipIntroOptions = arrayOf("30 秒", "60 秒", "85 秒", "90 秒", "120 秒")
    private val skipIntroValues = intArrayOf(30, 60, 85, 90, 120)
    private val subtitleDelayOptions = arrayOf("-2 秒", "-1 秒", "-0.5 秒", "0 秒", "+0.5 秒", "+1 秒", "+2 秒")
    private val subtitleDelayValues = intArrayOf(-2000, -1000, -500, 0, 500, 1000, 2000)
    private val subtitleFontOptions = arrayOf("80%", "90%", "100%", "110%", "125%", "150%")
    private val subtitleFontValues = floatArrayOf(0.8f, 0.9f, 1.0f, 1.1f, 1.25f, 1.5f)
    private val bufferOptions = arrayOf("标准（省内存）", "大（推荐）", "极大（弱网/高码率）")
    private val repeatOptions = arrayOf(
        R.string.repeat_off, R.string.repeat_all, R.string.repeat_one, R.string.repeat_shuffle
    )
    private val resizeOptions = arrayOf(
        R.string.resize_fit, R.string.resize_zoom, R.string.resize_fill
    )

    /** 单选弹窗的当前请求；null = 不显示 */
    private data class ChoiceRequest(
        val titleRes: Int,
        val labels: List<String>,
        val selected: Int,
        val onPick: (Int) -> Unit,
    )

    private var choiceRequest by mutableStateOf<ChoiceRequest?>(null)
    private var showClearHistory by mutableStateOf(false)
    private var showDebugLog by mutableStateOf(false)
    private var updateValueText by mutableStateOf("")
    private var updateChecking = false

    // 值行右侧文案的状态源：改设置后同步刷新（旧版 refresh() 的等价物）
    private var speedValue by mutableStateOf("")
    private var seekStepValue by mutableStateOf("")
    private var skipIntroValue by mutableStateOf("")
    private var subtitleDelayValue by mutableStateOf("")
    private var subtitleFontValue by mutableStateOf("")
    private var bufferValue by mutableStateOf("")
    private var repeatValue by mutableStateOf("")
    private var resizeValue by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SettingsStore(this)
        refreshValues()
        setContent {
            PulseTheme {
                SettingsScreen()
            }
        }
    }

    private fun refreshValues() {
        speedValue = formatSpeed(settings.defaultSpeed)
        seekStepValue = "${settings.seekStepSeconds} 秒"
        skipIntroValue = "${settings.skipIntroSeconds} 秒"
        subtitleDelayValue = "%+.1f 秒".format(settings.subtitleDelayMs / 1000f)
        subtitleFontValue = "${(settings.subtitleFontScale * 100).toInt()}%"
        bufferValue = arrayOf("标准", "大", "极大")[settings.bufferLevel]
        repeatValue = getString(repeatOptions[settings.repeatMode])
        resizeValue = getString(resizeOptions[settings.defaultResize])
    }

    @Composable
    private fun SettingsScreen() {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(PulseColors.Bg)
        ) {
            // 顶栏
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 12.dp, top = 14.dp, end = 20.dp)
            ) {
                IconButton(onClick = { finish() }, modifier = Modifier.size(48.dp)) {
                    Image(
                        painter = painterResource(R.drawable.ic_back),
                        contentDescription = stringResource(R.string.cd_back),
                        colorFilter = ColorFilter.tint(PulseColors.TextPrimary),
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(modifier = Modifier.padding(start = 6.dp)) {
                    Text(
                        text = stringResource(R.string.settings),
                        color = PulseColors.TextPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.settings_subtitle),
                        color = PulseColors.TextSecondary,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
            ) {
                // 播放（日常）
                SectionTitle(R.string.section_playback, note = "日常", topPadding = 8.dp)
                ValueRow(R.string.setting_default_speed, speedValue) {
                    choiceRequest = ChoiceRequest(
                        titleRes = R.string.setting_default_speed,
                        labels = speedOptions.toList(),
                        selected = indexOfSpeed(settings.defaultSpeed),
                    ) { which ->
                        settings.defaultSpeed = speedValues[which]
                        refreshValues()
                    }
                }
                RowDivider()
                ValueRow(R.string.setting_seek_step, seekStepValue) {
                    choiceRequest = ChoiceRequest(
                        titleRes = R.string.setting_seek_step,
                        labels = seekOptions.toList(),
                        selected = seekValues.indexOf(settings.seekStepSeconds),
                    ) { which ->
                        settings.seekStepSeconds = seekValues[which]
                        refreshValues()
                    }
                }
                RowDivider()
                ValueRow(R.string.setting_skip_intro, skipIntroValue) {
                    choiceRequest = ChoiceRequest(
                        titleRes = R.string.setting_skip_intro,
                        labels = skipIntroOptions.toList(),
                        selected = skipIntroValues.indexOf(settings.skipIntroSeconds)
                            .takeIf { it >= 0 } ?: 2,
                    ) { which ->
                        settings.skipIntroSeconds = skipIntroValues[which]
                        refreshValues()
                    }
                }
                RowDivider()
                ValueRow(R.string.setting_subtitle_delay, subtitleDelayValue) {
                    choiceRequest = ChoiceRequest(
                        titleRes = R.string.setting_subtitle_delay,
                        labels = subtitleDelayOptions.toList(),
                        selected = subtitleDelayValues.indices.minByOrNull {
                            kotlin.math.abs(subtitleDelayValues[it] - settings.subtitleDelayMs)
                        } ?: 3,
                    ) { which ->
                        settings.subtitleDelayMs = subtitleDelayValues[which]
                        refreshValues()
                    }
                }
                RowDivider()
                ValueRow(R.string.setting_subtitle_font, subtitleFontValue) {
                    choiceRequest = ChoiceRequest(
                        titleRes = R.string.setting_subtitle_font,
                        labels = subtitleFontOptions.toList(),
                        selected = subtitleFontValues.indices.minByOrNull {
                            kotlin.math.abs(subtitleFontValues[it] - settings.subtitleFontScale)
                        } ?: 2,
                    ) { which ->
                        settings.subtitleFontScale = subtitleFontValues[which]
                        refreshValues()
                    }
                }
                RowDivider()
                SwitchRow(R.string.setting_resume, settings.resumeEnabled) {
                    settings.resumeEnabled = it
                }
                RowDivider()
                SwitchRow(R.string.setting_keep_on, settings.keepScreenOn) {
                    settings.keepScreenOn = it
                }
                RowDivider()
                SwitchRow(R.string.setting_auto_finish, settings.autoFinishOnEnd) {
                    settings.autoFinishOnEnd = it
                }
                RowDivider()
                SwitchRow(
                    R.string.setting_auto_next, settings.autoPlayNext,
                    hint = "有播放列表时优先于「播完自动退出」",
                ) {
                    settings.autoPlayNext = it
                }
                RowDivider()
                ValueRow(R.string.setting_repeat, repeatValue) {
                    choiceRequest = ChoiceRequest(
                        titleRes = R.string.setting_repeat,
                        labels = repeatOptions.map { getString(it) },
                        selected = settings.repeatMode,
                    ) { which ->
                        settings.repeatMode = which
                        refreshValues()
                    }
                }
                RowDivider()
                ValueRow(R.string.setting_default_resize, resizeValue) {
                    choiceRequest = ChoiceRequest(
                        titleRes = R.string.setting_default_resize,
                        labels = resizeOptions.map { getString(it) },
                        selected = settings.defaultResize,
                    ) { which ->
                        settings.defaultResize = which
                        refreshValues()
                    }
                }
                RowDivider()
                SwitchRow(
                    R.string.setting_volume_boost, settings.volumeBoost,
                    hint = "小音量片源放大声音，开太响可能破音",
                ) {
                    settings.volumeBoost = it
                }
                RowDivider()
                SwitchRow(
                    R.string.setting_skip_silence, settings.skipSilence,
                    hint = "对白间隙的静音自动压缩，画面不缩短",
                ) {
                    settings.skipSilence = it
                }

                // 网络与缓冲（NAS）
                SectionTitle(R.string.section_network, note = "NAS")
                ValueRow(
                    titleRes = R.string.setting_buffer,
                    value = bufferValue,
                    hintRes = R.string.setting_buffer_hint,
                ) {
                    choiceRequest = ChoiceRequest(
                        titleRes = R.string.setting_buffer,
                        labels = bufferOptions.toList(),
                        selected = settings.bufferLevel,
                    ) { which ->
                        settings.bufferLevel = which
                        refreshValues()
                    }
                }
                RowDivider()
                SwitchRow(
                    R.string.setting_network_thumbs, settings.networkThumbnails,
                    hint = "会拉流抽帧生成封面，弱网可关",
                ) {
                    settings.networkThumbnails = it
                }

                // FLV 兼容（高级，一般不用改）
                SectionTitle(R.string.section_flv, note = "高级 · 一般不用改")
                SwitchRow(
                    R.string.setting_flv_remux, settings.flvRemux,
                    hint = "推荐开启，FLV 才能自由拖动定位",
                ) {
                    settings.flvRemux = it
                }
                RowDivider()
                SwitchRow(
                    R.string.setting_flv_low_data, settings.flvLowData,
                    hint = "流量 / 远程 NAS 建议开启，只读少量数据建索引",
                ) {
                    settings.flvLowData = it
                }
                RowDivider()
                SwitchRow(
                    R.string.setting_flv_seek_fix, settings.flvSeekFix,
                    hint = "原生模式下，无索引 FLV 快进时扫描关键帧",
                ) {
                    settings.flvSeekFix = it
                }

                // 手势
                SectionTitle(R.string.section_gesture)
                SwitchRow(R.string.setting_gesture, settings.gestureEnabled) {
                    settings.gestureEnabled = it
                }
                RowDivider()
                SwitchRow(R.string.setting_double_tap, settings.doubleTapSeekEnabled) {
                    settings.doubleTapSeekEnabled = it
                }
                RowDivider()
                SwitchRow(R.string.setting_long_press, settings.longPressSpeed) {
                    settings.longPressSpeed = it
                }

                // 数据与关于（与全页同一边距，不再内缩）
                SectionTitle(R.string.section_data_about)
                ActionRow(
                    R.string.setting_clear_history,
                    hint = "清空断点与最近播放，视频文件不受影响",
                ) { showClearHistory = true }
                RowDivider()
                ActionRow(
                    R.string.debug_log,
                    hint = "排障时复制或分享",
                ) { showDebugLog = true }
                RowDivider()
                // 版本与检查更新合并一行
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable { checkUpdateManually() }
                        .padding(vertical = 8.dp)
                ) {
                    Text(
                        text = "声影 PulsePlayer",
                        color = PulseColors.TextPrimary,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = updateValueText.ifBlank {
                            "${versionLabel()} · ${getString(R.string.setting_check_update)}"
                        },
                        color = PulseColors.TextSecondary,
                        fontSize = 14.sp,
                    )
                    Image(
                        painter = painterResource(R.drawable.ic_chevron_right),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                        modifier = Modifier.size(20.dp),
                    )
                }
                RowDivider()
                SwitchRow(R.string.setting_auto_update, settings.autoUpdateCheck) {
                    settings.autoUpdateCheck = it
                }

                Text(
                    text = stringResource(R.string.settings_footer),
                    color = PulseColors.TextSecondary,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp, bottom = 8.dp),
                )
            }
        }

        choiceRequest?.let { request ->
            AlertDialog(
                onDismissRequest = { choiceRequest = null },
                containerColor = PulseColors.DialogSurface,
                title = {
                    Text(
                        text = stringResource(request.titleRes),
                        color = PulseColors.TextPrimary,
                    )
                },
                text = {
                    Column {
                        request.labels.forEachIndexed { index, label ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = index == request.selected,
                                        role = Role.RadioButton,
                                    ) {
                                        request.onPick(index)
                                        choiceRequest = null
                                    }
                                    .padding(vertical = 10.dp)
                            ) {
                                RadioButton(
                                    selected = index == request.selected,
                                    onClick = null,
                                )
                                Text(
                                    text = label,
                                    color = PulseColors.TextPrimary,
                                    fontSize = 15.sp,
                                    modifier = Modifier.padding(start = 12.dp),
                                )
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { choiceRequest = null }) { Text("取消") }
                },
            )
        }

        if (showClearHistory) {
            AlertDialog(
                onDismissRequest = { showClearHistory = false },
                containerColor = PulseColors.DialogSurface,
                title = {
                    Text(
                        text = stringResource(R.string.setting_clear_history),
                        color = PulseColors.TextPrimary,
                    )
                },
                text = {
                    Text(
                        text = "会清空所有断点位置和最近播放列表，视频文件不受影响。",
                        color = PulseColors.TextSecondary,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showClearHistory = false
                        PlaybackStore(this@SettingsActivity).clearAll()
                        Toast.makeText(
                            this@SettingsActivity, "播放记录已清空", Toast.LENGTH_SHORT
                        ).show()
                    }) { Text("清空") }
                },
                dismissButton = {
                    TextButton(onClick = { showClearHistory = false }) { Text("取消") }
                },
            )
        }

        if (showDebugLog) {
            DebugLogDialog(
                copyToast = "已复制",
                clearToast = null,
                textColor = PulseColors.TextSecondary,
                onDismiss = { showDebugLog = false },
            )
        }
    }

    /** 分组标题：铜色组名 + 灰色用途注（如「播放 · 日常」） */
    @Composable
    private fun SectionTitle(
        titleRes: Int,
        note: String? = null,
        topPadding: androidx.compose.ui.unit.Dp = 24.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = topPadding, bottom = 6.dp)
        ) {
            Text(
                text = stringResource(titleRes),
                color = PulseColors.Accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp,
            )
            if (note != null) {
                Text(
                    text = note,
                    color = PulseColors.TextSecondary,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }

    @Composable
    private fun RowDivider() {
        HorizontalDivider(thickness = 1.dp, color = PulseColors.Stroke)
    }

    /** 标题（+可选一行说明）+ 右侧值 + chevron，点开单选弹窗。行高统一 ≥56dp */
    @Composable
    private fun ValueRow(
        titleRes: Int,
        value: String,
        hintRes: Int? = null,
        onClick: () -> Unit,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable { onClick() }
                .padding(vertical = 8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(titleRes),
                    color = PulseColors.TextPrimary,
                    fontSize = 15.sp,
                )
                if (hintRes != null) {
                    Text(
                        text = stringResource(hintRes),
                        color = PulseColors.TextSecondary,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (value.isNotEmpty()) {
                Text(
                    text = value,
                    color = PulseColors.TextSecondary,
                    fontSize = 14.sp,
                )
            }
            Image(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                modifier = Modifier.size(20.dp),
            )
        }
    }

    /** 标题（+可选说明）+ chevron 的动作行（清除记录 / 调试日志） */
    @Composable
    private fun ActionRow(titleRes: Int, hint: String? = null, onClick: () -> Unit) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable { onClick() }
                .padding(vertical = 8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(titleRes),
                    color = PulseColors.TextPrimary,
                    fontSize = 15.sp,
                )
                if (hint != null) {
                    Text(
                        text = hint,
                        color = PulseColors.TextSecondary,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Image(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                modifier = Modifier.size(20.dp),
            )
        }
    }

    /**
     * 开关行（标题 + 可选一行说明）。状态以 SettingsStore 为准、本地 state
     * 驱动重组；整行可点切换。行高与值行统一 ≥56dp。
     */
    @Composable
    private fun SwitchRow(
        titleRes: Int,
        initial: Boolean,
        hint: String? = null,
        onChange: (Boolean) -> Unit,
    ) {
        var checked by remember(titleRes) {
            mutableStateOf(initial)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable {
                    checked = !checked
                    onChange(checked)
                }
                .padding(vertical = 4.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(titleRes),
                    color = PulseColors.TextPrimary,
                    fontSize = 15.sp,
                )
                if (hint != null) {
                    Text(
                        text = hint,
                        color = PulseColors.TextSecondary,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Switch(
                checked = checked,
                onCheckedChange = {
                    checked = it
                    onChange(it)
                },
            )
        }
    }

    /** 手动检查：结果必有交代（新版弹窗 / 已是最新 / 失败原因），不受忽略版本影响 */
    private fun checkUpdateManually() {
        if (updateChecking) return
        updateChecking = true
        updateValueText = "检查中…"
        val current = currentVersionName()
        Thread {
            val outcome = UpdateChecker.check(current)
            settings.lastUpdateCheckAt = System.currentTimeMillis()
            runOnUiThread {
                updateChecking = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (outcome) {
                    is UpdateChecker.Outcome.UpdateAvailable -> {
                        updateValueText = "有新版 ${outcome.release.displayVersion}"
                        UpdateDialog.show(this, outcome.release, settings, current)
                    }
                    is UpdateChecker.Outcome.Latest -> {
                        updateValueText = "已是最新"
                        Toast.makeText(
                            this, "已是最新版本 v$current", Toast.LENGTH_SHORT
                        ).show()
                    }
                    is UpdateChecker.Outcome.Failed -> {
                        updateValueText = "检查失败"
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
}
