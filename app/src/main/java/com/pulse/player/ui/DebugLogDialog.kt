package com.pulse.player.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulse.player.data.DebugLog
import com.pulse.player.ui.theme.PulseColors

/**
 * 调试日志弹窗（首页/设置共用，Compose 版）。
 *
 * 行为与旧 MaterialAlertDialog 一致：等宽小字可选中，复制全部 / 清空 / 关闭，
 * 点任意按钮即关弹窗。两处旧实现的文案差异（复制 toast、清空后 toast、
 * 正文颜色）用参数保留，不擅自统一。
 */
@Composable
fun DebugLogDialog(
    copyToast: String,
    clearToast: String?,
    textColor: Color,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    // 打开时定格一份日志，滚动查看期间不随新日志跳动
    val dump = remember { DebugLog.dump() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PulseColors.DialogSurface,
        title = { Text("调试日志", color = PulseColors.TextPrimary) },
        text = {
            SelectionContainer {
                Text(
                    text = dump,
                    color = textColor,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .heightIn(max = 480.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = {
                    DebugLog.clear()
                    if (clearToast != null) {
                        Toast.makeText(context, clearToast, Toast.LENGTH_SHORT).show()
                    }
                    onDismiss()
                }) { Text("清空") }
                TextButton(onClick = onDismiss) { Text("关闭") }
                TextButton(onClick = {
                    copyTextToClipboard(context, DebugLog.dump())
                    Toast.makeText(context, copyToast, Toast.LENGTH_SHORT).show()
                    onDismiss()
                }) { Text("复制全部") }
            }
        },
    )
}

/** 复制到剪贴板（不带 toast，提示文案由调用方决定） */
fun copyTextToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("PulseVideo", text))
}
