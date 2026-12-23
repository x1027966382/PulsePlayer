package com.pulse.player

import android.app.Application
import com.pulse.player.data.DebugLog

/** 纯黑固定主题（values/values-night 同一套深色），无需按偏好切换 */
class PulseApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DebugLog.init(this)
    }
}
