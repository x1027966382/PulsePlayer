package com.pulse.player.ui.home

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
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
import com.pulse.player.ui.VideoThumbLoader
import com.pulse.player.ui.theme.PulseColors
import com.pulse.player.util.TextFormat

/**
 * 首页列表条目（Compose 版）：视频行 / 文件夹矮行 / 网格格 / 服务器行 /
 * 继续播放横排卡。尺寸、字号、颜色逐项对照旧 item_*.xml 与适配器逻辑，
 * 缩略图走 VideoThumbLoader.loadBitmap + produceState，取不到图退回
 * 纯色+片名排版占位（与旧版一致，不用假图）。
 */

/**
 * 缩略图状态：首帧先查内存缓存防闪占位，未命中再异步抽帧。
 * [large] 分级：列表行小图 320×180，网格/最近/billboard 大图 480×270；
 * 小图首帧可先用已缓存的大图顶上（防闪占位），随后换成小图省内存。
 * produceState 取消（条目滚出）会传导到 loadBitmap 摘等待者/出队。
 */
@Composable
fun rememberThumbBitmap(
    uri: String,
    serverId: String?,
    isDirectory: Boolean,
    large: Boolean = false
): State<Bitmap?> {
    val context = LocalContext.current
    fun firstFrame(): Bitmap? = when {
        isDirectory -> null
        else -> VideoThumbLoader.cached(uri, large)
            ?: if (!large) VideoThumbLoader.cached(uri, true) else null
    }
    return produceState<Bitmap?>(
        initialValue = firstFrame(),
        uri, serverId, isDirectory, large,
    ) {
        // uri 变化时先清掉上一张图（produceState 换 key 会保留旧 value）
        value = firstFrame()
        if (!isDirectory && VideoThumbLoader.cached(uri, large) == null) {
            VideoThumbLoader.loadBitmap(context, uri, serverId, isDirectory, large)
                ?.let { value = it }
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
    large: Boolean = false,
) {
    val bitmap by rememberThumbBitmap(uri, serverId, isDirectory, large)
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

private fun entrySubtitle(entry: MediaEntry, showFolder: Boolean): String = when {
    entry.isLocalFolder -> buildString {
        append("${entry.count} 个视频")
        if (entry.size > 0) append(" · ${TextFormat.formatSize(entry.size)}")
    }
    entry.isDirectory -> "文件夹"
    else -> buildString {
        if (entry.duration > 0) append("${TextFormat.formatDuration(entry.duration)} · ")
        if (entry.size > 0) append(TextFormat.formatSize(entry.size))
        if (showFolder && entry.folder.isNotBlank()) {
            if (isNotEmpty() && !endsWith("· ")) append(" · ")
            append(entry.folder)
        }
        if (isEmpty()) append("视频")
    }
}

/** 列表行副标题：时长已移到行尾右对齐，这里只剩大小/所属文件夹 */
private fun entryRowSubtitle(entry: MediaEntry, showFolder: Boolean): String = buildString {
    if (entry.size > 0) append(TextFormat.formatSize(entry.size))
    if (showFolder && entry.folder.isNotBlank()) {
        if (isNotEmpty()) append(" · ")
        append(entry.folder)
    }
    if (isEmpty()) append("视频")
}

/** 收藏星 / 已看勾小标记（列表行与网格共用） */
@Composable
private fun MarkBadges(isFavorite: Boolean, isWatched: Boolean, modifier: Modifier = Modifier) {
    if (!isFavorite && !isWatched) return
    Row(modifier = modifier) {
        if (isFavorite) {
            Image(
                painter = painterResource(R.drawable.ic_star),
                contentDescription = "已收藏",
                colorFilter = ColorFilter.tint(PulseColors.Accent),
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = "收藏",
                color = PulseColors.Accent,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 3.dp, end = 8.dp),
            )
        }
        if (isWatched) {
            Image(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = "已看",
                colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = "已看",
                color = PulseColors.TextSecondary,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 3.dp),
            )
        }
    }
}

private fun entryIcon(entry: MediaEntry): Int =
    if (entry.isDirectory) R.drawable.ic_folder else R.drawable.ic_movie

/**
 * 列表行：文件夹是纯文字矮行（不占缩略图位，首屏多露几行）；
 * 视频行缩略图 + 片名拿完整宽度，时长右对齐（去编号列）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EntryRow(
    entry: MediaEntry,
    serverId: String?,
    showFolder: Boolean,
    isFavorite: Boolean = false,
    isWatched: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
) {
    if (entry.isDirectory) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 20.dp, vertical = 10.dp)
        ) {
            Image(
                painter = painterResource(R.drawable.ic_folder),
                contentDescription = null,
                colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = entry.name,
                color = PulseColors.TextPrimary,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            )
            Text(
                text = entrySubtitle(entry, showFolder),
                color = PulseColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
            )
            Image(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(16.dp),
            )
        }
        return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        ThumbImage(
            uri = entry.uri,
            serverId = serverId,
            isDirectory = false,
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
                text = entryRowSubtitle(entry, showFolder),
                color = PulseColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
            MarkBadges(
                isFavorite = isFavorite,
                isWatched = isWatched,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (entry.duration > 0) {
            Text(
                text = TextFormat.formatDuration(entry.duration),
                color = PulseColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

/** 文件/视频网格格（item_entry_grid.xml） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EntryGridCell(
    entry: MediaEntry,
    serverId: String?,
    showFolder: Boolean,
    isFavorite: Boolean = false,
    isWatched: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 6.dp, vertical = 10.dp)
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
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
            large = true,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f),
        )
        if (isFavorite || isWatched) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xB3000000))
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                MarkBadges(isFavorite = isFavorite, isWatched = isWatched)
            }
        }
        }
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

/** 服务器平铺行（item_server.xml）：名称 + 眉题类型，长按出菜单（去编号列） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ServerRow(
    server: ServerConfig,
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

/**
 * 继续播放/最近播放横排卡：16:9 缩略图右上角「剩 xx」角标 + 铜色进度线，
 * 标题下「看到 xx」。长按移除。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecentCard(
    item: RecentItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val title = item.title.ifBlank { "未命名" }
    val remain = (item.duration - item.position).coerceAtLeast(0)
    Column(
        modifier = Modifier
            .width(196.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            ThumbImage(
                uri = item.uri,
                serverId = item.serverId,
                isDirectory = false,
                title = title,
                iconRes = R.drawable.ic_movie,
                placeholderPadding = 12.dp,
                iconSize = 18.dp,
                titleSize = 14,
                titleMaxLines = 2,
                titleColor = PulseColors.TextPrimary,
                large = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f),
            )
            val badge = when {
                item.progress >= 0.98f -> "已看完"
                remain > 0 -> "剩 " + TextFormat.formatDuration(remain)
                else -> null
            }
            if (badge != null) {
                Text(
                    text = badge,
                    color = PulseColors.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xB3000000))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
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
        Text(
            text = if (item.position > 0) {
                "看到 " + TextFormat.formatDuration(item.position)
            } else {
                "继续播放"
            },
            color = PulseColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
