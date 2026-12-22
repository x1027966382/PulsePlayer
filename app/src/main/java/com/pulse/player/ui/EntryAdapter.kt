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
            is ListHolder -> holder.bind(entry)
            is GridHolder -> holder.bind(entry)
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
            if (entry.isDirectory) R.color.accent_teal else R.color.accent
        )
        return ColorStateList.valueOf(color).also {
            if (entry.isDirectory) folderTint = it else fileTint = it
        }
    }

    inner class ListHolder(
        private val binding: ItemEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(entry: MediaEntry) {
            binding.tvName.text = entry.name
            binding.tvSubtitle.text = subtitleOf(entry)
            binding.ivIcon.setImageResource(iconOf(entry))
            binding.ivIcon.imageTintList = colorOf(entry, this)
            VideoThumbLoader.bind(binding.ivThumb, binding.ivIcon, entry.uri, serverId, entry.isDirectory)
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
            VideoThumbLoader.bind(binding.ivThumb, binding.ivIcon, entry.uri, serverId, entry.isDirectory)
            binding.root.setOnClickListener { onClick(entry) }
        }
    }

    companion object {
        private const val TYPE_LIST = 0
        private const val TYPE_GRID = 1

        fun formatDuration(ms: Long): String {
            val total = (ms / 1000).toInt()
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s)
            else "%d:%02d".format(m, s)
        }

        fun formatSize(bytes: Long): String = when {
            bytes <= 0 -> "未知大小"
            bytes >= 1L shl 30 -> "%.2f GB".format(bytes / 1073741824.0)
            bytes >= 1L shl 20 -> "%.1f MB".format(bytes / 1048576.0)
            else -> "%.0f KB".format(bytes / 1024.0)
        }

        private val DIFF = object : DiffUtil.ItemCallback<MediaEntry>() {
            override fun areItemsTheSame(oldItem: MediaEntry, newItem: MediaEntry): Boolean =
                oldItem.uri == newItem.uri

            override fun areContentsTheSame(oldItem: MediaEntry, newItem: MediaEntry): Boolean =
                oldItem == newItem
        }
    }
}
