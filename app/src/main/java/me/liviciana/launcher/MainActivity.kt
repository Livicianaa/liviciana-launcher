package me.liviciana.launcher

import android.annotation.SuppressLint
import android.appwidget.AppWidgetHost
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.media.MediaPlayer
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.Insets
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
    private lateinit var appWidgetHost: AppWidgetHost
    private lateinit var glanceView: GlanceView
    private lateinit var controlCenterView: ControlCenterView
    private lateinit var notificationPanelView: NotificationPanelView

    private val trLocale = Locale("tr", "TR")
    private val clockFormat = SimpleDateFormat("HH:mm", trLocale)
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
    private var glanceFlingVelocity = 0f
    private var downX = 0f
    private var downY = 0f
    private var draggingVertically = false
    private var draggingHorizontally = false
    private var draggingGlanceOpen = false
    private var gestureStartedInOverlay = false
    private var statusBarHiddenForOverlay = false
    private var draggingControlCenterOpen = false
    private var swipeHandled = false
    private var drawerDownAtTop = true
    private var drawerDownInHeader = false
    private var drawerDownInIndex = false
    private var homeVelocityTracker: VelocityTracker? = null

    private var lastBatteryPercent = -1
    private var isBatteryCharging = false
    private var lastSystemStatusBarVisible: Boolean? = null
    private var indexLetters: List<String> = emptyList()
    private var indexPositions: Map<String, Int> = emptyMap()
    private var activeIndexPos = -1

    private var timeReceiverRegistered = false
    private var packageReceiverRegistered = false

    private val timeAndBatteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    if (level >= 0 && scale > 0) {
                        lastBatteryPercent = (level * 100) / scale
                    }
                    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                    isBatteryCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                        (status == BatteryManager.BATTERY_STATUS_FULL && plugged != 0)
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    isBatteryCharging = true
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    isBatteryCharging = false
                }
            }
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
        glanceFlingVelocity = 400f * density

        setupEdgeToEdge()
        setupTypographyAndDecor()
        setupLists()
        setupDrawer()
        setupOverlays()
        setupGestures()
        setupBackPress()
        setupVideo()
        registerPackageReceiver()
        ensureDefaultVideoAndPrepare()
        loadAppsAsync(autoSeed = true)
        readBatteryState()
        updateClockAndDate()
    }

    override fun onStart() {
        super.onStart()
        try {
            appWidgetHost.startListening()
        } catch (_: Exception) {
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        draggingGlanceOpen = false
        draggingControlCenterOpen = false
        draggingVertically = false
        draggingHorizontally = false
        recycleHomeVelocityTracker()
        if (controlCenterView.visibility == View.VISIBLE) {
            controlCenterView.hide()
        }
        if (notificationPanelView.visibility == View.VISIBLE) {
            notificationPanelView.hide()
        }
        if (glanceView.visibility == View.VISIBLE) {
            glanceView.hide()
        }
        if (isDrawerOpen) {
            closeDrawer(animate = false)
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        applySystemBarsVisibility()
        ViewCompat.requestApplyInsets(binding.root)
        registerTimeReceiver()
        readBatteryState()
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applySystemBarsVisibility()
            ViewCompat.requestApplyInsets(binding.root)
        }
    }

    override fun onPause() {
        isActivityResumed = false
        lastBatteryPercent = -1
        unregisterTimeReceiver()
        pauseVideo()
        super.onPause()
    }

    override fun onStop() {
        try {
            appWidgetHost.stopListening()
        } catch (_: Exception) {
        }
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        glanceView.onWidgetPicked(requestCode, resultCode, data)
    }

    override fun onDestroy() {
        recycleHomeVelocityTracker()
        unregisterTimeReceiver()
        unregisterPackageReceiver()
        stopAndReleaseVideo()
        videoSurface = null
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            gestureStartedInOverlay = isOverlayOpen()
        }
        if (gestureStartedInOverlay) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                val handled = super.dispatchTouchEvent(ev)
                gestureStartedInOverlay = false
                return handled
            }
            return super.dispatchTouchEvent(ev)
        }
        if (!draggingGlanceOpen && !draggingControlCenterOpen && isOverlayOpen()) {
            draggingVertically = false
            draggingHorizontally = false
            recycleHomeVelocityTracker()
            return super.dispatchTouchEvent(ev)
        }
        if (!isDrawerOpen) {
            if (!draggingGlanceOpen && !draggingControlCenterOpen) {
                homeGestureDetector.onTouchEvent(ev)
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    draggingVertically = false
                    draggingHorizontally = false
                    draggingGlanceOpen = false
                    draggingControlCenterOpen = false
                    swipeHandled = false
                    downX = ev.rawX
                    downY = ev.rawY
                    recycleHomeVelocityTracker()
                    homeVelocityTracker = VelocityTracker.obtain()
                    addHomeRawMovement(ev)
                }
                MotionEvent.ACTION_MOVE -> {
                    addHomeRawMovement(ev)
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!draggingVertically && !draggingHorizontally) {
                        if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                            draggingVertically = true
                            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            if (dy > 0f && isInTopRightControlZone(downX, downY)) {
                                draggingControlCenterOpen = true
                                beginInteractiveControlCenterOpen()
                                updateInteractiveControlCenterOpen(dy)
                            }
                            return true
                        } else if (abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                            draggingHorizontally = true
                            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            if (dx < 0f && !isOverlayOpen()) {
                                draggingGlanceOpen = true
                                glanceView.beginInteractiveOpen()
                                updateHomeAlphaForGlanceDrag(dx)
                                glanceView.updateInteractiveOpen(dx)
                            }
                            return true
                        }
                    }
                    if (draggingGlanceOpen) {
                        updateHomeAlphaForGlanceDrag(dx)
                        glanceView.updateInteractiveOpen(dx)
                        return true
                    }
                    if (draggingControlCenterOpen) {
                        updateInteractiveControlCenterOpen(dy)
                        return true
                    }
                    if (draggingVertically || draggingHorizontally) return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    addHomeRawMovement(ev)
                    homeVelocityTracker?.computeCurrentVelocity(1000)
                    val vx = homeVelocityTracker?.xVelocity ?: 0f
                    val vy = homeVelocityTracker?.yVelocity ?: 0f
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    recycleHomeVelocityTracker()

                    if (draggingGlanceOpen) {
                        draggingGlanceOpen = false
                        draggingHorizontally = false
                        val w = currentScreenWidth().toFloat()
                        val shouldOpen = ev.actionMasked == MotionEvent.ACTION_UP &&
                            vx < glanceFlingVelocity &&
                            (-dx >= w * 0.30f || vx <= -glanceFlingVelocity)
                        if (shouldOpen) {
                            setHomeContentHidden(true)
                            glanceView.finishInteractiveOpen()
                        } else {
                            setHomeContentHidden(false)
                            glanceView.cancelInteractiveOpen()
                        }
                        return true
                    }

                    if (draggingControlCenterOpen) {
                        draggingControlCenterOpen = false
                        draggingVertically = false
                        val shouldOpen = ev.actionMasked == MotionEvent.ACTION_UP &&
                            vy > -glanceFlingVelocity &&
                            (dy >= swipeThresholdPx || vy >= glanceFlingVelocity)
                        if (shouldOpen) {
                            finishInteractiveControlCenterOpen()
                        } else {
                            cancelInteractiveControlCenterOpen()
                        }
                        return true
                    }

                    if (ev.actionMasked == MotionEvent.ACTION_UP && !swipeHandled) {
                        if (draggingVertically && abs(dy) > swipeThresholdPx && abs(dy) > abs(dx)) {
                            swipeHandled = true
                            if (dy < 0) openDrawer() else handleSwipeDown(downX, downY)
                        } else if (!draggingVertically && !draggingHorizontally &&
                            dx < -touchSlop && abs(dx) > abs(dy) &&
                            (-dx >= currentScreenWidth() * 0.30f || vx <= -glanceFlingVelocity)
                        ) {
                            swipeHandled = true
                            openGlance()
                        }
                    }
                    if (draggingVertically || draggingHorizontally) {
                        draggingVertically = false
                        draggingHorizontally = false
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
                    drawerDownInIndex = isPointInView(binding.drawer.alphabetIndex, ev.rawX, ev.rawY)
                    drawerDownAtTop = !binding.drawer.drawerList.canScrollVertically(-1)
                    val listLocation = IntArray(2)
                    binding.drawer.drawerList.getLocationInWindow(listLocation)
                    drawerDownInHeader = ev.rawY < listLocation[1]
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (!drawerDownInIndex && !draggingVertically && (drawerDownAtTop || drawerDownInHeader) &&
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
                    drawerDownInIndex = false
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

    private fun applySystemBarsVisibility() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (statusBarHiddenForOverlay) {
                hide(WindowInsetsCompat.Type.statusBars())
            } else {
                show(WindowInsetsCompat.Type.statusBars())
            }
            show(WindowInsetsCompat.Type.navigationBars())
        }
    }

    private fun setupEdgeToEdge() {
        applySystemBarsVisibility()
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            updateCustomStatusBarVisibility(insets.isVisible(WindowInsetsCompat.Type.statusBars()))

            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val cutoutInsets = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val statusIgnored = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val screenW = currentScreenWidth()

            var startPad = dp(22)
            var endPad = dp(22)
            var statusTopPad = dp(4)
            var effectiveTop = maxOf(statusIgnored.top, cutoutInsets.top, dp(28))

            val displayCutout = insets.displayCutout
            if (displayCutout != null && cutoutInsets.top > 0) {
                var wideTopCutout = false
                for (rect in displayCutout.boundingRects) {
                    if (rect.top <= cutoutInsets.top) {
                        if (rect.width() > screenW * 0.6f) {
                            wideTopCutout = true
                        } else if (rect.left < screenW / 3 && rect.right < screenW / 2) {
                            startPad = maxOf(startPad, rect.right + dp(8))
                        } else if (rect.right > (screenW * 2) / 3 && rect.left > screenW / 2) {
                            endPad = maxOf(endPad, screenW - rect.left + dp(8))
                        }
                    }
                }
                if (wideTopCutout) {
                    statusTopPad = cutoutInsets.top + dp(4)
                    effectiveTop = cutoutInsets.top + dp(28)
                }
            }

            binding.statusBar.visibility = View.GONE
            binding.statusBar.minimumHeight = effectiveTop
            binding.statusBar.setPadding(startPad, statusTopPad, endPad, dp(4))

            binding.home.root.setPadding(
                dp(22),
                effectiveTop + dp(44),
                dp(22),
                nav.bottom + dp(14)
            )
            binding.drawer.drawerContent.setPadding(
                0,
                effectiveTop + dp(12),
                0,
                0
            )
            binding.drawer.drawerList.setPadding(
                dp(20),
                0,
                dp(32),
                maxOf(nav.bottom, ime.bottom) + dp(16)
            )
            val indexLp = binding.drawer.alphabetIndex.layoutParams as? ViewGroup.MarginLayoutParams
            if (indexLp != null) {
                indexLp.topMargin = effectiveTop + dp(68)
                indexLp.bottomMargin = maxOf(nav.bottom, ime.bottom) + dp(16)
                binding.drawer.alphabetIndex.layoutParams = indexLp
            }

            WindowInsetsCompat.Builder(insets)
                .setInsets(
                    WindowInsetsCompat.Type.statusBars(),
                    Insets.of(statusIgnored.left, effectiveTop, statusIgnored.right, statusIgnored.bottom)
                )
                .build()
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun updateCustomStatusBarVisibility(systemStatusVisible: Boolean) {
        if (lastSystemStatusBarVisible == systemStatusVisible) return
        val isInitial = lastSystemStatusBarVisible == null
        lastSystemStatusBarVisible = systemStatusVisible
        val targetAlpha = if (systemStatusVisible) 0f else 1f
        binding.statusBar.animate().cancel()
        if (isInitial) {
            binding.statusBar.alpha = targetAlpha
        } else {
            binding.statusBar.animate()
                .alpha(targetAlpha)
                .setDuration(STATUS_BAR_FADE_MS)
                .start()
        }
    }

    private fun setupTypographyAndDecor() {
        binding.home.clock.typeface = Fonts.clock(this)
        binding.home.date.typeface = Fonts.title(this)
        binding.drawer.search.typeface = Fonts.body(this)

        val statusTypeface = loadInterSemiBold()
        binding.statusClock.typeface = statusTypeface
        binding.statusBattery.typeface = statusTypeface
        binding.statusCharging.setImageDrawable(createChargingIconDrawable())

        binding.home.homeIndicator.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(3).toFloat()
            setColor(ContextCompat.getColor(this@MainActivity, R.color.home_indicator))
        }

        binding.drawer.searchBox.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18).toFloat()
            setColor(ContextCompat.getColor(this@MainActivity, R.color.search_bg))
        }

        binding.drawer.searchIcon.setImageDrawable(createSearchIconDrawable())
    }

    private fun setupLists() {
        favoritesAdapter = AppsAdapter(
            onClick = { pkg -> launchPackage(pkg) },
            onLongClick = { pkg, anchor -> showHomeAppMenu(pkg, anchor) }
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
            onLongClick = { pkg, anchor -> showDrawerAppMenu(pkg, anchor) }
        )
        binding.drawer.drawerList.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = drawerAdapter
            itemAnimator = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDrawer() {
        binding.drawer.search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                drawerAdapter.filter(s?.toString().orEmpty())
                rebuildAlphabetIndex()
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
        binding.drawer.alphabetIndex.setOnTouchListener { view, event ->
            if (indexLetters.isEmpty()) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    hideKeyboard()
                    val usableHeight = (view.height - view.paddingTop - view.paddingBottom).coerceAtLeast(1)
                    val relY = (event.y - view.paddingTop).coerceIn(0f, usableHeight.toFloat())
                    val idx = ((relY / usableHeight) * indexLetters.size)
                        .toInt()
                        .coerceIn(0, indexLetters.lastIndex)
                    if (idx != activeIndexPos) {
                        activeIndexPos = idx
                        updateIndexHighlight(idx)
                        val targetPos = indexPositions[indexLetters[idx]]
                        if (targetPos != null) {
                            val lm = binding.drawer.drawerList.layoutManager as? LinearLayoutManager
                            lm?.scrollToPositionWithOffset(targetPos, 0)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeIndexPos = -1
                    updateIndexHighlight(-1)
                    true
                }
                else -> false
            }
        }
    }

    private fun rebuildAlphabetIndex() {
        val sectionMap = drawerAdapter.getSectionMap()
        indexPositions = sectionMap
        indexLetters = sectionMap.keys.toList()
        activeIndexPos = -1

        val container = binding.drawer.alphabetIndex
        container.removeAllViews()
        if (indexLetters.isEmpty()) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE

        val letterTypeface = Fonts.body(this)
        val normalColor = ContextCompat.getColor(this, R.color.index_letter)
        val verticalPad = dp(1)

        for (letter in indexLetters) {
            val tv = TextView(this).apply {
                text = letter
                typeface = letterTypeface
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(normalColor)
                includeFontPadding = false
                gravity = Gravity.CENTER
                setPadding(0, verticalPad, 0, verticalPad)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            container.addView(tv)
        }
    }

    private fun updateIndexHighlight(activeIdx: Int) {
        val container = binding.drawer.alphabetIndex
        val activeColor = ContextCompat.getColor(this, R.color.fg)
        val normalColor = ContextCompat.getColor(this, R.color.index_letter)
        for (i in 0 until container.childCount) {
            val tv = container.getChildAt(i) as? TextView ?: continue
            tv.setTextColor(if (i == activeIdx) activeColor else normalColor)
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
                    if (isDrawerOpen || isOverlayOpen() || swipeHandled ||
                        draggingGlanceOpen || draggingControlCenterOpen || e1 == null
                    ) {
                        return false
                    }
                    val dy = e2.rawY - e1.rawY
                    val dx = e2.rawX - e1.rawX
                    if (abs(dy) > abs(dx) && (abs(dy) > swipeThresholdPx || abs(velocityY) > minFlingVelocity)) {
                        swipeHandled = true
                        if (dy < 0) openDrawer() else handleSwipeDown(e1.rawX, e1.rawY)
                        return true
                    }
                    return false
                }
            }
        ).apply {
            setIsLongpressEnabled(false)
        }

        binding.home.root.setOnLongClickListener {
            if (!isDrawerOpen && !isOverlayOpen() && !draggingVertically && !draggingHorizontally) {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            } else {
                false
            }
        }
    }

    private fun isInTopRightControlZone(x: Float, y: Float): Boolean {
        val screenWidth = currentScreenWidth()
        val screenHeight = currentScreenHeight()
        return y <= screenHeight * TOP_SWIPE_ZONE_RATIO && x >= screenWidth / 2f
    }

    private fun handleSwipeDown(startX: Float, startY: Float) {
        val screenWidth = currentScreenWidth()
        val screenHeight = currentScreenHeight()
        if (startY <= screenHeight * TOP_SWIPE_ZONE_RATIO) {
            if (startX < screenWidth / 2f) {
                openNotifications()
            } else {
                openControlCenter()
            }
        }
    }

    private fun setupOverlays() {
        val fullParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        appWidgetHost = AppWidgetHost(this, APPWIDGET_HOST_ID)
        glanceView = GlanceView(this, appWidgetHost).apply {
            visibility = View.GONE
            onClosed = { setHomeContentHidden(false) }
        }
        binding.overlayContainer.addView(glanceView, fullParams)

        controlCenterView = ControlCenterView(this).apply {
            visibility = View.GONE
            onClosed = { setHomeContentHidden(false) }
        }
        binding.overlayContainer.addView(
            controlCenterView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        notificationPanelView = NotificationPanelView(this).apply {
            visibility = View.GONE
            onClosed = { setHomeContentHidden(false) }
        }
        binding.overlayContainer.addView(
            notificationPanelView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun isOverlayOpen(): Boolean {
        return controlCenterView.visibility == View.VISIBLE ||
            notificationPanelView.visibility == View.VISIBLE ||
            glanceView.visibility == View.VISIBLE
    }

    private fun setupBackPress() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        controlCenterView.visibility == View.VISIBLE -> controlCenterView.hide()
                        notificationPanelView.visibility == View.VISIBLE -> notificationPanelView.hide()
                        glanceView.visibility == View.VISIBLE -> glanceView.hide()
                        isDrawerOpen -> closeDrawer()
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
                if (!ioExecutor.isShutdown) {
                    try {
                        ioExecutor.execute {
                            WallpaperSync.syncIfNeeded(applicationContext, path)
                        }
                    } catch (_: Exception) {
                    }
                }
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
        setHomeContentHidden(true)
        pauseVideo()

        val drawerView = binding.drawer.root
        drawerView.animate().cancel()
        binding.drawer.search.setText("")
        drawerAdapter.filter("")
        rebuildAlphabetIndex()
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
        setHomeContentHidden(false)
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
        rebuildAlphabetIndex()
        if (autoSeed && !prefs.hasFavoritesInitialized() && prefs.getFavorites().isEmpty() && apps.isNotEmpty()) {
            val defaults = appRepository.getDefaultFavorites(apps)
            if (defaults.isNotEmpty()) {
                prefs.setFavorites(defaults)
            } else {
                prefs.setFavorites(apps.take(Prefs.MAX_FAVORITES).map { it.packageName })
            }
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

    private fun showHomeAppMenu(pkg: String, anchor: View) {
        val visibleOrder = favoritesAdapter.getPackages()
        val idx = visibleOrder.indexOf(pkg)
        val popup = PopupMenu(this, anchor, Gravity.START)
        popup.menu.add(0, MENU_REMOVE_HOME, 0, R.string.remove_favorite)
        popup.menu.add(0, MENU_MOVE_UP, 1, R.string.move_up).isEnabled = idx > 0
        popup.menu.add(0, MENU_MOVE_DOWN, 2, R.string.move_down).isEnabled = idx in 0 until visibleOrder.lastIndex
        popup.menu.add(0, MENU_APP_INFO, 3, R.string.app_info)
        popup.menu.add(0, MENU_UNINSTALL, 4, R.string.uninstall)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_REMOVE_HOME -> {
                    if (prefs.removeFavorite(pkg)) {
                        Toast.makeText(this, R.string.favorite_removed, Toast.LENGTH_SHORT).show()
                        refreshFavoritesFromApps(appRepository.getAllApps())
                    }
                    true
                }
                MENU_MOVE_UP -> {
                    if (prefs.moveFavoriteUp(pkg, visibleOrder)) {
                        refreshFavoritesFromApps(appRepository.getAllApps())
                    }
                    true
                }
                MENU_MOVE_DOWN -> {
                    if (prefs.moveFavoriteDown(pkg, visibleOrder)) {
                        refreshFavoritesFromApps(appRepository.getAllApps())
                    }
                    true
                }
                MENU_APP_INFO -> {
                    appRepository.openAppInfo(pkg)
                    true
                }
                MENU_UNINSTALL -> {
                    appRepository.uninstallApp(pkg)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun showDrawerAppMenu(pkg: String, anchor: View) {
        val isFav = prefs.getFavorites().contains(pkg)
        val popup = PopupMenu(this, anchor, Gravity.START)
        popup.menu.add(
            0,
            MENU_TOGGLE_HOME,
            0,
            if (isFav) R.string.remove_favorite else R.string.add_favorite
        )
        popup.menu.add(0, MENU_APP_INFO, 1, R.string.app_info)
        popup.menu.add(0, MENU_UNINSTALL, 2, R.string.uninstall)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_TOGGLE_HOME -> {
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
                    true
                }
                MENU_APP_INFO -> {
                    appRepository.openAppInfo(pkg)
                    true
                }
                MENU_UNINSTALL -> {
                    appRepository.uninstallApp(pkg)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun updateClockAndDate() {
        val now = Date()
        val timeText = clockFormat.format(now)
        binding.home.clock.text = timeText
        binding.statusClock.text = timeText
        val dateText = formatTurkishDate(now)
        if (lastBatteryPercent !in 0..100) {
            readBatteryState()
        }
        val battery = lastBatteryPercent
        binding.home.date.text = if (battery in 0..100) {
            "$dateText \u00B7 $battery%"
        } else {
            dateText
        }
        if (battery in 0..100) {
            binding.statusBattery.text = "$battery%"
            binding.statusBattery.visibility = View.VISIBLE
        } else {
            binding.statusBattery.text = ""
            binding.statusBattery.visibility = View.GONE
        }
        binding.statusCharging.visibility = if (isBatteryCharging) View.VISIBLE else View.GONE
    }

    private fun formatTurkishDate(date: Date): String {
        return dateFormat.format(date)
            .split(" ")
            .joinToString(" ") { part ->
                part.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(trLocale) else ch.toString()
                }
            }
    }

    private fun readBatteryState() {
        val sticky = ContextCompat.registerReceiver(
            this,
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        if (sticky != null) {
            val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                lastBatteryPercent = (level * 100) / scale
            }
            val status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            isBatteryCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                (status == BatteryManager.BATTERY_STATUS_FULL && plugged != 0)
            return
        }
        val bm = getSystemService(BATTERY_SERVICE) as? BatteryManager ?: return
        val capacity = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (capacity in 0..100) {
            lastBatteryPercent = capacity
        }
        isBatteryCharging = bm.isCharging
    }

    private fun beginInteractiveControlCenterOpen() {
        if (isDrawerOpen || isOverlayOpen()) return
        controlCenterView.show()
        controlCenterView.findViewById<View>(R.id.ccScrim)?.let { scrim ->
            scrim.animate().cancel()
            scrim.alpha = 0f
        }
        controlCenterView.findViewById<View>(R.id.ccContent)?.let { content ->
            content.animate().cancel()
            content.alpha = 0.25f
            content.translationY = -controlCenterDragTravel()
        }
    }

    private fun updateInteractiveControlCenterOpen(dy: Float) {
        val travel = controlCenterDragTravel()
        val progress = (dy / travel).coerceIn(0f, 1f)
        controlCenterView.findViewById<View>(R.id.ccScrim)?.alpha = progress
        controlCenterView.findViewById<View>(R.id.ccContent)?.let { content ->
            content.translationY = -(1f - progress) * travel
            content.alpha = (0.25f + 0.75f * progress).coerceIn(0f, 1f)
        }
        binding.home.root.animate().cancel()
        binding.home.root.alpha = (1f - progress * 1.4f).coerceIn(0f, 1f)
    }

    private fun finishInteractiveControlCenterOpen() {
        setHomeContentHidden(true)
        controlCenterView.findViewById<View>(R.id.ccScrim)?.let { scrim ->
            scrim.animate().cancel()
            scrim.animate()
                .alpha(1f)
                .setDuration(CONTROL_CENTER_OPEN_MS)
                .start()
        }
        controlCenterView.findViewById<View>(R.id.ccContent)?.let { content ->
            content.animate().cancel()
            content.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(CONTROL_CENTER_OPEN_MS)
                .setInterpolator(DecelerateInterpolator(2f))
                .start()
        }
    }

    private fun cancelInteractiveControlCenterOpen() {
        setHomeContentHidden(false)
        controlCenterView.hide()
    }

    private fun controlCenterDragTravel(): Float = dp(200).toFloat()

    private fun updateHomeAlphaForGlanceDrag(dx: Float) {
        val w = currentScreenWidth().coerceAtLeast(1).toFloat()
        val progress = (-dx / w).coerceIn(0f, 1f)
        binding.home.root.animate().cancel()
        binding.home.root.alpha = (1f - progress * 1.5f).coerceIn(0f, 1f)
    }

    private fun openControlCenter() {
        if (isDrawerOpen || isOverlayOpen()) return
        if (ShadeAccessibilityService.instance != null) {
            ShadeAccessibilityService.openControlCenter()
            return
        }
        setHomeContentHidden(true)
        controlCenterView.show()
        controlCenterView.findViewById<View>(R.id.ccScrim)?.let { scrim ->
            scrim.animate().cancel()
            scrim.alpha = 0f
            scrim.animate()
                .alpha(1f)
                .setDuration(CONTROL_CENTER_OPEN_MS)
                .start()
        }
        controlCenterView.findViewById<View>(R.id.ccContent)?.let { content ->
            content.animate().cancel()
            content.alpha = 0f
            content.translationY = -dp(96).toFloat()
            content.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(CONTROL_CENTER_OPEN_MS)
                .setInterpolator(DecelerateInterpolator(2f))
                .start()
        }
    }

    private fun setHomeContentHidden(hidden: Boolean) {
        statusBarHiddenForOverlay = hidden
        applySystemBarsVisibility()
        val home = binding.home.root
        home.animate().cancel()
        home.animate().alpha(if (hidden) 0f else 1f).setDuration(180).start()
    }

    private fun openNotifications() {
        if (isDrawerOpen || isOverlayOpen()) return
        if (ShadeAccessibilityService.instance != null) {
            ShadeAccessibilityService.openNotifications()
            return
        }
        setHomeContentHidden(true)
        notificationPanelView.show()
    }

    private fun openGlance() {
        if (isDrawerOpen || isOverlayOpen()) return
        setHomeContentHidden(true)
        glanceView.show()
    }

    private fun addHomeRawMovement(ev: MotionEvent) {
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(ev.rawX, ev.rawY)
        homeVelocityTracker?.addMovement(copy)
        copy.recycle()
    }

    private fun recycleHomeVelocityTracker() {
        homeVelocityTracker?.recycle()
        homeVelocityTracker = null
    }

    private fun currentScreenWidth(): Int {
        return binding.root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
    }

    private fun currentScreenHeight(): Int {
        return binding.root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
    }

    private fun registerTimeReceiver() {
        if (timeReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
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

    private fun isPointInView(view: View, rawX: Float, rawY: Float): Boolean {
        if (view.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        return rawX >= loc[0] && rawX <= loc[0] + view.width &&
            rawY >= loc[1] && rawY <= loc[1] + view.height
    }

    private fun createSearchIconDrawable(): Drawable {
        val strokeColor = ContextCompat.getColor(this, R.color.search_icon)
        val strokePx = 1.8f * resources.displayMetrics.density
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = strokeColor
                style = Paint.Style.STROKE
                strokeWidth = strokePx
                strokeCap = Paint.Cap.ROUND
            }

            override fun draw(canvas: Canvas) {
                val b = bounds
                val w = b.width().toFloat()
                val h = b.height().toFloat()
                val sx = w / 24f
                val sy = h / 24f
                canvas.drawCircle(b.left + 11f * sx, b.top + 11f * sy, 7f * minOf(sx, sy), paint)
                canvas.drawLine(
                    b.left + 16.5f * sx,
                    b.top + 16.5f * sy,
                    b.left + 21f * sx,
                    b.top + 21f * sy,
                    paint
                )
            }

            override fun setAlpha(alpha: Int) {
                paint.alpha = alpha
            }

            override fun setColorFilter(colorFilter: ColorFilter?) {
                paint.colorFilter = colorFilter
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    private fun loadInterSemiBold(): Typeface {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val font = Font.Builder(resources, R.font.inter)
                    .setWeight(600)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .setFontVariationSettings("'wght' 600")
                    .build()
                val family = FontFamily.Builder(font).build()
                return Typeface.CustomFallbackBuilder(family)
                    .setSystemFallback("sans-serif")
                    .setStyle(FontStyle(600, FontStyle.FONT_SLANT_UPRIGHT))
                    .build()
            } catch (_: Exception) {
            }
        }
        val base = try {
            ResourcesCompat.getFont(this, R.font.inter)
        } catch (_: Exception) {
            null
        } ?: Typeface.DEFAULT
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(base, 600, false)
        } else {
            Typeface.create(base, Typeface.BOLD)
        }
    }

    private fun createChargingIconDrawable(): Drawable {
        val tintColor = ContextCompat.getColor(this, R.color.fg)
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.FILL
            }
            private val path = Path()

            override fun draw(canvas: Canvas) {
                val b = bounds
                val w = b.width().toFloat()
                val h = b.height().toFloat()
                if (w <= 0f || h <= 0f) return
                val sx = w / 24f
                val sy = h / 24f
                path.reset()
                path.moveTo(b.left + 13.5f * sx, b.top + 1.5f * sy)
                path.lineTo(b.left + 5f * sx, b.top + 13.5f * sy)
                path.lineTo(b.left + 11.5f * sx, b.top + 13.5f * sy)
                path.lineTo(b.left + 10.5f * sx, b.top + 22.5f * sy)
                path.lineTo(b.left + 19f * sx, b.top + 10.5f * sy)
                path.lineTo(b.left + 12.5f * sx, b.top + 10.5f * sy)
                path.close()
                canvas.drawPath(path, paint)
            }

            override fun setAlpha(alpha: Int) {
                paint.alpha = alpha
            }

            override fun setColorFilter(colorFilter: ColorFilter?) {
                paint.colorFilter = colorFilter
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val APPWIDGET_HOST_ID = 1024
        private const val DEFAULT_WALLPAPER_FILE = "home_default.mp4"
        private const val TOP_SWIPE_ZONE_RATIO = 0.28f
        private const val CONTROL_CENTER_OPEN_MS = 200L
        private const val STATUS_BAR_FADE_MS = 150L
        private const val MENU_REMOVE_HOME = 1
        private const val MENU_MOVE_UP = 2
        private const val MENU_MOVE_DOWN = 3
        private const val MENU_APP_INFO = 4
        private const val MENU_UNINSTALL = 5
        private const val MENU_TOGGLE_HOME = 6
    }
}
