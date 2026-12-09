package me.liviciana.launcher

import android.content.Context
import java.io.File

class Prefs(context: Context) {

    private val appContext = context.applicationContext
    private val sp = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun is24Hour(): Boolean = true

    fun hasFavoritesInitialized(): Boolean = sp.contains(KEY_FAVORITES)

    fun getFavorites(): List<String> {
        val raw = sp.getString(KEY_FAVORITES, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return raw.split(SEPARATOR)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_FAVORITES)
    }

    fun setFavorites(list: List<String>) {
        val normalized = list.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_FAVORITES)
        sp.edit().putString(KEY_FAVORITES, normalized.joinToString(SEPARATOR)).apply()
    }

    fun addFavorite(pkg: String): Boolean {
        val clean = pkg.trim()
        if (clean.isEmpty()) return false
        val current = getFavorites().toMutableList()
        if (current.contains(clean) || current.size >= MAX_FAVORITES) return false
        current.add(clean)
        setFavorites(current)
        return true
    }

    fun removeFavorite(pkg: String): Boolean {
        val current = getFavorites().toMutableList()
        val removed = current.remove(pkg)
        if (removed) {
            setFavorites(current)
        }
        return removed
    }

    fun moveFavoriteUp(pkg: String, visibleOrder: List<String>? = null): Boolean {
        val current = (visibleOrder ?: getFavorites()).toMutableList()
        val idx = current.indexOf(pkg)
        if (idx <= 0) return false
        val prev = current[idx - 1]
        current[idx - 1] = current[idx]
        current[idx] = prev
        setFavorites(current)
        return true
    }

    fun moveFavoriteDown(pkg: String, visibleOrder: List<String>? = null): Boolean {
        val current = (visibleOrder ?: getFavorites()).toMutableList()
        val idx = current.indexOf(pkg)
        if (idx < 0 || idx >= current.lastIndex) return false
        val next = current[idx + 1]
        current[idx + 1] = current[idx]
        current[idx] = next
        setFavorites(current)
        return true
    }

    fun setHomeVideoPath(path: String?) {
        val editor = sp.edit()
        if (path.isNullOrBlank()) {
            editor.remove(KEY_HOME_VIDEO_PATH)
        } else {
            editor.putString(KEY_HOME_VIDEO_PATH, path)
        }
        editor.apply()
    }

    fun homeVideoPath(): String? {
        val file = File(appContext.filesDir, HOME_WALLPAPER_FILE)
        return if (file.isFile && file.length() > 0L) file.absolutePath else null
    }

    companion object {
        private const val PREFS_NAME = "liviciana_launcher_prefs"
        private const val KEY_FAVORITES = "favorites_ordered"
        private const val KEY_HOME_VIDEO_PATH = "home_video_path"
        private const val SEPARATOR = ","
        const val HOME_WALLPAPER_FILE = "home_wallpaper.mp4"
        const val MAX_FAVORITES = 6
    }
}
