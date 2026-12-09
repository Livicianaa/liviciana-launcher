package me.liviciana.launcher

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import kotlin.math.abs

class ShadeOverlay(private val service: AccessibilityService) {

    private enum class PanelType {
        NOTIFICATIONS,
        CONTROL_CENTER
    }

    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val themedContext = ContextThemeWrapper(service, R.style.Theme_LivicianaLauncher)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var triggerStrip: View? = null
    private var activeRoot: FrameLayout? = null
    private var activePanel: FrameLayout? = null
    private var activePanelType: PanelType? = null
    private var isClosingPanel = false
    private var systemReceiverRegistered = false

    private var downX = 0f
    private var downY = 0f
    private var draggingPanel = false
    private var gestureRejected = false
    private var velocityTracker: VelocityTracker? = null
    private var pendingDetachRunnable: Runnable? = null
    private var systemPanelPassthrough = false
    private var suppressAutoDismiss = false
    private var clearSuppressRunnable: Runnable? = null

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> forceDetachActivePanel()
                ACTION_CLOSE_SYSTEM_DIALOGS -> {
                    if (!suppressAutoDismiss) {
                        dismissActivePanel()
                    }
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attach() {
        if (triggerStrip != null) return
        val strip = View(themedContext).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnTouchListener { view, event -> onTriggerTouch(view, event) }
        }
        try {
            windowManager.addView(strip, createTriggerStripParams())
            triggerStrip = strip
            registerSystemReceiver()
        } catch (_: Throwable) {
        }
    }

    fun onConfigurationChanged() {
        val strip = triggerStrip ?: return
        try {
            windowManager.updateViewLayout(strip, createTriggerStripParams(touchable = !systemPanelPassthrough))
        } catch (_: Throwable) {
        }
    }

    fun setSystemPanelPassthrough(active: Boolean) {
        if (systemPanelPassthrough == active) return
        systemPanelPassthrough = active
        cancelSuppressClear()
        if (active) {
            suppressAutoDismiss = true
            applyOverlayWindowState()
        } else {
            applyOverlayWindowState()
            val runnable = Runnable {
                suppressAutoDismiss = false
                clearSuppressRunnable = null
            }
            clearSuppressRunnable = runnable
            mainHandler.postDelayed(runnable, SUPPRESS_DISMISS_GRACE_MS)
        }
    }

    fun openControlCenter() {
        openDirect(PanelType.CONTROL_CENTER)
    }

    fun openNotifications() {
        openDirect(PanelType.NOTIFICATIONS)
    }

    fun destroy() {
        cancelPendingDetach()
        cancelSuppressClear()
        systemPanelPassthrough = false
        suppressAutoDismiss = false
        recycleVelocityTracker()
        draggingPanel = false
        gestureRejected = false
        unregisterSystemReceiver()
        forceDetachActivePanel()
        triggerStrip?.let { strip ->
            triggerStrip = null
            try {
                windowManager.removeView(strip)
            } catch (_: Throwable) {
            }
        }
    }

    private fun openDirect(type: PanelType) {
        if (activePanel != null && !isClosingPanel && activePanelType == type) return
        forceDetachActivePanel()
        val panel = createPanel(type)
        val root = createOverlayRoot(panel)
        try {
            windowManager.addView(root, createPanelParams(focusable = !systemPanelPassthrough))
        } catch (_: Throwable) {
            return
        }
        activeRoot = root
        activePanel = panel
        activePanelType = type
        isClosingPanel = false
        when (panel) {
            is ControlCenterView -> panel.show()
            is NotificationPanelView -> panel.show()
        }
        if (!systemPanelPassthrough) {
            root.post {
                if (activeRoot === root && !systemPanelPassthrough) {
                    panel.requestFocus()
                }
            }
        }
    }

