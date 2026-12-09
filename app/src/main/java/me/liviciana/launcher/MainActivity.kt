package me.liviciana.launcher

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaPlayer
import android.os.BatteryManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import me.liviciana.launcher.databinding.ActivityMainBinding
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: Prefs
    private lateinit var appRepository: AppRepository
    private lateinit var favoritesAdapter: AppsAdapter
    private lateinit var drawerAdapter: DrawerAdapter
    private lateinit var homeGestureDetector: GestureDetector
    private lateinit var ioExecutor: ExecutorService

    private val trLocale = Locale("tr")
    private val clockFormat = SimpleDateFormat("HHmm", trLocale)
    private val dateFormat = SimpleDateFormat("EEEE, d MMMM", trLocale)

    private var mediaPlayer: MediaPlayer? = null
    private var videoSurface: Surface? = null
    private var isVideoPrepared = false
    private var isActivityResumed = false
    private var isDrawerOpen = false
    private var loadedVideoPath: String? = null
    private var loadedVideoModified = 0L
    private var videoWidth = 0
    private var videoHeight = 0
    private var defaultAssetReady = false
    private var defaultAssetCopying = false
    private var triedFallbackDefault = false

    private var touchSlop = 0
    private var swipeThresholdPx = 0
    private var minFlingVelocity = 0
    private var downX = 0f
    private var downY = 0f
    private var draggingVertically = false
    private var swipeHandled = false
    private var drawerDownAtTop = true
    private var drawerDownInHeader = false

    private var timeReceiverRegistered = false
    private var packageReceiverRegistered = false

    private val timeAndBatteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateClockAndDate()
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            appRepository.invalidateCache()
            loadAppsAsync(autoSeed = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs(this)
        appRepository = AppRepository(this)
        ioExecutor = Executors.newSingleThreadExecutor()

        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val density = resources.displayMetrics.density
        swipeThresholdPx = (48f * density).toInt()
        minFlingVelocity = (120f * density).toInt()

        setupEdgeToEdge()
        setupLists()
        setupDrawer()
        setupGestures()
        setupBackPress()
        setupVideo()
        registerPackageReceiver()
        ensureDefaultVideoAndPrepare()
        loadAppsAsync(autoSeed = true)
        updateClockAndDate()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (isDrawerOpen) {
            closeDrawer(animate = false)
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        registerTimeReceiver()
        updateClockAndDate()
        refreshFavoritesAndDrawer()

        val resolved = resolveVideoPath()
        val modified = resolved?.let { File(it).lastModified() } ?: 0L
        if (resolved != null && (resolved != loadedVideoPath || modified != loadedVideoModified)) {
            triedFallbackDefault = false
            prepareVideo(resolved)
        } else if (isVideoPrepared && !isDrawerOpen) {
            try {
                mediaPlayer?.let { mp ->
                    mp.seekTo(0)
                    mp.start()
                }
            } catch (_: Exception) {
            }
        }
    }

    override fun onPause() {
        isActivityResumed = false
        unregisterTimeReceiver()
        pauseVideo()
        super.onPause()
    }

    override fun onDestroy() {
        unregisterTimeReceiver()
        unregisterPackageReceiver()
        stopAndReleaseVideo()
        videoSurface = null
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!isDrawerOpen) {
            homeGestureDetector.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    draggingVertically = false
                    swipeHandled = false
                    downX = ev.x
                    downY = ev.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (!draggingVertically && abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                        draggingVertically = true
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        return true
                    }
                    if (draggingVertically) return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (ev.actionMasked == MotionEvent.ACTION_UP && draggingVertically && !swipeHandled) {
                        val dx = ev.x - downX
                        val dy = ev.y - downY
                        if (abs(dy) > swipeThresholdPx && abs(dy) > abs(dx)) {
                            swipeHandled = true
                            if (dy < 0) openDrawer() else expandNotifications()
                        }
                    }
                    if (draggingVertically) {
                        draggingVertically = false
                        return true
                    }
                }
            }
        } else {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    draggingVertically = false
                    downX = ev.x
                    downY = ev.y
                    drawerDownAtTop = !binding.drawer.drawerList.canScrollVertically(-1)
                    val listLocation = IntArray(2)
                    binding.drawer.drawerList.getLocationInWindow(listLocation)
                    drawerDownInHeader = ev.rawY < listLocation[1]
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (!draggingVertically && (drawerDownAtTop || drawerDownInHeader) &&
                        dy > touchSlop && abs(dy) > abs(dx)
                    ) {
                        draggingVertically = true
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        return true
                    }
                    if (draggingVertically) return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (draggingVertically) {
                        if (ev.actionMasked == MotionEvent.ACTION_UP) {
                            val dx = ev.x - downX
                            val dy = ev.y - downY
                            if (dy > swipeThresholdPx && abs(dy) > abs(dx)) {
                                closeDrawer()
                            }
                        }
                        draggingVertically = false
                        return true
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun setupEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            binding.home.root.setPadding(
                dp(20),
                sys.top + dp(16),
                dp(20),
                sys.bottom + dp(16)
            )
            binding.drawer.root.setPadding(
                dp(20),
                sys.top + dp(12),
                dp(20),
                0
            )
            binding.drawer.drawerList.setPadding(
                0,
                0,
                0,
                maxOf(sys.bottom, ime.bottom) + dp(12)
            )
            insets
        }
    }

    private fun setupLists() {
        favoritesAdapter = AppsAdapter(
            onClick = { pkg -> launchPackage(pkg) },
            onLongClick = { pkg ->
                if (prefs.removeFavorite(pkg)) {
                    Toast.makeText(this, R.string.favorite_removed, Toast.LENGTH_SHORT).show()
                    refreshFavoritesFromApps(appRepository.getAllApps())
                }
            }
        )
        binding.home.favorites.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = favoritesAdapter
            isNestedScrollingEnabled = false
            itemAnimator = null
        }

        drawerAdapter = DrawerAdapter(
            onClick = { pkg ->
                launchPackage(pkg)
                if (isDrawerOpen) {
                    closeDrawer(animate = false)
                }
            },
            onLongClick = { pkg -> showDrawerAppOptions(pkg) }
        )
        binding.drawer.drawerList.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = drawerAdapter
            itemAnimator = null
        }
    }

    private fun setupDrawer() {
        binding.drawer.search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                drawerAdapter.filter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.drawer.search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                if (drawerAdapter.itemCount == 1) {
                    drawerAdapter.getItemAt(0)?.let { app ->
                        launchPackage(app.packageName)
                        closeDrawer(animate = false)
                    }
                } else {
                    hideKeyboard()
                }
                true
            } else {
                false
            }
        }
    }

    private fun setupGestures() {
        homeGestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (isDrawerOpen || swipeHandled || e1 == null) return false
                    val dy = e2.y - e1.y
                    val dx = e2.x - e1.x
                    if (abs(dy) > abs(dx) && (abs(dy) > swipeThresholdPx || abs(velocityY) > minFlingVelocity)) {
                        swipeHandled = true
                        if (dy < 0) openDrawer() else expandNotifications()
                        return true
                    }
                    return false
                }
            }
        )

        binding.home.root.setOnLongClickListener {
            if (!isDrawerOpen && !draggingVertically) {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            } else {
                false
            }
        }
    }

    private fun setupBackPress() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isDrawerOpen) {
                        closeDrawer()
                    }
                }
            }
        )
    }

    private fun setupVideo() {
        binding.video.holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        videoSurface = holder.surface
        resolveVideoPath()?.let { prepareVideo(it) }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        applyCropScalingMode()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopAndReleaseVideo()
        videoSurface = null
    }

    private fun ensureDefaultVideoAndPrepare() {
        val defaultFile = File(filesDir, DEFAULT_WALLPAPER_FILE)
        if (defaultFile.isFile && defaultFile.length() > 0L) {
            defaultAssetReady = true
            resolveVideoPath()?.let { prepareVideo(it) }
            return
        }
        if (defaultAssetCopying) return
        defaultAssetCopying = true
        ioExecutor.execute {
            try {
                val temp = File(filesDir, "$DEFAULT_WALLPAPER_FILE.tmp")
                assets.open(DEFAULT_WALLPAPER_FILE).use { input ->
                    FileOutputStream(temp).use { output ->
                        input.copyTo(output)
                    }
                }
                if (temp.exists() && temp.length() > 0L) {
                    if (defaultFile.exists()) defaultFile.delete()
                    temp.renameTo(defaultFile)
                }
            } catch (_: Exception) {
            } finally {
                defaultAssetCopying = false
                defaultAssetReady = defaultFile.isFile && defaultFile.length() > 0L
                runOnUiThread {
                    if (!isDestroyed) {
                        resolveVideoPath()?.let { path ->
                            if (loadedVideoPath == null) {
                                prepareVideo(path)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun resolveVideoPath(): String? {
        prefs.homeVideoPath()?.let { return it }
        val defaultFile = File(filesDir, DEFAULT_WALLPAPER_FILE)
        return if (defaultFile.isFile && defaultFile.length() > 0L) defaultFile.absolutePath else null
    }

    private fun prepareVideo(path: String) {
        val surface = videoSurface ?: return
        val file = File(path)
        if (!file.isFile || file.length() <= 0L) {
            binding.video.visibility = View.INVISIBLE
            return
        }
        stopAndReleaseVideo()
        binding.video.visibility = View.VISIBLE
        loadedVideoPath = path
        loadedVideoModified = file.lastModified()
        try {
            val mp = MediaPlayer()
            mediaPlayer = mp
            mp.setSurface(surface)
            mp.setDataSource(path)
            mp.setOnVideoSizeChangedListener { _, w, h ->
                videoWidth = w
                videoHeight = h
                applyCropScalingMode()
            }
            mp.setOnPreparedListener { prepared ->
                prepared.isLooping = true
                prepared.setVolume(0f, 0f)
                isVideoPrepared = true
                videoWidth = prepared.videoWidth
                videoHeight = prepared.videoHeight
                if (isActivityResumed && !isDrawerOpen) {
                    try {
                        prepared.seekTo(0)
                        prepared.start()
                    } catch (_: Exception) {
                    }
                }
                applyCropScalingMode()
            }
            mp.setOnErrorListener { _, _, _ ->
                stopAndReleaseVideo()
                val defaultFile = File(filesDir, DEFAULT_WALLPAPER_FILE)
                if (!triedFallbackDefault && path != defaultFile.absolutePath &&
                    defaultFile.isFile && defaultFile.length() > 0L
                ) {
                    triedFallbackDefault = true
                    prepareVideo(defaultFile.absolutePath)
                } else {
                    binding.video.visibility = View.INVISIBLE
                }
                true
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            stopAndReleaseVideo()
            binding.video.visibility = View.INVISIBLE
        }
    }

    private fun applyCropScalingMode() {
        try {
            mediaPlayer?.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
        } catch (_: Exception) {
        }
    }

    private fun pauseVideo() {
        try {
            mediaPlayer?.let { mp ->
                if (isVideoPrepared && mp.isPlaying) {
                    mp.pause()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun resumeVideo() {
        if (!isActivityResumed || isDrawerOpen || !isVideoPrepared) return
        try {
            mediaPlayer?.let { mp ->
                if (!mp.isPlaying) {
                    mp.start()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun stopAndReleaseVideo() {
        isVideoPrepared = false
        val mp = mediaPlayer ?: return
        mediaPlayer = null
        try {
            if (mp.isPlaying) {
                mp.stop()
            }
        } catch (_: Exception) {
        }
        try {
            mp.reset()
        } catch (_: Exception) {
        }
        try {
            mp.release()
        } catch (_: Exception) {
        }
    }

    private fun openDrawer() {
        if (isDrawerOpen) return
        isDrawerOpen = true
        pauseVideo()

        val drawerView = binding.drawer.root
        drawerView.animate().cancel()
        binding.drawer.search.setText("")
        drawerAdapter.filter("")
        binding.drawer.drawerList.scrollToPosition(0)

        val startOffset = (if (drawerView.height > 0) drawerView.height else resources.displayMetrics.heightPixels).toFloat()
        drawerView.translationY = startOffset
        drawerView.visibility = View.VISIBLE
        drawerView.animate()
            .translationY(0f)
            .setDuration(240L)
            .withEndAction {
                drawerView.translationY = 0f
            }
            .start()
    }

    private fun closeDrawer(animate: Boolean = true) {
        if (!isDrawerOpen) return
        isDrawerOpen = false
        hideKeyboard()
        binding.drawer.search.clearFocus()

        val drawerView = binding.drawer.root
        drawerView.animate().cancel()
        if (!animate) {
            drawerView.visibility = View.GONE
            drawerView.translationY = 0f
            resumeVideo()
            return
        }
        val targetOffset = (if (drawerView.height > 0) drawerView.height else resources.displayMetrics.heightPixels).toFloat()
        resumeVideo()
        drawerView.animate()
            .translationY(targetOffset)
            .setDuration(200L)
            .withEndAction {
                if (!isDrawerOpen) {
                    drawerView.visibility = View.GONE
                    drawerView.translationY = 0f
                }
            }
            .start()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(binding.drawer.search.windowToken, 0)
    }

    private fun loadAppsAsync(autoSeed: Boolean) {
        ioExecutor.execute {
            val apps = appRepository.getAllApps()
            runOnUiThread {
                if (!isDestroyed) {
                    applyLoadedApps(apps, autoSeed)
                }
            }
        }
    }

    private fun refreshFavoritesAndDrawer() {
        ioExecutor.execute {
            val apps = appRepository.getAllApps()
            runOnUiThread {
                if (!isDestroyed) {
                    applyLoadedApps(apps, autoSeed = false)
                }
            }
        }
    }

    private fun applyLoadedApps(apps: List<AppInfo>, autoSeed: Boolean) {
        drawerAdapter.setApps(apps)
        if (autoSeed && !prefs.hasFavoritesInitialized() && prefs.getFavorites().isEmpty() && apps.isNotEmpty()) {
            prefs.setFavorites(apps.take(Prefs.MAX_FAVORITES).map { it.packageName })
        }
        refreshFavoritesFromApps(apps)
    }

    private fun refreshFavoritesFromApps(apps: List<AppInfo>) {
        val byPkg = apps.associateBy { it.packageName }
        val favApps = prefs.getFavorites().mapNotNull { byPkg[it] }
        favoritesAdapter.submitList(favApps)
    }

    private fun launchPackage(pkg: String) {
        if (!appRepository.launch(pkg)) {
            Toast.makeText(this, R.string.app_launch_error, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDrawerAppOptions(pkg: String) {
        val app = appRepository.getAllApps().firstOrNull { it.packageName == pkg } ?: return
        val isFav = prefs.getFavorites().contains(pkg)
        val firstOption = if (isFav) getString(R.string.remove_favorite) else getString(R.string.add_favorite)
        val options = arrayOf(firstOption, getString(R.string.app_info))
        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        if (isFav) {
                            if (prefs.removeFavorite(pkg)) {
                                Toast.makeText(this, R.string.favorite_removed, Toast.LENGTH_SHORT).show()
                                refreshFavoritesFromApps(appRepository.getAllApps())
                            }
                        } else {
                            if (prefs.addFavorite(pkg)) {
                                Toast.makeText(this, R.string.favorite_added, Toast.LENGTH_SHORT).show()
                                refreshFavoritesFromApps(appRepository.getAllApps())
                            } else {
                                Toast.makeText(this, R.string.max_favorites, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    1 -> appRepository.openAppInfo(pkg)
                }
            }
            .show()
    }

    private fun updateClockAndDate() {
        val now = Date()
        binding.home.clock.text = clockFormat.format(now)
        val dateText = dateFormat.format(now)
        val battery = readBatteryPercent()
        binding.home.date.text = if (battery in 0..100) {
            "$dateText . $battery%"
        } else {
            dateText
        }
    }

    private fun readBatteryPercent(): Int {
        val bm = getSystemService(BATTERY_SERVICE) as? BatteryManager
        val capacity = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        if (capacity in 0..100) return capacity
        val sticky = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100) / scale else -1
    }

    @SuppressLint("WrongConstant", "PrivateApi")
    private fun expandNotifications() {
        try {
            val statusBarService = getSystemService("statusbar") ?: return
            val statusBarManager = Class.forName("android.app.StatusBarManager")
            val expand = statusBarManager.getMethod("expandNotificationsPanel")
            expand.invoke(statusBarService)
        } catch (_: Exception) {
        }
    }

    private fun registerTimeReceiver() {
        if (timeReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        ContextCompat.registerReceiver(this, timeAndBatteryReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        timeReceiverRegistered = true
    }

    private fun unregisterTimeReceiver() {
        if (!timeReceiverRegistered) return
        try {
            unregisterReceiver(timeAndBatteryReceiver)
        } catch (_: Exception) {
        }
        timeReceiverRegistered = false
    }

    private fun registerPackageReceiver() {
        if (packageReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        packageReceiverRegistered = true
    }

    private fun unregisterPackageReceiver() {
        if (!packageReceiverRegistered) return
        try {
            unregisterReceiver(packageReceiver)
        } catch (_: Exception) {
        }
        packageReceiverRegistered = false
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val DEFAULT_WALLPAPER_FILE = "home_default.mp4"
    }
}
