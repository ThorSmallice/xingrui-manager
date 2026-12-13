package com.xingrui.manager

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/** Canonical, explicitly registered storage roots. No Android dependency: exercised by JVM tests. */
internal class UserStoragePolicy(roots: Collection<File>) {
    private data class Root(val declared: File, val canonical: File)
    private val roots = roots.mapNotNull { file ->
        try {
            val canonical = file.canonicalFile
            if (canonical.parentFile == null || protected(canonical)) null
            else Root(file.absoluteFile.toPath().normalize().toFile(), canonical)
        } catch (_: IOException) { null }
    }.distinctBy { it.canonical.path }

    fun require(file: File, allowRoot: Boolean = false): File {
        val absolute = file.absoluteFile.toPath().normalize().toFile()
        val canonical = file.canonicalFile
        val root = roots.filter { contains(it.canonical, canonical) }
            .maxByOrNull { it.canonical.path.length }
            ?: throw IOException("路径不在已授权的用户存储中：${file.path}")
        if (!allowRoot && canonical == root.canonical) throw IOException("不能修改存储根目录")
        if (protected(canonical)) throw IOException("禁止访问受保护的系统路径")
        // The platform's root alias (e.g. /sdcard) is trusted; user-created links below it are not.
        val declaredBase = if (contains(root.declared, absolute)) root.declared else root.canonical
        if (!contains(declaredBase, absolute)) throw IOException("路径别名不受信任")
        rejectLinks(declaredBase, absolute)
        rejectLinks(root.canonical, canonical)
        if (!contains(root.canonical, file.canonicalFile)) throw IOException("路径已改变")
        return canonical
    }

    private fun rejectLinks(root: File, file: File) {
        var current = file.toPath()
        val base = root.toPath()
        while (current != base) {
            if (Files.isSymbolicLink(current)) throw IOException("不允许通过符号链接访问用户文件")
            current = current.parent ?: throw IOException("路径越出存储根目录")
        }
    }

    companion object {
        fun contains(root: File, file: File): Boolean =
            file == root || file.path.startsWith(root.path + File.separator)

        private fun protected(file: File): Boolean {
            val path = file.path.replace('\\', '/')
            return listOf("/system", "/vendor", "/product", "/odm", "/persist", "/proc", "/sys", "/dev")
                .any { path == it || path.startsWith("$it/") }
        }
    }
}

/** Names used by recorder discovery and write protection must stay identical. */
internal object RecorderStoragePolicy {
    val directoryNames = setOf("dcim", "dvr", "dvrvideo", "cardvr", "car_dvr", "dashcam",
        "video", "videos", "movies", "record", "records", "camera", "行车记录仪")
}

/** File operations are restricted to roots supplied by Storage.configure(context). */
object FileOps {
    @Volatile private var policy = UserStoragePolicy(emptyList())

    internal fun configureRoots(roots: Collection<File>) { policy = UserStoragePolicy(roots) }

    @JvmStatic @Throws(IOException::class)
    fun requireWritable(file: File, allowRoot: Boolean = false): File {
        val safe = policy.require(file, allowRoot)
        if (safe.toPath().any { it.toString().lowercase(java.util.Locale.ROOT) in recorderDirectories })
            throw IOException("行车记录仪目录只允许读取或复制导出")
        return safe
    }

    private val recorderDirectories = RecorderStoragePolicy.directoryNames

    @JvmStatic @Throws(IOException::class)
    fun requireReadable(file: File, allowRoot: Boolean = true): File = policy.require(file, allowRoot)

    @JvmStatic @Throws(IOException::class)
    fun safeChild(dir: File, name: String): File {
        validateName(name)
        val parent = requireWritable(dir, true)
        return requireWritable(File(parent, name))
    }

    internal fun validateName(name: String) {
        if (name.isBlank() || name == "." || name == ".." || name.indexOf('\u0000') >= 0 ||
            name.contains('/') || name.contains('\\') || File(name).isAbsolute) {
            throw IOException("无效文件名")
        }
    }

    @JvmStatic @Throws(IOException::class)
    fun ensureDirectory(dir: File): File {
        val safe = requireWritable(dir, true)
        if (!safe.isDirectory && !safe.mkdirs() && !safe.isDirectory) throw IOException("无法创建目录 ${safe.name}")
        return requireWritable(safe, true).also { if (!it.isDirectory) throw IOException("目标不是目录") }
    }

    /** Exclusively creates a regular file; never follows/replaces a leaf symbolic link. */
    @JvmStatic @Throws(IOException::class)
    fun newOutput(file: File): OutputStream {
        val safe = requireWritable(file)
        return openNewOutput(safe)
    }

