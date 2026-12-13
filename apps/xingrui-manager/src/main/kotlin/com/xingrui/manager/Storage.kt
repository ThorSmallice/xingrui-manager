package com.xingrui.manager

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.text.format.Formatter
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** User storage volumes, bounded APK discovery and read-only DVR discovery. */
object Storage {
    class Vol {
        @JvmField var label = ""
        @JvmField var root = File("")
        @JvmField var removable = false
        @JvmField var emulated = false
        @JvmField var readable = false
        fun total(): Long = try { StatFs(root.path).totalBytes } catch (_: Exception) { 0 }
        fun free(): Long = freeOf(root)
        fun used(): Long = (total() - free()).coerceAtLeast(0)
        fun ratio(): Float = total().let { if (it <= 0) 0f else (used().toDouble() / it).toFloat().coerceIn(0f, 1f) }
    }

    /** Register only platform-reported user/app directories, never a caller-supplied root. */
    @JvmStatic fun configure(context: Context) {
        configure(context, enumerateVolumes(context))
    }

    private fun configure(context: Context, volumes: List<Vol>) {
        val app = context.applicationContext ?: context
        val roots = mutableListOf<File>()
        roots += Environment.getExternalStorageDirectory()
        roots += volumes.map { it.root }.filter { root ->
            val path = root.absolutePath
            path.startsWith("/storage/") || path.startsWith("/mnt/media_rw/")
        }
        roots += app.filesDir
        roots += app.cacheDir
        roots += app.noBackupFilesDir
        roots += app.codeCacheDir
        roots += app.getExternalFilesDirs(null).filterNotNull()
        roots += app.externalCacheDirs.filterNotNull()
        FileOps.configureRoots(roots)
    }

    @JvmStatic fun volumes(context: Context): List<Vol> = enumerateVolumes(context).also { configure(context, it) }

    private fun enumerateVolumes(context: Context): List<Vol> {
        val out = mutableListOf<Vol>()
        val seen = mutableSetOf<String>()
        fun key(file: File): String = try { file.canonicalPath } catch (_: IOException) { file.absolutePath }
        fun add(root: File, label: String, removable: Boolean, emulated: Boolean) {
            if (!seen.add(key(root))) return
            out += Vol().also {
                it.root = root; it.label = label; it.removable = removable
                it.emulated = emulated; it.readable = root.canRead()
            }
        }
        add(Environment.getExternalStorageDirectory(), "内部存储", false, true)
        val manager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        try {
            manager?.storageVolumes?.forEach { volume ->
                val root = dirOf(volume) ?: return@forEach
                val description = try { volume.getDescription(context) } catch (_: Exception) { null }
                val name = description?.takeIf { it.isNotBlank() } ?: root.name
                add(root, if (volume.isRemovable) "可移动存储 · $name" else name,
                    volume.isRemovable, volume.isEmulated)
            }
        } catch (_: Exception) { }
        for (base in listOf("/storage", "/mnt/media_rw")) {
            val children = try { File(base).listFiles() } catch (_: SecurityException) { null } ?: continue
            for (child in children) {
                if (child.name in setOf("emulated", "self", "sdcard0") || !child.isDirectory || Files.isSymbolicLink(child.toPath())) continue
                // Android exposes the same removable volume through two mount aliases.
                if (base == "/mnt/media_rw" && out.any { it.root.path == "/storage/${child.name}" }) continue
                val kind = if (child.name.matches(Regex("[0-9a-fA-F]{4}-[0-9a-fA-F]{4}"))) "SD 卡 / U 盘" else "外置存储"
                add(child, "$kind · ${child.name}" + if (child.canRead()) "" else "（不可读）", true, false)
            }
        }
        return out
    }

