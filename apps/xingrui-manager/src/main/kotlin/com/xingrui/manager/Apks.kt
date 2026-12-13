package com.xingrui.manager

import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.drawable.Drawable
import android.os.Build
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

internal object ApkValidation {
    fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }

    fun sameSigners(installed: Set<String>, candidate: Set<String>): Boolean =
        installed.isNotEmpty() && candidate.isNotEmpty() && installed == candidate &&
            installed.all { it.matches(Regex("[0-9a-f]{64}")) }

    fun updateError(currentVersion: Long, candidateVersion: Long, currentSigners: Set<String>,
                    candidateSigners: Set<String>, self: Boolean): String? = when {
        candidateVersion < currentVersion -> "禁止版本降级（当前 $currentVersion → APK $candidateVersion）"
        self && candidateVersion == currentVersion -> "自更新版本号必须递增（当前 $currentVersion）"
        !sameSigners(currentSigners, candidateSigners) -> "APK 完整签名证书集合与已安装版本不一致，或无法验证签名"
        else -> null
    }
}

/** Shared by the real PackageInstaller path and JVM ordering/failure tests. */
internal object InstallSessionLifecycle {
    fun submit(write: () -> Unit, commit: () -> Unit, close: () -> Unit, abandon: () -> Unit) {
        var committed = false
        try {
            write()
            commit()
            committed = true
        } finally {
            try { close() } finally { if (!committed) abandon() }
        }
    }
}

/** APK parsing, validated updates and rollback snapshots. No root or forced-downgrade channel. */
object Apks {
    const val ACTION_RESULT = "com.xingrui.manager.INSTALL_RESULT"
    const val MODE_SILENT = 1
    @Deprecated("Root installation is not permitted") const val MODE_ROOT = 2
    const val MODE_INSTALLER = 3
    @JvmField @Volatile var lastMessage = ""

    class Info {
        @JvmField var file = File("")
        @JvmField var label = ""
        @JvmField var pkg = ""
        @JvmField var versionName = ""
        @JvmField var versionCode = 0L
        @JvmField var size = 0L
        @JvmField var icon: Drawable? = null
        @JvmField var minSdk = 0
        @JvmField var targetSdk = 0
        @JvmField var perms = emptyArray<String>()
        /** All active signing certificates, full 256-bit fingerprints, sorted and separated by commas. */
        @JvmField var signer = ""
        @JvmField var installed = false
        @JvmField var installedVersionCode = 0L
        @JvmField var valid = false
    }