    private fun openNewOutput(safe: File): OutputStream {
        val parent = safe.parentFile ?: throw IOException("目标路径没有父目录")
        if (!parent.isDirectory) throw IOException("目标目录不存在")
        return Files.newOutputStream(safe.toPath(), StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
    }

    /** Writes beside the destination, then renames only after all bytes have been closed. */
    @JvmStatic @Throws(IOException::class)
    fun atomicWrite(file: File, writer: (OutputStream) -> Unit) {
        val safe = requireWritable(file)
        val parent = safe.parentFile ?: throw IOException("目标路径没有父目录")
        val temp = safeChild(parent, ".xr-${UUID.randomUUID()}.part")
        try {
            newOutput(temp).use { output -> writer(output); output.flush() }
            requireWritable(safe)
            try {
                Files.move(temp.toPath(), safe.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), safe.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            // Only remove the exact temporary path created by this operation.
            if (Files.exists(temp.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                try { requireWritable(temp); Files.deleteIfExists(temp.toPath()) } catch (_: IOException) { }
            }
        }
    }

    @JvmStatic fun delete(file: File?): Boolean {
        if (file == null) return false
        return try {
            val safe = requireWritable(file)
            if (!Files.exists(safe.toPath(), LinkOption.NOFOLLOW_LINKS)) return false
            validateTree(safe, forWrite = true)
            deleteTree(safe)
        } catch (_: IOException) { false } catch (_: SecurityException) { false }
    }

    private fun deleteTree(file: File): Boolean {
        val safe = requireWritable(file)
        if (safe.isDirectory) {
            val children = safe.listFiles() ?: return false
            for (child in children) if (!deleteTree(child)) return false
        }
        return Files.deleteIfExists(requireWritable(safe).toPath())
    }

    @JvmStatic fun isInside(dir: File?, target: File?): Boolean =
        if (dir == null || target == null) false else try {
            UserStoragePolicy.contains(dir.canonicalFile, target.canonicalFile)
        } catch (_: IOException) { false }

    @JvmStatic @Throws(IOException::class)
    fun unique(dir: File, name: String): File = uniqueFile(dir, name, false)

    private fun uniqueFile(dir: File, name: String, recorderExport: Boolean): File {
        validateName(name)
        val parent = requireWritable(dir, true)
        fun child(value: String): File = if (recorderExport) policy.require(File(parent, value)) else safeChild(parent, value)
        var file = child(name)
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val extension = name.substring(dot)
        var index = 1
        while (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            file = child("$base(${index++})$extension")
            if (index == Int.MAX_VALUE) throw IOException("重名文件过多")
        }
        return file
    }

    @JvmStatic @Throws(IOException::class)
    fun copy(src: File, dstDir: File): Int {
        val source = requireReadable(src, false)
        if (!source.exists()) throw IOException("源文件不存在")
        val parent = requireWritable(dstDir, true)
        if (!parent.isDirectory) throw IOException("目标目录不存在")
        if (source.isDirectory && isInside(source, parent)) throw IOException("不能复制到自身目录")
        validateTree(source)
        val destination = uniqueFile(parent, source.name, true)
        val created = mutableListOf<File>()
        try { return copyTree(source, destination, created) }
        catch (error: Exception) { cleanupCreated(created); throw error }
    }

    @JvmStatic @Throws(IOException::class)
    fun move(src: File, dstDir: File): Boolean {
        val source = requireWritable(src)
        if (!source.exists()) return false
        val parent = requireWritable(dstDir, true)
        if (!parent.isDirectory) throw IOException("目标目录不存在")
        if (source.isDirectory && isInside(source, parent)) throw IOException("不能移动到自身目录")
        validateTree(source, forWrite = true)
        val destination = unique(parent, source.name)
        try {
            Files.move(source.toPath(), destination.toPath())
            return true
        } catch (_: IOException) {
            // Cross-volume moves copy completely before touching the source.
        }
        val created = mutableListOf<File>()
        try { copyTree(source, destination, created) }
        catch (error: Exception) { cleanupCreated(created); throw error }
        if (!delete(source)) throw IOException("已复制，但无法删除源文件；请检查两处文件")
        return true
    }

    private fun validateTree(file: File, depth: Int = 0, forWrite: Boolean = false) {
        if (depth > 128) throw IOException("目录层级过深")
        val safe = if (forWrite) requireWritable(file) else requireReadable(file, false)
        val attrs = Files.readAttributes(safe.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java,
            LinkOption.NOFOLLOW_LINKS)
        if (!attrs.isRegularFile && !attrs.isDirectory) throw IOException("只允许普通文件和目录")
        if (attrs.isDirectory) {
            for (child in safe.listFiles() ?: throw IOException("无法读取目录 ${safe.name}")) validateTree(child, depth + 1, forWrite)
        }
    }

    private fun copyTree(src: File, dst: File, created: MutableList<File>): Int {
        val source = requireReadable(src, false)
        // copy() has approved a writable parent and reserved a new tree. A recorder-named
        // child is allowed only while creating that export, never through public write APIs.
        val destination = policy.require(dst)
        if (source.isDirectory) {
            Files.createDirectory(destination.toPath())
            created += destination
            var count = 0
            for (child in source.listFiles() ?: throw IOException("无法读取目录 ${source.name}")) {
                validateName(child.name)
                count += copyTree(child, policy.require(File(destination, child.name)), created)
            }
            destination.setLastModified(source.lastModified())
            return count
        }
        Files.newInputStream(source.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
            openNewOutput(destination).use { output ->
                created += destination
                copyBytes(input, output)
            }
        }
        destination.setLastModified(source.lastModified())
        return 1
    }

    private fun cleanupCreated(created: List<File>) {
        for (file in created.asReversed()) {
            try { Files.deleteIfExists(policy.require(file).toPath()) } catch (_: Exception) { }
        }
    }

    internal fun copyBytes(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("操作已取消")
            val count = input.read(buffer)
            if (count < 0) break
            if (count > 0) output.write(buffer, 0, count)
        }
    }
}
