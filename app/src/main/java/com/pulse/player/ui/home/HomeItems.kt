package com.pulse.player.ui.home

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulse.player.R
import com.pulse.player.data.MediaEntry
import com.pulse.player.data.RecentItem
import com.pulse.player.data.ServerConfig
import com.pulse.player.data.ServerType
import com.pulse.player.ui.ThumbLogic
import com.pulse.player.ui.VideoThumbLoader
import com.pulse.player.ui.theme.PulseColors
import com.pulse.player.util.TextFormat

/**
 * 首页列表条目（Compose 版）：编号行 / 网格格 / 服务器行 / 最近播放卡 /
 * 继续播放 billboard。尺寸、字号、颜色逐项对照旧 item_*.xml 与适配器逻辑，
 * 缩略图走 VideoThumbLoader.loadBitmap + produceState，取不到图退回
 * 纯色+片名排版占位（与旧版一致，不用假图）。
 */

/** 缩略图状态：首帧先查内存缓存防闪占位，未命中再异步抽帧 */
@Composable
fun rememberThumbBitmap(uri: String, serverId: String?, isDirectory: Boolean): State<Bitmap?> {
    val context = LocalContext.current
    return produceState<Bitmap?>(
        initialValue = if (isDirectory) null else VideoThumbLoader.cached(uri),
        uri, serverId, isDirectory,
    ) {
        // uri 变化时先清掉上一张图（produceState 换 key 会保留旧 value）
        value = if (isDirectory) null else VideoThumbLoader.cached(uri)
        if (value == null) {
            value = VideoThumbLoader.loadBitmap(context, uri, serverId, isDirectory)
        }
    }
}

