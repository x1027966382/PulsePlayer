package com.pulse.player.data

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 扫描本机视频（MediaStore.Video）。
 *
 * 每条视频都带 [MediaEntry.folder]——相对存储根的目录名（如 "Movies" / "DCIM/Camera"），
 * 首页据此分文件夹展示。Android 10+ 用 RELATIVE_PATH，老系统退回 DATA 的父目录。
 */
object LocalVideoRepository {

    suspend fun loadVideos(context: Context): List<MediaEntry> = withContext(Dispatchers.IO) {
        val entries = mutableListOf<MediaEntry>()
        val projection = mutableListOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED
        )
        val hasRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        if (hasRelativePath) {
            projection += MediaStore.Video.Media.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            projection += MediaStore.Video.Media.DATA
        }

        val sortOrder = "${MediaStore.Video.Media.DATE_MODIFIED} DESC"

        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection.toTypedArray(),
            null,
            null,
            sortOrder
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
            val pathCol = if (hasRelativePath) {
                cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                cursor.getColumnIndex(MediaStore.Video.Media.DATA)
            }

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id
                ).toString()
                val rawPath = if (pathCol >= 0) cursor.getString(pathCol) else null
                val folder = if (hasRelativePath) {
                    rawPath.orEmpty().trim('/')
                } else {
                    normalizeLegacyPath(rawPath)
                }

                entries += MediaEntry(
                    name = cursor.getString(nameCol)?.takeIf { it.isNotBlank() } ?: "未知视频",
                    uri = uri,
                    isDirectory = false,
                    size = cursor.getLong(sizeCol),
                    duration = cursor.getLong(durationCol),
                    modified = cursor.getLong(dateCol) * 1000L,
                    folder = folder
                )
            }
        }
        entries
    }

    /**
     * 老系统只有完整路径，砍掉 /storage/emulated/0/ 前缀，只留目录部分。
     * /storage/emulated/0/Movies/a.mp4 → Movies
     */
    private fun normalizeLegacyPath(fullPath: String?): String {
        if (fullPath.isNullOrBlank()) return ""
        val parent = fullPath.substringBeforeLast('/', "")
        val cut = listOf(
            "/storage/emulated/0/",
            "/sdcard/",
            "/storage/self/primary/"
        ).firstOrNull { parent.startsWith(it) }
        return if (cut != null) parent.removePrefix(cut).trim('/') else parent.trim('/')
    }
}
