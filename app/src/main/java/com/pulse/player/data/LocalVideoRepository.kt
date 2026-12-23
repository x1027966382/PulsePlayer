package com.pulse.player.data

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import java.io.File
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
     * 找本地视频同目录的字幕文件（同名自动加载用）。
     *
     * 两条路都试：1) 视频的 DATA 路径父目录直接列文件（老系统/可读目录有效，
     * 分区存储下多半列不到，失败静默）；2) MediaStore.Files 按 RELATIVE_PATH
     * 查同目录文件。注意只有 READ_MEDIA_VIDEO 权限时，系统可能不返回
     * 字幕这类非媒体文件——查不到就退回手动选字幕，不报错打扰。
     */
    suspend fun findSiblingSubtitles(
        context: Context,
        videoUri: String,
        videoTitle: String
    ): List<SubtitleCandidate> = withContext(Dispatchers.IO) {
        val result = mutableListOf<SubtitleCandidate>()
        val uri = runCatching { Uri.parse(videoUri) }.getOrNull()
        var displayName = videoTitle
        var relativePath: String? = null
        var dataPath: String? = null
        if (uri != null && uri.scheme == "content") {
            runCatching {
                val projection = mutableListOf(MediaStore.Video.Media.DISPLAY_NAME)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    projection += MediaStore.Video.Media.RELATIVE_PATH
                }
                @Suppress("DEPRECATION")
                projection += MediaStore.Video.Media.DATA
                context.contentResolver.query(uri, projection.toTypedArray(), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                                .takeIf { it >= 0 }
                                ?.let { displayName = cursor.getString(it) ?: displayName }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                                    .takeIf { it >= 0 }
                                    ?.let { relativePath = cursor.getString(it) }
                            }
                            @Suppress("DEPRECATION")
                            cursor.getColumnIndex(MediaStore.Video.Media.DATA)
                                .takeIf { it >= 0 }
                                ?.let { dataPath = cursor.getString(it) }
                        }
                    }
            }
        } else if (uri != null && uri.scheme == "file") {
            dataPath = uri.path
        }

        // 1) 文件系统父目录
        val parent = dataPath?.let { File(it).parentFile }
        if (parent != null) {
            runCatching {
                parent.listFiles()?.forEach { file ->
                    if (file.isFile && SubtitleMatch.isSubtitleFile(file.name)) {
                        result += SubtitleCandidate(file.name, Uri.fromFile(file).toString())
                    }
                }
            }
        }

        // 2) MediaStore.Files 同 RELATIVE_PATH
        val rel = relativePath
        if (result.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !rel.isNullOrBlank()) {
            runCatching {
                val filesUri = MediaStore.Files.getContentUri("external")
                context.contentResolver.query(
                    filesUri,
                    arrayOf(
                        MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.DISPLAY_NAME
                    ),
                    "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ?",
                    arrayOf(rel),
                    null
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                    val nameCol =
                        cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameCol) ?: continue
                        if (!SubtitleMatch.isSubtitleFile(name)) continue
                        val subUri = ContentUris.withAppendedId(filesUri, cursor.getLong(idCol))
                        result += SubtitleCandidate(name, subUri.toString())
                    }
                }
            }
        }
        result.distinctBy { it.name.lowercase() }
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
