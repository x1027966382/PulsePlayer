package com.pulse.player.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pulse.player.data.DebugLog
import com.pulse.player.data.SettingsStore
import com.pulse.player.data.UpdateChecker

/**
 * 新版弹窗，首页静默检查与设置页手动检查共用。
 * 下载用浏览器打开 APK 直链（无直链退 Release 页面），不申请安装权限。
 */
object UpdateDialog {

    fun show(
        activity: Activity,
        release: UpdateChecker.ReleaseInfo,
        settings: SettingsStore,
        currentVersion: String,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val notes = release.notes.ifBlank { "（无更新说明）" }
        val message = buildString {
            append("当前 v$currentVersion → ${release.displayVersion}\n\n")
            append(if (notes.length > 1200) notes.take(1200) + "…" else notes)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("发现新版本 ${release.displayVersion}")
            .setMessage(message)
            .setPositiveButton("下载更新") { _, _ -> openDownload(activity, release) }
            .setNeutralButton("忽略此版本") { _, _ ->
                settings.skippedUpdateTag = release.tag
                DebugLog.log("UPDATE", "用户忽略版本 ${release.tag}")
            }
            .setNegativeButton("稍后", null)
            .show()
    }

    private fun openDownload(activity: Activity, release: UpdateChecker.ReleaseInfo) {
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl)))
        }.onFailure {
            DebugLog.log("UPDATE", "打开下载链接失败", it)
            Toast.makeText(activity, "没有可用的浏览器打开下载链接", Toast.LENGTH_LONG).show()
        }
    }
}
