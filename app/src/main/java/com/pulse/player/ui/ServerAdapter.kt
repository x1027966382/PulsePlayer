package com.pulse.player.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.pulse.player.data.ServerConfig
import com.pulse.player.data.ServerType
import com.pulse.player.databinding.ItemServerBinding

/**
 * 已保存的服务器列表。
 */
class ServerAdapter(
    private val onClick: (server: ServerConfig) -> Unit,
    private val onLongClick: (server: ServerConfig) -> Unit
) : ListAdapter<ServerConfig, ServerAdapter.ServerViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ServerViewHolder {
        val binding = ItemServerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ServerViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ServerViewHolder, position: Int) {
        holder.bind(getItem(position), position)
    }

    inner class ServerViewHolder(
        private val binding: ItemServerBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(server: ServerConfig, position: Int) {
            binding.tvIndex.text = ThumbLogic.indexLabel(position)
            binding.tvName.text = server.name
            binding.tvType.text = when (server.type) {
                ServerType.SMB -> "SMB"
                ServerType.WEBDAV -> "WebDAV"
            }
            binding.tvSubtitle.text = when (server.type) {
                ServerType.SMB -> {
                    val share = server.share.takeIf { it.isNotBlank() } ?: "全部共享"
                    "${server.host}${sharePort(server)} · $share"
                }
                ServerType.WEBDAV -> {
                    val scheme = if (server.https) "HTTPS" else "HTTP"
                    "$scheme · ${server.host}${sharePort(server)}"
                }
            }
            binding.root.setOnClickListener { onClick(server) }
            binding.root.setOnLongClickListener {
                onLongClick(server); true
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
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<ServerConfig>() {
            override fun areItemsTheSame(oldItem: ServerConfig, newItem: ServerConfig): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: ServerConfig, newItem: ServerConfig): Boolean =
                false
        }
    }
}
