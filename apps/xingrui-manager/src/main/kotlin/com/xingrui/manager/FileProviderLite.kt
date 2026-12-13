package com.xingrui.manager

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

/** Read-only sharing. Every URI is a single encoded canonical path with an individual URI grant. */
class FileProviderLite : ContentProvider() {
    companion object {
        const val AUTHORITY = "com.xingrui.manager.files"

        @JvmStatic fun uriFor(context: Context, file: File): Uri {
            val safe = shareable(context, file)
            return Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(safe.path).build()
        }

        @JvmStatic fun mimeOf(file: File): String {
            val extension = file.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return if (extension == "apk") "application/vnd.android.package-archive"
            else MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        }

        private fun shareable(context: Context, file: File): File {
            Storage.configure(context)
            val canonical = file.canonicalFile
            if (!canonical.isFile || !canonical.canRead()) throw FileNotFoundException("文件不存在或不可读")
            try { return FileOps.requireReadable(file, false) } catch (_: java.io.IOException) { }
            // PackageManager's public installed APK paths may be shared, never arbitrary /data files.
            val applications = context.packageManager.getInstalledApplications(0)
            for (app in applications) {
                val paths = listOfNotNull(app.sourceDir, app.publicSourceDir) + app.splitSourceDirs.orEmpty()
                if (paths.any { try { File(it).canonicalFile == canonical } catch (_: java.io.IOException) { false } }) return canonical
            }
            throw FileNotFoundException("文件不在可共享的用户存储或公开 APK 路径中")
        }
    }

    override fun attachInfo(context: Context, info: ProviderInfo) {
        require(!info.exported) { "File provider must not be exported" }
        require(info.grantUriPermissions) { "File provider requires individual URI grants" }
        super.attachInfo(context, info)
    }

    private fun resolve(uri: Uri): File {
        if (uri.scheme != "content" || uri.authority != AUTHORITY || uri.query != null || uri.fragment != null || uri.pathSegments.size != 1)
            throw FileNotFoundException("无效共享 URI")
        val path = uri.pathSegments.single()
        if (!path.startsWith('/') || path.indexOf('\u0000') >= 0) throw FileNotFoundException("无效绝对路径")
        val app = context ?: throw FileNotFoundException("Provider 未初始化")
        return shareable(app, File(path))
    }

    override fun onCreate(): Boolean = true
    override fun getType(uri: Uri): String = mimeOf(resolve(uri))

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("共享文件仅允许只读访问")
        val file = resolve(uri)
        try {
            // Reject a leaf symlink even if it is swapped after path validation.
            val descriptor = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
            // ParcelFileDescriptor.dup creates the managed close-on-exec descriptor.
            try { return ParcelFileDescriptor.dup(descriptor) } finally { Os.close(descriptor) }
        } catch (error: Exception) { throw FileNotFoundException(error.message ?: "无法读取共享文件") }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val file = resolve(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map { column -> when (column) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            } })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read-only provider")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read-only provider")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read-only provider")
}
