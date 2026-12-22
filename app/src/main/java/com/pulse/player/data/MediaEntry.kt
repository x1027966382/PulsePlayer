package com.pulse.player.data

/**
 * 文件浏览器里的一个条目：本地视频、本地文件夹或网络目录 / 文件。
 * 只有 [uri] 能直接给播放器的才是视频。
 *
 * 本地视频带 [folder]（相对存储根的目录，如 "Movies/科幻"），首页按它分组；
 * 本地文件夹条目是虚拟的，[uri] 以 [LOCAL_FOLDER_PREFIX] 开头，[count] 是里面的视频数。
 */
data class MediaEntry(
    val name: String,
    val uri: String,
    val isDirectory: Boolean,
    val size: Long = 0L,
    val duration: Long = 0L,
    val modified: Long = 0L,
    val folder: String = "",
    val count: Int = 0
) {
    val isLocalFolder: Boolean get() = isDirectory && uri.startsWith(LOCAL_FOLDER_PREFIX)

    companion object {
        const val LOCAL_FOLDER_PREFIX = "pulse-folder://"

        fun localFolder(name: String, folder: String, count: Int, size: Long, modified: Long) =
            MediaEntry(
                name = name,
                uri = LOCAL_FOLDER_PREFIX + folder,
                isDirectory = true,
                size = size,
                modified = modified,
                folder = folder,
                count = count
            )
    }
}
