package com.pulse.player.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.pulse.player.data.RecentItem
import com.pulse.player.databinding.ItemRecentBinding

/** 首页横向「最近播放」卡片 */
class RecentAdapter(
    private val onClick: (RecentItem) -> Unit,
    private val onLongClick: (RecentItem) -> Unit
) : ListAdapter<RecentItem, RecentAdapter.Holder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemRecentBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    inner class Holder(
        private val binding: ItemRecentBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: RecentItem) {
            binding.tvRecentName.text = item.title.ifBlank { "未命名" }
            binding.pbRecent.progress = (item.progress * 100).toInt()
            val remain = (item.duration - item.position).coerceAtLeast(0)
            binding.tvRecentMeta.text = when {
                item.progress >= 0.98f -> "已看完"
                remain > 0 -> "还剩 " + formatRemain(remain)
                else -> "继续播放"
            }
            binding.tvThumbTitle.text = item.title.ifBlank { "未命名" }
            VideoThumbLoader.bind(
                binding.ivThumb, binding.placeholderBox, item.uri, item.serverId, false
            )
            binding.root.setOnClickListener { onClick(item) }
            binding.root.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }
    }

    private fun formatRemain(ms: Long): String {
        val minutes = (ms / 60_000).coerceAtLeast(1)
        return if (minutes >= 60) "${minutes / 60} 小时 ${minutes % 60} 分" else "${minutes} 分钟"
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<RecentItem>() {
            override fun areItemsTheSame(oldItem: RecentItem, newItem: RecentItem): Boolean =
                oldItem.uri == newItem.uri

            override fun areContentsTheSame(oldItem: RecentItem, newItem: RecentItem): Boolean =
                oldItem.uri == newItem.uri && oldItem.position == newItem.position &&
                    oldItem.updatedAt == newItem.updatedAt
        }
    }
}