    private fun onTriggerTouch(view: View, ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (activePanel != null && !isClosingPanel) return false
                downX = ev.rawX
                downY = ev.rawY
                draggingPanel = false
                gestureRejected = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain()
                addRawMovement(ev)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                addRawMovement(ev)
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                val triggerPx = dp(DRAG_TRIGGER_DP).toFloat()
                if (!draggingPanel && !gestureRejected) {
                    if (dy > triggerPx && dy > abs(dx)) {
                        draggingPanel = true
                        val width = view.width.takeIf { it > 0 } ?: realScreenWidth()
                        val type = if (downX < width / 2f) {
                            PanelType.NOTIFICATIONS
                        } else {
                            PanelType.CONTROL_CENTER
                        }
                        beginInteractivePanel(type)
                        updateInteractivePanel(dy)
                    } else if ((abs(dx) > triggerPx && abs(dx) >= abs(dy)) || dy < -triggerPx) {
                        gestureRejected = true
                    }
                } else if (draggingPanel) {
                    updateInteractivePanel(dy)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                addRawMovement(ev)
                velocityTracker?.computeCurrentVelocity(1000)
                val vy = velocityTracker?.yVelocity ?: 0f
                recycleVelocityTracker()
                if (draggingPanel) {
                    draggingPanel = false
                    val dy = ev.rawY - downY
                    val screenH = realScreenHeight().toFloat().coerceAtLeast(1f)
                    val flingVelocity = dp(OPEN_FLING_DP_PER_SEC).toFloat()
                    val shouldOpen = ev.actionMasked == MotionEvent.ACTION_UP &&
                        vy > -flingVelocity &&
                        (dy >= screenH * OPEN_THRESHOLD_RATIO || (vy >= flingVelocity && dy > dp(DRAG_TRIGGER_DP)))
                    if (shouldOpen) {
                        finishInteractivePanel()
                    } else {
                        dismissActivePanel()
                    }
                }
                gestureRejected = false
                return true
            }
            else -> return false
        }
    }

    private fun beginInteractivePanel(type: PanelType) {
        forceDetachActivePanel()
        val panel = createPanel(type)
        val root = createOverlayRoot(panel)
        try {
            windowManager.addView(root, createPanelParams(focusable = false))
        } catch (_: Throwable) {
            return
        }
        activeRoot = root
        activePanel = panel
        activePanelType = type
        isClosingPanel = false
        when (panel) {
            is ControlCenterView -> panel.beginInteractiveOpen()
            is NotificationPanelView -> panel.beginInteractiveOpen()
        }
    }

    private fun updateInteractivePanel(dy: Float) {
        when (val panel = activePanel) {
            is ControlCenterView -> panel.updateInteractiveOpen(dy)
            is NotificationPanelView -> panel.updateInteractiveOpen(dy)
        }
    }

    private fun finishInteractivePanel() {
        val root = activeRoot ?: return
        val panel = activePanel ?: return
        isClosingPanel = false
        try {
            windowManager.updateViewLayout(root, createPanelParams(focusable = !systemPanelPassthrough))
        } catch (_: Throwable) {
        }
        when (panel) {
            is ControlCenterView -> panel.finishInteractiveOpen()
            is NotificationPanelView -> panel.finishInteractiveOpen()
        }
        if (!systemPanelPassthrough) {
            root.post {
                if (activeRoot === root && !systemPanelPassthrough) {
                    panel.requestFocus()
                }
            }
        }
    }

    private fun dismissActivePanel() {
        val panel = activePanel ?: return
        if (isClosingPanel) return
        isClosingPanel = true
        scheduleDetachFallback(panel)
        when (panel) {
            is ControlCenterView -> panel.hide()
            is NotificationPanelView -> panel.hide()
        }
    }

    private fun createPanel(type: PanelType): FrameLayout {
        return when (type) {
            PanelType.CONTROL_CENTER -> ControlCenterView(themedContext).apply {
                closeOnExternalActivity = true
                onClosed = { detachPanel(this) }
            }
            PanelType.NOTIFICATIONS -> NotificationPanelView(themedContext).apply {
                closeOnExternalActivity = true
                onClosed = { detachPanel(this) }
            }
        }
    }

    private fun createOverlayRoot(panel: FrameLayout): FrameLayout {
        return OverlayRootLayout(themedContext) {
            if (!systemPanelPassthrough) {
                dismissActivePanel()
            }
        }.apply {
            addView(
                panel,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
    }

    private fun detachPanel(panel: FrameLayout) {
        if (activePanel !== panel) return
        cancelPendingDetach()
        val root = activeRoot
        activeRoot = null
        activePanel = null
        activePanelType = null
        isClosingPanel = false
        when (panel) {
            is ControlCenterView -> panel.onClosed = null
            is NotificationPanelView -> panel.onClosed = null
        }
        if (root != null) {
            try {
                windowManager.removeView(root)
            } catch (_: Throwable) {
            }
            root.removeAllViews()
        }
    }

    private fun forceDetachActivePanel() {
        val panel = activePanel ?: return
        detachPanel(panel)
    }

    private fun scheduleDetachFallback(panel: FrameLayout) {
        cancelPendingDetach()
        val runnable = Runnable {
            detachPanel(panel)
        }
        pendingDetachRunnable = runnable
        mainHandler.postDelayed(runnable, HIDE_FALLBACK_MS)
    }

    private fun cancelPendingDetach() {
        pendingDetachRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingDetachRunnable = null
    }

    private fun cancelSuppressClear() {
        clearSuppressRunnable?.let { mainHandler.removeCallbacks(it) }
        clearSuppressRunnable = null
    }

    private fun applyOverlayWindowState() {
        triggerStrip?.let { strip ->
            try {
                windowManager.updateViewLayout(
                    strip,
                    createTriggerStripParams(touchable = !systemPanelPassthrough)
                )
            } catch (_: Throwable) {
            }
        }
        val root = activeRoot ?: return
        val panel = activePanel ?: return
        if (isClosingPanel) return
        try {
            windowManager.updateViewLayout(root, createPanelParams(focusable = !systemPanelPassthrough))
        } catch (_: Throwable) {
        }
        if (!systemPanelPassthrough) {
            root.post {
                if (activeRoot === root && !systemPanelPassthrough && !isClosingPanel) {
                    panel.requestFocus()
                }
            }
        }
    }

    private fun createTriggerStripParams(touchable: Boolean = true): WindowManager.LayoutParams {
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val flags = if (touchable) {
            baseFlags
        } else {
            baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            getStatusBarHeight(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            applyFullscreenCutoutParams(this)
        }
    }

    private fun createPanelParams(focusable: Boolean): WindowManager.LayoutParams {
        val baseFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val flags = if (focusable) {
            baseFlags
        } else {
            baseFlags or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            applyFullscreenCutoutParams(this)
        }
    }

    private fun applyFullscreenCutoutParams(params: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            params.setFitInsetsTypes(0)
            params.setFitInsetsIgnoringVisibility(true)
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun registerSystemReceiver() {
        if (systemReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(ACTION_CLOSE_SYSTEM_DIALOGS)
        }
        try {
            ContextCompat.registerReceiver(
                service,
                systemReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            systemReceiverRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun unregisterSystemReceiver() {
        if (!systemReceiverRegistered) return
        try {
            service.unregisterReceiver(systemReceiver)
        } catch (_: Throwable) {
        }
        systemReceiverRegistered = false
    }

    private fun getStatusBarHeight(): Int {
        return try {
            val resId = service.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (resId > 0) service.resources.getDimensionPixelSize(resId) else dp(24)
        } catch (_: Throwable) {
            dp(24)
        }
    }

    private fun realScreenWidth(): Int {
        val measured = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                windowManager.currentWindowMetrics.bounds.width()
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(dm)
                dm.widthPixels
            }
        } catch (_: Throwable) {
            0
        }
        return measured.takeIf { it > 0 } ?: service.resources.displayMetrics.widthPixels
    }

    private fun realScreenHeight(): Int {
        val measured = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                windowManager.currentWindowMetrics.bounds.height()
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(dm)
                dm.heightPixels
            }
        } catch (_: Throwable) {
            0
        }
        return measured.takeIf { it > 0 } ?: service.resources.displayMetrics.heightPixels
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

    private fun dp(value: Int): Int = (value * service.resources.displayMetrics.density).toInt()

    private class OverlayRootLayout(
        context: Context,
        private val onBackPressed: () -> Unit
    ) : FrameLayout(context) {

        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    keyDispatcherState?.startTracking(event, this)
                    return true
                }
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    onBackPressed()
                    return true
                }
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    companion object {
        private const val DRAG_TRIGGER_DP = 20
        private const val OPEN_THRESHOLD_RATIO = 0.25f
        private const val OPEN_FLING_DP_PER_SEC = 400
        private const val HIDE_FALLBACK_MS = 400L
        private const val SUPPRESS_DISMISS_GRACE_MS = 300L
        private const val ACTION_CLOSE_SYSTEM_DIALOGS = "android.intent.action.CLOSE_SYSTEM_DIALOGS"
    }
}
