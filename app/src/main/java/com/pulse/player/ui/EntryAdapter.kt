package com.pulse.player.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.pulse.player.R
import com.pulse.player.data.MediaEntry
import com.pulse.player.databinding.ItemEntryBinding
import com.pulse.player.databinding.ItemEntryGridBinding
import com.pulse.player.util.TextFormat

/**
 * 文件 / 视频条目，支持列表与网格两种形态。
 */
class EntryAdapter(
    private val onClick: (entry: MediaEntry) -> Unit
) : ListAdapter<MediaEntry, RecyclerView.ViewHolder>(DIFF) {

    var grid: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    /** 当前浏览的服务器 id，网络视频抽帧时要拿凭据 */
    var serverId: String? = null

    /** 跨文件夹搜索时，在视频副标题后面带上所属文件夹 */
    var showFolder: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    override fun getItemViewType(position: Int): Int = if (grid) TYPE_GRID else TYPE_LIST

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_GRID) {
            GridHolder(ItemEntryGridBinding.inflate(inflater, parent, false))
        } else {
            ListHolder(ItemEntryBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val entry = getItem(position)
        when (holder) {
            is ListHolder -> holder.bind(entry, position)
            is GridHolder -> holder.bind(entry)
        }
    }

    // 编号随位置变但内容没变：payload 局部刷新只改编号，不重绑缩略图/副标题。
    // areContentsTheSame 按 AndroidX 官方示例用 equals，恒 false 会导致每次
    // submitList 全量重绑+多余动画（developer.android.com ListAdapter 文档）。
    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_INDEX)) {
            // 网格没有编号，直接忽略 payload，避免回退全量重绑
            if (holder is ListHolder) holder.bindIndex(position)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    /** 排序/过滤后编号可能变：提交后对可见行做 payload 局部刷新 */
    fun submitEntries(list: List<MediaEntry>) {
        submitList(list) {
            if (itemCount > 0) notifyItemRangeChanged(0, itemCount, PAYLOAD_INDEX)
        }
    }

    private fun subtitleOf(entry: MediaEntry): String = when {
        entry.isLocalFolder -> buildString {
            append("${entry.count} 个视频")
            if (entry.size > 0) append(" · ${formatSize(entry.size)}")
        }
        entry.isDirectory -> "文件夹"
        else -> buildString {
            if (entry.duration > 0) append("${formatDuration(entry.duration)} · ")
            append(formatSize(entry.size))
            if (showFolder && entry.folder.isNotBlank()) append(" · ${entry.folder}")
        }
    }

    private fun iconOf(entry: MediaEntry): Int =
        if (entry.isDirectory) R.drawable.ic_folder else R.drawable.ic_movie

    // 颜色只有两种，缓存 ColorStateList，避免每次 bind 分配+查资源
    private var folderTint: ColorStateList? = null
    private var fileTint: ColorStateList? = null

    private fun colorOf(entry: MediaEntry, holder: RecyclerView.ViewHolder): ColorStateList {
        val cached = if (entry.isDirectory) folderTint else fileTint
        if (cached != null) return cached
        val color = ContextCompat.getColor(
            holder.itemView.context,
            R.color.text_secondary
        )
        return ColorStateList.valueOf(color).also {
            if (entry.isDirectory) folderTint = it else fileTint = it
        }
    }

    inner class ListHolder(
        private val binding: ItemEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bindIndex(position: Int) {
            val label = ThumbLogic.indexLabel(position)
            if (binding.tvIndex.text != label) binding.tvIndex.text = label
        }

        fun bind(entry: MediaEntry, position: Int) {
            // Editorial Noir 编号索引：01 起，铜色等宽
            bindIndex(position)
            binding.tvName.text = entry.name
            binding.tvSubtitle.text = subtitleOf(entry)
            binding.ivIcon.setImageResource(iconOf(entry))
            binding.ivIcon.imageTintList = colorOf(entry, this)
            binding.tvThumbTitle.text = entry.name
            VideoThumbLoader.bind(binding.ivThumb, binding.placeholderBox, entry.uri, serverId, entry.isDirectory)
            binding.root.setOnClickListener { onClick(entry) }
        }
    }

    inner class GridHolder(
        private val binding: ItemEntryGridBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(entry: MediaEntry) {
            binding.tvName.text = entry.name
            binding.tvSubtitle.text = subtitleOf(entry)
            binding.ivIcon.setImageResource(iconOf(entry))
            binding.ivIcon.imageTintList = colorOf(entry, this)
            binding.tvThumbTitle.text = entry.name
            VideoThumbLoader.bind(binding.ivThumb, binding.placeholderBox, entry.uri, serverId, entry.isDirectory)
            binding.root.setOnClickListener { onClick(entry) }
        }
    }

    companion object {
        private const val PAYLOAD_INDEX = "index"
        private const val TYPE_LIST = 0
        private const val TYPE_GRID = 1

        fun formatDuration(ms: Long): String = TextFormat.formatDuration(ms)

        fun formatSize(bytes: Long): String = TextFormat.formatSize(bytes)

        private val DIFF = object : DiffUtil.ItemCallback<MediaEntry>() {
            override fun areItemsTheSame(oldItem: MediaEntry, newItem: MediaEntry): Boolean =
                oldItem.uri == newItem.uri

            override fun areContentsTheSame(oldItem: MediaEntry, newItem: MediaEntry): Boolean =
                oldItem == newItem
        }
    }
}
