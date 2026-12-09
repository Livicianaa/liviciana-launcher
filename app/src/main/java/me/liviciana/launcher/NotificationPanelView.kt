package me.liviciana.launcher

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class NotificationPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var onClosed: (() -> Unit)? = null
    var closeOnExternalActivity: Boolean = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val slideOffset = dp(96).toFloat()
    private val shortDateFormat = SimpleDateFormat("d MMM", Locale("tr", "TR"))
    private val iconCache = HashMap<String, Drawable?>()

    private val scrim: View
    private val content: View
    private val headerTitle: TextView
    private val btnClearAll: TextView
    private val recyclerView: RecyclerView
    private val emptyView: TextView
    private val permissionBtn: TextView

    private val adapter: NotificationAdapter

    private var isShowing = false
    private var swipeDownX = 0f
    private var swipeDownY = 0f
    private var swipeOriginY = 0f
    private var swipeStartedInList = false
    private var swipingUp = false
    private var velocityTracker: VelocityTracker? = null

    private val debouncedRefresh = Runnable {
        if (isShowing && isAttachedToWindow) {
            refreshNotifications()
        }
    }

    private val timeTickRunnable = object : Runnable {
        override fun run() {
            if (!isShowing || !isAttachedToWindow) return
            refreshNotifications()
            uiHandler.postDelayed(this, TIME_REFRESH_INTERVAL_MS)
        }
    }

    private val serviceChangedListener: () -> Unit = {
        if (isShowing) {
            uiHandler.removeCallbacks(debouncedRefresh)
            uiHandler.postDelayed(debouncedRefresh, DEBOUNCE_REFRESH_MS)
        }
    }

    init {
        LayoutInflater.from(context).inflate(R.layout.view_notification_panel, this, true)

        scrim = findViewById(R.id.notifScrim)
        content = findViewById(R.id.notifContent)
        headerTitle = findViewById(R.id.notifHeaderTitle)
        btnClearAll = findViewById(R.id.notifClearAll)
        recyclerView = findViewById(R.id.notifList)
        emptyView = findViewById(R.id.notifEmpty)
        permissionBtn = findViewById(R.id.notifPermissionBtn)

        visibility = View.GONE
        isFocusable = true
        isFocusableInTouchMode = true
        setOnKeyListener { _, keyCode, event ->
            if (isShowing && keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    hide()
                }
                true
            } else {
                false
            }
        }

        adapter = NotificationAdapter(
            onItemClick = { item -> onNotificationClicked(item) }
        )

        setupTypographyAndBackgrounds()
        setupInsets()
        setupList()
        setupClicks()
    }

    fun show() {
        if (isShowing) {
            refreshNotifications()
            return
        }
        isShowing = true
        visibility = View.VISIBLE
        recyclerView.scrollToPosition(0)
        ViewCompat.requestApplyInsets(this)
        requestFocus()

        scrim.animate().cancel()
        content.animate().cancel()

        scrim.alpha = 0f
        content.alpha = 0f
        content.translationY = -slideOffset

        scrim.animate()
            .alpha(1f)
            .setDuration(SHOW_DURATION_MS)
            .start()

        content.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(SHOW_DURATION_MS)
            .setInterpolator(DecelerateInterpolator(2f))
            .start()

        MediaListenerService.onChanged = serviceChangedListener
        refreshNotifications()
        uiHandler.removeCallbacks(timeTickRunnable)
        uiHandler.postDelayed(timeTickRunnable, TIME_REFRESH_INTERVAL_MS)
    }

    fun beginInteractiveOpen() {
        show()
        scrim.animate().cancel()
        content.animate().cancel()
        scrim.alpha = 0f
        content.alpha = 0.35f
        content.translationY = -interactiveDragTravel()
    }

    fun updateInteractiveOpen(dy: Float) {
        if (!isShowing) return
        val travel = interactiveDragTravel()
        val progress = (dy.coerceAtLeast(0f) / travel).coerceIn(0f, 1f)
        scrim.alpha = progress
        content.translationY = -(1f - progress) * travel
        content.alpha = (0.35f + 0.65f * progress).coerceIn(0f, 1f)
    }

    fun finishInteractiveOpen() {
        if (!isShowing) return
        requestFocus()
        scrim.animate().cancel()
        content.animate().cancel()
        scrim.animate()
            .alpha(1f)
            .setDuration(SHOW_DURATION_MS)
            .start()
        content.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(SHOW_DURATION_MS)
            .setInterpolator(DecelerateInterpolator(2f))
            .start()
    }

    fun hide() {
        if (!isShowing) return
        isShowing = false
        swipingUp = false
        recycleVelocityTracker()
        uiHandler.removeCallbacks(debouncedRefresh)
        uiHandler.removeCallbacks(timeTickRunnable)
        if (MediaListenerService.onChanged === serviceChangedListener) {
            MediaListenerService.onChanged = null
        }

        scrim.animate().cancel()
        content.animate().cancel()

        val targetY = -maxOf(currentHeight() * 0.45f, abs(content.translationY) + dp(120).toFloat())

        scrim.animate()
            .alpha(0f)
            .setDuration(HIDE_DURATION_MS)
            .start()

        content.animate()
            .alpha(0f)
            .translationY(targetY)
            .setDuration(HIDE_DURATION_MS)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction {
                if (!isShowing) {
                    visibility = View.GONE
                    content.translationY = 0f
                    scrim.alpha = 1f
                    content.alpha = 1f
                    onClosed?.invoke()
                }
            }
            .start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isShowing) {
            ViewCompat.requestApplyInsets(this)
            requestFocus()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && isShowing) {
            requestFocus()
            refreshNotifications()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isShowing && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                keyDispatcherState?.startTracking(event, this)
                return true
            }
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                hide()
                return true
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isShowing) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeDownX = ev.rawX
                swipeDownY = ev.rawY
                swipeOriginY = ev.rawY
                swipeStartedInList = isPointInView(recyclerView, ev.rawX, ev.rawY)
                swipingUp = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain()
                addRawMovement(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                addRawMovement(ev)
                val dx = ev.rawX - swipeDownX
                val dy = ev.rawY - swipeDownY
                val canListScrollDown = swipeStartedInList &&
                    recyclerView.visibility == View.VISIBLE &&
                    recyclerView.canScrollVertically(1)
                if (dy < -touchSlop && abs(dy) > abs(dx) && !canListScrollDown) {
                    swipingUp = true
                    swipeOriginY = ev.rawY
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swipingUp = false
                recycleVelocityTracker()
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isShowing) return false
        if (!swipingUp) return super.onTouchEvent(ev)
        addRawMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val drag = (ev.rawY - swipeOriginY).coerceAtMost(0f)
                content.translationY = drag
                val h = currentHeight().coerceAtLeast(1).toFloat()
                val progress = (abs(drag) / (h * 0.55f)).coerceIn(0f, 1f)
                scrim.alpha = (1f - progress).coerceIn(0.1f, 1f)
                content.alpha = (1f - progress * 0.3f).coerceIn(0.5f, 1f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val drag = ev.rawY - swipeOriginY
                velocityTracker?.computeCurrentVelocity(1000)
                val vy = velocityTracker?.yVelocity ?: 0f
                recycleVelocityTracker()
                swipingUp = false
                val closeThreshold = currentHeight() * CLOSE_DRAG_RATIO
                val shouldClose = ev.actionMasked == MotionEvent.ACTION_UP &&
                    vy < dp(300) &&
                    (-drag >= closeThreshold || (vy <= -dp(800) && drag < -dp(24)))
                if (shouldClose) {
                    hide()
                } else {
                    snapBack()
                }
                return true
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        isShowing = false
        swipingUp = false
        uiHandler.removeCallbacks(debouncedRefresh)
        uiHandler.removeCallbacks(timeTickRunnable)
        if (MediaListenerService.onChanged === serviceChangedListener) {
            MediaListenerService.onChanged = null
        }
        recycleVelocityTracker()
        scrim.animate().cancel()
        content.animate().cancel()
        super.onDetachedFromWindow()
    }

    private fun snapBack() {
        scrim.animate().cancel()
        content.animate().cancel()
        scrim.animate().alpha(1f).setDuration(180L).start()
        content.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator(2f))
            .start()
    }

    private fun setupTypographyAndBackgrounds() {
        val titleTypeface = Fonts.title(context)
        val bodyTypeface = Fonts.body(context)

        headerTitle.typeface = titleTypeface
        btnClearAll.typeface = bodyTypeface
        emptyView.typeface = bodyTypeface
        permissionBtn.typeface = titleTypeface

        btnClearAll.background = createGlassPill(dp(14).toFloat(), 0x26FFFFFF, 0x1AFFFFFF)
        permissionBtn.background = createGlassPill(dp(20).toFloat(), 0x59202020, 0x24FFFFFF)
    }

    private fun setupInsets() {
        val initialTop = getSystemStatusBarHeight() + dp(12)
        content.setPadding(0, initialTop, 0, dp(16))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val statusIgnored = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val topInset = maxOf(sys.top, statusIgnored.top, getSystemStatusBarHeight())
            content.setPadding(0, topInset + dp(12), 0, sys.bottom + dp(12))
            insets
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupList() {
        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.adapter = adapter
        recyclerView.itemAnimator = null

        val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            0,
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun onMove(
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun getSwipeDirs(rv: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
                val pos = viewHolder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION || adapter.itemAt(pos)?.clearable != true) return 0
                return super.getSwipeDirs(rv, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return
                val removed = adapter.removeAt(pos) ?: return
                try {
                    viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                } catch (_: Throwable) {
                }
                MediaListenerService.dismiss(removed.key)
                updateStateViews(hasAccess = true)
            }

            override fun onChildDraw(
                c: Canvas,
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                val w = viewHolder.itemView.width.coerceAtLeast(1).toFloat()
                viewHolder.itemView.alpha = (1f - abs(dX) / w).coerceIn(0f, 1f)
                super.onChildDraw(c, rv, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }

            override fun clearView(rv: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(rv, viewHolder)
                viewHolder.itemView.alpha = 1f
            }
        })
        touchHelper.attachToRecyclerView(recyclerView)

        var listDownX = 0f
        var listDownY = 0f
        var listDownOnEmpty = false
        var listMoved = false

        recyclerView.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    listDownX = ev.x
                    listDownY = ev.y
                    listMoved = false
                    listDownOnEmpty = recyclerView.findChildViewUnder(ev.x, ev.y) == null
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(ev.x - listDownX) > touchSlop || abs(ev.y - listDownY) > touchSlop) {
                        listMoved = true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (listDownOnEmpty && !listMoved && recyclerView.findChildViewUnder(ev.x, ev.y) == null) {
                        hide()
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupClicks() {
        scrim.setOnClickListener { hide() }
        content.setOnClickListener { hide() }
        emptyView.setOnClickListener { hide() }

        attachPressScale(btnClearAll)
        btnClearAll.setOnClickListener { v ->
            try {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            } catch (_: Throwable) {
            }
            MediaListenerService.dismissAll()
            adapter.submitList(emptyList())
            updateStateViews(hasAccess = true)
        }

        attachPressScale(permissionBtn)
        permissionBtn.setOnClickListener { v ->
            try {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            } catch (_: Throwable) {
            }
            try {
                val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                if (closeOnExternalActivity) hide()
            } catch (_: Throwable) {
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPressScale(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(PRESS_SCALE)
                        .scaleY(PRESS_SCALE)
                        .setDuration(PRESS_ANIM_MS)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(PRESS_ANIM_MS)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }
            false
        }
    }

    private fun refreshNotifications() {
        val hasAccess = MediaListenerService.isNotificationAccessGranted(context)
        if (!hasAccess) {
            adapter.submitList(emptyList())
            updateStateViews(hasAccess = false)
            return
        }
        val items = buildNotificationItems()
        adapter.submitList(items)
        updateStateViews(hasAccess = true)
    }

    private fun updateStateViews(hasAccess: Boolean) {
        if (!hasAccess) {
            recyclerView.visibility = View.GONE
            emptyView.visibility = View.GONE
            btnClearAll.visibility = View.GONE
            permissionBtn.visibility = View.VISIBLE
            return
        }
        permissionBtn.visibility = View.GONE
        val hasItems = adapter.itemCount > 0
        recyclerView.visibility = if (hasItems) View.VISIBLE else View.GONE
        emptyView.visibility = if (hasItems) View.GONE else View.VISIBLE
        btnClearAll.visibility = if (hasItems) View.VISIBLE else View.GONE
    }

    private fun buildNotificationItems(): List<NotificationItem> {
        val raw = MediaListenerService.activeNotifications().filterNot { isExcluded(it) }
        if (raw.isEmpty()) return emptyList()

        val nonSummaryGroups = raw
            .filter { (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            .mapNotNull { it.groupKey }
            .toHashSet()

        val items = ArrayList<NotificationItem>(raw.size)
        for (sbn in raw) {
            val notification = sbn.notification ?: continue
            val isSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
            if (isSummary && sbn.groupKey != null && nonSummaryGroups.contains(sbn.groupKey)) {
                continue
            }
            val extras = notification.extras
            val title = extractTitle(extras)
            val text = extractText(notification, extras)
            if (title.isEmpty() && text.isEmpty()) continue

            val appName = resolveAppName(sbn.packageName)
            val postTime = if (sbn.postTime > 0L) sbn.postTime else System.currentTimeMillis()
            items.add(
                NotificationItem(
                    key = sbn.key,
                    packageName = sbn.packageName,
                    appName = appName,
                    title = title,
                    text = text,
                    timeText = formatRelativeTime(postTime),
                    contentIntent = notification.contentIntent,
                    autoCancel = (notification.flags and Notification.FLAG_AUTO_CANCEL) != 0,
                    smallIcon = try {
                        notification.smallIcon
                    } catch (_: Throwable) {
                        null
                    },
                    clearable = sbn.isClearable
                )
            )
        }
        return items
    }

    private fun isExcluded(sbn: StatusBarNotification): Boolean {
        val notification = sbn.notification ?: return true
        if (sbn.packageName == context.packageName) return true
        if (notification.category == Notification.CATEGORY_TRANSPORT) return true
        val extras = notification.extras
        if (extras != null) {
            if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return true
            val template = extras.getString(Notification.EXTRA_TEMPLATE)
            if (template != null && (
                    template.contains("MediaStyle", ignoreCase = true) ||
                    template.contains("DecoratedMediaCustomViewStyle", ignoreCase = true)
                )
            ) {
                return true
            }
        }
        return false
    }

    private fun extractTitle(extras: android.os.Bundle?): String {
        if (extras == null) return ""
        return extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: ""
    }

    private fun extractText(notification: Notification, extras: android.os.Bundle?): String {
        if (extras != null) {
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }?.let { return it }
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }?.let { return it }
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (lines != null && lines.isNotEmpty()) {
                val joined = lines.takeLast(3)
                    .mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
                    .joinToString("\n")
                if (joined.isNotEmpty()) return joined
            }
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }?.let { return it }
            extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return notification.tickerText?.toString()?.trim().orEmpty()
    }

    private fun resolveAppName(packageName: String): String {
        return try {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString().ifBlank { packageName }
        } catch (_: Throwable) {
            packageName
        }
    }

    private fun resolveAppIcon(packageName: String, fallbackIcon: Icon?): Drawable? {
        if (iconCache.containsKey(packageName)) {
            return iconCache[packageName]
        }
        val drawable = try {
            context.packageManager.getApplicationIcon(packageName)
        } catch (_: Throwable) {
            try {
                fallbackIcon?.loadDrawable(context)
            } catch (_: Throwable) {
                null
            }
        }
        iconCache[packageName] = drawable
        return drawable
    }

    private fun formatRelativeTime(postTime: Long): String {
        val diffMs = (System.currentTimeMillis() - postTime).coerceAtLeast(0L)
        val minutes = diffMs / 60_000L
        return when {
            minutes < 1L -> "Şimdi"
            minutes < 60L -> "$minutes dk"
            minutes < 1440L -> "${minutes / 60L} sa"
            minutes < 10_080L -> "${minutes / 1440L} g"
            else -> try {
                shortDateFormat.format(Date(postTime))
            } catch (_: Throwable) {
                ""
            }
        }
    }

    private fun onNotificationClicked(item: NotificationItem) {
        var opened = false
        val pi = item.contentIntent
        if (pi != null) {
            try {
                pi.send()
                opened = true
            } catch (_: Throwable) {
            }
        }
        if (!opened) {
            try {
                val launch = context.packageManager.getLaunchIntentForPackage(item.packageName)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launch)
                }
            } catch (_: Throwable) {
            }
        }
        if (item.autoCancel) {
            MediaListenerService.dismiss(item.key)
        }
        hide()
    }

    private fun createGlassPill(radiusPx: Float, fillColor: Int, strokeColor: Int): Drawable {
        val shape = GradientDrawable().apply {
            this.shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }
        return RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null)
    }

    private fun getSystemStatusBarHeight(): Int {
        return try {
            val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
            if (resId > 0) resources.getDimensionPixelSize(resId) else dp(24)
        } catch (_: Throwable) {
            dp(24)
        }
    }

    private fun isPointInView(view: View, rawX: Float, rawY: Float): Boolean {
        if (view.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        return rawX >= loc[0] && rawX <= loc[0] + view.width &&
            rawY >= loc[1] && rawY <= loc[1] + view.height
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

    private fun currentHeight(): Int {
        return height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
    }

    private fun interactiveDragTravel(): Float {
        return (currentHeight() * 0.35f).coerceIn(dp(200).toFloat(), dp(320).toFloat())
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private data class NotificationItem(
        val key: String,
        val packageName: String,
        val appName: String,
        val title: String,
        val text: String,
        val timeText: String,
        val contentIntent: PendingIntent?,
        val autoCancel: Boolean,
        val smallIcon: Icon?,
        val clearable: Boolean
    )

    private inner class NotificationAdapter(
        private val onItemClick: (NotificationItem) -> Unit
    ) : RecyclerView.Adapter<NotificationViewHolder>() {

        private val items = ArrayList<NotificationItem>()
        private val titleTypeface = Fonts.title(context)
        private val bodyTypeface = Fonts.body(context)

        @SuppressLint("NotifyDataSetChanged")
        fun submitList(newItems: List<NotificationItem>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        fun itemAt(position: Int): NotificationItem? = items.getOrNull(position)

        fun removeAt(position: Int): NotificationItem? {
            if (position !in 0 until items.size) return null
            val removed = items.removeAt(position)
            notifyItemRemoved(position)
            return removed
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NotificationViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_notification, parent, false)
            view.background = createGlassPill(dp(20).toFloat(), COLOR_CARD_BG, COLOR_CARD_STROKE)
            return NotificationViewHolder(view, titleTypeface, bodyTypeface)
        }

        override fun onBindViewHolder(holder: NotificationViewHolder, position: Int) {
            val item = items[position]
            holder.itemView.alpha = 1f
            val icon = resolveAppIcon(item.packageName, item.smallIcon)
            if (icon != null) {
                holder.appIcon.setImageDrawable(icon)
                holder.appIcon.visibility = View.VISIBLE
            } else {
                holder.appIcon.setImageDrawable(null)
                holder.appIcon.visibility = View.GONE
            }
            holder.appName.text = item.appName
            holder.timeView.text = item.timeText

            if (item.title.isNotEmpty()) {
                holder.titleView.text = item.title
                holder.titleView.visibility = View.VISIBLE
            } else {
                holder.titleView.text = ""
                holder.titleView.visibility = View.GONE
            }

            if (item.text.isNotEmpty()) {
                holder.textView.text = item.text
                holder.textView.visibility = View.VISIBLE
            } else {
                holder.textView.text = ""
                holder.textView.visibility = View.GONE
            }

            holder.itemView.setOnClickListener { v ->
                try {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                } catch (_: Throwable) {
                }
                onItemClick(item)
            }
        }

        override fun getItemCount(): Int = items.size
    }

    private class NotificationViewHolder(
        view: View,
        titleTypeface: android.graphics.Typeface,
        bodyTypeface: android.graphics.Typeface
    ) : RecyclerView.ViewHolder(view) {
        val appIcon: ImageView = view.findViewById(R.id.notifAppIcon)
        val appName: TextView = view.findViewById(R.id.notifAppName)
        val timeView: TextView = view.findViewById(R.id.notifTime)
        val titleView: TextView = view.findViewById(R.id.notifTitle)
        val textView: TextView = view.findViewById(R.id.notifText)

        init {
            appName.typeface = bodyTypeface
            timeView.typeface = bodyTypeface
            titleView.typeface = titleTypeface
            textView.typeface = bodyTypeface
        }
    }

    companion object {
        private const val SHOW_DURATION_MS = 240L
        private const val HIDE_DURATION_MS = 190L
        private const val DEBOUNCE_REFRESH_MS = 60L
        private const val TIME_REFRESH_INTERVAL_MS = 30_000L
        private const val PRESS_SCALE = 0.92f
        private const val PRESS_ANIM_MS = 120L
        private const val CLOSE_DRAG_RATIO = 0.30f
        private const val COLOR_CARD_BG = 0x59202020
        private const val COLOR_CARD_STROKE = 0x14FFFFFF
    }
}
