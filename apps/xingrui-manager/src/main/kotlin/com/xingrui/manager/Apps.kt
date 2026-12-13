package com.xingrui.manager

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Process

/** Keep newer API reads behind an explicit API check (including invocation of the lambda). */
internal object ApiCompatibility {
    fun versionCode(sdk: Int, legacy: Int, modern: () -> Long): Long =
        if (sdk >= 28) modern() else legacy.toLong()
}

@Suppress("DEPRECATION")
internal fun packageVersionCode(info: PackageInfo): Long =
    if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

internal object AppSafetyPolicy {
    // FLAG_SYSTEM and FLAG_UPDATED_SYSTEM_APP. Numeric constants keep this policy testable on the JVM.
    fun isSystem(flags: Int): Boolean = flags and (1 or 128) != 0
    fun canManage(flags: Int, uid: Int, packageName: String, ownPackage: String): Boolean =
        !isSystem(flags) && uid >= 10_000 && packageName.isNotBlank() && packageName != ownPackage
}

/** Installed applications and memory information; system/core applications cannot be stopped or removed. */
object Apps {
    class Item {
        @JvmField var pkg = ""
        @JvmField var label = ""
        @JvmField var icon: Drawable? = null
        @JvmField var system = false
        @JvmField var running = false
        @JvmField var memBytes = 0L
        @JvmField var pid = 0
        @JvmField var versionName = ""
        @JvmField var versionCode = 0L
        @JvmField var apkSize = 0L
        @JvmField var apkPath = ""
    }

    @JvmField @Volatile var lastError = ""

    @JvmStatic fun installed(context: Context): List<Item> {
        val manager = context.packageManager
        val packages = try { manager.getInstalledPackages(0) } catch (_: Exception) { return emptyList() }
        return packages.mapNotNull { info ->
            val app = info.applicationInfo ?: return@mapNotNull null
            Item().also { item ->
                item.pkg = info.packageName
                item.label = try { app.loadLabel(manager).toString() } catch (_: Exception) { item.pkg }
                item.icon = try { app.loadIcon(manager) } catch (_: Exception) { null }
                item.system = AppSafetyPolicy.isSystem(app.flags) || app.uid < 10_000
                item.versionName = info.versionName.orEmpty()
                item.versionCode = packageVersionCode(info)
                item.apkPath = app.sourceDir.orEmpty()
                item.apkSize = try { java.io.File(item.apkPath).length() } catch (_: Exception) { 0L }
            }
        }.sortedWith(compareBy<Item> { it.system }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    @JvmStatic fun running(context: Context): List<Item> {
        val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return emptyList()
        val processes = try { activity.runningAppProcesses } catch (_: Exception) { null } ?: return emptyList()
        val seen = mutableSetOf<String>()
        val out = mutableListOf<Item>()
        for (process in processes) {
            val pkg = process.pkgList?.firstOrNull() ?: continue
            if (pkg == context.packageName || !seen.add(pkg)) continue
            val item = Item().also { it.pkg = pkg; it.label = pkg; it.pid = process.pid; it.running = true }
            try {
                val app = context.packageManager.getApplicationInfo(pkg, 0)
                item.system = AppSafetyPolicy.isSystem(app.flags) || app.uid < 10_000
                item.label = app.loadLabel(context.packageManager).toString()
                item.icon = app.loadIcon(context.packageManager)
                item.apkPath = app.sourceDir.orEmpty()
            } catch (_: Exception) {
                // Unknown ownership must not become permission to kill a process.
                item.system = true
            }
            try { item.memBytes = (activity.getProcessMemoryInfo(intArrayOf(process.pid)).firstOrNull()?.totalPss ?: 0).toLong() * 1024 }
            catch (_: Exception) { }
            out += item
        }
        return out.sortedWith(compareBy<Item> { it.system }.thenByDescending { it.memBytes })
    }

    @JvmStatic fun ram(context: Context): LongArray {
        val memory = ActivityManager.MemoryInfo()
        try { (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(memory) }
        catch (_: Exception) { }
        return longArrayOf(memory.totalMem, memory.availMem)
    }

    @JvmStatic fun canUninstall(context: Context, pkg: String): Boolean = manageable(context, pkg)

    private fun manageable(context: Context, pkg: String): Boolean = try {
        val app = context.packageManager.getApplicationInfo(pkg, 0)
        AppSafetyPolicy.canManage(app.flags, app.uid, pkg, context.packageName)
    } catch (_: Exception) { false }

    @JvmStatic fun kill(context: Context, pkg: String): Int {
        if (!manageable(context, pkg)) { lastError = "禁止停止系统、核心或本应用"; return -3 }
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return -1
        return try { manager.killBackgroundProcesses(pkg); lastError = ""; 0 }
        catch (error: Exception) { lastError = error.message.orEmpty(); -2 }
    }

    @JvmStatic fun uninstall(context: Context, pkg: String) {
        if (!manageable(context, pkg)) { lastError = "禁止卸载系统、核心或本应用"; return }
        try {
            context.startActivity(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", pkg, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            lastError = ""
        } catch (error: Exception) { lastError = error.message.orEmpty() }
    }

    @JvmStatic fun open(context: Context, pkg: String) {
        try {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                ?: run { lastError = "此应用没有可打开的界面"; return }
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            lastError = ""
        } catch (error: Exception) { lastError = error.message.orEmpty() }
    }

    @JvmStatic fun isSystemUid(): Boolean = Process.myUid() == 1000

    @JvmStatic fun forceStop(context: Context, pkg: String) {
        if (!manageable(context, pkg)) { lastError = "禁止停止系统、核心或本应用"; return }
        try {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            ActivityManager::class.java.getMethod("forceStopPackage", String::class.java).invoke(manager, pkg)
            lastError = ""
        } catch (error: Exception) { lastError = error.cause?.message ?: error.message.orEmpty() }
    }
}
