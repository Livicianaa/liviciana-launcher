package me.liviciana.launcher

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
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

    private val expandedKeys = HashSet<String>()
    private val overflowingKeys = HashSet<String>()
    private val replyDrafts = HashMap<String, String>()
    private val stableIds = HashMap<String, Long>()
    private var nextStableId = 1L

    private var activeReplyKey: String? = null
    private var activeReplyActionIndex = -1
    private var pendingReplyFocusKey: String? = null

    private val scrim: View
    private val backdrop: ImageView
    private val scrimDim: View
    private val content: View
    private val statusHeader: StatusHeaderView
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
        backdrop = findViewById(R.id.notifBackdrop)
        scrimDim = findViewById(R.id.notifScrimDim)
        content = findViewById(R.id.notifContent)
        statusHeader = findViewById(R.id.notifStatusHeader)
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
            onItemClick = { item -> onNotificationClicked(item) },
            onToggleExpand = { key -> toggleExpand(key) },
            onActionClick = { item, index, action -> onNotificationActionClicked(item, index, action) },
            onSendReply = { item, action, text -> sendRemoteReply(item, action, text) }
        )

        setupTypographyAndBackgrounds()
        setupInsets()
        setupList()
        setupClicks()
        applyBackdrop()
    }

    fun show() {
        applyBackdrop()
        if (isShowing) {
            statusHeader.refresh()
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

        statusHeader.startListening()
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
        clearActiveReply()
        TransitionManager.endTransitions(recyclerView)
        recycleVelocityTracker()
        uiHandler.removeCallbacks(debouncedRefresh)
        uiHandler.removeCallbacks(timeTickRunnable)
        statusHeader.stopListening()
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

    private fun hideImmediate() {
        if (!isShowing) return
        isShowing = false
        swipingUp = false
        clearActiveReply()
        TransitionManager.endTransitions(recyclerView)
        recycleVelocityTracker()
        uiHandler.removeCallbacks(debouncedRefresh)
        uiHandler.removeCallbacks(timeTickRunnable)
        statusHeader.stopListening()
        if (MediaListenerService.onChanged === serviceChangedListener) {
            MediaListenerService.onChanged = null
        }
        scrim.animate().cancel()
        content.animate().cancel()
        visibility = View.GONE
        content.translationY = 0f
        scrim.alpha = 1f
        content.alpha = 1f
        onClosed?.invoke()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isShowing) {
            ViewCompat.requestApplyInsets(this)
            if (activeReplyKey == null) {
                requestFocus()
            }
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && isShowing) {
            if (activeReplyKey == null) {
                requestFocus()
            }
            statusHeader.refresh()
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
        clearActiveReply()
        TransitionManager.endTransitions(recyclerView)
        uiHandler.removeCallbacks(debouncedRefresh)
        uiHandler.removeCallbacks(timeTickRunnable)
        statusHeader.stopListening()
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

    private fun applyBackdrop() {
        val bmp = WallpaperSync.loadBackdrop(context)
        if (bmp != null) {
            backdrop.setImageBitmap(bmp)
            backdrop.visibility = View.VISIBLE
            scrimDim.setBackgroundColor(COLOR_SCRIM_WITH_BACKDROP)
        } else {
            backdrop.setImageDrawable(null)
            backdrop.visibility = View.GONE
            scrimDim.setBackgroundColor(COLOR_SCRIM_SOLID)
        }
    }

    private fun setupTypographyAndBackgrounds() {
        val titleTypeface = Fonts.title(context)
        val bodyTypeface = Fonts.body(context)

        headerTitle.typeface = titleTypeface
        btnClearAll.typeface = bodyTypeface
        emptyView.typeface = bodyTypeface
        permissionBtn.typeface = titleTypeface

        btnClearAll.background = createGlassPill(dp(16).toFloat(), COLOR_CARD_BG, COLOR_CARD_STROKE)
        permissionBtn.background = createGlassPill(dp(20).toFloat(), COLOR_CARD_BG, COLOR_CARD_STROKE)
    }

    private fun setupInsets() {
        val initialTop = getSystemStatusBarHeight()
        content.setPadding(0, initialTop, 0, dp(16))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val statusIgnored = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val topInset = maxOf(sys.top, statusIgnored.top, getSystemStatusBarHeight())
            val bottomInset = maxOf(sys.bottom, ime.bottom)
            content.setPadding(0, topInset, 0, bottomInset + dp(12))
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
                val item = if (pos == RecyclerView.NO_POSITION) null else adapter.itemAt(pos)
                if (item == null || !item.clearable || item.key == activeReplyKey) return 0
                return super.getSwipeDirs(rv, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return
                val removed = adapter.removeAt(pos) ?: return
                expandedKeys.remove(removed.key)
                overflowingKeys.remove(removed.key)
                replyDrafts.remove(removed.key)
                if (activeReplyKey == removed.key) {
                    clearActiveReply()
                }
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
            clearActiveReply()
            expandedKeys.clear()
            overflowingKeys.clear()
            replyDrafts.clear()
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
                hideImmediate()
                context.startActivity(intent)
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
            clearActiveReply()
            adapter.submitList(emptyList())
            updateStateViews(hasAccess = false)
            return
        }
        val items = buildNotificationItems()
        val activeKeys = items.mapTo(HashSet(items.size)) { it.key }
        expandedKeys.retainAll(activeKeys)
        overflowingKeys.retainAll(activeKeys)
        replyDrafts.keys.retainAll(activeKeys)
        if (activeReplyKey != null && !activeKeys.contains(activeReplyKey)) {
            clearActiveReply()
        }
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
            val messages = extractMessages(extras)
            val inboxLines = extractTextLines(extras)
            val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
            val plainText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val bigPicture = extractBigPicture(extras)
            val actions = extractActions(notification)

            val collapsedText = resolveCollapsedText(notification, extras, plainText, bigText, messages, inboxLines)
            val expandedBody = resolveExpandedBody(collapsedText, bigText, messages, inboxLines)

            if (title.isEmpty() && collapsedText.isEmpty() && expandedBody.isEmpty() && bigPicture == null) {
                continue
            }

            val hasStaticExtra = bigPicture != null ||
                actions.isNotEmpty() ||
                messages.size > 1 ||
                (messages.isNotEmpty() && expandedBody.toString() != collapsedText) ||
                inboxLines.size > 1 ||
                (inboxLines.isNotEmpty() && expandedBody.toString() != collapsedText) ||
                (bigText.isNotEmpty() && bigText != collapsedText) ||
                collapsedText.count { it == '\n' } >= COLLAPSED_MAX_LINES

            val appName = resolveAppName(sbn.packageName)
            val postTime = if (sbn.postTime > 0L) sbn.postTime else System.currentTimeMillis()
            items.add(
                NotificationItem(
                    key = sbn.key,
                    packageName = sbn.packageName,
                    appName = appName,
                    title = title,
                    collapsedText = collapsedText,
                    expandedBody = expandedBody,
                    timeText = formatRelativeTime(postTime),
                    contentIntent = notification.contentIntent,
                    autoCancel = (notification.flags and Notification.FLAG_AUTO_CANCEL) != 0,
                    smallIcon = try {
                        notification.smallIcon
                    } catch (_: Throwable) {
                        null
                    },
                    bigPicture = bigPicture,
                    actions = actions,
                    hasStaticExtraContent = hasStaticExtra,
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

    private fun extractTitle(extras: Bundle?): String {
        if (extras == null) return ""
        return extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: ""
    }

    private fun resolveCollapsedText(
        notification: Notification,
        extras: Bundle?,
        plainText: String,
        bigText: String,
        messages: List<MessageEntry>,
        inboxLines: List<String>
    ): String {
        if (plainText.isNotEmpty()) return plainText
        if (bigText.isNotEmpty()) return bigText
        if (messages.isNotEmpty()) {
            return messages.takeLast(COLLAPSED_MAX_LINES).joinToString("\n") { entry ->
                if (entry.sender.isNotEmpty()) "${entry.sender}: ${entry.text}" else entry.text
            }
        }
        if (inboxLines.isNotEmpty()) {
            return inboxLines.takeLast(COLLAPSED_MAX_LINES).joinToString("\n")
        }
        if (extras != null) {
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }?.let { return it }
            extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return notification.tickerText?.toString()?.trim().orEmpty()
    }

    private fun resolveExpandedBody(
        collapsedText: String,
        bigText: String,
        messages: List<MessageEntry>,
        inboxLines: List<String>
    ): CharSequence {
        if (messages.isNotEmpty()) {
            return formatMessagesStyled(messages)
        }
        if (inboxLines.isNotEmpty()) {
            return inboxLines.joinToString("\n")
        }
        if (bigText.isNotEmpty()) {
            return bigText
        }
        return collapsedText
    }

    @Suppress("DEPRECATION")
    private fun extractMessages(extras: Bundle?): List<MessageEntry> {
        if (extras == null) return emptyList()
        val raw = try {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        } catch (_: Throwable) {
            null
        } ?: return emptyList()
        if (raw.isEmpty()) return emptyList()
        val list = ArrayList<MessageEntry>(raw.size)
        for (item in raw) {
            val bundle = item as? Bundle ?: continue
            val msgText = bundle.getCharSequence("text")?.toString()?.trim().orEmpty()
            if (msgText.isEmpty()) continue
            val sender = extractMessageSender(bundle)
            list.add(MessageEntry(sender, msgText))
        }
        return if (list.size > MAX_EXPANDED_MESSAGES) {
            list.subList(list.size - MAX_EXPANDED_MESSAGES, list.size)
        } else {
            list
        }
    }

    @Suppress("DEPRECATION")
    private fun extractMessageSender(bundle: Bundle): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val person = try {
                bundle.getParcelable<Person>("sender_person")
            } catch (_: Throwable) {
                null
            }
            val personName = person?.name?.toString()?.trim()
            if (!personName.isNullOrEmpty()) return personName
        }
        return bundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
    }

    private fun formatMessagesStyled(messages: List<MessageEntry>): CharSequence {
        val sb = SpannableStringBuilder()
        for (i in messages.indices) {
            if (i > 0) sb.append('\n')
            val entry = messages[i]
            if (entry.sender.isNotEmpty()) {
                val start = sb.length
                sb.append(entry.sender)
                sb.append(": ")
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(0xFFFFFFFF.toInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            sb.append(entry.text)
        }
        return sb
    }

    private fun extractTextLines(extras: Bundle?): List<String> {
        if (extras == null) return emptyList()
        val raw = try {
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        } catch (_: Throwable) {
            null
        } ?: return emptyList()
        if (raw.isEmpty()) return emptyList()
        return raw.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
    }

    @Suppress("DEPRECATION")
    private fun extractBigPicture(extras: Bundle?): Bitmap? {
        if (extras == null) return null
        val bmp = try {
            extras.getParcelable<Bitmap>(Notification.EXTRA_PICTURE)
        } catch (_: Throwable) {
            null
        }
        if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
            return bmp
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val icon = try {
                extras.getParcelable<Icon>(Notification.EXTRA_PICTURE_ICON)
            } catch (_: Throwable) {
                null
            }
            val drawable = try {
                icon?.loadDrawable(context)
            } catch (_: Throwable) {
                null
            }
            val fromIcon = (drawable as? BitmapDrawable)?.bitmap
            if (fromIcon != null && !fromIcon.isRecycled && fromIcon.width > 0 && fromIcon.height > 0) {
                return fromIcon
            }
        }
        return null
    }

    private fun extractActions(notification: Notification): List<NotificationActionItem> {
        val raw = notification.actions ?: return emptyList()
        if (raw.isEmpty()) return emptyList()
        val list = ArrayList<NotificationActionItem>(raw.size)
        for (action in raw) {
            val title = action.title?.toString()?.trim().orEmpty()
            val pi = action.actionIntent ?: continue
            if (title.isEmpty()) continue
            val inputs = action.remoteInputs
            val primaryInput = inputs?.firstOrNull { it.allowFreeFormInput } ?: inputs?.firstOrNull()
            val semantic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                action.semanticAction
            } else {
                0
            }
            list.add(
                NotificationActionItem(
                    title = title,
                    pendingIntent = pi,
                    remoteInputs = inputs,
                    primaryRemoteInput = primaryInput,
                    semanticAction = semantic
                )
            )
        }
        return list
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

    private fun toggleExpand(key: String) {
        val wasExpanded = expandedKeys.contains(key)
        if (wasExpanded) {
            expandedKeys.remove(key)
            if (activeReplyKey == key) {
                clearActiveReply()
            }
        } else {
            expandedKeys.add(key)
        }
        val pos = adapter.positionOfKey(key)
        if (pos >= 0) {
            beginListTransition()
            adapter.notifyItemChanged(pos, PAYLOAD_EXPAND)
        }
    }

    private fun onNotificationClicked(item: NotificationItem) {
        val pi = item.contentIntent
        val launch = if (pi == null) {
            try {
                context.packageManager.getLaunchIntentForPackage(item.packageName)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        if (item.autoCancel) {
            MediaListenerService.dismiss(item.key)
        }
        hideImmediate()
        var opened = false
        if (pi != null) {
            try {
                pi.send()
                opened = true
            } catch (_: Throwable) {
            }
        }
        if (!opened) {
            val fallback = launch ?: try {
                context.packageManager.getLaunchIntentForPackage(item.packageName)
            } catch (_: Throwable) {
                null
            }
            if (fallback != null) {
                try {
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(fallback)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun onNotificationActionClicked(
        item: NotificationItem,
        actionIndex: Int,
        action: NotificationActionItem
    ) {
        if (action.primaryRemoteInput != null) {
            val prevKey = activeReplyKey
            val sameReply = activeReplyKey == item.key && activeReplyActionIndex == actionIndex
            if (sameReply) {
                clearActiveReply()
                val pos = adapter.positionOfKey(item.key)
                if (pos >= 0) {
                    beginListTransition()
                    adapter.notifyItemChanged(pos, PAYLOAD_EXPAND)
                }
            } else {
                activeReplyKey = item.key
                activeReplyActionIndex = actionIndex
                pendingReplyFocusKey = item.key
                expandedKeys.add(item.key)
                beginListTransition()
                if (prevKey != null && prevKey != item.key) {
                    val prevPos = adapter.positionOfKey(prevKey)
                    if (prevPos >= 0) {
                        adapter.notifyItemChanged(prevPos, PAYLOAD_EXPAND)
                    }
                }
                val pos = adapter.positionOfKey(item.key)
                if (pos >= 0) {
                    adapter.notifyItemChanged(pos, PAYLOAD_EXPAND)
                    recyclerView.post { recyclerView.smoothScrollToPosition(pos) }
                }
            }
            return
        }

        val startsActivity = launchesActivity(action)
        if (startsActivity) {
            hideImmediate()
        }
        try {
            action.pendingIntent.send()
        } catch (_: Throwable) {
        }
    }

    private fun sendRemoteReply(
        item: NotificationItem,
        action: NotificationActionItem,
        rawText: String
    ) {
        val text = rawText.trim()
        val remoteInput = action.primaryRemoteInput ?: return
        if (text.isEmpty()) return
        val inputs = action.remoteInputs ?: arrayOf(remoteInput)
        val replyIntent = Intent()
        val results = Bundle().apply {
            putCharSequence(remoteInput.resultKey, text)
        }
        RemoteInput.addResultsToIntent(inputs, replyIntent, results)
        try {
            action.pendingIntent.send(context, 0, replyIntent)
        } catch (_: Throwable) {
        }
        replyDrafts.remove(item.key)
        clearActiveReply()
        val pos = adapter.positionOfKey(item.key)
        if (pos >= 0) {
            beginListTransition()
            adapter.notifyItemChanged(pos, PAYLOAD_EXPAND)
        }
    }

    private fun launchesActivity(action: NotificationActionItem): Boolean {
        val pi = action.pendingIntent
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return pi.isActivity
        }
        try {
            val method = PendingIntent::class.java.getMethod("isActivity")
            return (method.invoke(pi) as? Boolean) == true
        } catch (_: Throwable) {
        }
        try {
            val method = PendingIntent::class.java.getMethod("isBroadcast")
            if ((method.invoke(pi) as? Boolean) == true) return false
        } catch (_: Throwable) {
        }
        try {
            val method = PendingIntent::class.java.getMethod("isService")
            if ((method.invoke(pi) as? Boolean) == true) return false
        } catch (_: Throwable) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val semantic = action.semanticAction
            if (semantic == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ ||
                semantic == Notification.Action.SEMANTIC_ACTION_MARK_AS_UNREAD ||
                semantic == Notification.Action.SEMANTIC_ACTION_DELETE ||
                semantic == Notification.Action.SEMANTIC_ACTION_ARCHIVE ||
                semantic == Notification.Action.SEMANTIC_ACTION_MUTE ||
                semantic == Notification.Action.SEMANTIC_ACTION_UNMUTE ||
                semantic == Notification.Action.SEMANTIC_ACTION_THUMBS_UP ||
                semantic == Notification.Action.SEMANTIC_ACTION_THUMBS_DOWN
            ) {
                return false
            }
        }
        return true
    }

    private fun beginListTransition() {
        val transition = AutoTransition().apply {
            duration = EXPAND_DURATION_MS
            interpolator = DecelerateInterpolator(1.6f)
        }
        TransitionManager.beginDelayedTransition(recyclerView, transition)
    }

    private fun clearActiveReply() {
        activeReplyKey = null
        activeReplyActionIndex = -1
        pendingReplyFocusKey = null
        hideKeyboard()
    }

    private fun showKeyboard(target: EditText) {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        val token = findFocus()?.windowToken ?: windowToken ?: return
        imm.hideSoftInputFromWindow(token, 0)
    }

    private fun stableIdFor(key: String): Long {
        return stableIds.getOrPut(key) { nextStableId++ }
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

    private fun createCirclePill(fillColor: Int): Drawable {
        val shape = GradientDrawable().apply {
            this.shape = GradientDrawable.OVAL
            setColor(fillColor)
        }
        return RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape, null)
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

    private data class MessageEntry(
        val sender: String,
        val text: String
    )

    private class NotificationActionItem(
        val title: String,
        val pendingIntent: PendingIntent,
        val remoteInputs: Array<RemoteInput>?,
        val primaryRemoteInput: RemoteInput?,
        val semanticAction: Int
    ) {
        fun sameVisual(other: NotificationActionItem): Boolean {
            return title == other.title &&
                pendingIntent == other.pendingIntent &&
                (primaryRemoteInput != null) == (other.primaryRemoteInput != null)
        }
    }

    private class NotificationItem(
        val key: String,
        val packageName: String,
        val appName: String,
        val title: String,
        val collapsedText: String,
        val expandedBody: CharSequence,
        val timeText: String,
        val contentIntent: PendingIntent?,
        val autoCancel: Boolean,
        val smallIcon: Icon?,
        val bigPicture: Bitmap?,
        val actions: List<NotificationActionItem>,
        val hasStaticExtraContent: Boolean,
        val clearable: Boolean
    ) {
        fun sameVisual(other: NotificationItem): Boolean {
            if (key != other.key ||
                packageName != other.packageName ||
                appName != other.appName ||
                title != other.title ||
                collapsedText != other.collapsedText ||
                expandedBody.toString() != other.expandedBody.toString() ||
                timeText != other.timeText ||
                contentIntent != other.contentIntent ||
                bigPicture !== other.bigPicture ||
                hasStaticExtraContent != other.hasStaticExtraContent ||
                clearable != other.clearable ||
                actions.size != other.actions.size
            ) {
                return false
            }
            for (i in actions.indices) {
                if (!actions[i].sameVisual(other.actions[i])) return false
            }
            return true
        }
    }

    private inner class NotificationAdapter(
        private val onItemClick: (NotificationItem) -> Unit,
        private val onToggleExpand: (String) -> Unit,
        private val onActionClick: (NotificationItem, Int, NotificationActionItem) -> Unit,
        private val onSendReply: (NotificationItem, NotificationActionItem, String) -> Unit
    ) : RecyclerView.Adapter<NotificationViewHolder>() {

        private val items = ArrayList<NotificationItem>()
        private val titleTypeface = Fonts.title(context)
        private val bodyTypeface = Fonts.body(context)

        init {
            setHasStableIds(true)
        }

        fun submitList(newItems: List<NotificationItem>) {
            val oldItems = ArrayList(items)
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldItems.size
                override fun getNewListSize(): Int = newItems.size
                override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                    return oldItems[oldPos].key == newItems[newPos].key
                }
                override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                    val oldItem = oldItems[oldPos]
                    val newItem = newItems[newPos]
                    if (activeReplyKey == newItem.key &&
                        oldItem.title == newItem.title &&
                        oldItem.expandedBody.toString() == newItem.expandedBody.toString() &&
                        oldItem.actions.size == newItem.actions.size
                    ) {
                        return true
                    }
                    return oldItem.sameVisual(newItem)
                }
            })
            items.clear()
            items.addAll(newItems)
            diff.dispatchUpdatesTo(this)
        }

        fun itemAt(position: Int): NotificationItem? = items.getOrNull(position)

        fun positionOfKey(key: String): Int = items.indexOfFirst { it.key == key }

        fun removeAt(position: Int): NotificationItem? {
            if (position !in 0 until items.size) return null
            val removed = items.removeAt(position)
            notifyItemRemoved(position)
            return removed
        }

        override fun getItemId(position: Int): Long = stableIdFor(items[position].key)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NotificationViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_notification, parent, false)
            view.background = createGlassPill(dp(24).toFloat(), COLOR_CARD_BG, COLOR_CARD_STROKE)
            return NotificationViewHolder(view, titleTypeface, bodyTypeface)
        }

        override fun onBindViewHolder(
            holder: NotificationViewHolder,
            position: Int,
            payloads: MutableList<Any>
        ) {
            if (payloads.contains(PAYLOAD_EXPAND)) {
                bindExpansionState(holder, items[position], animateChevron = true)
                return
            }
            super.onBindViewHolder(holder, position, payloads)
        }

        override fun onBindViewHolder(holder: NotificationViewHolder, position: Int) {
            val item = items[position]
            holder.boundKey = item.key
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

            holder.expandBtn.setOnClickListener { v ->
                val current = items.getOrNull(holder.bindingAdapterPosition) ?: return@setOnClickListener
                try {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                } catch (_: Throwable) {
                }
                onToggleExpand(current.key)
            }

            holder.itemView.setOnClickListener { v ->
                val current = items.getOrNull(holder.bindingAdapterPosition) ?: return@setOnClickListener
                try {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                } catch (_: Throwable) {
                }
                onItemClick(current)
            }

            holder.itemView.setOnLongClickListener { v ->
                val current = items.getOrNull(holder.bindingAdapterPosition) ?: return@setOnLongClickListener false
                if (!holder.canExpand && !expandedKeys.contains(current.key)) {
                    return@setOnLongClickListener false
                }
                try {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                } catch (_: Throwable) {
                }
                onToggleExpand(current.key)
                true
            }

            bindExpansionState(holder, item, animateChevron = false)
        }

        private fun bindExpansionState(
            holder: NotificationViewHolder,
            item: NotificationItem,
            animateChevron: Boolean
        ) {
            val isExpanded = expandedKeys.contains(item.key)
            val isExpandable = isExpanded || item.hasStaticExtraContent || overflowingKeys.contains(item.key)
            holder.canExpand = isExpandable

            holder.expandBtn.visibility = if (isExpandable) View.VISIBLE else View.GONE
            holder.expandBtn.contentDescription = if (isExpanded) "Bildirimi daralt" else "Bildirimi genişlet"
            val targetRotation = if (isExpanded) 180f else 0f
            holder.expandIcon.animate().cancel()
            if (animateChevron) {
                holder.expandIcon.animate()
                    .rotation(targetRotation)
                    .setDuration(EXPAND_DURATION_MS)
                    .setInterpolator(DecelerateInterpolator(1.6f))
                    .start()
            } else {
                holder.expandIcon.rotation = targetRotation
            }

            holder.titleView.maxLines = if (isExpanded) Int.MAX_VALUE else 2
            holder.titleView.ellipsize = if (isExpanded) null else TextUtils.TruncateAt.END

            if (isExpanded) {
                val body = item.expandedBody
                holder.textView.maxLines = Int.MAX_VALUE
                holder.textView.ellipsize = null
                if (body.isNotEmpty()) {
                    holder.textView.text = body
                    holder.textView.visibility = View.VISIBLE
                } else {
                    holder.textView.text = ""
                    holder.textView.visibility = View.GONE
                }
            } else {
                holder.textView.maxLines = COLLAPSED_MAX_LINES
                holder.textView.ellipsize = TextUtils.TruncateAt.END
                if (item.collapsedText.isNotEmpty()) {
                    holder.textView.text = item.collapsedText
                    holder.textView.visibility = View.VISIBLE
                    if (!isExpandable) {
                        val keyAtBind = item.key
                        holder.textView.doOnPreDraw {
                            if (holder.boundKey != keyAtBind || expandedKeys.contains(keyAtBind)) return@doOnPreDraw
                            val layout = holder.textView.layout ?: return@doOnPreDraw
                            val lines = layout.lineCount
                            if (lines > 0 &&
                                (lines > COLLAPSED_MAX_LINES || layout.getEllipsisCount(lines - 1) > 0)
                            ) {
                                overflowingKeys.add(keyAtBind)
                                holder.canExpand = true
                                holder.expandBtn.visibility = View.VISIBLE
                            }
                        }
                    }
                } else {
                    holder.textView.text = ""
                    holder.textView.visibility = View.GONE
                }
            }

            val bmp = item.bigPicture?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
            val showPicture = isExpanded && bmp != null
            val showActions = isExpanded && item.actions.isNotEmpty()
            val replyAction = if (isExpanded && activeReplyKey == item.key) {
                item.actions.getOrNull(activeReplyActionIndex)
            } else {
                null
            }
            val showReply = replyAction?.primaryRemoteInput != null

            holder.expandedContainer.visibility =
                if (showPicture || showActions || showReply) View.VISIBLE else View.GONE

            if (showPicture && bmp != null) {
                val availW = (recyclerView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - dp(64)
                val targetH = if (availW > 0) {
                    ((availW.toFloat() * bmp.height.toFloat()) / bmp.width.toFloat())
                        .toInt()
                        .coerceIn(dp(110), dp(220))
                } else {
                    dp(160)
                }
                val lp = holder.bigPicture.layoutParams
                if (lp.height != targetH) {
                    lp.height = targetH
                    holder.bigPicture.layoutParams = lp
                }
                holder.bigPicture.setImageBitmap(bmp)
                holder.bigPicture.visibility = View.VISIBLE
            } else {
                holder.bigPicture.setImageDrawable(null)
                holder.bigPicture.visibility = View.GONE
            }

            holder.actionsRow.removeAllViews()
            if (showActions) {
                holder.actionsRow.visibility = View.VISIBLE
                for (i in item.actions.indices) {
                    val action = item.actions[i]
                    val selectedReply = showReply && activeReplyActionIndex == i
                    val pill = createActionPill(action.title, selectedReply)
                    pill.setOnClickListener { v ->
                        try {
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        } catch (_: Throwable) {
                        }
                        onActionClick(item, i, action)
                    }
                    holder.actionsRow.addView(pill)
                }
            } else {
                holder.actionsRow.visibility = View.GONE
            }

            holder.replyWatcher?.let { holder.replyInput.removeTextChangedListener(it) }
            holder.replyWatcher = null
            if (showReply && replyAction != null) {
                val remoteInput = replyAction.primaryRemoteInput!!
                holder.replyRow.visibility = View.VISIBLE
                holder.replyInput.hint = remoteInput.label?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "Yanıt yaz..."
                val draft = replyDrafts[item.key].orEmpty()
                if (holder.replyInput.text?.toString() != draft) {
                    holder.replyInput.setText(draft)
                    holder.replyInput.setSelection(draft.length)
                }
                val watcher = object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        replyDrafts[item.key] = s?.toString().orEmpty()
                    }
                    override fun afterTextChanged(s: Editable?) {}
                }
                holder.replyWatcher = watcher
                holder.replyInput.addTextChangedListener(watcher)
                holder.replyInput.setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                        onSendReply(item, replyAction, holder.replyInput.text?.toString().orEmpty())
                        true
                    } else {
                        false
                    }
                }
                holder.replySend.setOnClickListener { v ->
                    try {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    } catch (_: Throwable) {
                    }
                    onSendReply(item, replyAction, holder.replyInput.text?.toString().orEmpty())
                }
                if (pendingReplyFocusKey == item.key) {
                    pendingReplyFocusKey = null
                    holder.replyInput.post {
                        if (activeReplyKey == item.key) {
                            holder.replyInput.requestFocus()
                            showKeyboard(holder.replyInput)
                        }
                    }
                }
            } else {
                holder.replyInput.setOnEditorActionListener(null)
                holder.replySend.setOnClickListener(null)
                holder.replyRow.visibility = View.GONE
            }
        }

        private fun createActionPill(label: String, highlighted: Boolean): TextView {
            val fill = if (highlighted) COLOR_ACTION_BG_ACTIVE else COLOR_ACTION_BG
            val stroke = if (highlighted) COLOR_ACTION_STROKE_ACTIVE else COLOR_ACTION_STROKE
            return TextView(context).apply {
                text = label
                typeface = titleTypeface
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(0xFFF5F6F8.toInt())
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(13), dp(7), dp(13), dp(7))
                minHeight = dp(32)
                background = createGlassPill(dp(16).toFloat(), fill, stroke)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        }

        override fun getItemCount(): Int = items.size
    }

    private inner class NotificationViewHolder(
        view: View,
        titleTypeface: Typeface,
        bodyTypeface: Typeface
    ) : RecyclerView.ViewHolder(view) {
        val appIcon: ImageView = view.findViewById(R.id.notifAppIcon)
        val appName: TextView = view.findViewById(R.id.notifAppName)
        val timeView: TextView = view.findViewById(R.id.notifTime)
        val expandBtn: View = view.findViewById(R.id.notifExpandBtn)
        val expandIcon: ImageView = view.findViewById(R.id.notifExpandIcon)
        val titleView: TextView = view.findViewById(R.id.notifTitle)
        val textView: TextView = view.findViewById(R.id.notifText)
        val expandedContainer: LinearLayout = view.findViewById(R.id.notifExpandedContainer)
        val bigPicture: ImageView = view.findViewById(R.id.notifBigPicture)
        val actionsRow: NotificationActionFlowLayout = view.findViewById(R.id.notifActionsRow)
        val replyRow: LinearLayout = view.findViewById(R.id.notifReplyRow)
        val replyInput: EditText = view.findViewById(R.id.notifReplyInput)
        val replySend: TextView = view.findViewById(R.id.notifReplySend)

        var boundKey: String = ""
        var canExpand: Boolean = false
        var replyWatcher: TextWatcher? = null

        init {
            appName.typeface = bodyTypeface
            timeView.typeface = bodyTypeface
            titleView.typeface = titleTypeface
            textView.typeface = bodyTypeface
            replyInput.typeface = bodyTypeface
            replySend.typeface = titleTypeface

            expandBtn.background = createCirclePill(COLOR_CHEVRON_BG)
            ImageViewCompat.setImageTintList(expandIcon, ColorStateList.valueOf(0xD9FFFFFF.toInt()))

            val picRadius = dp(16).toFloat()
            bigPicture.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(target: View, outline: Outline) {
                    outline.setRoundRect(0, 0, target.width, target.height, picRadius)
                }
            }
            bigPicture.clipToOutline = true

            replyInput.background = createGlassPill(dp(18).toFloat(), COLOR_REPLY_INPUT_BG, COLOR_ACTION_STROKE)
            replySend.background = createGlassPill(dp(18).toFloat(), COLOR_ACCENT_BLUE, 0x33FFFFFF)
        }
    }

    companion object {
        private const val SHOW_DURATION_MS = 240L
        private const val HIDE_DURATION_MS = 190L
        private const val EXPAND_DURATION_MS = 200L
        private const val DEBOUNCE_REFRESH_MS = 60L
        private const val TIME_REFRESH_INTERVAL_MS = 30_000L
        private const val PRESS_SCALE = 0.92f
        private const val PRESS_ANIM_MS = 120L
        private const val CLOSE_DRAG_RATIO = 0.30f
        private const val COLLAPSED_MAX_LINES = 3
        private const val MAX_EXPANDED_MESSAGES = 6
        private const val PAYLOAD_EXPAND = "expand"
        private const val COLOR_SCRIM_WITH_BACKDROP = 0xB3000000.toInt()
        private const val COLOR_SCRIM_SOLID = 0xF00B0B0E.toInt()
        private const val COLOR_CARD_BG = 0x26FFFFFF
        private const val COLOR_CARD_STROKE = 0x33FFFFFF
        private const val COLOR_CHEVRON_BG = 0x1FFFFFFF
        private const val COLOR_ACTION_BG = 0x24FFFFFF
        private const val COLOR_ACTION_STROKE = 0x38FFFFFF
        private const val COLOR_ACTION_BG_ACTIVE = 0x45FFFFFF
        private const val COLOR_ACTION_STROKE_ACTIVE = 0x66FFFFFF
        private const val COLOR_REPLY_INPUT_BG = 0x40000000
        private const val COLOR_ACCENT_BLUE = 0xFF0A84FF.toInt()
    }
}

class NotificationActionFlowLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ViewGroup(context, attrs, defStyleAttr) {

    private val horizontalGap = (8f * resources.displayMetrics.density).toInt()
    private val verticalGap = (8f * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        }

        var rowWidth = 0
        var rowHeight = 0
        var totalHeight = paddingTop + paddingBottom
        var maxRowWidth = 0

        val childWidthSpec = if (maxWidth == Int.MAX_VALUE) {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        } else {
            MeasureSpec.makeMeasureSpec(maxWidth.coerceAtLeast(0), MeasureSpec.AT_MOST)
        }
        val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            child.measure(childWidthSpec, childHeightSpec)
            val cw = child.measuredWidth
            val ch = child.measuredHeight

            if (rowWidth > 0 && rowWidth + horizontalGap + cw > maxWidth) {
                maxRowWidth = maxOf(maxRowWidth, rowWidth)
                totalHeight += rowHeight + verticalGap
                rowWidth = cw
                rowHeight = ch
            } else {
                if (rowWidth > 0) rowWidth += horizontalGap
                rowWidth += cw
                rowHeight = maxOf(rowHeight, ch)
            }
        }

        maxRowWidth = maxOf(maxRowWidth, rowWidth)
        totalHeight += rowHeight

        val resolvedWidth = resolveSize(maxRowWidth + paddingLeft + paddingRight, widthMeasureSpec)
        val resolvedHeight = resolveSize(totalHeight, heightMeasureSpec)
        setMeasuredDimension(resolvedWidth, resolvedHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxRight = r - l - paddingRight
        var x = paddingLeft
        var y = paddingTop
        var rowHeight = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            val cw = child.measuredWidth
            val ch = child.measuredHeight

            if (x > paddingLeft && x + cw > maxRight) {
                x = paddingLeft
                y += rowHeight + verticalGap
                rowHeight = 0
            }

            child.layout(x, y, x + cw, y + ch)
            x += cw + horizontalGap
            rowHeight = maxOf(rowHeight, ch)
        }
    }
}
