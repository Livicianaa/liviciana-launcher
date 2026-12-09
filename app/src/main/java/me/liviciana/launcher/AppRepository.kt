package me.liviciana.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import java.text.Collator
import java.util.Locale

class AppRepository(context: Context) {

    private val appContext = context.applicationContext
    private val pm = appContext.packageManager
    private val iconPack = getIconPack(appContext)
    private val trLocale = Locale("tr", "TR")

    fun getAllApps(forceRefresh: Boolean = false): List<AppInfo> {
        if (!forceRefresh) {
            cachedApps?.let { return it }
        }
        synchronized(cacheLock) {
            if (!forceRefresh) {
                cachedApps?.let { return it }
            }
            val intent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
            val selfPackage = appContext.packageName
            val collator = Collator.getInstance(trLocale).apply {
                strength = Collator.SECONDARY
            }
            val seen = HashSet<String>()
            val list = ArrayList<AppInfo>(resolved.size)
            for (info in resolved) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == selfPackage || !seen.add(pkg)) continue
                val cls = info.activityInfo?.name.orEmpty()
                val label = info.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
                val icon = iconPack.loadIcon(pkg, cls) { info.loadIcon(pm) }
                list.add(AppInfo(pkg, label, icon))
            }
            list.sortWith { a, b ->
                val cmp = collator.compare(a.label, b.label)
                if (cmp != 0) cmp else a.packageName.compareTo(b.packageName)
            }
            cachedApps = list
            return list
        }
    }

    fun getDefaultFavorites(apps: List<AppInfo>): List<String> {
        val installed = apps.map { it.packageName }.toSet()
        val result = ArrayList<String>(Prefs.MAX_FAVORITES)
        val clockPkg = when {
            CLOCK_GOOGLE in installed -> CLOCK_GOOGLE
            CLOCK_AOSP in installed -> CLOCK_AOSP
            else -> null
        }
        val cameraPkg = resolveCameraPackage(installed)
        val candidates = listOfNotNull(
            ZIRAAT_PACKAGE,
            WHATSAPP_PACKAGE,
            clockPkg,
            cameraPkg,
            SETTINGS_PACKAGE
        )
        for (pkg in candidates) {
            if (pkg in installed && pkg !in result) {
                result.add(pkg)
            }
        }
        return result.take(Prefs.MAX_FAVORITES)
    }

    private fun resolveCameraPackage(installed: Set<String>): String? {
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        val primary = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        val primaryPkg = primary?.activityInfo?.packageName
        if (primaryPkg != null && primaryPkg != "android" && primaryPkg in installed) {
            return primaryPkg
        }
        val candidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return candidates.firstOrNull { it.activityInfo?.packageName in installed }?.activityInfo?.packageName
    }

    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedApps = null
            sharedIconPack?.invalidate()
        }
    }

    fun launch(pkg: String): Boolean {
        return try {
            val launchIntent = pm.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } ?: return false
            appContext.startActivity(launchIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun openAppInfo(pkg: String): Boolean {
        return try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", pkg, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    fun uninstallApp(pkg: String): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_DELETE, Uri.fromParts("package", pkg, null)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        } catch (_: Exception) {
            openAppInfo(pkg)
        }
    }

    companion object {
        private const val ZIRAAT_PACKAGE = "com.ziraat.ziraatmobil"
        private const val WHATSAPP_PACKAGE = "com.whatsapp"
        private const val CLOCK_GOOGLE = "com.google.android.deskclock"
        private const val CLOCK_AOSP = "com.android.deskclock"
        private const val SETTINGS_PACKAGE = "com.android.settings"

        private val cacheLock = Any()
        @Volatile
        private var cachedApps: List<AppInfo>? = null
        @Volatile
        private var sharedIconPack: IconPack? = null

        private fun getIconPack(appContext: Context): IconPack {
            return sharedIconPack ?: synchronized(cacheLock) {
                sharedIconPack ?: IconPack(appContext).also { sharedIconPack = it }
            }
        }
    }
}
