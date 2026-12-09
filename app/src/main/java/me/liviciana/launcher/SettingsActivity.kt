package me.liviciana.launcher

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import me.liviciana.launcher.databinding.ActivitySettingsBinding
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: Prefs
    private lateinit var appRepository: AppRepository
    private lateinit var ioExecutor: ExecutorService

    private val pickVideoLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri -> copyWallpaperVideo(uri) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs(this)
        appRepository = AppRepository(this)
        ioExecutor = Executors.newSingleThreadExecutor()

        setupEdgeToEdge()

        binding.btnWallpaper.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "video/*"
            }
            pickVideoLauncher.launch(intent)
        }

        binding.btnFavorites.setOnClickListener {
            showFavoritesDialog()
        }

        binding.btnDefaultLauncher.setOnClickListener {
            openHomeSettings()
        }
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun setupEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        val basePadding = dp(24)
        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot) { v, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(
                basePadding + sys.left,
                basePadding + sys.top,
                basePadding + sys.right,
                basePadding + sys.bottom
            )
            insets
        }
    }

    private fun copyWallpaperVideo(uri: Uri) {
        ioExecutor.execute {
            val dest = File(filesDir, Prefs.HOME_WALLPAPER_FILE)
            val temp = File(filesDir, "${Prefs.HOME_WALLPAPER_FILE}.tmp")
            val success = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(temp).use { output ->
                        input.copyTo(output)
                    }
                } ?: false
                if (temp.exists() && temp.length() > 0L) {
                    if (dest.exists()) dest.delete()
                    temp.renameTo(dest)
                } else {
                    false
                }
            } catch (_: Exception) {
                if (temp.exists()) temp.delete()
                false
            }
            runOnUiThread {
                if (!isDestroyed) {
                    if (success) {
                        prefs.setHomeVideoPath(dest.absolutePath)
                        Toast.makeText(this, R.string.home_video_updated, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, R.string.home_video_error, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun showFavoritesDialog() {
        val apps = appRepository.getAllApps()
        val availablePackages = apps.map { it.packageName }.toSet()
        val selectedOrder = prefs.getFavorites().filter { it in availablePackages }.toMutableList()
        val labels = apps.map { it.label }.toTypedArray()
        val checked = BooleanArray(apps.size) { idx -> selectedOrder.contains(apps[idx].packageName) }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.choose_favorites)
            .setMultiChoiceItems(labels, checked) { d, which, isChecked ->
                val pkg = apps[which].packageName
                if (isChecked) {
                    if (selectedOrder.size >= Prefs.MAX_FAVORITES && !selectedOrder.contains(pkg)) {
                        checked[which] = false
                        (d as AlertDialog).listView.setItemChecked(which, false)
                        Toast.makeText(this, R.string.max_favorites, Toast.LENGTH_SHORT).show()
                    } else if (!selectedOrder.contains(pkg)) {
                        selectedOrder.add(pkg)
                    }
                } else {
                    selectedOrder.remove(pkg)
                }
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                prefs.setFavorites(selectedOrder)
                Toast.makeText(this, R.string.favorites_updated, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
    }

    private fun openHomeSettings() {
        try {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Exception) {
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
