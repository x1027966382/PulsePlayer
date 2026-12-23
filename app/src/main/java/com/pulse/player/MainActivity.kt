package com.pulse.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.pulse.player.data.DebugLog
import com.pulse.player.data.EntryListLogic
import com.pulse.player.data.FavoriteItem
import com.pulse.player.data.LocalVideoRepository
import com.pulse.player.data.MediaEntry
import com.pulse.player.data.PlaybackStore
import com.pulse.player.data.RecentItem
import com.pulse.player.data.ServerConfig
import com.pulse.player.data.ServerStore
import com.pulse.player.data.ServerType
import com.pulse.player.data.SettingsStore
import com.pulse.player.data.UpdateChecker
import com.pulse.player.net.SmbClient
import com.pulse.player.net.WebDavClient
import com.pulse.player.player.MpvPlayerActivity
import com.pulse.player.player.PlayerActivity
import com.pulse.player.ui.HeroCollapseLogic
import com.pulse.player.ui.UpdateDialog
import com.pulse.player.ui.copyTextToClipboard
import com.pulse.player.ui.home.EntryGridCell
import com.pulse.player.ui.home.EntryRow
import com.pulse.player.ui.home.RecentCard
import com.pulse.player.ui.home.ServerDialog
import com.pulse.player.ui.home.ServerRow
import com.pulse.player.ui.theme.PulseColors
import com.pulse.player.ui.theme.PulseTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 首页（Compose 版）：折叠 hero（继续播放/最近播放合并横排卡，第一条即
 * 继续播放）+ 本地/网络标签 + 搜索/排序状态/网格 + 列表（文件夹矮行）。
 *
 * 业务逻辑与旧 View 版逐项对应（浏览栈、搜索防抖、排序持久化、404 路径
 * 自愈、权限、崩溃提示、静默检查更新），只是状态改 mutableState 驱动重组。
 *
 * hero 折叠：自定义 NestedScrollConnection 消费列表滚动量，hero 内容只做
 * graphicsLayer 位移（滑到标题区下方被裁剪），不逐帧改 hero 自身布局高度；
 * 外层容器高度随折叠量收起，列表视口在 Compose 里只是重新布局可见项，
 * 不重绑条目，不重演旧 View 版改高度导致的滑动闪屏。松手半截 snap 到
 * 全开/全收（旧 AppBarLayout scroll|snap 的等价行为）。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var serverStore: ServerStore
    private lateinit var settings: SettingsStore
    private lateinit var playbackStore: PlaybackStore

    private var currentServer by mutableStateOf<ServerConfig?>(null)

    /** 当前列表的完整数据（未过滤），搜索/排序都基于它 */
    private var sourceEntries: List<MediaEntry> = emptyList()
    private var displayedEntries by mutableStateOf<List<MediaEntry>>(emptyList())
    private var showFolderInSubtitle by mutableStateOf(false)
    private var servers by mutableStateOf<List<ServerConfig>>(emptyList())

    private var query: String = ""
    private var searchText by mutableStateOf("")
    private var sortMode by mutableIntStateOf(SORT_NAME)
    private var sortAscending by mutableStateOf(false)
    private var gridMode by mutableStateOf(false)
    private var emptyText by mutableStateOf("")
    private var progressVisible by mutableStateOf(false)

    /** 继续播放的目标（最近一条没看完的记录，横排里排第一）与最近播放横排 */
    private var continueTarget by mutableStateOf<RecentItem?>(null)
    private var recents by mutableStateOf<List<RecentItem>>(emptyList())
    private var showRecent by mutableStateOf(false)

    /** 本机全部视频（带 folder），以及当前在看的本地文件夹；null = 文件夹总览 */
    private var localVideos: List<MediaEntry> = emptyList()
    private var localFolder by mutableStateOf<String?>(null)
    private var localLoaded = false

    /** false = 本地视频，true = 网络存储；favoritesTab 为真时显示收藏（优先） */
    private var networkTab by mutableStateOf(false)
    private var favoritesTab by mutableStateOf(false)

    /** 收藏 / 已看标记（列表行星/勾），onResume 与切换标记后刷新 */
    private var favoriteUris by mutableStateOf<Set<String>>(emptySet())
    private var watchedUris by mutableStateOf<Set<String>>(emptySet())
    /** 收藏页每条的服务器（收藏可来自不同服务器，播放列表逐条带） */
    private var favoriteServerByUri: Map<String, String> = emptyMap()

    /** 浏览栈：第一项是服务器根，后面每进一级目录压一项 */
    private val crumbs = mutableStateListOf<Crumb>()
    private var pathText by mutableStateOf("")

    private data class Crumb(val name: String, val target: String)

    /** true = 正在显示服务器列表，false = 正在浏览某台服务器的目录 */
    private var showingServerList by mutableStateOf(true)

    // hero 折叠量（px）：0 = 全展开，heroHeightPx = 全收起
    private var collapsePx by mutableFloatStateOf(0f)
    private var heroHeightPx by mutableFloatStateOf(0f)
    private val heroMaxCollapse: Float
        get() = if (showRecent) heroHeightPx else 0f

    /** 切标签/进出目录时回到顶部并展开 hero，避免旧滚动位置串到新列表 */
    private var resetScrollCounter by mutableIntStateOf(0)

    private fun resetHomeScroll() {
        collapsePx = 0f
        resetScrollCounter++
    }

    // 弹窗状态
    private var showSortDialog by mutableStateOf(false)
    private var showServerDialog by mutableStateOf(false)
    private var serverDialogExisting by mutableStateOf<ServerConfig?>(null)
    private var serverMenuTarget by mutableStateOf<ServerConfig?>(null)
    private var recentMenuTarget by mutableStateOf<RecentItem?>(null)
    private var entryMenuTarget by mutableStateOf<MediaEntry?>(null)
    private var entryInfoTarget by mutableStateOf<MediaEntry?>(null)
    private var deleteTarget by mutableStateOf<ServerConfig?>(null)
    private var connectError by mutableStateOf<String?>(null)
    private var pathFixOffer by mutableStateOf<PathFixOffer?>(null)
    private var testResult by mutableStateOf<TestResult?>(null)
    private var crashNotice by mutableStateOf<String?>(null)

    private data class PathFixOffer(
        val server: ServerConfig,
        val current: String,
        val path: String,
        val count: Int,
    )

    private data class TestResult(val server: ServerConfig, val message: String)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasVideoPermission()) loadLocalVideos() else showEmpty(getString(R.string.permission_denied))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        serverStore = ServerStore(this)
        settings = SettingsStore(this)
        playbackStore = PlaybackStore(this)
        gridMode = settings.gridView
        sortMode = settings.sortMode
        sortAscending = settings.sortAscending
        emptyText = getString(R.string.empty_local)

        setContent {
            PulseTheme {
                HomeScreen()
            }
        }

        if (hasVideoPermission()) {
            loadLocalVideos()
        } else {
            requestPermission()
        }
        val crash = DebugLog.consumeCrashNotice()
        if (crash != null) {
            crashNotice = crash
        } else {
            // 崩溃提示优先，两个弹窗不叠；静默检查明天还会再查
            checkUpdateSilently()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshMarks()
        if (favoritesTab) loadFavoriteEntries()
        refreshRecents()
    }

    private fun refreshMarks() {
        favoriteUris = playbackStore.favoriteUris()
        watchedUris = playbackStore.watchedUris()
    }

    /**
     * 启动静默检查更新：开关开且距上次满一天才查（尝试即记时间，失败不重试打扰）。
     * 只有发现未被忽略的新版才弹窗，其余情况只记日志。
     */
    private fun checkUpdateSilently() {
        val now = System.currentTimeMillis()
        if (!UpdateChecker.shouldSilentCheck(
                settings.autoUpdateCheck, settings.lastUpdateCheckAt, now
            )
        ) return
        settings.lastUpdateCheckAt = now
        val current = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        }.getOrDefault("")
        if (current.isBlank()) return
        Thread {
            val outcome = UpdateChecker.check(current)
            if (outcome is UpdateChecker.Outcome.UpdateAvailable &&
                outcome.release.tag != settings.skippedUpdateTag
            ) {
                runOnUiThread {
                    UpdateDialog.show(this, outcome.release, settings, current)
                }
            }
        }.start()
    }

    // ------------------------------------------------------------ 首页骨架

    @Composable
    private fun HomeScreen() {
        val listState = rememberLazyListState()
        val gridState = rememberLazyGridState()

        // 搜索防抖：150ms 内连打只算一次（旧版 Handler 防抖的等价物）
        LaunchedEffect(searchText) {
            delay(150L)
            val q = searchText.trim()
            if (q != query) {
                query = q
                applyEntries()
            }
        }
        // 切标签/进出目录回顶部（hero 展开在 resetHomeScroll 里同步做）
        LaunchedEffect(resetScrollCounter) {
            if (resetScrollCounter > 0) {
                runCatching { listState.scrollToItem(0) }
                runCatching { gridState.scrollToItem(0) }
            }
        }
        BackHandler(enabled = favoritesTab || currentServer != null || localFolder != null) {
            when {
                favoritesTab -> selectTab(false)
                currentServer != null && !showingServerList && crumbs.size > 1 -> navigateUp()
                currentServer != null -> showServerList()
                localFolder != null -> navigateUp()
            }
        }

        val nestedScrollConnection = remember {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    // 上滑先折叠 hero，折满后滚动量才交给列表
                    if (available.y < 0f && collapsePx < heroMaxCollapse) {
                        val consumed = minOf(-available.y, heroMaxCollapse - collapsePx)
                        collapsePx += consumed
                        return Offset(0f, -consumed)
                    }
                    return Offset.Zero
                }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource
                ): Offset {
                    // 下滑时列表已到顶的余量用来展开 hero
                    if (available.y > 0f && collapsePx > 0f) {
                        val expand = minOf(available.y, collapsePx)
                        collapsePx -= expand
                        return Offset(0f, expand)
                    }
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    // 半截停留 snap：按速度方向定去留，慢速松手按过半定
                    val max = heroMaxCollapse
                    if (max > 0f && collapsePx > 0f && collapsePx < max) {
                        val target = when {
                            available.y < -300f -> max
                            available.y > 300f -> 0f
                            collapsePx > max / 2f -> max
                            else -> 0f
                        }
                        animateCollapseTo(target)
                        return available
                    }
                    return Velocity.Zero
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(PulseColors.Bg)
                .nestedScroll(nestedScrollConnection)
        ) {
            Header()
            Hero()
            TabBar()
            if (!(networkTab && showingServerList)) {
                SearchBar()
            }
            if (!favoritesTab &&
                ((!networkTab && localFolder != null) || (currentServer != null && !showingServerList))
            ) {
                PathBar()
            }
            Box(modifier = Modifier.weight(1f)) {
                when {
                    networkTab && showingServerList -> ServerList(listState)
                    gridMode -> EntryGrid(gridState)
                    else -> EntryList(listState)
                }
                EmptyAndProgress()
            }
        }

        HomeDialogs()
    }

    private suspend fun animateCollapseTo(target: Float) {
        animate(
            initialValue = collapsePx,
            targetValue = target,
            animationSpec = tween(durationMillis = 250),
        ) { value, _ -> collapsePx = value }
    }

    /** 顶栏一行：品牌+标题同行，右侧只留设置（网络根另有加服务器）；调试日志已移入设置页 */
    @Composable
    private fun Header() {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 20.dp, top = 14.dp, end = 8.dp)
        ) {
            Text(
                text = stringResource(R.string.app_name),
                color = PulseColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.brand),
                color = PulseColors.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.8.sp,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp, top = 4.dp),
            )
            if (networkTab && showingServerList) {
                HeaderIcon(R.drawable.ic_add, R.string.add_server, PulseColors.TextPrimary) {
                    openServerDialog(null)
                }
            }
            HeaderIcon(R.drawable.ic_settings, R.string.cd_settings, PulseColors.TextPrimary) {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        }
    }

    @Composable
    private fun HeaderIcon(iconRes: Int, cdRes: Int, tint: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
        IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
            Image(
                painter = painterResource(iconRes),
                contentDescription = stringResource(cdRes),
                colorFilter = ColorFilter.tint(tint),
                modifier = Modifier.size(22.dp),
            )
        }
    }

    /**
     * 折叠 hero：外层容器高度 = 全高 - 折叠量并裁剪，内容固定全高只做
     * graphicsLayer 上移（底边锚定，滑到标题区下方），不逐帧重测内容。
     */
    @Composable
    private fun Hero() {
        if (!showRecent) return
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clipToBounds()
                // 可见高度 = 全高 - 折叠量，在 layout 阶段读状态，滚动不重组
                .layout { measurable, constraints ->
                    val visible = (heroHeightPx - collapsePx).toInt().coerceAtLeast(0)
                    val placeable = measurable.measure(
                        constraints.copy(minHeight = 0, maxHeight = visible)
                    )
                    layout(placeable.width, visible) { placeable.place(0, 0) }
                }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // 内容按无限高测量拿全高，容器只露未折叠部分
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(
                            constraints.copy(maxHeight = Int.MAX_VALUE)
                        )
                        if (heroHeightPx != placeable.height.toFloat()) {
                            heroHeightPx = placeable.height.toFloat()
                        }
                        layout(placeable.width, placeable.height) {
                            placeable.place(0, 0)
                        }
                    }
                    .graphicsLayer { translationY = -collapsePx }
            ) {
                if (showRecent) {
                    // 继续播放与最近播放合并：没看完的排第一条，不再单独占一屏 billboard
                    val ordered = continueTarget?.let { target ->
                        listOf(target) + recents.filterNot { it.uri == target.uri }
                    } ?: recents
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.continue_playing),
                            color = PulseColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "最近 ${ordered.size} 条",
                            color = PulseColors.TextSecondary,
                            fontSize = 11.sp,
                        )
                    }
                    LazyRow(
                        contentPadding = PaddingValues(start = 20.dp, end = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                    ) {
                        items(ordered, key = { it.uri }, contentType = { "recent" }) { item ->
                            RecentCard(
                                item = item,
                                onClick = { onRecentClick(item) },
                                onLongClick = { recentMenuTarget = item },
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun TabBar() {
        Row(modifier = Modifier.padding(start = 20.dp, top = 8.dp, end = 20.dp)) {
            TabLabel(R.string.tab_local, selected = !networkTab && !favoritesTab) {
                if (networkTab || favoritesTab) selectTab(false)
            }
            Spacer(modifier = Modifier.width(26.dp))
            TabLabel(R.string.tab_network, selected = networkTab && !favoritesTab) {
                if (!networkTab || favoritesTab) selectTab(true)
            }
            Spacer(modifier = Modifier.width(26.dp))
            TabLabel(R.string.tab_favorites, selected = favoritesTab) {
                if (!favoritesTab) showFavorites()
            }
        }
    }

    /** 文字标签 + 铜色下划线。IntrinsicSize.Min 让下划线 fillMaxWidth = 文字宽，
     *  否则在 Row 里会撑满整行把后面标签挤没（4.1 真机 bug）。 */
    @Composable
    private fun TabLabel(labelRes: Int, selected: Boolean, onClick: () -> Unit) {
        Column(
            modifier = Modifier
                .width(IntrinsicSize.Min)
                .height(48.dp)
                .clickable { onClick() }
                .padding(end = 4.dp),
            verticalArrangement = Arrangement.Bottom,
        ) {
            Text(
                text = stringResource(labelRes),
                color = if (selected) PulseColors.TextPrimary else PulseColors.TextSecondary,
                fontSize = 16.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(
                        if (selected) PulseColors.Accent
                        else androidx.compose.ui.graphics.Color.Transparent
                    )
            )
        }
    }

    @Composable
    private fun SearchBar() {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 20.dp, top = 14.dp, end = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .background(PulseColors.SearchBg, RoundedCornerShape(6.dp))
                    .border(1.dp, PulseColors.Stroke, RoundedCornerShape(6.dp))
                    .padding(start = 12.dp, end = 8.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_search),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                    modifier = Modifier.size(17.dp),
                )
                BasicTextField(
                    value = searchText,
                    onValueChange = { searchText = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = PulseColors.TextPrimary,
                        fontSize = 14.sp,
                    ),
                    cursorBrush = SolidColor(PulseColors.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    decorationBox = { inner ->
                        Box {
                            if (searchText.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.search_hint),
                                    color = PulseColors.TextSecondary,
                                    fontSize = 14.sp,
                                )
                            }
                            inner()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 8.dp),
                )
            }
            // 排序状态常显（「时间 ↓」），不用点开才知道当前排序
            val sortLabel = when (sortMode) {
                SORT_TIME -> "时间"
                SORT_SIZE -> "大小"
                else -> "名称"
            } + if (sortAscending) " ↑" else " ↓"
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clickable { showSortDialog = true }
                    .semantics {
                        contentDescription = "排序，当前$sortLabel"
                    }
                    .padding(horizontal = 8.dp)
            ) {
                Text(
                    text = sortLabel,
                    color = PulseColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
            IconButton(
                onClick = {
                    gridMode = !gridMode
                    settings.gridView = gridMode
                },
                modifier = Modifier.size(48.dp)
            ) {
                Image(
                    painter = painterResource(
                        if (gridMode) R.drawable.ic_list else R.drawable.ic_grid
                    ),
                    contentDescription = stringResource(R.string.cd_view),
                    colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }

    @Composable
    private fun PathBar() {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 10.dp, top = 8.dp, end = 20.dp, bottom = 2.dp)
        ) {
            IconButton(onClick = { navigateUp() }, modifier = Modifier.size(48.dp)) {
                Image(
                    painter = painterResource(R.drawable.ic_up),
                    contentDescription = stringResource(R.string.cd_back),
                    colorFilter = ColorFilter.tint(PulseColors.TextPrimary),
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = pathText,
                color = PulseColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    private fun EntryList(listState: androidx.compose.foundation.lazy.LazyListState) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(
                displayedEntries,
                key = { _, entry -> entry.uri },
                contentType = { _, entry -> if (entry.isDirectory) "dir" else "video" }
            ) { index, entry ->
                EntryRow(
                    entry = entry,
                    serverId = favoriteServerByUri[entry.uri]?.takeIf { it.isNotBlank() }
                        ?: currentServer?.id,
                    showFolder = showFolderInSubtitle,
                    isFavorite = entry.uri in favoriteUris,
                    isWatched = entry.uri in watchedUris,
                    onClick = { onEntryClick(entry) },
                    onLongClick = { entryMenuTarget = entry },
                )
                if (index < displayedEntries.lastIndex) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = PulseColors.Stroke,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }
        }
    }

    @Composable
    private fun EntryGrid(gridState: androidx.compose.foundation.lazy.grid.LazyGridState) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(
                displayedEntries,
                key = { _, entry -> entry.uri },
                contentType = { _, entry -> if (entry.isDirectory) "dir" else "video" }
            ) { _, entry ->
                EntryGridCell(
                    entry = entry,
                    serverId = favoriteServerByUri[entry.uri]?.takeIf { it.isNotBlank() }
                        ?: currentServer?.id,
                    showFolder = showFolderInSubtitle,
                    isFavorite = entry.uri in favoriteUris,
                    isWatched = entry.uri in watchedUris,
                    onClick = { onEntryClick(entry) },
                    onLongClick = { entryMenuTarget = entry },
                )
            }
        }
    }

    @Composable
    private fun ServerList(listState: androidx.compose.foundation.lazy.LazyListState) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(
                servers,
                key = { _, server -> server.id },
                contentType = { _, _ -> "server" }
            ) { index, server ->
                ServerRow(
                    server = server,
                    onClick = { onServerClick(server) },
                    onLongClick = { serverMenuTarget = server },
                )
                if (index < servers.lastIndex) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = PulseColors.Stroke,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }
        }
    }

    /** 空状态 + 加载指示（覆盖在列表区，加载时不显示空状态） */
    @Composable
    private fun EmptyAndProgress() {
        val serverMode = networkTab && showingServerList
        val isEmpty = if (serverMode) servers.isEmpty() else displayedEntries.isEmpty()
        if (isEmpty && !progressVisible) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 44.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_movie),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(PulseColors.TextSecondary),
                    modifier = Modifier
                        .size(40.dp)
                        .alpha(0.55f),
                )
                Text(
                    text = when {
                        serverMode -> getString(R.string.empty_servers)
                        query.isNotBlank() ->
                            getString(R.string.no_result) + "\n" +
                                getString(R.string.empty_search_hint)
                        else -> emptyText
                    },
                    color = PulseColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
        if (progressVisible) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    color = PulseColors.Accent,
                    modifier = Modifier.size(40.dp),
                )
            }
        }
    }

    // ------------------------------------------------------------ 弹窗

    @Composable
    private fun HomeDialogs() {
        if (showSortDialog) SortDialog()

        if (showServerDialog) {
            ServerDialog(
                existing = serverDialogExisting,
                onDismiss = { showServerDialog = false },
                onSave = { config ->
                    serverStore.save(config)
                    showServerDialog = false
                    toast("已保存，正在连接…")
                    if (!networkTab) selectTab(true)
                    openServer(config)
                },
                onTest = { config -> probe(config) },
                toast = { toast(it) },
            )
        }

        serverMenuTarget?.let { server ->
            MenuDialog(
                title = server.name,
                items = listOf("打开", "测试连接", "编辑", "删除"),
                onDismiss = { serverMenuTarget = null },
            ) { which ->
                serverMenuTarget = null
                when (which) {
                    0 -> openServer(server)
                    1 -> testServer(server)
                    2 -> openServerDialog(server)
                    3 -> deleteTarget = server
                }
            }
        }

        recentMenuTarget?.let { item ->
            MenuDialog(
                title = item.title.ifBlank { "未命名" },
                items = listOf("从最近播放中移除"),
                onDismiss = { recentMenuTarget = null },
                showCancel = true,
            ) {
                recentMenuTarget = null
                playbackStore.removeRecent(item.uri)
                refreshRecents()
            }
        }

        entryMenuTarget?.let { entry ->
            val items = if (entry.isDirectory) {
                listOf("打开", "复制路径")
            } else {
                listOf(
                    "软解播放",
                    if (entry.uri in favoriteUris) "取消收藏" else "收藏",
                    if (entry.uri in watchedUris) "标记未看" else "标记已看",
                    "信息",
                    "复制路径"
                )
            }
            MenuDialog(
                title = entry.name,
                items = items,
                onDismiss = { entryMenuTarget = null },
                showCancel = true,
            ) { which ->
                entryMenuTarget = null
                when (items[which]) {
                    "打开" -> onEntryClick(entry)
                    "软解播放" -> playEntry(entry, softDecode = true)
                    "收藏", "取消收藏" -> toggleFavorite(entry)
                    "标记已看", "标记未看" -> toggleWatched(entry)
                    "信息" -> entryInfoTarget = entry
                    "复制路径" -> copyToClipboard(
                        if (entry.isLocalFolder) entry.folder else entry.uri
                    )
                }
            }
        }

        entryInfoTarget?.let { entry ->
            AlertDialog(
                onDismissRequest = { entryInfoTarget = null },
                containerColor = PulseColors.DialogSurface,
                title = { Text(entry.name, color = PulseColors.TextPrimary) },
                text = {
                    Text(
                        buildString {
                            append(
                                when {
                                    entry.isLocalFolder -> "本地文件夹 · ${entry.count} 个视频"
                                    entry.isDirectory -> "文件夹"
                                    else -> "视频"
                                }
                            )
                            if (entry.size > 0) {
                                append("\n大小 ${com.pulse.player.util.TextFormat.formatSize(entry.size)}")
                            }
                            if (entry.duration > 0) {
                                append(
                                    "\n时长 " +
                                        com.pulse.player.util.TextFormat.formatDuration(entry.duration)
                                )
                            }
                            if (entry.folder.isNotBlank()) append("\n目录 ${entry.folder}")
                            currentServer?.let { append("\n服务器 ${it.name}") }
                            if (!entry.isDirectory) {
                                append(
                                    "\n状态 " + listOfNotNull(
                                        "已收藏".takeIf { entry.uri in favoriteUris },
                                        "已看".takeIf { entry.uri in watchedUris }
                                    ).joinToString(" · ").ifBlank { "未收藏 · 未看" }
                                )
                            }
                            append("\n路径 ${if (entry.isLocalFolder) entry.folder else entry.uri}")
                        },
                        color = PulseColors.TextSecondary,
                    )
                },
                confirmButton = {
                    TextButton(onClick = { entryInfoTarget = null }) { Text("知道了") }
                },
            )
        }

        deleteTarget?.let { server ->
            AlertDialog(
                onDismissRequest = { deleteTarget = null },
                containerColor = PulseColors.DialogSurface,
                title = { Text("删除服务器", color = PulseColors.TextPrimary) },
                text = {
                    Text(
                        "不再保存「${server.name}」的连接信息？",
                        color = PulseColors.TextSecondary,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        deleteTarget = null
                        serverStore.delete(server.id)
                        showServerList()
                    }) { Text("删除") }
                },
                dismissButton = {
                    TextButton(onClick = { deleteTarget = null }) { Text("取消") }
                },
            )
        }

        connectError?.let { message ->
            AlertDialog(
                onDismissRequest = { connectError = null },
                containerColor = PulseColors.DialogSurface,
                title = { Text("连接失败", color = PulseColors.TextPrimary) },
                text = { Text(message, color = PulseColors.TextSecondary) },
                confirmButton = {
                    Row {
                        TextButton(onClick = {
                            connectError = null
                            browse()
                        }) { Text("重试") }
                        TextButton(onClick = {
                            connectError = null
                            copyToClipboard(message)
                        }) { Text("复制") }
                        TextButton(onClick = {
                            connectError = null
                            currentServer?.let { openServerDialog(it) }
                        }) { Text("编辑服务器") }
                    }
                },
            )
        }

        pathFixOffer?.let { offer ->
            AlertDialog(
                onDismissRequest = { pathFixOffer = null },
                containerColor = PulseColors.DialogSurface,
                title = { Text("路径不对，但我试出来了", color = PulseColors.TextPrimary) },
                text = {
                    Text(
                        "「${offer.current}」这台服务器上没有。\n" +
                            "自动试到「${offer.path}」，那里有 ${offer.count} 项。\n\n" +
                            "要不要改用它重新连接？",
                        color = PulseColors.TextSecondary,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        pathFixOffer = null
                        val fixed = offer.server.copy(basePath = offer.path)
                        serverStore.save(fixed)
                        openServer(fixed)
                    }) { Text("改用 ${offer.path}") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        pathFixOffer = null
                        openServerDialog(offer.server)
                    }) { Text("手动改") }
                },
            )
        }

        testResult?.let { result ->
            AlertDialog(
                onDismissRequest = { testResult = null },
                containerColor = PulseColors.DialogSurface,
                title = { Text("测试结果", color = PulseColors.TextPrimary) },
                text = { Text(result.message, color = PulseColors.TextSecondary) },
                confirmButton = {
                    Row {
                        TextButton(onClick = {
                            testResult = null
                            copyToClipboard(result.message)
                        }) { Text("复制") }
                        TextButton(onClick = {
                            testResult = null
                            openServerDialog(result.server)
                        }) { Text("编辑") }
                        TextButton(onClick = { testResult = null }) { Text("知道了") }
                    }
                },
            )
        }

        crashNotice?.let { notice ->
            AlertDialog(
                onDismissRequest = { crashNotice = null },
                containerColor = PulseColors.DialogSurface,
                title = { Text("上次异常退出", color = PulseColors.TextPrimary) },
                text = { Text(notice, color = PulseColors.TextSecondary) },
                confirmButton = {
                    TextButton(onClick = {
                        crashNotice = null
                        copyToClipboard(DebugLog.dump())
                    }) { Text("复制日志") }
                },
                dismissButton = {
                    TextButton(onClick = { crashNotice = null }) { Text("知道了") }
                },
            )
        }
    }

    /** 长按菜单：标题 + 选项列（旧 setItems 等价物） */
    @Composable
    private fun MenuDialog(
        title: String,
        items: List<String>,
        onDismiss: () -> Unit,
        showCancel: Boolean = false,
        onPick: (Int) -> Unit,
    ) {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = PulseColors.DialogSurface,
            title = {
                Text(
                    text = title,
                    color = PulseColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column {
                    items.forEachIndexed { index, label ->
                        Text(
                            text = label,
                            color = PulseColors.TextPrimary,
                            fontSize = 15.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(index) }
                                .padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                if (showCancel) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                }
            },
        )
    }

    /** 排序：选排序键 + 升/降序开关，选完持久化（跨启动保持） */
    @Composable
    private fun SortDialog() {
        var radioIndex by remember { mutableIntStateOf(sortMode) }
        var descending by remember { mutableStateOf(!sortAscending) }
        val keys = listOf(
            stringResource(R.string.sort_name),
            stringResource(R.string.sort_time),
            stringResource(R.string.sort_size),
        )
        AlertDialog(
            onDismissRequest = { showSortDialog = false },
            containerColor = PulseColors.DialogSurface,
            title = {
                Text(
                    text = stringResource(R.string.cd_sort),
                    color = PulseColors.TextPrimary,
                )
            },
            text = {
                Column {
                    keys.forEachIndexed { index, label ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { radioIndex = index }
                                .padding(vertical = 6.dp)
                        ) {
                            RadioButton(
                                selected = index == radioIndex,
                                onClick = { radioIndex = index },
                            )
                            Text(
                                text = label,
                                color = PulseColors.TextPrimary,
                                fontSize = 15.sp,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { descending = !descending }
                            .padding(top = 12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.sort_descending),
                            color = PulseColors.TextPrimary,
                            fontSize = 14.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = descending,
                            onCheckedChange = { descending = it },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showSortDialog = false
                    sortMode = radioIndex
                    sortAscending = !descending
                    settings.sortMode = sortMode
                    settings.sortAscending = sortAscending
                    applyEntries()
                }) { Text(stringResource(R.string.sort_apply)) }
            },
            dismissButton = {
                TextButton(onClick = { showSortDialog = false }) { Text("取消") }
            },
        )
    }

    // ------------------------------------------------------------ 搜索 / 排序 / 视图

    /** 切换「本地 / 网络」分段 */
    private fun selectTab(network: Boolean) {
        favoritesTab = false
        favoriteServerByUri = emptyMap()
        networkTab = network
        resetHomeScroll()
        if (network) showNetworkRoot() else showLocal()
    }

    /** 收藏标签：跨本地/各服务器的收藏条目平铺，搜索/排序照常可用 */
    private fun showFavorites() {
        favoritesTab = true
        networkTab = false
        currentServer = null
        showingServerList = true
        crumbs.clear()
        resetHomeScroll()
        emptyText = "还没有收藏\n长按任意视频，选「收藏」就会出现在这里"
        refreshMarks()
        loadFavoriteEntries()
        refreshRecents()
    }

    private fun loadFavoriteEntries() {
        val favorites = playbackStore.favorites()
        favoriteServerByUri = favorites.associate { it.uri to it.serverId.orEmpty() }
        submitEntries(favorites.map {
            MediaEntry(
                name = it.title,
                uri = it.uri,
                isDirectory = false,
                size = it.size,
                duration = it.duration
            )
        })
    }

    private fun toggleFavorite(entry: MediaEntry) {
        val nowFavorite = playbackStore.toggleFavorite(
            FavoriteItem(
                uri = entry.uri,
                title = entry.name,
                serverId = favoriteServerByUri[entry.uri]?.takeIf { it.isNotBlank() }
                    ?: currentServer?.id,
                size = entry.size,
                duration = entry.duration
            )
        )
        refreshMarks()
        if (favoritesTab) loadFavoriteEntries()
        toast(if (nowFavorite) "已收藏" else "已取消收藏")
    }

    private fun toggleWatched(entry: MediaEntry) {
        val nowWatched = entry.uri !in watchedUris
        playbackStore.setWatched(entry.uri, nowWatched)
        refreshMarks()
        toast(if (nowWatched) "已标记已看" else "已标记未看")
    }

    /** 把一份完整数据交给列表：先过滤再排序，然后统一处理空状态 */
    private fun submitEntries(list: List<MediaEntry>) {
        sourceEntries = list
        applyEntries()
    }

    /** 搜索/排序计算任务：新请求取消旧的，防旧结果覆盖新结果（竞态） */
    private var applyJob: Job? = null

    private fun applyEntries() {
        // 本地文件夹总览里搜索时，跨所有文件夹搜视频，比只过滤文件夹名有用
        val localRootSearch = !favoritesTab && currentServer == null &&
            localFolder == null && query.isNotBlank()
        val base = if (localRootSearch) localVideos else sourceEntries
        // 「全部视频」和跨文件夹搜索结果里，副标题带上所属文件夹
        showFolderInSubtitle = !favoritesTab && (localRootSearch ||
            (currentServer == null && localFolder == FOLDER_ALL))
        // 快照入参：后台计算期间 query/排序再变，由新任务接管，本任务取消
        val q = query
        val mode = sortMode
        val asc = sortAscending
        applyJob?.cancel()
        // 大库 filter+sort 放后台线程，不卡主线程滚动/输入
        applyJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                EntryListLogic.filterAndSort(
                    base = base,
                    query = q,
                    sortMode = mode,
                    ascending = asc,
                    pinnedUri = MediaEntry.LOCAL_FOLDER_PREFIX + FOLDER_ALL
                )
            }
            displayedEntries = result
        }
    }

    // ------------------------------------------------------------ 最近播放

    private fun refreshRecents() {
        val items = playbackStore.recents()
        // 本地根与网络根都显示最近播放；进本地文件夹/服务器目录才隐藏
        val show = !favoritesTab && HeroCollapseLogic.shouldShowRecent(
            hasItems = items.isNotEmpty(),
            inLocalFolder = localFolder != null,
            inRemoteDirectory = crumbs.isNotEmpty()
        )
        showRecent = show
        if (show) recents = items.take(8)
        refreshContinueRow(if (show) items else emptyList())
        if (!show) collapsePx = 0f
    }

    /** 横排第一条「继续播放」：最近一条没看完的（>30s 且离结尾 >30s） */
    private fun refreshContinueRow(candidates: List<RecentItem>) {
        continueTarget = candidates.firstOrNull {
            it.position > 30_000L && (it.duration <= 0 || it.position < it.duration - 30_000L)
        }
    }

    private fun onRecentClick(item: RecentItem) {
        // 最近播放本身就是一个列表：按当前显示顺序带过去，serverId 逐条带上，跨服务器也能切
        val recentList = playbackStore.recents().take(8)
        val index = recentList.indexOfFirst { it.uri == item.uri }
        startActivity(
            Intent(this, PlayerActivity::class.java).apply {
                putExtra(PlayerActivity.EXTRA_URI, item.uri)
                putExtra(PlayerActivity.EXTRA_TITLE, item.title)
                item.serverId?.let { putExtra(PlayerActivity.EXTRA_SERVER_ID, it) }
                putStringArrayListExtra(
                    PlayerActivity.EXTRA_URIS, ArrayList(recentList.map { it.uri })
                )
                putStringArrayListExtra(
                    PlayerActivity.EXTRA_TITLES, ArrayList(recentList.map { it.title })
                )
                putStringArrayListExtra(
                    PlayerActivity.EXTRA_SERVER_IDS,
                    ArrayList(recentList.map { it.serverId.orEmpty() })
                )
                putExtra(PlayerActivity.EXTRA_INDEX, index.coerceAtLeast(0))
            }
        )
    }

    // ------------------------------------------------------------ 本地视频

    private fun hasVideoPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermission() {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permissionLauncher.launch(permissions)
    }

    private fun loadLocalVideos() {
        lifecycleScope.launch {
            progressVisible = true
            val videos = runCatching { LocalVideoRepository.loadVideos(this@MainActivity) }
                .getOrDefault(emptyList())
            progressVisible = false
            localVideos = videos
            localLoaded = true
            renderLocal()
        }
    }

    // 文件夹分组缓存：localVideos 不变时复用，避免每次 render 重复 groupBy 全库
    private var cachedGroupsFor: List<MediaEntry>? = null
    private var cachedGroups: Map<String, List<MediaEntry>> = emptyMap()

    private fun folderGroups(videos: List<MediaEntry>): Map<String, List<MediaEntry>> {
        if (cachedGroupsFor === videos) return cachedGroups
        return videos.groupBy { it.folder }.also {
            cachedGroupsFor = videos
            cachedGroups = it
        }
    }

    private fun folderLabel(key: String): String = when {
        key == FOLDER_ALL -> getString(R.string.all_videos)
        key.isBlank() -> getString(R.string.local_root_folder)
        else -> key
    }

    /** 本机标签页：总览显示文件夹，进到某个文件夹后显示里面的视频 */
    private fun renderLocal() {
        favoritesTab = false
        resetHomeScroll()
        currentServer = null
        showingServerList = true
        crumbs.clear()
        val folder = localFolder
        if (folder == null) {
            emptyText = getString(R.string.empty_local)
            showFolderInSubtitle = false
            submitEntries(buildFolderEntries())
        } else {
            pathText = getString(R.string.local_library) + " / " + folderLabel(folder)
            emptyText = getString(R.string.empty_folder)
            submitEntries(
                if (folder == FOLDER_ALL) localVideos else localVideos.filter { it.folder == folder }
            )
        }
        refreshRecents()
    }

    /** 文件夹总览：每个目录一个虚拟条目，带视频数、总大小、最新修改时间 */
    private fun buildFolderEntries(): List<MediaEntry> {
        if (localVideos.isEmpty()) return emptyList()
        val all = MediaEntry.localFolder(
            name = getString(R.string.all_videos),
            folder = FOLDER_ALL,
            count = localVideos.size,
            size = localVideos.sumOf { if (it.size > 0) it.size else 0L },
            modified = localVideos.maxOfOrNull { it.modified } ?: 0L
        )
        return listOf(all) + folderGroups(localVideos).map { (folder, list) ->
            MediaEntry.localFolder(
                name = folderLabel(folder),
                folder = folder,
                count = list.size,
                size = list.sumOf { if (it.size > 0) it.size else 0L },
                modified = list.maxOfOrNull { it.modified } ?: 0L
            )
        }
    }

    private fun showLocal() {
        localFolder = null
        currentServer = null
        showingServerList = true
        crumbs.clear()
        refreshRecents()
        if (localLoaded) {
            loadLocalVideos()
        } else if (hasVideoPermission()) {
            loadLocalVideos()
        } else {
            requestPermission()
        }
    }

    // ------------------------------------------------------------ 网络存储

    private fun showNetworkRoot() {
        val server = currentServer
        if (server == null || crumbs.isEmpty()) {
            showServerList()
        } else {
            browse()
        }
    }

    private fun showServerList() {
        favoritesTab = false
        resetHomeScroll()
        currentServer = null
        showingServerList = true
        crumbs.clear()
        // 服务器列表是网络根：最近播放照常显示在上面，不留空位
        refreshRecents()
        servers = serverStore.loadAll()
    }

    private fun openServer(server: ServerConfig) {
        DebugLog.log(
            "UI",
            "打开服务器：${server.name}（${server.type} ${server.host}:${server.port}，" +
                "路径=${if (server.type == ServerType.WEBDAV) server.basePath.ifBlank { "/" } else server.share.ifBlank { "(列共享)" }}，" +
                "HTTPS=${server.https}，忽略证书=${server.allowInsecure}）"
        )
        resetHomeScroll()
        currentServer = server
        showingServerList = false
        crumbs.clear()
        crumbs += when (server.type) {
            ServerType.SMB -> Crumb(
                server.name,
                if (server.share.isBlank()) "" else server.share.trim('/') + "/"
            )
            ServerType.WEBDAV -> Crumb(server.name, WebDavClient(server).baseUrl())
        }
        browse()
    }

    private fun browse() {
        resetHomeScroll()
        val server = currentServer ?: return
        val target = crumbs.lastOrNull()?.target ?: ""
        showingServerList = false
        refreshRecents()
        progressVisible = true

        lifecycleScope.launch {
            try {
                val entries = when (server.type) {
                    ServerType.SMB -> SmbClient.list(server, target)
                    ServerType.WEBDAV -> WebDavClient(server).list(target)
                }
                emptyText = getString(R.string.empty_folder)
                submitEntries(entries)
            } catch (e: Exception) {
                emptyText = getString(R.string.empty_folder)
                submitEntries(emptyList())
                progressVisible = false
                val message = e.message ?: e.javaClass.simpleName
                // 404 基本都是挂载路径不对，直接帮用户试一遍常见路径，别让他自己猜
                if (server.type == ServerType.WEBDAV && message.contains("404") && !probingPath) {
                    offerPathFix(server, message)
                } else {
                    showConnectError(message)
                }
                updateBreadcrumb()
                return@launch
            }
            progressVisible = false
            updateBreadcrumb()
        }
    }

    private var probingPath = false

    /** 404 时自动在同一个 host:port 上试常见挂载路径，找到就一键切换；全都失败则逐条报告原因 */
    private fun offerPathFix(server: ServerConfig, rawMessage: String) {
        probingPath = true
        lifecycleScope.launch {
            progressVisible = true
            val result = runCatching { WebDavClient(server).findWorkingBase(skipPath = server.basePath) }.getOrNull()
            progressVisible = false
            probingPath = false

            if (result == null || result.foundPath == null) {
                // 连 "/" 都不通，说明问题不在路径，把每个候选的返回亮出来
                val report = result?.attempts.orEmpty()
                    .filter { it.contains("401") || it.contains("403") || it.contains("404") || it.contains("不是") || it.contains("超时") || it.contains("连不上") || it.contains("证书") }
                    .distinct()
                    .take(6)
                    .joinToString("\n")
                showConnectError(
                    rawMessage + if (report.isBlank()) "" else "\n\n―― 自动排查了这些路径，全部失败：\n$report\n\n" +
                        "连根路径「/」都不是 WebDAV，多半是 NAS 上的 WebDAV 服务没开（群晖：套件中心 → WebDAV Server → 启用），" +
                        "或者手机开着 VPN 把局域网流量劫走了。"
                )
                return@launch
            }
            val path = result.foundPath
            val count = result.itemCount
            val current = server.basePath.trim().ifBlank { "/" }
            if (path == current) {
                showConnectError(rawMessage)
                return@launch
            }
            pathFixOffer = PathFixOffer(server, current, path, count)
        }
    }

    /** 连接失败时给完整原因 + 就地编辑入口 + 一键复制，比一行 Toast 有用得多 */
    private fun showConnectError(message: String) {
        connectError = message
        DebugLog.log("UI", "连接失败弹窗：${message.lineSequence().firstOrNull()}")
    }

    private fun copyToClipboard(text: String) {
        copyTextToClipboard(this, text)
        Toast.makeText(this, "已复制，可以直接粘贴给别人", Toast.LENGTH_SHORT).show()
    }

    private fun updateBreadcrumb() {
        val names = crumbs.map { it.name }
        pathText = when {
            names.isEmpty() -> currentServer?.name.orEmpty()
            names.size <= 3 -> names.joinToString(" / ")
            else -> names.first() + " / … / " + names.takeLast(2).joinToString(" / ")
        }
    }

    private fun navigateUp() {
        if (currentServer == null) {
            // 本地文件夹 → 回到文件夹总览
            if (localFolder != null) {
                localFolder = null
                searchText = ""
                query = ""
                renderLocal()
            }
            return
        }
        if (crumbs.size <= 1) {
            showServerList()
            return
        }
        crumbs.removeAt(crumbs.lastIndex)
        browse()
    }

    private fun onServerClick(server: ServerConfig) {
        openServer(server)
    }

    private fun testServer(server: ServerConfig) {
        lifecycleScope.launch {
            progressVisible = true
            val result = probe(server)
            progressVisible = false
            testResult = TestResult(server, result)
        }
    }

    /** 真连一次，返回给人看的结果 */
    private suspend fun probe(config: ServerConfig): String = try {
        val entries = when (config.type) {
            ServerType.SMB -> {
                val path = if (config.share.isBlank()) "" else config.share.trim('/') + "/"
                SmbClient.list(config, path)
            }
            ServerType.WEBDAV -> WebDavClient(config).list(WebDavClient(config).baseUrl())
        }
        val preview = entries.take(5).joinToString("\n") {
            (if (it.isDirectory) "📁 " else "🎬 ") + it.name
        }
        buildString {
            append("✅ 连接成功\n")
            append(
                when (config.type) {
                    ServerType.SMB -> "SMB  ${config.host}:445\n"
                    ServerType.WEBDAV -> "WebDAV  ${WebDavClient(config).baseUrl()}\n"
                }
            )
            append("本层共 ${entries.size} 项")
            if (preview.isNotBlank()) append("\n\n").append(preview)
        }
    } catch (e: Exception) {
        "❌ ${e.message ?: e.javaClass.simpleName}"
    }

    private fun openServerDialog(existing: ServerConfig?) {
        serverDialogExisting = existing
        showServerDialog = true
    }

    // ------------------------------------------------------------ 播放入口

    private fun onEntryClick(entry: MediaEntry) {
        val server = currentServer
        // 本机文件夹：进到目录里看视频
        if (entry.isLocalFolder) {
            localFolder = entry.folder
            searchText = ""
            query = ""
            renderLocal()
            return
        }
        if (entry.isDirectory) {
            val parent = crumbs.lastOrNull()?.target ?: ""
            val next = when (server?.type) {
                // WebDAV 直接用服务器给的 href，不做任何字符串拼接
                ServerType.WEBDAV -> entry.uri
                // SMB 用「当前路径 + 子目录名」
                else -> parent + entry.name.trimEnd('/') + "/"
            }
            crumbs += Crumb(entry.name, next)
            browse()
            return
        }
        playEntry(entry, softDecode = false)
    }

    /**
     * 播当前列表里的一个视频：把当前列表所有视频一起带进播放页
     * （列表/上下首），服务器逐条带（收藏页可跨服务器）。
     * [softDecode] 为真时直接进 libmpv 软解页（长按菜单「软解播放」）。
     */
    private fun playEntry(entry: MediaEntry, softDecode: Boolean) {
        val videos = displayedEntries.filter { !it.isDirectory }
        val index = videos.indexOfFirst { it.uri == entry.uri }.coerceAtLeast(0)
        val servers = videos.map {
            favoriteServerByUri[it.uri]?.takeIf { id -> id.isNotBlank() }
                ?: currentServer?.id.orEmpty()
        }
        if (softDecode) {
            startActivity(
                MpvPlayerActivity.intent(
                    this, entry.uri, entry.name,
                    servers.getOrNull(index)?.takeIf { it.isNotBlank() },
                    videos.map { it.uri }, videos.map { it.name }, servers, index
                )
            )
            return
        }
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_URI, entry.uri)
            putExtra(PlayerActivity.EXTRA_TITLE, entry.name)
            servers.getOrNull(index)?.takeIf { it.isNotBlank() }
                ?.let { putExtra(PlayerActivity.EXTRA_SERVER_ID, it) }
            putStringArrayListExtra(
                PlayerActivity.EXTRA_URIS, ArrayList(videos.map { it.uri })
            )
            putStringArrayListExtra(
                PlayerActivity.EXTRA_TITLES, ArrayList(videos.map { it.name })
            )
            putStringArrayListExtra(
                PlayerActivity.EXTRA_SERVER_IDS, ArrayList(servers)
            )
            putExtra(PlayerActivity.EXTRA_INDEX, index)
        })
    }

    private fun showEmpty(message: String) {
        emptyText = message
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private companion object {
        /** 虚拟的「全部视频」文件夹 */
        const val FOLDER_ALL = "__all__"

        const val SORT_NAME = EntryListLogic.SORT_NAME
        const val SORT_TIME = EntryListLogic.SORT_TIME
        const val SORT_SIZE = EntryListLogic.SORT_SIZE
    }
}
