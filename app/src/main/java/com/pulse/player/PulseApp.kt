package com.pulse.player

import android.app.Application
import com.pulse.player.data.DebugLog
import com.pulse.player.data.SettingsStore

/** 建进程时就把主题定下来，避免启动瞬间闪一下默认配色 */
class PulseApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DebugLog.init(this)
        SettingsStore(this).applyTheme()
    }
}
