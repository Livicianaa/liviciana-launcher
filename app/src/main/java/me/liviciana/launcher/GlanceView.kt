package me.liviciana.launcher

import android.app.Activity
import android.app.DatePickerDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class GlanceView(
    private val activity: Activity,
    private val host: AppWidgetHost
) : FrameLayout(activity) {

    var onClosed: (() -> Unit)? = null

    private val store = GlanceStore(activity)
    private val weatherFetcher = WeatherFetcher(activity)
    private val appWidgetManager = AppWidgetManager.getInstance(activity)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val trLocale = Locale("tr", "TR")
    private val weekdayFormat = SimpleDateFormat("EEEE", trLocale)
    private val monthFormat = SimpleDateFormat("MMMM", trLocale)
    private val mediaListenerComponent = ComponentName(context, MEDIA_LISTENER_CLASS)

    private val fredokaBold = loadWeightedFont(R.font.fredoka, 700)
    private val fredokaSemiBold = loadWeightedFont(R.font.fredoka, 600)
    private val interRegular = loadWeightedFont(R.font.inter, 400)

    private val scrollView: ScrollView
    private val titleView: TextView
    private val editButton: ImageButton
    private val cardsContainer: LinearLayout
    private val restoreContainer: LinearLayout

    private lateinit var dateDayView: TextView
    private lateinit var dateSubView: TextView
    private lateinit var batteryPctView: TextView
    private lateinit var batterySubView: TextView
    private lateinit var weatherIconView: ImageView
    private lateinit var weatherTempView: TextView
    private lateinit var weatherSubView: TextView
    private lateinit var countdownDaysView: TextView
    private lateinit var countdownSubView: TextView
    private lateinit var countdownLabelView: TextView
    private lateinit var storageValView: TextView
    private lateinit var mediaArtView: ImageView
    private lateinit var mediaDiscView: ImageView
    private lateinit var mediaTitleView: TextView
    private lateinit var mediaSubView: TextView
    private lateinit var mediaProgressView: ProgressBar
    private lateinit var mediaPrevBtn: ImageButton
    private lateinit var mediaPlayBtn: ImageButton
    private lateinit var mediaNextBtn: ImageButton

    private val dateCardBody: View
    private val batteryCardBody: View
    private val weatherCardBody: View
    private val countdownCardBody: View
    private val storageCardBody: View
    private val addWidgetCardBody: View
    private val mediaCardBody: View

    private val widgetViews = mutableMapOf<Int, AppWidgetHostView>()
    private var pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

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
    private var draggingToClose = false
    private var verticalScrolling = false
    private var velocityTracker: VelocityTracker? = null

    private var backCallback: OnBackPressedCallback? = null

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> updateBattery(intent)
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_DATE_CHANGED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> {
                    updateDate()
                    updateCountdown()
                }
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

    init {
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(COLOR_BACKDROP)

        LayoutInflater.from(activity).inflate(R.layout.view_glance, this, true)
        scrollView = findViewById(R.id.glanceScroll)
        titleView = findViewById(R.id.glanceTitle)
        editButton = findViewById(R.id.glanceEditButton)
        cardsContainer = findViewById(R.id.glanceCardsContainer)
        restoreContainer = findViewById(R.id.glanceRestoreContainer)

        titleView.typeface = fredokaBold
        scrollView.setPadding(0, dp(36), 0, dp(24))

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val statusIgnored = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val topInset = maxOf(bars.top, statusIgnored.top, dp(28))
            scrollView.setPadding(0, topInset + dp(12), 0, bars.bottom + dp(24))
            insets
        }

        editButton.setOnClickListener {
            setEditMode(!editMode)
        }

        dateCardBody = createDateCardBody()
        batteryCardBody = createBatteryCardBody()
        weatherCardBody = createWeatherCardBody()
        countdownCardBody = createCountdownCardBody()
        storageCardBody = createStorageCardBody()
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
        applyWeatherData(weatherFetcher.getCached(), loading = true)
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
                    isHiding = false
                    onClosed?.invoke()
                }
            }
            .start()
    }

    fun refresh() {
        updateDate()
        updateBattery(null)
        updateCountdown()
        updateStorage()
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
                    } else if (dx > touchSlop && abs(dx) > abs(dy) * 1.2f) {
                        draggingToClose = true
                        animate().cancel()
                        translationX = dx.coerceIn(0f, pageWidth())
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
                    } else if (dx > touchSlop && abs(dx) > abs(dy) * 1.2f) {
                        draggingToClose = true
                        animate().cancel()
                    }
                }
                if (draggingToClose) {
                    val w = pageWidth()
                    translationX = dx.coerceIn(0f, w)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingToClose) {
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    val dx = ev.rawX - downX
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
        editButton.setImageResource(
            if (editMode) R.drawable.ic_glance_done else R.drawable.ic_glance_edit
        )
        rebuildCards()
    }

    private fun rebuildCards() {
        cardsContainer.removeAllViews()
        val order = store.getCardOrder()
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
                val leftCard = buildCardSlot(id, i, order.size)
                val rightCard = buildCardSlot(nextId, i + 1, order.size)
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
                val card = buildCardSlot(id, i, order.size)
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

    private fun buildCardSlot(cardId: String, index: Int, totalCount: Int): View? {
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
                GlanceStore.CARD_DATE -> dateCardBody
                GlanceStore.CARD_BATTERY -> batteryCardBody
                GlanceStore.CARD_WEATHER -> weatherCardBody
                GlanceStore.CARD_COUNTDOWN -> countdownCardBody
                GlanceStore.CARD_STORAGE -> storageCardBody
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
            val pad = if (isWidget) dp(10) else dp(15)
            setPadding(pad, pad, pad, pad)
            if (!editMode && !isWidget) {
                when (cardId) {
                    GlanceStore.CARD_DATE -> setOnClickListener { openCalendarApp() }
                    GlanceStore.CARD_WEATHER -> setOnClickListener {
                        alpha = 0.7f
                        animate().alpha(1f).setDuration(220L).start()
                        refreshWeather(forceRefresh = true)
                    }
                    GlanceStore.CARD_COUNTDOWN -> setOnClickListener { showCountdownEditor() }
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
            wrapper.addView(createEditControlsRow(cardId, index, totalCount))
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

    private fun createEditControlsRow(cardId: String, index: Int, totalCount: Int): View {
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
            isEnabled = index < totalCount - 1
            alpha = if (index < totalCount - 1) 1f else 0.3f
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
        GlanceStore.CARD_DATE -> "Tarih"
        GlanceStore.CARD_BATTERY -> "Batarya"
        GlanceStore.CARD_WEATHER -> "Hava durumu"
        GlanceStore.CARD_COUNTDOWN -> "Geri sayım"
        GlanceStore.CARD_STORAGE -> "Depolama"
        GlanceStore.CARD_MEDIA -> "Medya"
        else -> cardId
    }

    private fun createDateCardBody(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val iconBox = createIconBox(R.drawable.ic_glance_calendar, dp(36), dp(18))
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        }

        dateDayView = TextView(activity).apply {
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(COLOR_PRIMARY)
            includeFontPadding = false
        }
        dateSubView = TextView(activity).apply {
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

        col.addView(dateDayView)
        col.addView(dateSubView)
        root.addView(iconBox)
        root.addView(col)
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

    private fun createWeatherCardBody(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val iconBox = FrameLayout(activity).apply {
            setBackgroundResource(R.drawable.bg_glance_icon_box)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        }
        weatherIconView = ImageView(activity).apply {
            setImageResource(R.drawable.ic_glance_weather_partly)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LayoutParams(dp(20), dp(20), Gravity.CENTER)
        }
        iconBox.addView(weatherIconView)

        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
        }

        weatherTempView = TextView(activity).apply {
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(COLOR_PRIMARY)
            includeFontPadding = false
        }
        weatherSubView = TextView(activity).apply {
            typeface = interRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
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

        col.addView(weatherTempView)
        col.addView(weatherSubView)
        root.addView(iconBox)
        root.addView(col)
        return root
    }

    private fun createCountdownCardBody(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        countdownDaysView = TextView(activity).apply {
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(COLOR_COUNTDOWN)
            includeFontPadding = false
        }
        countdownSubView = TextView(activity).apply {
            typeface = interRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(COLOR_SUBTITLE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
            }
        }
        countdownLabelView = TextView(activity).apply {
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(COLOR_PRIMARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        root.addView(countdownDaysView)
        root.addView(countdownSubView)
        root.addView(countdownLabelView)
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

    private fun createIconBox(iconRes: Int, boxSizePx: Int, iconSizePx: Int): FrameLayout {
        val box = FrameLayout(activity).apply {
            setBackgroundResource(R.drawable.bg_glance_icon_box)
            layoutParams = LinearLayout.LayoutParams(boxSizePx, boxSizePx)
        }
        val icon = ImageView(activity).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LayoutParams(iconSizePx, iconSizePx, Gravity.CENTER)
        }
        box.addView(icon)
        return box
    }

    private fun updateDate() {
        val now = Calendar.getInstance()
        val dayNum = now.get(Calendar.DAY_OF_MONTH).toString()
        val weekday = capitalizeTr(weekdayFormat.format(now.time))
        val month = capitalizeTr(monthFormat.format(now.time))
        dateDayView.text = dayNum
        dateSubView.text = "$weekday · $month"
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
            BatteryManager.BATTERY_STATUS_CHARGING -> "Batarya · şarj oluyor"
            BatteryManager.BATTERY_STATUS_FULL -> "Batarya · tam dolu"
            else -> {
                val estHours = (pct * 0.16f).roundToInt().coerceAtLeast(1)
                "Batarya · $estHours saat"
            }
        }
    }

    private fun updateCountdown() {
        val target = store.getCountdownTarget()
        val days = store.getDaysRemaining(target)
        when {
            days > 0L -> {
                countdownDaysView.text = days.toString()
                countdownSubView.text = "gün kaldı"
            }
            days == 0L -> {
                countdownDaysView.text = "0"
                countdownSubView.text = "bugün"
            }
            else -> {
                countdownDaysView.text = (-days).toString()
                countdownSubView.text = "gün geçti"
            }
        }
        countdownLabelView.text = target.label
    }

    private fun showCountdownEditor() {
        val current = store.getCountdownTarget()
        var selectedYear = current.year
        var selectedMonth = current.month
        var selectedDay = current.day
        val dateFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", trLocale)

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(4))
        }

        val labelInput = EditText(activity).apply {
            hint = "Etiket (ör. Yılbaşı)"
            setText(current.label)
            setTextColor(COLOR_PRIMARY)
            setHintTextColor(COLOR_SUBTITLE)
            isSingleLine = true
            setSelection(text.length)
        }

        val dateRow = TextView(activity).apply {
            typeface = fredokaSemiBold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.parseColor("#FFF1A9C4"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundResource(R.drawable.bg_glance_card)
            text = "Tarih: ${LocalDate.of(selectedYear, selectedMonth, selectedDay).format(dateFormatter)}"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
            }
            setOnClickListener {
                DatePickerDialog(
                    activity,
                    { _, y, mZero, d ->
                        selectedYear = y
                        selectedMonth = mZero + 1
                        selectedDay = d
                        text = "Tarih: ${LocalDate.of(selectedYear, selectedMonth, selectedDay).format(dateFormatter)}"
                    },
                    selectedYear,
                    selectedMonth - 1,
                    selectedDay
                ).show()
            }
        }

        container.addView(labelInput)
        container.addView(dateRow)

        AlertDialog.Builder(activity)
            .setTitle("Geri sayımı düzenle")
            .setView(container)
            .setPositiveButton("Kaydet") { _, _ ->
                store.setCountdownTarget(
                    selectedYear,
                    selectedMonth,
                    selectedDay,
                    labelInput.text?.toString().orEmpty()
                )
                updateCountdown()
            }
            .setNeutralButton("Varsayılan") { _, _ ->
                store.resetCountdownTarget()
                updateCountdown()
            }
            .setNegativeButton("İptal", null)
            .show()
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

    private fun refreshWeather(forceRefresh: Boolean) {
        val cached = weatherFetcher.getCached()
        if (cached != null) {
            applyWeatherData(cached, loading = false)
        }
        weatherFetcher.fetch(forceRefresh = forceRefresh) { data ->
            applyWeatherData(data, loading = false)
        }
    }

    private fun applyWeatherData(data: WeatherFetcher.WeatherData?, loading: Boolean) {
        if (data == null) {
            weatherIconView.setImageResource(R.drawable.ic_glance_weather_partly)
            weatherTempView.text = "--°C"
            weatherSubView.text = if (loading) "Hava durumu yükleniyor..." else "Bağlantı yok · dokunup yenile"
            return
        }
        val tempInt = data.temperatureC.roundToInt()
        val windInt = data.windSpeedKmh.roundToInt()
        weatherIconView.setImageResource(WeatherFetcher.iconResForWeatherCode(data.weatherCode))
        weatherTempView.text = "${tempInt}°C"
        weatherSubView.text = "${data.description} · ${data.cityName} · rüzgar ${windInt}km/s"
    }

    private fun openCalendarApp() {
        try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
            activity.startActivity(intent)
        } catch (_: Exception) {
        }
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
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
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
    }

    private fun unregisterLiveUpdates() {
        mainHandler.removeCallbacks(mediaProgressTicker)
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

    private fun capitalizeTr(text: String): String {
        return text.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(trLocale) else ch.toString()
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

        private val COLOR_BACKDROP = Color.parseColor("#9406070A")
        private val COLOR_PRIMARY = Color.parseColor("#FFFFFFFF")
        private val COLOR_SUBTITLE = Color.parseColor("#B3FFFFFF")
        private val COLOR_COUNTDOWN = Color.parseColor("#FFFF7A90")
    }
}