    private fun dirOf(volume: StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= 30) volume.directory?.let { return it }
        for (name in listOf("getPathFile", "getPath")) {
            try {
                when (val value = StorageVolume::class.java.getMethod(name).invoke(volume)) {
                    is File -> return value
                    is String -> return File(value)
                }
            } catch (_: ReflectiveOperationException) { } catch (_: SecurityException) { }
        }
        return volume.uuid?.let { File("/storage", it) }
    }

    private val dvrNames = RecorderStoragePolicy.directoryNames

    @JvmStatic fun dvrDirs(context: Context): List<File> {
        val out = mutableListOf<File>()
        val seen = mutableSetOf<String>()
        fun walk(root: File, dir: File, depth: Int) {
            if (depth > 2 || out.size >= 12) return
            val children = try { dir.listFiles() } catch (_: SecurityException) { null } ?: return
            for (child in children.sortedBy { it.name }) {
                if (out.size >= 12) break
                if (!child.isDirectory || Files.isSymbolicLink(child.toPath())) continue
                val canonical = try { child.canonicalFile } catch (_: IOException) { continue }
                if (!UserStoragePolicy.contains(root, canonical)) continue
                val name = child.name.lowercase(Locale.ROOT)
                if (name in dvrNames && child.canRead() && seen.add(canonical.path)) out += child
                if (name in dvrNames || name == "data") walk(root, child, depth + 1)
            }
        }
        for (volume in volumes(context)) {
            if (!volume.readable || out.size >= 12) continue
            val root = try { volume.root.canonicalFile } catch (_: IOException) { continue }
            walk(root, root, 0)
        }
        return out
    }

    @JvmStatic fun freeOf(dir: File): Long = try { StatFs(dir.path).availableBytes } catch (_: Exception) { 0 }
    @JvmStatic fun size(context: Context, bytes: Long): String = if (bytes <= 0) "0 B" else Formatter.formatFileSize(context, bytes)
    @JvmStatic fun time(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ms))
    @JvmStatic fun extOf(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    @JvmStatic fun iconOf(file: File): Int {
        if (file.isDirectory) return R.drawable.ic_folder
        return when (extOf(file.name)) {
            "apk" -> R.drawable.ic_apk
            "mp4", "mkv", "avi", "mov", "ts" -> R.drawable.ic_play
            "jpg", "jpeg", "png", "webp", "gif" -> R.drawable.ic_eye
            "mp3", "flac", "wav", "aac" -> R.drawable.ic_volume
            "zip", "rar", "7z", "tar", "gz" -> R.drawable.ic_copy
            else -> R.drawable.ic_file
        }
    }

    @JvmStatic fun kindOf(file: File): String {
        if (file.isDirectory) return "文件夹"
        return when (val extension = extOf(file.name)) {
            "apk" -> "安装包"
            "mp4", "mkv", "avi", "mov", "ts" -> "视频"
            "jpg", "jpeg", "png", "webp", "gif" -> "图片"
            "mp3", "flac", "wav", "aac" -> "音频"
            "zip", "rar", "7z", "tar", "gz" -> "压缩包"
            "pdf" -> "文档"
            "txt", "log" -> "文本"
            "" -> "文件"
            else -> extension.uppercase(Locale.ROOT)
        }
    }

    @JvmStatic fun iconOfName(name: String): Int = iconOf(File(name))

    /** Hard limits and canonical visited paths prevent cycles and accidentally scanning private app data. */
    @JvmStatic fun scanApks(root: File?, maxDepth: Int): List<File> {
        if (root == null || maxDepth < 0) return emptyList()
        val base = try { root.canonicalFile } catch (_: IOException) { return emptyList() }
        val visited = mutableSetOf<String>()
        val out = mutableListOf<File>()
        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth.coerceAtMost(32) || out.size >= 300 || Thread.currentThread().isInterrupted) return
            val canonical = try { dir.canonicalFile } catch (_: IOException) { return }
            if (!UserStoragePolicy.contains(base, canonical) || !visited.add(canonical.path)) return
            val children = try { dir.listFiles() } catch (_: SecurityException) { null } ?: return
            for (file in children.sortedBy { it.name.lowercase(Locale.ROOT) }) {
                if (out.size >= 300) break
                if (file.name.startsWith('.') || Files.isSymbolicLink(file.toPath())) continue
                val target = try { file.canonicalFile } catch (_: IOException) { continue }
                if (!UserStoragePolicy.contains(base, target)) continue
                if (file.isDirectory) {
                    if (file.name.equals("Android", true)) continue
                    if (depth == 0 && (file.name.equals("DCIM", true) || file.name.equals("Tencent", true))) continue
                    walk(file, depth + 1)
                } else if (file.isFile && file.name.endsWith(".apk", true)) out += file
            }
        }
        walk(base, 0)
        return out
    }
}
