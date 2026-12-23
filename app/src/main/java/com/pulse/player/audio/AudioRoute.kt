package com.pulse.player.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.pulse.player.R

enum class OutputKind { BUILTIN, BLUETOOTH, WIRED, USB, HDMI, OTHER }

/**
 * 当前声音从哪儿出来：手机扬声器、蓝牙耳机 / 音箱、有线耳机、USB 声卡、HDMI。
 */
data class AudioOutputInfo(
    val kind: OutputKind,
    /** 完整描述，如「蓝牙 · WH-1000XM4」 */
    val label: String,
    /** 胶囊上的短标签，如「蓝牙」 */
    val shortLabel: String,
    val deviceName: String
) {
    val isBluetooth: Boolean get() = kind == OutputKind.BLUETOOTH
}

/**
 * 读取 / 监听系统音频输出设备。
 *
 * Android 没有「当前媒体路由」的公开 API，这里按设备类型优先级推断：
 * 蓝牙 > USB > 有线耳机 > HDMI > 内置扬声器。蓝牙一旦连上，媒体默认就走它，
 * 这个推断在绝大多数机器上都是对的。
 */
object AudioRoute {

    fun read(context: Context): AudioOutputInfo {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return fallback(context)
        val devices = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.isSink }
        }.getOrNull().orEmpty()

        val picked = devices.minByOrNull { rank(it.type) } ?: return fallback(context)
        val kind = kindOf(picked.type)
        val name = picked.productName?.toString()?.takeIf { it.isNotBlank() } ?: ""
        val short = shortLabel(context, kind)
        val label = if (name.isBlank() || name.equals(short, true)) {
            fullLabel(context, kind)
        } else {
            "${fullLabel(context, kind)} · $name"
        }
        return AudioOutputInfo(kind, label, short, name)
    }

    /**
     * 可选的输出设备列表（音频输出选择用）：只留能出声的 sink，
     * 按 蓝牙 > USB > 有线 > HDMI > 内置 排序，同类型同名去重。
     * 选中后由播放页 setPreferredAudioDevice 指定，选「自动」传 null 回系统路由。
     */
    fun outputs(context: Context): List<AudioDeviceInfo> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return emptyList()
        val devices = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.isSink }
        }.getOrNull().orEmpty()
        return devices
            .filter { kindOf(it.type) != OutputKind.OTHER || it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            .distinctBy { it.type to (it.productName?.toString().orEmpty()) }
            .sortedBy { rank(it.type) }
    }

    fun deviceById(context: Context, id: Int): AudioDeviceInfo? =
        outputs(context).firstOrNull { it.id == id }

    /** 单个设备的展示文案，如「蓝牙 · WH-1000XM4」 */
    fun labelFor(context: Context, device: AudioDeviceInfo): String {
        val kind = kindOf(device.type)
        val name = device.productName?.toString()?.takeIf { it.isNotBlank() } ?: ""
        val short = shortLabel(context, kind)
        return if (name.isBlank() || name.equals(short, true)) {
            fullLabel(context, kind)
        } else {
            "${fullLabel(context, kind)} · $name"
        }
    }

    /** 注册设备插拔回调，返回的对象用于注销 */
    fun watch(
        context: Context,
        onChange: (AudioOutputInfo) -> Unit
    ): AudioDeviceCallback? {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                onChange(read(context))
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                onChange(read(context))
            }
        }
        return runCatching {
            am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
            callback
        }.getOrNull()
    }

    fun unwatch(context: Context, callback: AudioDeviceCallback?) {
        if (callback == null) return
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching { am.unregisterAudioDeviceCallback(callback) }
    }

    private fun fallback(context: Context) = AudioOutputInfo(
        kind = OutputKind.BUILTIN,
        label = fullLabel(context, OutputKind.BUILTIN),
        shortLabel = shortLabel(context, OutputKind.BUILTIN),
        deviceName = ""
    )

    private fun kindOf(type: Int): OutputKind = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_HEARING_AID -> OutputKind.BLUETOOTH

        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> OutputKind.USB

        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> OutputKind.WIRED

        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC,
        AudioDeviceInfo.TYPE_AUX_LINE -> OutputKind.HDMI

        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> OutputKind.BUILTIN

        else -> OutputKind.OTHER
    }

    /** 数字越小越优先 */
    private fun rank(type: Int): Int = when (kindOf(type)) {
        OutputKind.BLUETOOTH -> 0
        OutputKind.USB -> 1
        OutputKind.WIRED -> 2
        OutputKind.HDMI -> 3
        OutputKind.BUILTIN -> 4
        OutputKind.OTHER -> 5
    }

    private fun fullLabel(context: Context, kind: OutputKind): String = when (kind) {
        OutputKind.BUILTIN -> context.getString(R.string.audio_builtin)
        OutputKind.BLUETOOTH -> context.getString(R.string.audio_bluetooth)
        OutputKind.WIRED -> context.getString(R.string.audio_wired)
        OutputKind.USB -> context.getString(R.string.audio_usb)
        OutputKind.HDMI -> context.getString(R.string.audio_hdmi)
        OutputKind.OTHER -> context.getString(R.string.audio_other)
    }

    private fun shortLabel(context: Context, kind: OutputKind): String = when (kind) {
        OutputKind.BUILTIN -> context.getString(R.string.audio_builtin_short)
        OutputKind.BLUETOOTH -> context.getString(R.string.audio_bluetooth)
        OutputKind.WIRED -> context.getString(R.string.audio_wired_short)
        OutputKind.USB -> context.getString(R.string.audio_usb_short)
        OutputKind.HDMI -> context.getString(R.string.audio_hdmi_short)
        OutputKind.OTHER -> context.getString(R.string.audio_other_short)
    }
}
