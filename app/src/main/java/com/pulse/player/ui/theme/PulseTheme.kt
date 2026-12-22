package com.pulse.player.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Cinema Gallery + Editorial Noir 令牌，与 res/values/colors.xml 一一对应。
 *
 * 纯黑画廊底，铜色只出现在进度/选中/编号一处；浅色/深色共用同一套，
 * 界面身份固定，不随系统翻白（与 View 主题 Theme.PulsePlayer 一致）。
 * 改色时两边同步：Compose 页吃这里，colors.xml 只剩主题/对话框在用。
 */
object PulseColors {
    val Bg = Color(0xFF000000)
    val Surface = Color(0xFF0B0B0B)
    val SurfaceAlt = Color(0xFF141311)
    val Accent = Color(0xFFC8803C)
    val TextPrimary = Color(0xFFF5F2EB)
    val TextSecondary = Color(0xFF9A968E)
    val Track = Color(0xFF2B2B2B)
    val Stroke = Color(0xFF23211E)
    val ThumbPlaceholder = Color(0xFF171512)

    /** 搜索框底（bg_search.xml） */
    val SearchBg = Color(0xFF101010)

    /** 对话框底（Theme.Pulse.Dialog colorSurface） */
    val DialogSurface = Color(0xFF101010)
}

private val PulseColorScheme = darkColorScheme(
    primary = PulseColors.Accent,
    onPrimary = Color.Black,
    secondary = PulseColors.TextSecondary,
    onSecondary = Color.Black,
    tertiary = PulseColors.Accent,
    onTertiary = Color.Black,
    background = PulseColors.Bg,
    onBackground = PulseColors.TextPrimary,
    surface = PulseColors.Surface,
    onSurface = PulseColors.TextPrimary,
    surfaceVariant = PulseColors.SurfaceAlt,
    onSurfaceVariant = PulseColors.TextSecondary,
    surfaceContainer = PulseColors.DialogSurface,
    surfaceContainerHigh = PulseColors.DialogSurface,
    outline = PulseColors.Stroke,
    outlineVariant = PulseColors.Track,
)

/** 圆角与现有 drawable 对齐：缩略图/搜索框 6dp，对话框 10dp */
private val PulseShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(10.dp),
)

@Composable
fun PulseTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PulseColorScheme,
        shapes = PulseShapes,
        content = content,
    )
}
