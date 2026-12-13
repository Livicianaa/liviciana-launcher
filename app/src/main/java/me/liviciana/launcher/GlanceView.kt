package me.liviciana.launcher

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.FileReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

class GlanceView(
    private val activity: Activity,
    private val host: AppWidgetHost
) : FrameLayout(activity) {

    private data class GlanceWeather(
        val temperatureC: Double,
        val weatherCode: Int,
        val description: String,
        val windSpeedKmh: Double,
        val cityName: String,
        val maxTempC: Double?,
        val minTempC: Double?,
        val timestampMs: Long
    )

    private data class SystemStats(
        val ramText: String,
        val ramProgress: Int,
        val cpuText: String,
        val cpuProgress: Int,
        val tempText: String,
        val tempProgress: Int
    )

    private data class ThermalReading(
        val value: Double,
        val type: Int,
        val name: String
    )

    var onClosed: (() -> Unit)? = null

    private val appContext = activity.applicationContext
    private val store = GlanceStore(activity)
    private val weatherPrefs = appContext.getSharedPreferences(WEATHER_PREFS_NAME, Context.MODE_PRIVATE)
    private val appWidgetManager = AppWidgetManager.getInstance(activity)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mediaListenerComponent = ComponentName(context, MEDIA_LISTENER_CLASS)

    private val fredokaSemiBold = loadWeightedFont(R.font.fredoka, 600)
    private val interMedium = loadWeightedFont(R.font.inter, 500)
    private val interRegular = loadWeightedFont(R.font.inter, 400)

    private val scrollView: NestedScrollView
    private val editButton: TextView
    private val cardsContainer: LinearLayout
    private val restoreContainer: LinearLayout

    private lateinit var batteryPctView: TextView
    private lateinit var batterySubView: TextView
    private lateinit var weatherIconView: ImageView
    private lateinit var weatherTempView: TextView
    private lateinit var weatherSubView: TextView
    private lateinit var weatherMaxView: TextView
    private lateinit var weatherMinView: TextView
    private lateinit var storageValView: TextView
    private lateinit var systemRamValView: TextView
    private lateinit var systemRamBarView: ProgressBar
    private lateinit var systemCpuValView: TextView
    private lateinit var systemCpuBarView: ProgressBar
    private lateinit var systemTempValView: TextView
    private lateinit var systemTempBarView: ProgressBar
    private lateinit var mediaArtView: ImageView
    private lateinit var mediaDiscView: ImageView
    private lateinit var mediaTitleView: TextView
    private lateinit var mediaSubView: TextView
    private lateinit var mediaProgressView: ProgressBar
    private lateinit var mediaPrevBtn: ImageButton
    private lateinit var mediaPlayBtn: ImageButton
    private lateinit var mediaNextBtn: ImageButton

    private val weatherCardBody: View
    private val batteryCardBody: View
    private val storageCardBody: View
    private val systemCardBody: View
    private val addWidgetCardBody: View
    private val mediaCardBody: View

    private val widgetViews = mutableMapOf<Int, AppWidgetHostView>()
    private var pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    private val weatherLock = Any()
    private var weatherInFlight = false
    private var weatherMemoryCache: GlanceWeather? = loadPersistedWeather()
    private val systemInFlight = AtomicBoolean(false)
    private var hasSystemCard = false

    private var editMode = false
    private var isOpen = false
    private var isDraggingOpen = false
    private var isHiding = false
    private var liveRegistered = false
    private var sessionListenerRegistered = false
    private var hasMediaPermission = false
    private var activeController: MediaController? = null

    private val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
    private val minFlingVelocity = (400f * resources.displayMetrics.density)
    private var downX = 0f
    private var downY = 0f
    private var dragStartX = 0f
    private var draggingToClose = false
    private var verticalScrolling = false
    private var velocityTracker: VelocityTracker? = null

    private var backCallback: OnBackPressedCallback? = null

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                updateBattery(intent)
            }
        }
    }

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        applyMediaSessions(list.orEmpty())
    }

    private val mediaControllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            updateMediaUi()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            updateMediaUi()
            scheduleMediaProgressTick()
        }

        override fun onSessionDestroyed() {
            refreshMedia()
        }
    }

    private val mediaProgressTicker = object : Runnable {
        override fun run() {
            updateMediaProgressOnly()
            if (isOpen && activeController?.playbackState?.state == PlaybackState.STATE_PLAYING) {
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private val systemStatsTicker = object : Runnable {
        override fun run() {
            if (!shouldRunSystemUpdates()) return
            refreshSystem()
            mainHandler.removeCallbacks(this)
            mainHandler.postDelayed(this, SYSTEM_REFRESH_INTERVAL_MS)
        }
    }

    init {
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(COLOR_BACKDROP)

        LayoutInflater.from(activity).inflate(R.layout.view_glance, this, true)
        scrollView = findViewById(R.id.glanceScroll)
        editButton = findViewById(R.id.glanceEditButton)
        cardsContainer = findViewById(R.id.glanceCardsContainer)
        restoreContainer = findViewById(R.id.glanceRestoreContainer)

        editButton.typeface = interMedium
        scrollView.setPadding(0, dp(40), 0, dp(48))

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val statusIgnored = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val navIgnored = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars())
            val topInset = maxOf(bars.top, statusIgnored.top, dp(28))
            val bottomInset = maxOf(bars.bottom, navIgnored.bottom)
            scrollView.setPadding(0, topInset + dp(10), 0, bottomInset + dp(28))
            insets
        }

        editButton.setOnClickListener {
            setEditMode(!editMode)
        }

        weatherCardBody = createWeatherCardBody()
        batteryCardBody = createBatteryCardBody()
        storageCardBody = createStorageCardBody()
        systemCardBody = createSystemCardBody()
        addWidgetCardBody = createAddWidgetCardBody()
        mediaCardBody = createMediaCardBody()

        if (activity is ComponentActivity) {
            backCallback = object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() {
                    if (editMode) {
                        setEditMode(false)
                    } else {
                        hide()
                    }
                }
            }
        }

        rebuildCards()
        applyWeatherData(getCachedWeather(), loading = true)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val cb = backCallback
        if (cb != null && activity is ComponentActivity) {
            cb.remove()
            cb.isEnabled = isOpen
            activity.onBackPressedDispatcher.addCallback(cb)
        }
        ViewCompat.requestApplyInsets(this)
        if (isOpen) {
            registerLiveUpdates()
            refreshSystem()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) {
            if (shouldRunSystemUpdates()) {
                refreshSystem()
                scheduleSystemTick()
            }
        } else {
            stopSystemTick()
        }
    }

    override fun onDetachedFromWindow() {
        unregisterLiveUpdates()
        backCallback?.remove()
        recycleVelocityTracker()
        super.onDetachedFromWindow()
    }

    fun beginInteractiveOpen() {
        animate().cancel()
        isDraggingOpen = true
        isHiding = false
        isOpen = false
        if (visibility != View.VISIBLE) {
            translationX = pageWidth()
            alpha = 1f
            visibility = View.VISIBLE
            refresh()
            ViewCompat.requestApplyInsets(this)
        }
    }

    fun updateInteractiveOpen(dx: Float) {
        if (!isDraggingOpen) return
        val w = pageWidth()
        translationX = (w + dx).coerceIn(0f, w)
    }

    fun finishInteractiveOpen() {
        isDraggingOpen = false
        isOpen = true
        isHiding = false
        backCallback?.isEnabled = true
        registerLiveUpdates()
        requestFocus()
        ViewCompat.requestApplyInsets(this)

        val w = pageWidth()
        val remaining = (translationX / w).coerceIn(0f, 1f)
        val duration = (110L + (150L * remaining).toLong()).coerceIn(110L, 260L)
        animate().cancel()
        animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(duration)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .withEndAction(null)
            .start()
    }

    fun cancelInteractiveOpen() {
        isDraggingOpen = false
        isOpen = false
        isHiding = true
        backCallback?.isEnabled = false
        unregisterLiveUpdates()

        val w = pageWidth()
        animate().cancel()
        if (translationX >= w - 1f) {
            visibility = View.GONE
            translationX = 0f
            alpha = 1f
            isHiding = false
            onClosed?.invoke()
            return
        }
        val remaining = ((w - translationX) / w).coerceIn(0f, 1f)
        val duration = (100L + (140L * remaining).toLong()).coerceIn(100L, 240L)
        animate()
            .translationX(w)
            .alpha(1f)
            .setDuration(duration)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction {
                if (!isOpen && !isDraggingOpen) {
                    visibility = View.GONE
                    translationX = 0f
                    alpha = 1f
                    isHiding = false
                    onClosed?.invoke()
                }
            }
            .start()
    }

    fun show() {
        if (isOpen && !isHiding) {
            refresh()
            return
        }
        isDraggingOpen = false
        isOpen = true
        isHiding = false
        backCallback?.isEnabled = true
        registerLiveUpdates()
        refresh()

        animate().cancel()
        if (visibility != View.VISIBLE) {
            translationX = pageWidth()
            alpha = 1f
            visibility = View.VISIBLE
        }
        requestFocus()
        ViewCompat.requestApplyInsets(this)
        animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(240L)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .withEndAction(null)
            .start()
    }

    fun hide() {
        if (!isOpen && !isDraggingOpen && visibility != View.VISIBLE) return
        if (isHiding) return
        isDraggingOpen = false
        isHiding = true
        isOpen = false
        if (editMode) {
            setEditMode(false)
        }
        backCallback?.isEnabled = false
        unregisterLiveUpdates()

        val w = pageWidth()
        animate().cancel()
        if (translationX >= w - 1f) {
            visibility = View.GONE
            translationX = 0f
            alpha = 1f
            scrollView.scrollTo(0, 0)
            isHiding = false
            onClosed?.invoke()
            return
        }
        val remaining = ((w - translationX) / w).coerceIn(0f, 1f)
        val duration = (110L + (130L * remaining).toLong()).coerceIn(110L, 240L)
        animate()
            .translationX(w)
            .alpha(1f)
            .setDuration(duration)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .withEndAction {
                if (!isOpen && !isDraggingOpen) {
                    visibility = View.GONE
                    translationX = 0f
                    alpha = 1f
                    scrollView.scrollTo(0, 0)
                    isHiding = false
                    onClosed?.invoke()
                }
            }
            .start()
    }

    fun refresh() {
        updateBattery(null)
        updateStorage()
        refreshSystem()
        refreshWeather(forceRefresh = false)
        refreshMedia()
    }

    fun onWidgetPicked(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_PICK_APPWIDGET &&
            requestCode != REQUEST_BIND_APPWIDGET &&
            requestCode != REQUEST_CONFIGURE_APPWIDGET
        ) {
            return
        }

        val returnedId = data?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val appWidgetId = if (returnedId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            returnedId
        } else {
            pendingWidgetId
        }

        if (resultCode != Activity.RESULT_OK || appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                host.deleteAppWidgetId(appWidgetId)
            }
            pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            return
        }

        when (requestCode) {
            REQUEST_PICK_APPWIDGET -> handleWidgetPicked(appWidgetId, data)
            REQUEST_BIND_APPWIDGET -> configureOrCompleteWidget(appWidgetId)
            REQUEST_CONFIGURE_APPWIDGET -> completeAddWidget(appWidgetId)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isOpen && event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            if (editMode) {
                setEditMode(false)
            } else {
                hide()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isOpen || isHiding) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                dragStartX = ev.rawX
                draggingToClose = false
                verticalScrolling = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain()
                addRawMovement(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                addRawMovement(ev)
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (!draggingToClose && !verticalScrolling) {
                    if (abs(dy) > touchSlop && abs(dy) >= abs(dx)) {
                        verticalScrolling = true
                    } else if (dx > touchSlop && dx > abs(dy) * 1.5f) {
                        draggingToClose = true
                        dragStartX = ev.rawX
                        animate().cancel()
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!draggingToClose) {
                    recycleVelocityTracker()
                }
                draggingToClose = false
                verticalScrolling = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isOpen || isHiding) return false
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain()
        }
        addRawMovement(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                dragStartX = ev.rawX
                draggingToClose = false
                verticalScrolling = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (!draggingToClose && !verticalScrolling) {
                    if (abs(dy) > touchSlop && abs(dy) >= abs(dx)) {
                        verticalScrolling = true
                    } else if (dx > touchSlop && dx > abs(dy) * 1.5f) {
                        draggingToClose = true
                        dragStartX = ev.rawX
                        animate().cancel()
                    }
                }
                if (draggingToClose) {
                    val w = pageWidth()
                    translationX = (ev.rawX - dragStartX).coerceIn(0f, w)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingToClose) {
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    val dx = ev.rawX - dragStartX
                    val w = pageWidth()
                    draggingToClose = false
                    verticalScrolling = false
                    recycleVelocityTracker()
                    if (ev.actionMasked == MotionEvent.ACTION_UP &&
                        vx > -minFlingVelocity &&
                        (dx >= w * 0.30f || vx >= minFlingVelocity)
                    ) {
                        hide()
                    } else {
                        val remaining = (translationX / w).coerceIn(0f, 1f)
                        val duration = (100L + (120L * remaining).toLong()).coerceIn(100L, 220L)
                        animate().cancel()
                        animate()
                            .translationX(0f)
                            .alpha(1f)
                            .setDuration(duration)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                    return true
                }
                verticalScrolling = false
                recycleVelocityTracker()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun setEditMode(enabled: Boolean) {
        if (editMode == enabled) return
        editMode = enabled
        editButton.text = if (editMode) "Bitti" else "Düzenle"
        editButton.setTextColor(if (editMode) COLOR_PRIMARY else COLOR_SUBTITLE)
        rebuildCards()
    }

    private fun rebuildCards() {
        cardsContainer.removeAllViews()
        val order = store.getCardOrder()
        hasSystemCard = GlanceStore.CARD_SYSTEM in order
        if (!hasSystemCard) {
            stopSystemTick()
        } else if (shouldRunSystemUpdates()) {
            scheduleSystemTick()
        }
        val movableCount = order.count { it != GlanceStore.CARD_ADD_WIDGET }
        val gap = dp(12)

        var i = 0
        while (i < order.size) {
            val id = order[i]
            val halfFirst = GlanceStore.isHalfWidth(id)
            val nextId = order.getOrNull(i + 1)
            if (halfFirst && nextId != null && GlanceStore.isHalfWidth(nextId)) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    weightSum = 2f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = gap
                    }
                }
                val leftCard = buildCardSlot(id, i, movableCount)
                val rightCard = buildCardSlot(nextId, i + 1, movableCount)
                if (leftCard != null && rightCard != null) {
                    leftCard.layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1f
                    ).apply {
                        marginEnd = gap / 2
                    }
                    rightCard.layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1f
                    ).apply {
                        marginStart = gap / 2
                    }
                    row.addView(leftCard)
                    row.addView(rightCard)
                    cardsContainer.addView(row)
                } else {
                    leftCard?.let { addFullWidthCard(it, gap) }
                    rightCard?.let { addFullWidthCard(it, gap) }
                }
                i += 2
            } else {
                val card = buildCardSlot(id, i, movableCount)
                if (card != null) {
                    addFullWidthCard(card, gap)
                }
                i += 1
            }
        }

        rebuildRestoreSection()
    }

    private fun addFullWidthCard(view: View, bottomGap: Int) {
        view.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = bottomGap
        }
        cardsContainer.addView(view)
    }

    private fun buildCardSlot(cardId: String, index: Int, movableCount: Int): View? {
        if (cardId == GlanceStore.CARD_ADD_WIDGET) {
            detachFromParent(addWidgetCardBody)
            return addWidgetCardBody
        }

        val isWidget = GlanceStore.isWidgetCard(cardId)
        val innerView: View = if (isWidget) {
            val widgetId = GlanceStore.extractWidgetId(cardId) ?: return null
            getOrCreateWidgetHostView(widgetId) ?: return null
        } else {
            when (cardId) {
                GlanceStore.CARD_WEATHER -> weatherCardBody
                GlanceStore.CARD_BATTERY -> batteryCardBody
                GlanceStore.CARD_STORAGE -> storageCardBody
                GlanceStore.CARD_SYSTEM -> systemCardBody
                GlanceStore.CARD_MEDIA -> mediaCardBody
                else -> return null
            }
        }

        detachFromParent(innerView)

        val wrapper = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_glance_card)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            val pad = when {
                isWidget -> dp(10)
                cardId == GlanceStore.CARD_WEATHER -> dp(18)
                else -> dp(15)
            }
            setPadding(pad, pad, pad, pad)
            if (!editMode && !isWidget) {
                when (cardId) {
                    GlanceStore.CARD_WEATHER -> setOnClickListener {
                        alpha = 0.7f
                        animate().alpha(1f).setDuration(220L).start()
                        refreshWeather(forceRefresh = true)
                    }
                    GlanceStore.CARD_MEDIA -> setOnClickListener {
                        if (!hasMediaPermission) {
                            openNotificationListenerSettings()
                        } else {
                            openActiveMediaApp()
                        }
                    }
                }
            }
        }

        if (editMode) {
            wrapper.addView(createEditControlsRow(cardId, index, movableCount))
        }

        val bodyParams = if (isWidget) {
            val widgetId = GlanceStore.extractWidgetId(cardId)
            val info = widgetId?.let { appWidgetManager.getAppWidgetInfo(it) }
            val h = computeWidgetHeightPx(info)
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, h)
        } else {
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        wrapper.addView(innerView, bodyParams)
        return wrapper
    }

    private fun createEditControlsRow(cardId: String, index: Int, movableCount: Int): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val btnSize = dp(28)
        val btnGap = dp(6)

        val upBtn = ImageButton(activity).apply {
            setBackgroundResource(R.drawable.bg_glance_edit_btn)
            setImageResource(R.drawable.ic_glance_up)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Yukarı taşı"
            isEnabled = index > 0
            alpha = if (index > 0) 1f else 0.3f
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply {
                marginEnd = btnGap
            }
            setOnClickListener {
                if (store.moveCard(cardId, -1)) {
                    rebuildCards()
                }
            }
        }

        val downBtn = ImageButton(activity).apply {
            setBackgroundResource(R.drawable.bg_glance_edit_btn)
            setImageResource(R.drawable.ic_glance_down)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Aşağı taşı"
            isEnabled = index < movableCount - 1
            alpha = if (index < movableCount - 1) 1f else 0.3f
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply {
                marginEnd = btnGap
            }
            setOnClickListener {
                if (store.moveCard(cardId, 1)) {
                    rebuildCards()
                }
            }
        }

        val removeBtn = ImageButton(activity).apply {
            setBackgroundResource(R.drawable.bg_glance_edit_btn)
            setImageResource(R.drawable.ic_glance_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Kaldır"
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize)
            setOnClickListener {
                removeCardById(cardId)
            }
        }

        row.addView(upBtn)
        row.addView(downBtn)
        row.addView(removeBtn)
        return row
    }

    private fun removeCardById(cardId: String) {
        if (GlanceStore.isWidgetCard(cardId)) {
            val widgetId = GlanceStore.extractWidgetId(cardId)
            if (widgetId != null) {
                widgetViews.remove(widgetId)?.let { detachFromParent(it) }
                host.deleteAppWidgetId(widgetId)
                store.removeWidgetId(widgetId)
            }
        } else {
            store.removeCard(cardId)
        }
        rebuildCards()
    }

    private fun rebuildRestoreSection() {
        restoreContainer.removeAllViews()
        val hidden = store.getHiddenBuiltinCards()
        if (!editMode || hidden.isEmpty()) {
            restoreContainer.visibility = View.GONE
            return
        }
        restoreContainer.visibility = View.VISIBLE

        val label = TextView(activity).apply {
            text = "Gizli kartları geri ekle"
            typeface = interRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(COLOR_SUBTITLE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }
        restoreContainer.addView(label)

        for (cardId in hidden) {
            val chip = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_glance_card_dashed)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener {
                    store.restoreCard(cardId)
                    rebuildCards()
                    refresh()
                }
            }
            val plus = ImageView(activity).apply {
                setImageResource(R.drawable.ic_glance_plus)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                    marginEnd = dp(8)
                }
            }
            val title = TextView(activity).apply {
                text = cardDisplayName(cardId)
                typeface = fredokaSemiBold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(COLOR_PRIMARY)
            }
            chip.addView(plus)
            chip.addView(title)
            restoreContainer.addView(chip)
        }
    }

    private fun cardDisplayName(cardId: String): String = when (cardId) {
        GlanceStore.CARD_WEATHER -> "Hava durumu"
        GlanceStore.CARD_BATTERY -> "Pil"
        GlanceStore.CARD_STORAGE -> "Depolama"
        GlanceStore.CARD_SYSTEM -> "Sistem"
        GlanceStore.CARD_MEDIA -> "Medya"
        else -> cardId
    }

    private fun createWeatherCardBody(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val leftCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        weatherTempView = TextView(activity).apply {
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
            setTextColor(COLOR_PRIMARY)
            includeFontPadding = false
            maxLines = 1
        }
        weatherSubView = TextView(activity).apply {
            typeface = interRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(COLOR_SUBTITLE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
        }
        leftCol.addView(weatherTempView)
        leftCol.addView(weatherSubView)

        val rightCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(12)
            }
        }

        val iconBox = FrameLayout(activity).apply {
            setBackgroundResource(R.drawable.bg_glance_icon_box)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        }
        weatherIconView = ImageView(activity).apply {
            setImageResource(R.drawable.ic_glance_weather_partly)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LayoutParams(dp(22), dp(22), Gravity.CENTER)
        }
        iconBox.addView(weatherIconView)

        weatherMaxView = TextView(activity).apply {
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(COLOR_PRIMARY)
            includeFontPadding = false
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }
        weatherMinView = TextView(activity).apply {
            typeface = interRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(COLOR_SUBTITLE)
            includeFontPadding = false
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
            }
        }

        rightCol.addView(iconBox)
        rightCol.addView(weatherMaxView)
        rightCol.addView(weatherMinView)

        root.addView(leftCol)
        root.addView(rightCol)
        return root
    }

    private fun createBatteryCardBody(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }

        batteryPctView = TextView(activity).apply {
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(COLOR_PRIMARY)
            includeFontPadding = false
        }
        batterySubView = TextView(activity).apply {
            typeface = interRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(COLOR_SUBTITLE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
            }
        }

        root.addView(batteryPctView)
        root.addView(batterySubView)
        return root
    }

    private fun createStorageCardBody(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }

        storageValView = TextView(activity).apply {
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(COLOR_PRIMARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val sub = TextView(activity).apply {
            text = "Depolama"
            typeface = interRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(COLOR_SUBTITLE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
        }

        root.addView(storageValView)
        root.addView(sub)
        return root
    }

    private fun createSystemCardBody(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        val (ramVal, ramBar) = addSystemMetricRow(root, "RAM", 0)
        val (cpuVal, cpuBar) = addSystemMetricRow(root, "CPU", dp(10))
        val (tempVal, tempBar) = addSystemMetricRow(root, "Sıcaklık", dp(10))

        systemRamValView = ramVal
        systemRamBarView = ramBar
        systemCpuValView = cpuVal
        systemCpuBarView = cpuBar
        systemTempValView = tempVal
        systemTempBarView = tempBar

        return root
    }

    private fun addSystemMetricRow(
        parent: LinearLayout,
        labelText: String,
        topMarginPx: Int
    ): Pair<TextView, ProgressBar> {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = topMarginPx
            }
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val labelView = TextView(activity).apply {
            text = labelText
            typeface = interRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(COLOR_SUBTITLE)
            includeFontPadding = false
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
        }

        val valueView = TextView(activity).apply {
            text = "--"
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(COLOR_PRIMARY)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        val barView = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            progressDrawable = ContextCompat.getDrawable(activity, R.drawable.bg_glance_progress)?.mutate()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(3)
            ).apply {
                topMargin = dp(6)
            }
        }

        header.addView(labelView)
        header.addView(valueView)
        row.addView(header)
        row.addView(barView)
        parent.addView(row)
        return valueView to barView
    }

    private fun createAddWidgetCardBody(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_glance_card_dashed)
            minimumHeight = dp(56)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener {
                startWidgetPick()
            }
        }

        val icon = ImageView(activity).apply {
            setImageResource(R.drawable.ic_glance_plus)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(8)
            }
        }
        val label = TextView(activity).apply {
            text = "Widget ekle"
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(COLOR_SUBTITLE)
        }

        root.addView(icon)
        root.addView(label)
        return root
    }

    private fun createMediaCardBody(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val artFrame = FrameLayout(activity).apply {
            setBackgroundResource(R.drawable.bg_glance_art)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
        }
        mediaArtView = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        mediaDiscView = ImageView(activity).apply {
            setImageResource(R.drawable.ic_glance_disc)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LayoutParams(dp(24), dp(24), Gravity.CENTER)
        }
        artFrame.addView(mediaArtView)
        artFrame.addView(mediaDiscView)

        val rightCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(14)
            }
        }

        mediaTitleView = TextView(activity).apply {
            text = "Çalan yok"
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(COLOR_PRIMARY)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        mediaSubView = TextView(activity).apply {
            text = "Medya"
            typeface = interRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(COLOR_SUBTITLE)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
            }
        }

        mediaProgressView = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            progressDrawable = ContextCompat.getDrawable(activity, R.drawable.bg_glance_progress)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(3)
            ).apply {
                topMargin = dp(10)
            }
        }

        val selectableBg = resolveSelectableBorderless()
        val controls = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        mediaPrevBtn = ImageButton(activity).apply {
            setBackgroundResource(selectableBg)
            setImageResource(R.drawable.ic_glance_prev)
            imageTintList = ColorStateList.valueOf(COLOR_PRIMARY)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Önceki"
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener { handleMediaAction(MEDIA_ACTION_PREV) }
        }
        mediaPlayBtn = ImageButton(activity).apply {
            setBackgroundResource(selectableBg)
            setImageResource(R.drawable.ic_glance_play)
            imageTintList = ColorStateList.valueOf(COLOR_PRIMARY)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Oynat veya duraklat"
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                marginStart = dp(10)
                marginEnd = dp(10)
            }
            setOnClickListener { handleMediaAction(MEDIA_ACTION_PLAY_PAUSE) }
        }
        mediaNextBtn = ImageButton(activity).apply {
            setBackgroundResource(selectableBg)
            setImageResource(R.drawable.ic_glance_next)
            imageTintList = ColorStateList.valueOf(COLOR_PRIMARY)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Sonraki"
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener { handleMediaAction(MEDIA_ACTION_NEXT) }
        }

        controls.addView(mediaPrevBtn)
        controls.addView(mediaPlayBtn)
        controls.addView(mediaNextBtn)

        rightCol.addView(mediaTitleView)
        rightCol.addView(mediaSubView)
        rightCol.addView(mediaProgressView)
        rightCol.addView(controls)

        root.addView(artFrame)
        root.addView(rightCol)
        return root
    }

    private fun updateBattery(receivedIntent: Intent?) {
        val batteryIntent = receivedIntent
            ?: context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else 0
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1

        batteryPctView.text = "$pct%"
        batterySubView.text = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Pil · şarj oluyor"
            BatteryManager.BATTERY_STATUS_FULL -> "Pil · tam dolu"
            else -> {
                val estHours = (pct * 0.16f).roundToInt().coerceAtLeast(1)
                "Pil · $estHours saat"
            }
        }
    }

    private fun updateStorage() {
        try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val totalBytes = stat.totalBytes
            val availableBytes = stat.availableBytes
            val usedBytes = (totalBytes - availableBytes).coerceAtLeast(0L)
            val gb = 1024.0 * 1024.0 * 1024.0
            val usedGb = usedBytes / gb
            val totalGb = totalBytes / gb
            val usedText = String.format(Locale.US, "%.1f", usedGb)
            val totalText = " / ${totalGb.roundToInt()} GB"
            val full = usedText + totalText
            val spannable = SpannableString(full).apply {
                setSpan(
                    RelativeSizeSpan(0.62f),
                    usedText.length,
                    full.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                setSpan(
                    ForegroundColorSpan(COLOR_SUBTITLE),
                    usedText.length,
                    full.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            storageValView.text = spannable
        } catch (_: Exception) {
            storageValView.text = "-- GB"
        }
    }

    private fun shouldRunSystemUpdates(): Boolean =
        isOpen && !isHiding && isAttachedToWindow && windowVisibility == View.VISIBLE && hasSystemCard

    private fun scheduleSystemTick() {
        mainHandler.removeCallbacks(systemStatsTicker)
        if (shouldRunSystemUpdates()) {
            mainHandler.postDelayed(systemStatsTicker, SYSTEM_REFRESH_INTERVAL_MS)
        }
    }

    private fun stopSystemTick() {
        mainHandler.removeCallbacks(systemStatsTicker)
    }

    private fun refreshSystem() {
        if (!hasSystemCard) return
        if (!systemInFlight.compareAndSet(false, true)) return
        systemExecutor.execute {
            val stats = try {
                readSystemStats()
            } catch (_: Exception) {
                null
            } finally {
                systemInFlight.set(false)
            }
            if (stats != null) {
                mainHandler.post {
                    applySystemStats(stats)
                }
            }
        }
    }

    private fun applySystemStats(stats: SystemStats) {
        if (!isAttachedToWindow) return
        systemRamValView.text = stats.ramText
        systemRamBarView.progress = stats.ramProgress
        systemCpuValView.text = stats.cpuText
        systemCpuBarView.progress = stats.cpuProgress
        systemTempValView.text = stats.tempText
        systemTempBarView.progress = stats.tempProgress
    }

    private fun readSystemStats(): SystemStats {
        val (ramText, ramProgress) = readRamInfo()
        val (cpuText, cpuProgress) = readCpuInfo()
        val (tempText, tempProgress) = readTemperatureInfo()
        return SystemStats(
            ramText = ramText,
            ramProgress = ramProgress,
            cpuText = cpuText,
            cpuProgress = cpuProgress,
            tempText = tempText,
            tempProgress = tempProgress
        )
    }

    private fun readRamInfo(): Pair<String, Int> {
        return try {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return "--" to 0
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val total = info.totalMem
            if (total <= 0L) return "--" to 0
            val used = (total - info.availMem).coerceIn(0L, total)
            val gb = 1024.0 * 1024.0 * 1024.0
            val usedGb = used / gb
            val totalGb = total / gb
            val text = String.format(Locale.US, "%.1f / %.1f GB", usedGb, totalGb)
            val progress = ((used.toDouble() / total.toDouble()) * 1000.0).roundToInt().coerceIn(0, 1000)
            text to progress
        } catch (_: Exception) {
            "--" to 0
        }
    }

    private fun readCpuInfo(): Pair<String, Int> {
        val cpuRoot = File("/sys/devices/system/cpu")
        val listed = try {
            cpuRoot.listFiles { f -> f.isDirectory && isCpuCoreDir(f.name) }?.toList()
        } catch (_: Exception) {
            null
        }
        val coreDirs = if (!listed.isNullOrEmpty()) {
            listed
        } else {
            val count = Runtime.getRuntime().availableProcessors().coerceIn(1, 16)
            (0 until count).map { File(cpuRoot, "cpu$it") }
        }

        var curSumKhz = 0.0
        var curCount = 0
        var ratioSum = 0.0
        var ratioCount = 0

        for (dir in coreDirs) {
            val cpufreq = File(dir, "cpufreq")
            val cur = readLongFile(File(cpufreq, "scaling_cur_freq")) ?: continue
            if (cur <= 0L) continue
            curSumKhz += cur.toDouble()
            curCount++

            val min = readLongFile(File(cpufreq, "cpuinfo_min_freq"))
                ?: readLongFile(File(cpufreq, "scaling_min_freq"))
            val max = readLongFile(File(cpufreq, "cpuinfo_max_freq"))
                ?: readLongFile(File(cpufreq, "scaling_max_freq"))
            if (min != null && max != null) {
                if (max > min) {
                    val ratio = ((cur - min).toDouble() / (max - min).toDouble()).coerceIn(0.0, 1.0)
                    ratioSum += ratio
                    ratioCount++
                } else if (max > 0L) {
                    val ratio = (cur.toDouble() / max.toDouble()).coerceIn(0.0, 1.0)
                    ratioSum += ratio
                    ratioCount++
                }
            }
        }

        if (curCount == 0) return "--" to 0
        val avgGhz = (curSumKhz / curCount) / 1_000_000.0
        val text = String.format(Locale.US, "%.1f GHz", avgGhz)
        val progress = if (ratioCount > 0) {
            ((ratioSum / ratioCount) * 1000.0).roundToInt().coerceIn(0, 1000)
        } else {
            0
        }
        return text to progress
    }

    private fun isCpuCoreDir(name: String): Boolean {
        if (!name.startsWith("cpu") || name.length <= 3) return false
        for (i in 3 until name.length) {
            if (name[i] !in '0'..'9') return false
        }
        return true
    }

    private fun readLongFile(file: File): Long? {
        return try {
            BufferedReader(FileReader(file)).use { it.readLine()?.trim()?.toLongOrNull() }
        } catch (_: Exception) {
            null
        }
    }

    private fun readTemperatureInfo(): Pair<String, Int> {
        val thermal = readThermalServiceTemperature()
        if (thermal != null) {
            return thermal
        }
        return readBatteryTemperatureFallback()
    }

    private fun readThermalServiceTemperature(): Pair<String, Int>? {
        val dump = dumpThermalService() ?: return null
        if (dump.isBlank()) return null
        val lines = dump.lineSequence().toList()
        val halReadings = parseThermalSection(lines, "Current temperatures from HAL:")
        val readings = if (halReadings.isNotEmpty()) {
            halReadings
        } else {
            parseThermalSection(lines, "Cached temperatures:")
        }
        if (readings.isEmpty()) return null

        val cpuTemp = readings
            .filter { it.type == 0 }
            .maxOfOrNull { it.value }
            ?: readings
                .filter {
                    it.name.contains("soc", ignoreCase = true) ||
                        it.name.contains("cpu", ignoreCase = true)
                }
                .maxOfOrNull { it.value }
        val gpuTemp = readings
            .filter { it.type == 1 }
            .maxOfOrNull { it.value }

        val primary = cpuTemp ?: return null
        val cpuInt = primary.roundToInt()
        val text = if (gpuTemp != null) {
            "${cpuInt}°C · GPU ${gpuTemp.roundToInt()}°C"
        } else {
            "${cpuInt}°C"
        }
        val progress = (((primary - 30.0) / 60.0).coerceIn(0.0, 1.0) * 1000.0).roundToInt()
        return text to progress
    }

    private fun dumpThermalService(): String? {
        var tempFile: File? = null
        return try {
            val serviceManager = Class.forName("android.os.ServiceManager")
            val getService = serviceManager.getMethod("getService", String::class.java)
            val binder = getService.invoke(null, "thermalservice") as? IBinder ?: return null
            val dir = appContext.cacheDir ?: return null
            if (!dir.exists()) dir.mkdirs()
            val file = File.createTempFile("thermal_", ".tmp", dir)
            tempFile = file
            FileOutputStream(file).use { fos ->
                binder.dump(fos.fd, emptyArray())
            }
            file.readText()
        } catch (_: Exception) {
            null
        } finally {
            try {
                tempFile?.delete()
            } catch (_: Exception) {
            }
        }
    }

    private fun parseThermalSection(lines: List<String>, header: String): List<ThermalReading> {
        val startIndex = lines.indexOfFirst { it.trim().startsWith(header, ignoreCase = true) }
        if (startIndex < 0) return emptyList()
        val result = mutableListOf<ThermalReading>()
        for (i in (startIndex + 1) until lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val tempIdx = trimmed.indexOf("Temperature{")
            if (tempIdx < 0) {
                if (!line[0].isWhitespace() || trimmed.endsWith(":")) {
                    break
                }
                continue
            }
            val entry = trimmed.substring(tempIdx)
            val value = THERMAL_VALUE_REGEX.find(entry)?.groupValues?.get(1)?.toDoubleOrNull()
                ?: continue
            if (!value.isFinite() || value <= -40.0 || value > 150.0) continue
            val type = THERMAL_TYPE_REGEX.find(entry)?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            val name = THERMAL_NAME_REGEX.find(entry)?.groupValues?.get(1)?.trim().orEmpty()
            result.add(ThermalReading(value = value, type = type, name = name))
        }
        return result
    }

    private fun readBatteryTemperatureFallback(): Pair<String, Int> {
        return try {
            val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                ?: Int.MIN_VALUE
            if (tenths == Int.MIN_VALUE || tenths <= -500 || tenths >= 1500) {
                "--" to 0
            } else {
                val tempC = tenths / 10.0
                val progress = (((tempC - 20.0) / 30.0).coerceIn(0.0, 1.0) * 1000.0).roundToInt()
                "Pil ${tempC.roundToInt()}°C" to progress
            }
        } catch (_: Exception) {
            "--" to 0
        }
    }

    private fun getCachedWeather(): GlanceWeather? = synchronized(weatherLock) { weatherMemoryCache }

    private fun refreshWeather(forceRefresh: Boolean) {
        val cached = getCachedWeather()
        if (cached != null) {
            applyWeatherData(cached, loading = false)
        }
        val shouldFetch = synchronized(weatherLock) {
            val current = weatherMemoryCache
            val now = System.currentTimeMillis()
            val freshEnough = !forceRefresh &&
                current != null &&
                current.maxTempC != null &&
                current.minTempC != null &&
                (now - current.timestampMs) < WEATHER_CACHE_TTL_MS
            if (freshEnough || weatherInFlight) {
                false
            } else {
                weatherInFlight = true
                true
            }
        }
        if (!shouldFetch) return

        weatherExecutor.execute {
            val fresh = fetchWeatherFromOpenMeteo()
            val result = synchronized(weatherLock) {
                if (fresh != null) {
                    weatherMemoryCache = fresh
                    persistWeather(fresh)
                }
                weatherInFlight = false
                weatherMemoryCache
            }
            mainHandler.post {
                applyWeatherData(result, loading = false)
            }
        }
    }

    private fun fetchWeatherFromOpenMeteo(): GlanceWeather? {
        val location = resolveWeatherLocation()
        val lat = location?.latitude ?: DEFAULT_LAT
        val lon = location?.longitude ?: DEFAULT_LON
        val city = if (location != null) resolveWeatherCity(lat, lon) else DEFAULT_CITY

        val urlStr = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=1",
            lat,
            lon
        )

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) {
                return null
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(body)
            val current = root.getJSONObject("current")
            val temp = current.getDouble("temperature_2m")
            val code = current.getInt("weather_code")
            val wind = current.getDouble("wind_speed_10m")
            val daily = root.optJSONObject("daily")
            val maxTemp = daily?.optJSONArray("temperature_2m_max")
                ?.takeIf { it.length() > 0 && !it.isNull(0) }
                ?.optDouble(0, Double.NaN)
                ?.takeIf { !it.isNaN() }
            val minTemp = daily?.optJSONArray("temperature_2m_min")
                ?.takeIf { it.length() > 0 && !it.isNull(0) }
                ?.optDouble(0, Double.NaN)
                ?.takeIf { !it.isNaN() }
            GlanceWeather(
                temperatureC = temp,
                weatherCode = code,
                description = WeatherFetcher.describeWeatherCode(code),
                windSpeedKmh = wind,
                cityName = city,
                maxTempC = maxTemp,
                minTempC = minTemp,
                timestampMs = System.currentTimeMillis()
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun resolveWeatherLocation(): Location? {
        val hasCoarse = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasFine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCoarse && !hasFine) return null

        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null

        val providers = linkedSetOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            providers.add(LocationManager.FUSED_PROVIDER)
        }
        providers.add(LocationManager.NETWORK_PROVIDER)
        providers.add(LocationManager.GPS_PROVIDER)
        providers.add(LocationManager.PASSIVE_PROVIDER)
        try {
            providers.addAll(lm.getProviders(true))
        } catch (_: Exception) {
        }

        var best: Location? = null
        for (provider in providers) {
            val candidate = try {
                lm.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            } ?: continue
            if (best == null || candidate.time > best.time) {
                best = candidate
            }
        }
        return best
    }

    private fun resolveWeatherCity(lat: Double, lon: Double): String {
        if (!Geocoder.isPresent()) return DEFAULT_CITY
        val geocoder = Geocoder(appContext, Locale("tr", "TR"))
        val address: Address? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val ref = AtomicReference<Address?>()
                val latch = CountDownLatch(1)
                geocoder.getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) {
                        ref.set(addresses.firstOrNull())
                        latch.countDown()
                    }

                    override fun onError(errorMessage: String?) {
                        latch.countDown()
                    }
                })
                latch.await(3, TimeUnit.SECONDS)
                ref.get()
            } else {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
            }
        } catch (_: Exception) {
            null
        }

        if (address == null) return DEFAULT_CITY
        val locality = address.locality?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("Merkez", ignoreCase = true) }
        val admin = address.adminArea?.trim()?.takeIf { it.isNotEmpty() }
        val subAdmin = address.subAdminArea?.trim()?.takeIf { it.isNotEmpty() }
        return locality ?: admin ?: subAdmin ?: DEFAULT_CITY
    }

    private fun loadPersistedWeather(): GlanceWeather? {
        if (!weatherPrefs.contains(KEY_WEATHER_TS)) return null
        val ts = weatherPrefs.getLong(KEY_WEATHER_TS, 0L)
        if (ts <= 0L) return null
        val temp = java.lang.Double.longBitsToDouble(weatherPrefs.getLong(KEY_WEATHER_TEMP, 0L))
        val wind = java.lang.Double.longBitsToDouble(weatherPrefs.getLong(KEY_WEATHER_WIND, 0L))
        val code = weatherPrefs.getInt(KEY_WEATHER_CODE, 0)
        val city = weatherPrefs.getString(KEY_WEATHER_CITY, DEFAULT_CITY)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_CITY
        val maxTemp = if (weatherPrefs.contains(KEY_WEATHER_MAX)) {
            java.lang.Double.longBitsToDouble(weatherPrefs.getLong(KEY_WEATHER_MAX, 0L))
        } else {
            null
        }
        val minTemp = if (weatherPrefs.contains(KEY_WEATHER_MIN)) {
            java.lang.Double.longBitsToDouble(weatherPrefs.getLong(KEY_WEATHER_MIN, 0L))
        } else {
            null
        }
        return GlanceWeather(
            temperatureC = temp,
            weatherCode = code,
            description = WeatherFetcher.describeWeatherCode(code),
            windSpeedKmh = wind,
            cityName = city,
            maxTempC = maxTemp,
            minTempC = minTemp,
            timestampMs = ts
        )
    }

    private fun persistWeather(data: GlanceWeather) {
        val editor = weatherPrefs.edit()
            .putLong(KEY_WEATHER_TEMP, java.lang.Double.doubleToRawLongBits(data.temperatureC))
            .putLong(KEY_WEATHER_WIND, java.lang.Double.doubleToRawLongBits(data.windSpeedKmh))
            .putInt(KEY_WEATHER_CODE, data.weatherCode)
            .putString(KEY_WEATHER_CITY, data.cityName)
            .putLong(KEY_WEATHER_TS, data.timestampMs)
        if (data.maxTempC != null) {
            editor.putLong(KEY_WEATHER_MAX, java.lang.Double.doubleToRawLongBits(data.maxTempC))
        } else {
            editor.remove(KEY_WEATHER_MAX)
        }
        if (data.minTempC != null) {
            editor.putLong(KEY_WEATHER_MIN, java.lang.Double.doubleToRawLongBits(data.minTempC))
        } else {
            editor.remove(KEY_WEATHER_MIN)
        }
        editor.apply()
    }

    private fun applyWeatherData(data: GlanceWeather?, loading: Boolean) {
        if (data == null) {
            weatherIconView.setImageResource(R.drawable.ic_glance_weather_partly)
            weatherTempView.text = "--°"
            weatherSubView.text = if (loading) "Hava durumu yükleniyor..." else "Bağlantı yok · dokunup yenile"
            weatherMaxView.text = "Maks --°"
            weatherMinView.text = "Min --°"
            return
        }
        val tempInt = data.temperatureC.roundToInt()
        weatherIconView.setImageResource(WeatherFetcher.iconResForWeatherCode(data.weatherCode))
        weatherTempView.text = "${tempInt}°"
        weatherSubView.text = "${data.description} · ${data.cityName}"
        weatherMaxView.text = data.maxTempC?.let { "Maks ${it.roundToInt()}°" } ?: "Maks --°"
        weatherMinView.text = data.minTempC?.let { "Min ${it.roundToInt()}°" } ?: "Min --°"
    }

    @Suppress("DEPRECATION")
    private fun startWidgetPick() {
        val appWidgetId = host.allocateAppWidgetId()
        pendingWidgetId = appWidgetId
        val pickIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_PICK).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            putParcelableArrayListExtra(
                AppWidgetManager.EXTRA_CUSTOM_INFO,
                ArrayList<AppWidgetProviderInfo>()
            )
            putParcelableArrayListExtra(
                AppWidgetManager.EXTRA_CUSTOM_EXTRAS,
                ArrayList<Bundle>()
            )
        }
        try {
            activity.startActivityForResult(pickIntent, REQUEST_PICK_APPWIDGET)
        } catch (_: Exception) {
            host.deleteAppWidgetId(appWidgetId)
            pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        }
    }

    @Suppress("DEPRECATION")
    private fun handleWidgetPicked(appWidgetId: Int, data: Intent?) {
        val existingInfo = appWidgetManager.getAppWidgetInfo(appWidgetId)
        if (existingInfo != null) {
            configureOrCompleteWidget(appWidgetId)
            return
        }

        val provider = getProviderComponent(data)
        if (provider == null) {
            host.deleteAppWidgetId(appWidgetId)
            pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            return
        }

        val profile = getProviderProfile(data)
        val bound = try {
            if (profile != null) {
                appWidgetManager.bindAppWidgetIdIfAllowed(appWidgetId, profile, provider, null)
            } else {
                appWidgetManager.bindAppWidgetIdIfAllowed(appWidgetId, provider)
            }
        } catch (_: Exception) {
            false
        }

        if (bound) {
            configureOrCompleteWidget(appWidgetId)
        } else {
            val bindIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
                if (profile != null) {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, profile)
                }
            }
            try {
                activity.startActivityForResult(bindIntent, REQUEST_BIND_APPWIDGET)
            } catch (_: Exception) {
                host.deleteAppWidgetId(appWidgetId)
                pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun configureOrCompleteWidget(appWidgetId: Int) {
        val info = appWidgetManager.getAppWidgetInfo(appWidgetId)
        if (info == null) {
            host.deleteAppWidgetId(appWidgetId)
            pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            return
        }

        if (info.configure != null) {
            try {
                host.startAppWidgetConfigureActivityForResult(
                    activity,
                    appWidgetId,
                    0,
                    REQUEST_CONFIGURE_APPWIDGET,
                    null
                )
                return
            } catch (_: Exception) {
                val configIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).apply {
                    component = info.configure
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                }
                try {
                    activity.startActivityForResult(configIntent, REQUEST_CONFIGURE_APPWIDGET)
                    return
                } catch (_: Exception) {
                }
            }
        }

        completeAddWidget(appWidgetId)
    }

    private fun completeAddWidget(appWidgetId: Int) {
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        store.addWidgetId(appWidgetId)
        rebuildCards()
    }

    private fun getOrCreateWidgetHostView(appWidgetId: Int): AppWidgetHostView? {
        val info = appWidgetManager.getAppWidgetInfo(appWidgetId)
        if (info == null) {
            widgetViews.remove(appWidgetId)
            host.deleteAppWidgetId(appWidgetId)
            store.removeWidgetId(appWidgetId)
            return null
        }

        val hostView = widgetViews.getOrPut(appWidgetId) {
            host.createView(activity, appWidgetId, info).apply {
                setPadding(0, 0, 0, 0)
            }
        }

        val density = resources.displayMetrics.density
        val widthDp = ((resources.displayMetrics.widthPixels / density) - 52f).toInt().coerceAtLeast(180)
        val heightDp = (computeWidgetHeightPx(info) / density).toInt().coerceAtLeast(72)
        @Suppress("DEPRECATION")
        hostView.updateAppWidgetSize(null, widthDp, heightDp, widthDp, heightDp)
        return hostView
    }

    private fun computeWidgetHeightPx(info: AppWidgetProviderInfo?): Int {
        val minPx = dp(72)
        val maxPx = dp(360)
        if (info == null) return dp(120)
        val desired = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellHeight > 0) {
            dp(info.targetCellHeight * 72)
        } else {
            info.minHeight
        }
        return desired.coerceIn(minPx, maxPx)
    }

    private fun getProviderComponent(data: Intent?): ComponentName? {
        if (data == null) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            data.getParcelableExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, ComponentName::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelableExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER)
        }
    }

    private fun getProviderProfile(data: Intent?): UserHandle? {
        if (data == null) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            data.getParcelableExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, UserHandle::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelableExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE)
        }
    }

    private fun refreshMedia() {
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        if (msm == null) {
            hasMediaPermission = false
            setActiveController(null)
            updateMediaUi()
            return
        }

        try {
            val sessions = msm.getActiveSessions(mediaListenerComponent)
            hasMediaPermission = true
            if (isOpen && !sessionListenerRegistered) {
                try {
                    msm.addOnActiveSessionsChangedListener(
                        activeSessionsListener,
                        mediaListenerComponent,
                        mainHandler
                    )
                    sessionListenerRegistered = true
                } catch (_: SecurityException) {
                }
            }
            applyMediaSessions(sessions)
        } catch (_: SecurityException) {
            hasMediaPermission = false
            setActiveController(null)
            updateMediaUi()
        }
    }

    private fun applyMediaSessions(sessions: List<MediaController>) {
        val chosen = sessions.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: sessions.firstOrNull {
            it.metadata != null
        } ?: sessions.firstOrNull()
        setActiveController(chosen)
        updateMediaUi()
        scheduleMediaProgressTick()
    }

    private fun setActiveController(controller: MediaController?) {
        val old = activeController
        if (old?.sessionToken == controller?.sessionToken) {
            activeController = controller
            return
        }
        try {
            old?.unregisterCallback(mediaControllerCallback)
        } catch (_: Exception) {
        }
        activeController = controller
        if (isOpen && controller != null) {
            try {
                controller.registerCallback(mediaControllerCallback, mainHandler)
            } catch (_: Exception) {
            }
        }
    }

    private fun updateMediaUi() {
        if (!hasMediaPermission) {
            mediaArtView.setImageDrawable(null)
            mediaArtView.visibility = View.GONE
            mediaDiscView.visibility = View.VISIBLE
            mediaTitleView.text = "Çalan yok"
            mediaSubView.text = "Bildirim erişimi için dokun"
            mediaProgressView.progress = 0
            mediaPlayBtn.setImageResource(R.drawable.ic_glance_play)
            return
        }

        val controller = activeController
        val metadata = controller?.metadata
        val state = controller?.playbackState
        val isPlaying = state?.state == PlaybackState.STATE_PLAYING

        val art = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (art != null) {
            mediaArtView.setImageBitmap(art)
            mediaArtView.visibility = View.VISIBLE
            mediaDiscView.visibility = View.GONE
        } else {
            mediaArtView.setImageDrawable(null)
            mediaArtView.visibility = View.GONE
            mediaDiscView.visibility = View.VISIBLE
        }

        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "Çalan yok"
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.trim()
            ?.takeIf { it.isNotEmpty() }
        val appLabel = controller?.packageName?.let { resolveAppLabel(it) }

        mediaTitleView.text = title
        mediaSubView.text = when {
            artist != null && appLabel != null -> "$artist · $appLabel"
            appLabel != null -> appLabel
            artist != null -> artist
            else -> "Medya"
        }

        mediaPlayBtn.setImageResource(
            if (isPlaying) R.drawable.ic_glance_pause else R.drawable.ic_glance_play
        )
        updateMediaProgressOnly()
    }

    private fun updateMediaProgressOnly() {
        val controller = activeController
        val duration = controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val state = controller?.playbackState
        if (duration > 0L && state != null) {
            val elapsed = if (state.state == PlaybackState.STATE_PLAYING) {
                ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
            } else {
                0L
            }
            val pos = (state.position + elapsed).coerceIn(0L, duration)
            mediaProgressView.progress = ((pos * 1000L) / duration).toInt()
        } else {
            mediaProgressView.progress = 0
        }
    }

    private fun scheduleMediaProgressTick() {
        mainHandler.removeCallbacks(mediaProgressTicker)
        if (isOpen && activeController?.playbackState?.state == PlaybackState.STATE_PLAYING) {
            mainHandler.postDelayed(mediaProgressTicker, 1000L)
        }
    }

    private fun handleMediaAction(action: Int) {
        if (editMode) return
        if (!hasMediaPermission) {
            openNotificationListenerSettings()
            return
        }
        val controller = activeController
        if (controller != null) {
            val controls = controller.transportControls
            when (action) {
                MEDIA_ACTION_PREV -> controls.skipToPrevious()
                MEDIA_ACTION_NEXT -> controls.skipToNext()
                MEDIA_ACTION_PLAY_PAUSE -> {
                    if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
                        controls.pause()
                    } else {
                        controls.play()
                    }
                }
            }
            return
        }
        val keyCode = when (action) {
            MEDIA_ACTION_PREV -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MEDIA_ACTION_NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        } catch (_: Exception) {
        }
    }

    private fun openNotificationListenerSettings() {
        try {
            activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (_: Exception) {
        }
    }

    private fun openActiveMediaApp() {
        val controller = activeController ?: return
        try {
            val pi = controller.sessionActivity
            if (pi != null) {
                pi.send()
                return
            }
        } catch (_: Exception) {
        }
        try {
            val launch = activity.packageManager.getLaunchIntentForPackage(controller.packageName)
            if (launch != null) {
                activity.startActivity(launch)
            }
        } catch (_: Exception) {
        }
    }

    private fun resolveAppLabel(packageName: String): String? {
        return try {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getApplicationInfo(packageName, 0)
            context.packageManager.getApplicationLabel(info)?.toString()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun registerLiveUpdates() {
        if (!liveRegistered) {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            try {
                ContextCompat.registerReceiver(
                    context,
                    systemReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                liveRegistered = true
            } catch (_: Exception) {
            }
        }
        activeController?.let {
            try {
                it.registerCallback(mediaControllerCallback, mainHandler)
            } catch (_: Exception) {
            }
        }
        scheduleMediaProgressTick()
        scheduleSystemTick()
    }

    private fun unregisterLiveUpdates() {
        mainHandler.removeCallbacks(mediaProgressTicker)
        stopSystemTick()
        if (liveRegistered) {
            try {
                context.unregisterReceiver(systemReceiver)
            } catch (_: Exception) {
            }
            liveRegistered = false
        }
        if (sessionListenerRegistered) {
            val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            try {
                msm?.removeOnActiveSessionsChangedListener(activeSessionsListener)
            } catch (_: Exception) {
            }
            sessionListenerRegistered = false
        }
        try {
            activeController?.unregisterCallback(mediaControllerCallback)
        } catch (_: Exception) {
        }
    }

    private fun loadWeightedFont(resId: Int, weight: Int): Typeface {
        val base = ResourcesCompat.getFont(context, resId) ?: Typeface.DEFAULT
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(base, weight, false)
        } else {
            Typeface.create(base, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun resolveSelectableBorderless(): Int {
        val tv = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
        return tv.resourceId
    }

    private fun detachFromParent(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
    }

    private fun pageWidth(): Float {
        val w = width.takeIf { it > 0 }
            ?: (parent as? View)?.width?.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels
        return w.coerceAtLeast(1).toFloat()
    }

    private fun addRawMovement(ev: MotionEvent) {
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(ev.rawX, ev.rawY)
        velocityTracker?.addMovement(copy)
        copy.recycle()
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    companion object {
        const val REQUEST_PICK_APPWIDGET = 9401
        const val REQUEST_BIND_APPWIDGET = 9402
        const val REQUEST_CONFIGURE_APPWIDGET = 9403

        private const val MEDIA_LISTENER_CLASS = "me.liviciana.launcher.MediaListenerService"
        private const val MEDIA_ACTION_PREV = 1
        private const val MEDIA_ACTION_PLAY_PAUSE = 2
        private const val MEDIA_ACTION_NEXT = 3

        private const val WEATHER_PREFS_NAME = "glance"
        private const val KEY_WEATHER_TEMP = "weather_temp_bits"
        private const val KEY_WEATHER_WIND = "weather_wind_bits"
        private const val KEY_WEATHER_CODE = "weather_code"
        private const val KEY_WEATHER_CITY = "weather_city"
        private const val KEY_WEATHER_TS = "weather_ts"
        private const val KEY_WEATHER_MAX = "weather_max_bits"
        private const val KEY_WEATHER_MIN = "weather_min_bits"
        private const val DEFAULT_LAT = 41.2061
        private const val DEFAULT_LON = 32.6204
        private const val DEFAULT_CITY = "Karabük"
        private const val WEATHER_CACHE_TTL_MS = 30L * 60L * 1000L
        private const val SYSTEM_REFRESH_INTERVAL_MS = 2000L

        private val THERMAL_VALUE_REGEX = Regex("""mValue=([^,}\s]+)""")
        private val THERMAL_TYPE_REGEX = Regex("""mType=(-?\d+)""")
        private val THERMAL_NAME_REGEX = Regex("""mName=([^,}]+)""")

        private val weatherExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
            Thread(r, "glance-weather-daily").apply { isDaemon = true }
        }
        private val systemExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
            Thread(r, "glance-system-stats").apply { isDaemon = true }
        }

        private val COLOR_BACKDROP = Color.parseColor("#9406070A")
        private val COLOR_PRIMARY = Color.parseColor("#FFFFFFFF")
        private val COLOR_SUBTITLE = Color.parseColor("#B3FFFFFF")
    }
}