/** 16:9 帧图：有图铺满裁剪，无图占位（图标 + 片名，底左对齐） */
@Composable
fun ThumbImage(
    uri: String,
    serverId: String?,
    isDirectory: Boolean,
    title: String,
    iconRes: Int,
    modifier: Modifier = Modifier,
    placeholderPadding: Dp = 8.dp,
    iconSize: Dp = 16.dp,
    titleSize: Int = 9,
    titleMaxLines: Int = 1,
    titleColor: Color = PulseColors.TextSecondary,
) {
    val bitmap by rememberThumbBitmap(uri, serverId, isDirectory)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(PulseColors.ThumbPlaceholder)
    ) {
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(placeholderPadding),
            ) {
                Spacer(modifier = Modifier.weight(1f))
                Image(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                    modifier = Modifier.size(iconSize),
                )
                Text(
                    text = title,
                    color = titleColor,
                    fontSize = titleSize.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}

/** Editorial Noir 编号：01 起，铜色等宽粗体 */
@Composable
private fun IndexLabel(position: Int) {
    Text(
        text = ThumbLogic.indexLabel(position),
        color = PulseColors.Accent,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier.width(34.dp),
    )
}

private fun entrySubtitle(entry: MediaEntry, showFolder: Boolean): String = when {
    entry.isLocalFolder -> buildString {
        append("${entry.count} 个视频")
        if (entry.size > 0) append(" · ${TextFormat.formatSize(entry.size)}")
    }
    entry.isDirectory -> "文件夹"
    else -> buildString {
        if (entry.duration > 0) append("${TextFormat.formatDuration(entry.duration)} · ")
        append(TextFormat.formatSize(entry.size))
        if (showFolder && entry.folder.isNotBlank()) append(" · ${entry.folder}")
    }
}

private fun entryIcon(entry: MediaEntry): Int =
    if (entry.isDirectory) R.drawable.ic_folder else R.drawable.ic_movie

/** 文件/视频编号行（item_entry.xml） */
@Composable
fun EntryRow(
    entry: MediaEntry,
    position: Int,
    serverId: String?,
    showFolder: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        IndexLabel(position)
        ThumbImage(
            uri = entry.uri,
            serverId = serverId,
            isDirectory = entry.isDirectory,
            title = entry.name,
            iconRes = entryIcon(entry),
            modifier = Modifier.size(width = 112.dp, height = 63.dp),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp)
        ) {
            Text(
                text = entry.name,
                color = PulseColors.TextPrimary,
                fontSize = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = entrySubtitle(entry, showFolder),
                color = PulseColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** 文件/视频网格格（item_entry_grid.xml） */
@Composable
fun EntryGridCell(
    entry: MediaEntry,
    serverId: String?,
    showFolder: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 6.dp, vertical = 10.dp)
    ) {
        ThumbImage(
            uri = entry.uri,
            serverId = serverId,
            isDirectory = entry.isDirectory,
            title = entry.name,
            iconRes = entryIcon(entry),
            placeholderPadding = 10.dp,
            iconSize = 18.dp,
            titleSize = 11,
            titleMaxLines = 2,
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp),
        )
        Text(
            text = entry.name,
            color = PulseColors.TextPrimary,
            fontSize = 13.sp,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            text = entrySubtitle(entry, showFolder),
            color = PulseColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** 服务器平铺行（item_server.xml）：编号 + 名称 + 眉题类型，长按出菜单 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ServerRow(
    server: ServerConfig,
    position: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        IndexLabel(position)
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = server.name,
                    color = PulseColors.TextPrimary,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = when (server.type) {
                        ServerType.SMB -> "SMB"
                        ServerType.WEBDAV -> "WEBDAV"
                    },
                    color = PulseColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
            Text(
                text = serverSubtitle(server),
                color = PulseColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Image(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
            modifier = Modifier
                .padding(start = 6.dp)
                .size(16.dp),
        )
    }
}

private fun serverSubtitle(server: ServerConfig): String = when (server.type) {
    ServerType.SMB -> {
        val share = server.share.takeIf { it.isNotBlank() } ?: "全部共享"
        "${server.host}${sharePort(server)} · $share"
    }
    ServerType.WEBDAV -> {
        val scheme = if (server.https) "HTTPS" else "HTTP"
        "$scheme · ${server.host}${sharePort(server)}"
    }
}

private fun sharePort(server: ServerConfig): String {
    val defaultPort = when (server.type) {
        ServerType.SMB -> 445
        ServerType.WEBDAV -> if (server.https) 443 else 80
    }
    return if (server.port in 1..0xFFFF && server.port != defaultPort) {
        ":${server.port}"
    } else {
        ""
    }
}

/** 铜色进度线（2dp）：底轨 + 铜色已播段 */
@Composable
fun CopperProgress(fraction: Float, trackColor: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(trackColor)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .background(PulseColors.Accent)
        )
    }
}

/** 最近播放横排卡（item_recent.xml）：长按移除 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecentCard(
    item: RecentItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val title = item.title.ifBlank { "未命名" }
    Column(
        modifier = Modifier
            .width(224.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        ThumbImage(
            uri = item.uri,
            serverId = item.serverId,
            isDirectory = false,
            title = title,
            iconRes = R.drawable.ic_movie,
            placeholderPadding = 14.dp,
            iconSize = 20.dp,
            titleSize = 16,
            titleMaxLines = 2,
            titleColor = PulseColors.TextPrimary,
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp),
        )
        CopperProgress(
            fraction = item.progress,
            trackColor = PulseColors.Track,
            modifier = Modifier.padding(top = 2.dp),
        )
        Text(
            text = title,
            color = PulseColors.TextPrimary,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        val remain = (item.duration - item.position).coerceAtLeast(0)
        Text(
            text = when {
                item.progress >= 0.98f -> "已看完"
                remain > 0 -> "还剩 " + formatRemain(remain)
                else -> "继续播放"
            },
            color = PulseColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

private fun formatRemain(ms: Long): String {
    val minutes = (ms / 60_000).coerceAtLeast(1)
    return if (minutes >= 60) "${minutes / 60} 小时 ${minutes % 60} 分" else "${minutes} 分钟"
}

/**
 * Billboard 继续播放：大图 + 左下标题 + 铜色进度线（activity_main continueRow）。
 * 无图时占位为左上播放图标，底部渐变 scrim 保证标题可读。
 */
@Composable
fun ContinueBillboard(
    item: RecentItem,
    label: String,
    onClick: () -> Unit,
) {
    val bitmap by rememberThumbBitmap(item.uri, item.serverId, isDirectory = false)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(160.dp)
            .padding(horizontal = 20.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(PulseColors.ThumbPlaceholder)
            .clickable { onClick() }
    ) {
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Image(
                painter = painterResource(R.drawable.ic_play),
                contentDescription = null,
                colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(18.dp)
                    .size(22.dp),
            )
        }
        // 底部 scrim（bg_scrim_bottom：#CC000000 → 透明，96dp）
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(96.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color(0xCC000000))
                    )
                )
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, bottom = 14.dp)
        ) {
            Text(
                text = item.title,
                color = PulseColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = label,
                color = PulseColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
            CopperProgress(
                fraction = item.progress,
                trackColor = Color(0x40FFFFFF),
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}
