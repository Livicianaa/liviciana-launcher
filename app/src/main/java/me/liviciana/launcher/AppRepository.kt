package me.liviciana.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.text.Collator
import java.util.Locale

class AppRepository(context: Context) {

    private val appContext = context.applicationContext
    private val pm = appContext.packageManager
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
                val label = info.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
                val icon = info.loadIcon(pm)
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

    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedApps = null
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

    companion object {
        private val cacheLock = Any()
        @Volatile
        private var cachedApps: List<AppInfo>? = null
    }
}