    @Suppress("DEPRECATION")
    internal fun signatureFlags(): Int = if (Build.VERSION.SDK_INT >= 28)
        // Some Android 9/10 vendor PackageManager implementations only populate
        // SigningInfo for archives when the deprecated flag is requested as well.
        PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
    else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    internal fun signers(info: PackageInfo): Set<String> {
        val certificates: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28)
            info.signingInfo?.apkContentsSigners else info.signatures
        return certificates?.map { ApkValidation.digest(it.toByteArray()) }?.toSortedSet() ?: emptySet()
    }

    @JvmStatic fun parse(context: Context, file: File): Info {
        val info = Info().also { it.file = file; it.size = file.length() }
        if (!file.isFile || !file.canRead() || info.size <= 0 || Files.isSymbolicLink(file.toPath())) return info
        val manager = context.packageManager
        try {
            val pkg = manager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_PERMISSIONS or signatureFlags()) ?: return info
            val app = pkg.applicationInfo ?: return info
            val certificates = signers(pkg)
            app.sourceDir = file.absolutePath
            app.publicSourceDir = file.absolutePath
            info.pkg = pkg.packageName.orEmpty()
            info.versionName = pkg.versionName.orEmpty()
            info.versionCode = packageVersionCode(pkg)
            info.label = try { app.loadLabel(manager).toString() } catch (_: Exception) { info.pkg }
            info.icon = try { app.loadIcon(manager) } catch (_: Exception) { null }
            info.perms = pkg.requestedPermissions ?: emptyArray()
            info.signer = certificates.joinToString(",")
            info.minSdk = app.minSdkVersion
            info.targetSdk = app.targetSdkVersion
            try {
                info.installedVersionCode = packageVersionCode(manager.getPackageInfo(info.pkg, 0))
                info.installed = true
            } catch (_: PackageManager.NameNotFoundException) { }
            info.valid = info.pkg.isNotBlank() && info.versionCode >= 0 && certificates.isNotEmpty()
        } catch (_: Exception) { }
        return info
    }

    @JvmStatic fun hasInstallPackages(context: Context): Boolean = try {
        context.checkSelfPermission("android.permission.INSTALL_PACKAGES") == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) { false }

    /** Retained solely for source compatibility; never searches for or invokes su. */
    @Deprecated("Root installation is not permitted") @JvmStatic fun hasRoot(): Boolean = false
    @JvmStatic fun silentMode(context: Context): Int = if (hasInstallPackages(context)) MODE_SILENT else MODE_INSTALLER
    @JvmStatic fun modeText(context: Context): String = if (silentMode(context) == MODE_SILENT)
        "安装会话 · INSTALL_PACKAGES" else "系统安装器（需在系统界面确认）"

    @JvmStatic fun currentVersionCode(context: Context): Long = try {
        packageVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))
    } catch (_: Exception) { 0 }

    private data class Prepared(val file: File, val rollback: File?)

    /** Snapshot first, then validate the exact bytes consumed by the installer. */
    private fun prepare(context: Context, apk: File): Prepared {
        Storage.configure(context)
        val source = FileOps.requireReadable(apk, false)
        if (!source.isFile || !source.canRead() || source.length() <= 0) throw IOException("APK 不存在、不可读或为空")
        val stageDir = FileOps.ensureDirectory(File(context.cacheDir, "apk-install"))
        // Retain installer URI files for one day; never touch files outside our private staging directory.
        stageDir.listFiles()?.filter { it.name.endsWith(".apk") && System.currentTimeMillis() - it.lastModified() > 86_400_000L }
            ?.forEach { FileOps.delete(it) }
        val staged = FileOps.safeChild(stageDir, "install-${UUID.randomUUID()}.apk")
        try {
            FileOps.atomicWrite(staged) { output ->
                Files.newInputStream(source.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
                    .use { FileOps.copyBytes(it, output) }
            }
            val info = parse(context, staged)
            if (!info.valid) throw IOException("APK 无法解析或没有可验证的签名证书")
            if (info.minSdk > Build.VERSION.SDK_INT) throw IOException("APK 需要 Android API ${info.minSdk}，当前为 ${Build.VERSION.SDK_INT}")
            if (info.installed) {
                val installed = context.packageManager.getPackageInfo(info.pkg, signatureFlags())
                val own = info.pkg == context.packageName
                val app = installed.applicationInfo
                if (!own && app != null && (AppSafetyPolicy.isSystem(app.flags) || app.uid < 10_000))
                    throw IOException("禁止覆盖系统或车机核心应用")
                ApkValidation.updateError(packageVersionCode(installed), info.versionCode, signers(installed),
                    info.signer.split(',').filter { it.isNotEmpty() }.toSet(), own)?.let { throw IOException(it) }
            }
            var rollback: File? = null
            if (info.pkg == context.packageName) {
                // A single base APK cannot restore a split installation; refuse a misleading backup.
                if (!context.applicationInfo.splitSourceDirs.isNullOrEmpty()) throw IOException("当前是拆分 APK 安装，无法生成完整回滚包")
                rollback = backupSelf(context, source.parentFile)
                    ?: backupSelf(context, File(context.filesDir, "rollback"))
                    ?: throw IOException("无法验证并保存当前版本的回滚 APK，已取消自更新")
            }
            return Prepared(staged, rollback)
        } catch (error: Exception) {
            FileOps.delete(staged)
            throw error
        }
    }

    @JvmStatic fun install(context: Context, apk: File): String? {
        lastMessage = ""
        return try {
            val prepared = prepare(context, apk)
            val error = if (silentMode(context) == MODE_SILENT) {
                installSilently(context, prepared.file).also { FileOps.delete(prepared.file) }
            } else launchInstaller(context, prepared.file)
            if (error == null) lastMessage = "已提交安装，等待系统结果" +
                (prepared.rollback?.let { "；回滚包：${it.absolutePath}" } ?: "")
            else lastMessage = error
            error
        } catch (error: Exception) { (error.message ?: error.javaClass.simpleName).also { lastMessage = it } }
    }

    @JvmStatic fun openWithSystemInstaller(context: Context, apk: File): String? = try {
        val prepared = prepare(context, apk)
        launchInstaller(context, prepared.file).also { lastMessage = it ?: "已调起系统安装器，等待确认" }
    } catch (error: Exception) { (error.message ?: error.javaClass.simpleName).also { lastMessage = it } }

    private fun launchInstaller(context: Context, apk: File): String? = try {
        val uri = FileProviderLite.uriFor(context, apk)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.clipData = ClipData.newRawUri("APK", uri)
        context.startActivity(intent)
        null
    } catch (error: Exception) { error.message ?: "无法打开系统安装器" }

    @JvmStatic fun backupSelf(context: Context, dir: File?): File? {
        if (dir == null) return null
        return try {
            Storage.configure(context)
            val app = context.packageManager.getApplicationInfo(context.packageName, 0)
            if (!app.splitSourceDirs.isNullOrEmpty()) return null
            val source = File(app.sourceDir)
            val parent = FileOps.ensureDirectory(dir)
            val destination = FileOps.safeChild(parent, "xingrui-rollback-${currentVersionCode(context)}.apk")
            val expected = hashFile(source)
            if (destination.isFile && hashFile(destination) == expected) return destination
            FileOps.atomicWrite(destination) { output -> source.inputStream().use { FileOps.copyBytes(it, output) } }
            if (hashFile(destination) != expected) { FileOps.delete(destination); return null }
            val original = context.packageManager.getPackageInfo(context.packageName, signatureFlags())
            val archive = context.packageManager.getPackageArchiveInfo(destination.path, signatureFlags()) ?: return null
            if (archive.packageName != context.packageName || packageVersionCode(archive) != packageVersionCode(original) ||
                !ApkValidation.sameSigners(signers(original), signers(archive))) {
                FileOps.delete(destination); return null
            }
            destination
        } catch (_: Exception) { null }
    }

    private fun hashFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65_536)
            while (true) { val count = input.read(buffer); if (count < 0) break; if (count > 0) digest.update(buffer, 0, count) }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }

    private fun installSilently(context: Context, apk: File): String? {
        val installer = context.packageManager.packageInstaller
        var sessionId = -1
        var opened = false
        return try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31 && hasInstallPackages(context))
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)
            opened = true
            InstallSessionLifecycle.submit(
                write = {
                    apk.inputStream().use { input -> session.openWrite("base.apk", 0, apk.length()).use { output ->
                        FileOps.copyBytes(input, output)
                        session.fsync(output)
                    } }
                },
                commit = {
                    val intent = Intent(context, InstallReceiver::class.java).setAction(ACTION_RESULT)
                    var flags = PendingIntent.FLAG_UPDATE_CURRENT
                    if (Build.VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
                    val result = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                    session.commit(result.intentSender)
                },
                close = { session.close() },
                abandon = { try { installer.abandonSession(sessionId) } catch (_: Exception) { } }
            )
            null
        } catch (error: Exception) {
            if (!opened && sessionId >= 0) try { installer.abandonSession(sessionId) } catch (_: Exception) { }
            if (error is SecurityException) "安装权限不足，请使用系统安装器：${error.message.orEmpty()}"
            else error.message ?: "提交安装会话失败"
        }
    }
}
