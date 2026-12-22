package com.pulse.player

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pulse.player.data.DebugLog
import com.pulse.player.data.EntryListLogic
import com.pulse.player.data.LocalVideoRepository
import com.pulse.player.data.MediaEntry
import com.pulse.player.data.PlaybackStore
import com.pulse.player.data.RecentItem
import com.pulse.player.data.ServerConfig
import com.pulse.player.data.ServerInput
import com.pulse.player.data.ServerStore
import com.pulse.player.data.ServerType
import com.pulse.player.data.SettingsStore
import com.pulse.player.data.UpdateChecker
import com.pulse.player.databinding.ActivityMainBinding
import com.pulse.player.databinding.DialogAddServerBinding
import com.pulse.player.net.SmbClient
import com.pulse.player.net.WebDavClient
import com.pulse.player.player.PlayerActivity
import com.google.android.material.divider.MaterialDividerItemDecoration
import com.pulse.player.ui.EntryAdapter
import com.pulse.player.ui.HeroCollapseLogic
import com.pulse.player.ui.VideoThumbLoader
import com.pulse.player.ui.RecentAdapter
import com.pulse.player.ui.ServerAdapter
import com.pulse.player.ui.UpdateDialog
import com.pulse.player.util.TextFormat
import kotlinx.coroutines.launch
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var entryAdapter: EntryAdapter
    private lateinit var serverAdapter: ServerAdapter
    private lateinit var recentAdapter: RecentAdapter
    private var hairlineDecoration: MaterialDividerItemDecoration? = null
    private lateinit var serverStore: ServerStore
    private lateinit var settings: SettingsStore
    private lateinit var playbackStore: PlaybackStore

    private var currentServer: ServerConfig? = null

    /** 当前列表的完整数据（未过滤），搜索/排序都基于它 */
    private var sourceEntries: List<MediaEntry> = emptyList()
    private var query: String = ""
    private var sortMode = SORT_NAME
    private var sortAscending = false
    private var gridMode = false
    private var emptyText: String = ""
    private var themeAtCreate = 0
    private val searchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val searchRunnable = Runnable { applyEntries() }

    /** 继续播放的目标（最近一条没看完的记录） */
    private var continueTarget: RecentItem? = null

    /**
     * 首页 hero（billboard+最近）折叠：只看列表滚动位置，与速度无关。
     * 回顶全展开，下滑按位置线性折叠，高度+透明度同步跟手，不跳变。
     * 旧实现用单次 dy>12 速度阈值：慢滑不触发、快滑才触发，
     * 慢慢滑回顶部最近播放不出现——已废弃。
     */
    private var wantRecent = false
    private var wantContinue = false
    private var heroFullHeight = 0
    private var heroFraction = 1f

    private fun applyHeroVisibility() {
        binding.recentBlock.visibility = if (wantRecent) View.VISIBLE else View.GONE
        binding.continueRow.visibility = if (wantContinue) View.VISIBLE else View.GONE
        // 内容构成变了，全高失效重测；按当前滚动位置重新定比例
        heroFullHeight = 0
        binding.heroContainer.post { updateHeroForScroll() }
    }

    private fun measureHeroFullHeight(): Int {
        if (!wantRecent && !wantContinue) return 0
        if (heroFullHeight > 0) return heroFullHeight
        val container = binding.heroContainer
        val width = binding.root.width.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels
        val lp = container.layoutParams
        val oldHeight = lp.height
        lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        container.layoutParams = lp
        container.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        heroFullHeight = container.measuredHeight
        lp.height = oldHeight
        container.layoutParams = lp
        return heroFullHeight
    }

    /** 按列表当前滚动位置定 hero 展开比例（慢滑快滑一致）。 */
    private fun updateHeroForScroll() {
        val container = binding.heroContainer
        if (!wantRecent && !wantContinue) {
            if (container.visibility != View.GONE) container.visibility = View.GONE
            return
        }
        val full = measureHeroFullHeight()
        if (full <= 0) return
        val offset = binding.rvEntries.computeVerticalScrollOffset()
        val fraction = HeroCollapseLogic.fraction(
            offset, HeroCollapseLogic.collapseDistance(full)
        )
        if (fraction == heroFraction && container.visibility == View.VISIBLE) return
        heroFraction = fraction
        container.visibility = View.VISIBLE
        val lp = container.layoutParams
        lp.height = HeroCollapseLogic.heightFor(full, fraction)
        container.layoutParams = lp
        container.alpha = fraction
        // 折叠过半后不再接收点击，避免半截 billboard 误触
        container.isClickable = fraction > 0.5f
        binding.continueRow.isClickable = fraction > 0.5f
    }

    /** 本机全部视频（带 folder），以及当前在看的本地文件夹；null = 文件夹总览 */
    private var localVideos: List<MediaEntry> = emptyList()
    private var localFolder: String? = null

    /** false = 本地视频，true = 网络存储 */
    private var networkTab = false

    /** 浏览栈：第一项是服务器根，后面每进一级目录压一项 */
    private val crumbs = mutableListOf<Crumb>()

    private data class Crumb(val name: String, val target: String)

    /** true = 正在显示服务器列表，false = 正在浏览某台服务器的目录 */
    private var showingServerList = true

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasVideoPermission()) loadLocalVideos() else showEmpty(getString(R.string.permission_denied))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        serverStore = ServerStore(this)
        settings = SettingsStore(this)
        playbackStore = PlaybackStore(this)
        themeAtCreate = settings.themeMode
        gridMode = settings.gridView
        sortMode = settings.sortMode
        sortAscending = settings.sortAscending
        emptyText = getString(R.string.empty_local)

        entryAdapter = EntryAdapter(::onEntryClick)
        serverAdapter = ServerAdapter(::onServerClick, ::onServerLongClick)
        recentAdapter = RecentAdapter(::onRecentClick, ::onRecentLongClick)

        binding.rvEntries.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = entryAdapter
            setHasFixedSize(true)
            // 编号列表发丝线分隔，左右各缩进 20dp 与内容对齐
            hairlineDecoration =
                MaterialDividerItemDecoration(this@MainActivity, LinearLayoutManager.VERTICAL).apply {
                    dividerColor = ContextCompat.getColor(this@MainActivity, R.color.stroke)
                    dividerThickness = 1
                    dividerInsetStart = (20 * resources.displayMetrics.density).toInt()
                    dividerInsetEnd = (20 * resources.displayMetrics.density).toInt()
                    isLastItemDecorated = false
                }
            addItemDecoration(hairlineDecoration!!)
            // 文件列表不要条目动画：提交/过滤时动画与滚动打架、位置跳变
            itemAnimator = null
            addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
                override fun onScrolled(
                    rv: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int
                ) {
                    // 只看位置不看 dy 速度：慢滑快滑、回顶展开行为一致
                    updateHeroForScroll()
                }
            })
        }
        binding.rvRecent.apply {
            layoutManager = LinearLayoutManager(this@MainActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = recentAdapter
            setHasFixedSize(true)
            itemAnimator = null
            isNestedScrollingEnabled = false
        }

        binding.tabLocal.setOnClickListener { if (networkTab) selectTab(false) }
        binding.tabNetwork.setOnClickListener { if (!networkTab) selectTab(true) }
        binding.btnAddServer.setOnClickListener { showServerDialog(null) }
        binding.btnDebug.setOnClickListener { showDebugLog() }
        binding.btnUp.setOnClickListener { navigateUp() }
        binding.tvEmpty.text = getString(R.string.empty_local)
        binding.continueRow.setOnClickListener {
            continueTarget?.let { onRecentClick(it) }
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // 搜索：输入即过滤当前列表。150ms 防抖：逐字全量过滤+排序大库会卡主线程，
        // 连打时只在停顿后算一次（成熟列表搜索的常规做法）
        binding.etSearch.doAfterTextChanged { text ->
            val q = text?.toString()?.trim().orEmpty()
            if (q == query) return@doAfterTextChanged
            query = q
            searchHandler.removeCallbacks(searchRunnable)
            searchHandler.postDelayed(searchRunnable, 150L)
        }

        binding.btnSort.setOnClickListener { showSortDialog() }
        binding.btnView.setOnClickListener {
            gridMode = !gridMode
            settings.gridView = gridMode
            applyViewMode()
        }
        applyViewMode()

        if (hasVideoPermission()) {
            loadLocalVideos()
        } else {
            requestPermission()
        }
        val crashNotice = DebugLog.consumeCrashNotice()
        if (crashNotice != null) {
            MaterialAlertDialogBuilder(this)
                .setTitle("上次异常退出")
                .setMessage(crashNotice)
                .setPositiveButton("复制日志") { _, _ -> copyToClipboard(DebugLog.dump()) }
                .setNegativeButton("知道了", null)
                .show()
        } else {
            // 崩溃提示优先，两个弹窗不叠；静默检查明天还会再查
            checkUpdateSilently()
        }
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

    /**
     * 只在形态真变时换 LayoutManager/Adapter：重复赋值会重置滚动位置并全量重绑。
     */
    private fun ensureEntryListMode() {
        val lm = binding.rvEntries.layoutManager
        if (gridMode && lm !is GridLayoutManager) {
            binding.rvEntries.layoutManager = GridLayoutManager(this, 2)
        } else if (!gridMode && (lm == null || lm is GridLayoutManager)) {
            binding.rvEntries.layoutManager = LinearLayoutManager(this)
        }
        if (binding.rvEntries.adapter !== entryAdapter) binding.rvEntries.adapter = entryAdapter
    }

    override fun onDestroy() {
        searchHandler.removeCallbacks(searchRunnable)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // 设置里可能改了主题，重建一次让配色即时生效
        if (themeAtCreate != SettingsStore(this).themeMode) {
            settings.applyTheme()
            recreate()
            return
        }
        refreshRecents()
    }

    // ------------------------------------------------------------ 搜索 / 排序 / 视图

    /** 切换「本地 / 网络」分段，顺便把选中态画出来 */
    private fun selectTab(network: Boolean) {
        networkTab = network
        styleTab(binding.tabLocal, selected = !network)
        styleTab(binding.tabNetwork, selected = network)
        if (network) showNetworkRoot() else showLocal()
    }

    private fun styleTab(tab: TextView, selected: Boolean) {
        tab.setBackgroundResource(
            if (selected) R.drawable.bg_segment_on else R.drawable.bg_segment_off
        )
        tab.setTextColor(
            ContextCompat.getColor(this, if (selected) R.color.text_primary else R.color.text_secondary)
        )
        tab.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun updateHeroStat(
        localCount: Int? = null,
        folderCount: Int? = null,
        serverCount: Int? = null
    ) {
        val text = when {
            localCount != null -> buildString {
                append("本机 $localCount 个视频")
                if ((folderCount ?: 0) > 0) append(" · $folderCount 个文件夹")
            }
            serverCount != null -> "$serverCount 台网络存储 · SMB / WebDAV"
            else -> return
        }
        binding.tvHeroStat.text = text
    }

    /** 排序：选排序键 + 升/降序开关，选完持久化（跨启动保持） */
    private fun showSortDialog() {
        var radioIndex = sortMode
        val keys = arrayOf(
            getString(R.string.sort_name),
            getString(R.string.sort_time),
            getString(R.string.sort_size)
        )
        val radios = keys.mapIndexed { idx, label ->
            android.widget.RadioButton(this).apply {
                text = label
                textSize = 15f
                setPadding(0, 18, 0, 18)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                isChecked = (idx == sortMode)
                id = View.generateViewId()
                setOnClickListener { radioIndex = idx }
            }
        }
        val group = android.widget.RadioGroup(this).apply {
            orientation = android.widget.RadioGroup.VERTICAL
            radios.forEach { addView(it) }
        }
        val descSwitch = com.google.android.material.materialswitch.MaterialSwitch(this).apply {
            text = getString(R.string.sort_descending)
            textSize = 14f
            isChecked = !sortAscending
            setPadding(0, 20, 0, 8)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 8)
            addView(group)
            addView(descSwitch)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.cd_sort)
            .setView(root)
            .setPositiveButton(R.string.sort_apply) { _, _ ->
                sortMode = radioIndex
                sortAscending = !descSwitch.isChecked
                settings.sortMode = sortMode
                settings.sortAscending = sortAscending
                applyEntries()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun applyViewMode() {
        binding.rvEntries.layoutManager =
            if (gridMode) GridLayoutManager(this, 2) else LinearLayoutManager(this)
        binding.rvEntries.setPadding(
            if (gridMode) 10 else 0, binding.rvEntries.paddingTop,
            if (gridMode) 10 else 0, binding.rvEntries.paddingBottom
        )
        entryAdapter.grid = gridMode
        // 网格不画发丝线，列表才画
        hairlineDecoration?.let { deco ->
            val has = (0 until binding.rvEntries.itemDecorationCount)
                .any { binding.rvEntries.getItemDecorationAt(it) === deco }
            if (gridMode && has) binding.rvEntries.removeItemDecoration(deco)
            if (!gridMode && !has) binding.rvEntries.addItemDecoration(deco)
        }
        binding.btnView.setImageResource(if (gridMode) R.drawable.ic_list else R.drawable.ic_grid)
    }

    /** 把一份完整数据交给列表：先过滤再排序，然后统一处理空状态 */
    private fun submitEntries(list: List<MediaEntry>) {
        sourceEntries = list
        applyEntries()
    }

    private fun applyEntries() {
        // 本地文件夹总览里搜索时，跨所有文件夹搜视频，比只过滤文件夹名有用
        val localRootSearch = currentServer == null && localFolder == null && query.isNotBlank()
        val base = if (localRootSearch) localVideos else sourceEntries
        // 「全部视频」和跨文件夹搜索结果里，副标题带上所属文件夹
        entryAdapter.showFolder = localRootSearch ||
            (currentServer == null && localFolder == FOLDER_ALL)
        entryAdapter.serverId = currentServer?.id
        val sorted = EntryListLogic.filterAndSort(
            base = base,
            query = query,
            sortMode = sortMode,
            ascending = sortAscending,
            pinnedUri = MediaEntry.LOCAL_FOLDER_PREFIX + FOLDER_ALL
        )
        entryAdapter.submitEntries(sorted)
        binding.rvEntries.post { updateHeroForScroll() }
        val isEmpty = sorted.isEmpty()
        binding.emptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
        if (isEmpty) {
            binding.tvEmpty.text = if (query.isNotBlank()) {
                getString(R.string.no_result) + "\n" + getString(R.string.empty_search_hint)
            } else emptyText
        }
    }

    // ------------------------------------------------------------ 最近播放

    private fun refreshRecents() {
        val items = playbackStore.recents()
        val show = items.isNotEmpty() &&
            currentServer == null &&
            !networkTab &&
            localFolder == null
        wantRecent = show
        applyHeroVisibility()
        if (show) recentAdapter.submitList(items.take(8))
        refreshContinueRow(items)
    }

    /** Hero 卡「继续播放」：最近一条没看完的（>30s 且离结尾 >30s） */
    private fun refreshContinueRow(candidates: List<RecentItem>) {
        val target = candidates.firstOrNull {
            it.position > 30_000L && (it.duration <= 0 || it.position < it.duration - 30_000L)
        }
        continueTarget = target
        if (target == null) {
            wantContinue = false
            applyHeroVisibility()
            return
        }
        val label = getString(R.string.continue_hint, formatMs(target.position))
        binding.tvContinueTitle.text = target.title
        binding.tvContinueLabel.text = label
        binding.pbContinue.progress = (target.progress * 100).toInt()
        VideoThumbLoader.bind(
            binding.ivContinueThumb, binding.continuePlaceholder,
            target.uri, target.serverId, false
        )
        wantContinue = true
        applyHeroVisibility()
    }

    private fun formatMs(ms: Long): String = TextFormat.formatClockPadded(ms)

    private fun onRecentClick(item: RecentItem) {
        // 最近播放本身就是一个列表：按当前显示顺序带过去，serverId 逐条带上，跨服务器也能切
        val recents = playbackStore.recents().take(8)
        val index = recents.indexOfFirst { it.uri == item.uri }
        startActivity(
            Intent(this, PlayerActivity::class.java).apply {
                putExtra(PlayerActivity.EXTRA_URI, item.uri)
                putExtra(PlayerActivity.EXTRA_TITLE, item.title)
                item.serverId?.let { putExtra(PlayerActivity.EXTRA_SERVER_ID, it) }
                putStringArrayListExtra(
                    PlayerActivity.EXTRA_URIS, ArrayList(recents.map { it.uri })
                )
                putStringArrayListExtra(
                    PlayerActivity.EXTRA_TITLES, ArrayList(recents.map { it.title })
                )
                putStringArrayListExtra(
                    PlayerActivity.EXTRA_SERVER_IDS,
                    ArrayList(recents.map { it.serverId.orEmpty() })
                )
                putExtra(PlayerActivity.EXTRA_INDEX, index.coerceAtLeast(0))
            }
        )
    }

    private fun onRecentLongClick(item: RecentItem) {
        MaterialAlertDialogBuilder(this)
            .setTitle(item.title.ifBlank { "未命名" })
            .setItems(arrayOf("从最近播放中移除")) { _, _ ->
                playbackStore.removeRecent(item.uri)
                refreshRecents()
            }
            .setNegativeButton("取消", null)
            .show()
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

    private var localLoaded = false

    private fun loadLocalVideos() {
        lifecycleScope.launch {
            binding.progress.visibility = View.VISIBLE
            val videos = runCatching { LocalVideoRepository.loadVideos(this@MainActivity) }
                .getOrDefault(emptyList())
            binding.progress.visibility = View.GONE
            localVideos = videos
            updateHeroStat(localCount = videos.size, folderCount = folderGroups(videos).size)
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
        currentServer = null
        showingServerList = true
        crumbs.clear()
        binding.btnAddServer.visibility = View.GONE
        binding.searchBar.visibility = View.VISIBLE
        ensureEntryListMode()

        val folder = localFolder
        if (folder == null) {
            binding.pathBar.visibility = View.GONE
            emptyText = getString(R.string.empty_local)
            entryAdapter.showFolder = false
            submitEntries(buildFolderEntries())
            updateHeroStat(localCount = localVideos.size, folderCount = folderGroups(localVideos).size)
        } else {
            binding.pathBar.visibility = View.VISIBLE
            binding.tvPath.text = getString(R.string.local_library) + " / " + folderLabel(folder)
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
        binding.pathBar.visibility = View.GONE
        binding.btnAddServer.visibility = View.GONE
        binding.searchBar.visibility = View.VISIBLE
        ensureEntryListMode()
        refreshRecents()
        if (localLoaded) {
            lifecycleScope.launch { loadLocalVideos() }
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
            binding.pathBar.visibility = View.VISIBLE
            binding.btnAddServer.visibility = View.GONE
            browse()
        }
    }

    private fun showServerList() {
        currentServer = null
        showingServerList = true
        crumbs.clear()
        binding.pathBar.visibility = View.GONE
        binding.btnAddServer.visibility = View.VISIBLE
        binding.searchBar.visibility = View.GONE
        wantRecent = false
        wantContinue = false
        applyHeroVisibility()
        if (binding.rvEntries.layoutManager !is LinearLayoutManager ||
            binding.rvEntries.layoutManager is GridLayoutManager
        ) binding.rvEntries.layoutManager = LinearLayoutManager(this)
        val servers = serverStore.loadAll()
        serverAdapter.submitServers(servers)
        updateHeroStat(serverCount = servers.size)
        if (binding.rvEntries.adapter !== serverAdapter) binding.rvEntries.adapter = serverAdapter
        binding.emptyState.visibility = if (servers.isEmpty()) View.VISIBLE else View.GONE
        binding.tvEmpty.text = getString(R.string.empty_servers)
    }

    private fun openServer(server: ServerConfig) {
        DebugLog.log(
            "UI",
            "打开服务器：${server.name}（${server.type} ${server.host}:${server.port}，" +
                "路径=${if (server.type == ServerType.WEBDAV) server.basePath.ifBlank { "/" } else server.share.ifBlank { "(列共享)" }}，" +
                "HTTPS=${server.https}，忽略证书=${server.allowInsecure}）"
        )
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
        val server = currentServer ?: return
        val target = crumbs.lastOrNull()?.target ?: ""
        showingServerList = false
        ensureEntryListMode()
        binding.pathBar.visibility = View.VISIBLE
        binding.btnAddServer.visibility = View.GONE
        binding.searchBar.visibility = View.VISIBLE
        wantRecent = false
        wantContinue = false
        applyHeroVisibility()
        binding.progress.visibility = View.VISIBLE
        binding.emptyState.visibility = View.GONE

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
                binding.progress.visibility = View.GONE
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
            binding.progress.visibility = View.GONE
            updateBreadcrumb()
        }
    }

    private var probingPath = false

    /** 404 时自动在同一个 host:port 上试常见挂载路径，找到就一键切换；全都失败则逐条报告原因 */
    private fun offerPathFix(server: ServerConfig, rawMessage: String) {
        probingPath = true
        lifecycleScope.launch {
            binding.progress.visibility = View.VISIBLE
            val result = runCatching { WebDavClient(server).findWorkingBase(skipPath = server.basePath) }.getOrNull()
            binding.progress.visibility = View.GONE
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
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("路径不对，但我试出来了")
                .setMessage(
                    "「$current」这台服务器上没有。\n" +
                        "自动试到「$path」，那里有 $count 项。\n\n" +
                        "要不要改用它重新连接？"
                )
                .setPositiveButton("改用 $path") { _, _ ->
                    val fixed = server.copy(basePath = path)
                    serverStore.save(fixed)
                    openServer(fixed)
                }
                .setNegativeButton("手动改") { _, _ -> showServerDialog(server) }
                .show()
        }
    }

    /** 连接失败时给完整原因 + 就地编辑入口 + 一键复制，比一行 Toast 有用得多 */
    private fun showConnectError(message: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("连接失败")
            .setMessage(message)
            .setPositiveButton("编辑服务器") { _, _ ->
                currentServer?.let { showServerDialog(it) }
            }
            .setNeutralButton("重试") { _, _ -> browse() }
            .setNegativeButton("复制") { _, _ -> copyToClipboard(message) }
            .show()
        DebugLog.log("UI", "连接失败弹窗：${message.lineSequence().firstOrNull()}")
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("PulseVideo", text))
        Toast.makeText(this, "已复制，可以直接粘贴给别人", Toast.LENGTH_SHORT).show()
    }

    /** 调试日志：最近 400 条连接/请求记录，一键复制成文字 */
    private fun showDebugLog() {
        val scroll = android.widget.ScrollView(this)
        val text = TextView(this).apply {
            text = DebugLog.dump()
            textSize = 11f
            setTextColor(androidx.core.content.ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(40, 32, 40, 32)
            setTextIsSelectable(true)
        }
        scroll.addView(text)
        MaterialAlertDialogBuilder(this)
            .setTitle("调试日志")
            .setView(scroll)
            .setPositiveButton("复制全部") { _, _ -> copyToClipboard(DebugLog.dump()) }
            .setNeutralButton("清空") { _, _ ->
                DebugLog.clear()
                Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun updateBreadcrumb() {
        val names = crumbs.map { it.name }
        binding.tvPath.text = when {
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
                binding.etSearch.setText("")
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

    private fun onServerLongClick(server: ServerConfig) {
        val items = arrayOf("打开", "测试连接", "编辑", "删除")
        MaterialAlertDialogBuilder(this)
            .setTitle(server.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openServer(server)
                    1 -> testServer(server)
                    2 -> showServerDialog(server)
                    3 -> confirmDelete(server)
                }
            }
            .show()
    }

    private fun confirmDelete(server: ServerConfig) {
        MaterialAlertDialogBuilder(this)
            .setTitle("删除服务器")
            .setMessage("不再保存「${server.name}」的连接信息？")
            .setPositiveButton("删除") { _, _ ->
                serverStore.delete(server.id)
                if (currentServer?.id == server.id) showServerList() else showServerList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun testServer(server: ServerConfig) {
        lifecycleScope.launch {
            binding.progress.visibility = View.VISIBLE
            val result = probe(server)
            binding.progress.visibility = View.GONE
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("测试结果")
                .setMessage(result)
                .setPositiveButton("知道了", null)
                .setNeutralButton("编辑") { _, _ -> showServerDialog(server) }
                .setNegativeButton("复制") { _, _ -> copyToClipboard(result) }
                .show()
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

    // ------------------------------------------------------------ 新建 / 编辑服务器

    private fun showServerDialog(existing: ServerConfig?) {
        val dialogBinding = DialogAddServerBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "添加服务器" else "编辑服务器")
            .setView(dialogBinding.root)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()

        // 回填
        existing?.let { c ->
            dialogBinding.etName.setText(c.name)
            dialogBinding.etHost.setText(
                if (c.port in 1..65535) "${c.host}:${c.port}" else c.host
            )
            dialogBinding.etPort.setText(c.port.toString())
            dialogBinding.etShare.setText(if (c.type == ServerType.SMB) c.share else c.basePath)
            dialogBinding.etUser.setText(c.username)
            dialogBinding.etPassword.setText(c.password)
            dialogBinding.swHttps.isChecked = c.https
            dialogBinding.swInsecure.isChecked = c.allowInsecure
            dialogBinding.swSmb1.isChecked = c.forceSmb1
            dialogBinding.groupType.check(
                if (c.type == ServerType.SMB) R.id.btnTypeSmb else R.id.btnTypeWebdav
            )
        }

        fun currentType(): ServerType =
            if (dialogBinding.groupType.checkedButtonId == R.id.btnTypeWebdav) {
                ServerType.WEBDAV
            } else {
                ServerType.SMB
            }

        fun applyType(resetPort: Boolean = true) {
            val isSmb = currentType() == ServerType.SMB
            dialogBinding.layoutShare.hint =
                getString(if (isSmb) R.string.hint_smb_share else R.string.hint_dav_path)
            dialogBinding.swHttps.visibility = if (isSmb) View.GONE else View.VISIBLE
            dialogBinding.swSmb1.visibility = if (isSmb) View.VISIBLE else View.GONE
            dialogBinding.swInsecure.visibility =
                if (isSmb || !dialogBinding.swHttps.isChecked) View.GONE else View.VISIBLE
            if (resetPort) {
                val text = dialogBinding.etPort.text.toString()
                val defaultSays = setOf("", "445", "80", "443")
                if (text in defaultSays) {
                    dialogBinding.etPort.setText(
                        when {
                            isSmb -> "445"
                            dialogBinding.swHttps.isChecked -> "443"
                            else -> "80"
                        }
                    )
                }
            }
        }

        // 从输入框读出配置，顺便把「地址里带端口」这种情况处理好
        fun readConfig(): ServerConfig? {
            val parsed = ServerInput.parseHost(dialogBinding.etHost.text.toString())
            if (parsed == null) {
                toast("地址不能为空")
                return null
            }
            val type = currentType()
            val hostPart = parsed.host
            val port = ServerInput.resolvePort(
                inlinePort = parsed.inlinePort,
                portText = dialogBinding.etPort.text.toString(),
                defaultPort = when (type) {
                    ServerType.SMB -> 445
                    ServerType.WEBDAV -> if (dialogBinding.swHttps.isChecked) 443 else 80
                }
            )
            val share = dialogBinding.etShare.text.toString().trim()
            return ServerConfig(
                id = existing?.id ?: UUID.randomUUID().toString(),
                type = type,
                name = dialogBinding.etName.text.toString().trim().ifBlank { hostPart },
                host = hostPart,
                port = port,
                share = if (type == ServerType.SMB) share else "",
                basePath = if (type == ServerType.WEBDAV) share else "",
                https = dialogBinding.swHttps.isChecked,
                username = dialogBinding.etUser.text.toString().trim(),
                password = dialogBinding.etPassword.text.toString(),
                allowInsecure = dialogBinding.swInsecure.isChecked,
                forceSmb1 = dialogBinding.swSmb1.isChecked
            )
        }

        dialogBinding.groupType.addOnButtonCheckedListener { _, _, isChecked ->
            if (isChecked) applyType()
        }
        dialogBinding.swHttps.setOnCheckedChangeListener { _, _ -> applyType(resetPort = true) }
        applyType(resetPort = existing == null)

        dialogBinding.btnTest.setOnClickListener {
            val config = readConfig() ?: return@setOnClickListener
            dialogBinding.btnTest.isEnabled = false
            dialogBinding.tvTestResult.text = "正在连接…"
            dialogBinding.tvTestResult.visibility = View.VISIBLE
            lifecycleScope.launch {
                val result = probe(config)
                dialogBinding.tvTestResult.text = result
                dialogBinding.btnTest.isEnabled = true
            }
        }

        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener {
                    val config = readConfig() ?: return@setOnClickListener
                    serverStore.save(config)
                    dialog.dismiss()
                    toast("已保存，正在连接…")
                    if (!networkTab) selectTab(true)
                    openServer(config)
                }
        }
        dialog.show()
    }

    // ------------------------------------------------------------ 播放入口

    private fun onEntryClick(entry: MediaEntry) {
        val server = currentServer
        // 本机文件夹：进到目录里看视频
        if (entry.isLocalFolder) {
            localFolder = entry.folder
            binding.etSearch.setText("")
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
        // 把当前列表里所有视频一起带进播放页，播放页就能显示列表、切上一个/下一个
        val videos = entryAdapter.currentList.filter { !it.isDirectory }
        val index = videos.indexOfFirst { it.uri == entry.uri }
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_URI, entry.uri)
            putExtra(PlayerActivity.EXTRA_TITLE, entry.name)
            server?.let { putExtra(PlayerActivity.EXTRA_SERVER_ID, it.id) }
            putStringArrayListExtra(
                PlayerActivity.EXTRA_URIS, ArrayList(videos.map { it.uri })
            )
            putStringArrayListExtra(
                PlayerActivity.EXTRA_TITLES, ArrayList(videos.map { it.name })
            )
            putStringArrayListExtra(
                PlayerActivity.EXTRA_SERVER_IDS,
                ArrayList(videos.map { server?.id.orEmpty() })
            )
            putExtra(PlayerActivity.EXTRA_INDEX, index.coerceAtLeast(0))
        })
    }

    // ------------------------------------------------------------ 杂项

    private fun showEmpty(message: String) {
        binding.emptyState.visibility = View.VISIBLE
        binding.tvEmpty.text = message
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            currentServer != null && !showingServerList && crumbs.size > 1 -> navigateUp()
            currentServer != null -> showServerList()
            localFolder != null -> navigateUp()
            else -> super.onBackPressed()
        }
    }

    private companion object {
        /** 虚拟的「全部视频」文件夹 */
        const val FOLDER_ALL = "__all__"

        const val SORT_NAME = EntryListLogic.SORT_NAME
        const val SORT_TIME = EntryListLogic.SORT_TIME
        const val SORT_SIZE = EntryListLogic.SORT_SIZE
    }
}
