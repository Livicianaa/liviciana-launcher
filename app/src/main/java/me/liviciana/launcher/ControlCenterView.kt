package me.liviciana.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

class ControlCenterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var onClosed: (() -> Unit)? = null
    var closeOnExternalActivity: Boolean = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val slideOffset = dp(96).toFloat()
    private val mediaListenerComponent = ComponentName(context, MediaListenerService::class.java)

    private val scrim: View
    private val backdrop: ImageView
    private val scrimDim: View
    private val content: ScrollView
    private val grid: View
    private val statusHeader: StatusHeaderView

    private val btnAirplane: ImageButton
    private val btnMobileData: ImageButton
    private val btnWifi: ImageButton
    private val btnBluetooth: ImageButton

    private val mediaCard: View
    private val mediaArt: ImageView
    private val mediaTitle: TextView
    private val mediaArtist: TextView
    private val btnMediaPrev: ImageButton
    private val btnMediaPlayPause: ImageButton
    private val btnMediaNext: ImageButton

    private val btnRotation: ImageButton
    private val btnSilent: ImageButton
    private val btnLocation: ImageButton
    private val btnCamera: ImageButton

    private val brightnessSlider: VerticalSliderView
    private val volumeSlider: VerticalSliderView

    private val pillDnd: View
    private val dndIconCircle: View
    private val dndIcon: ImageView
    private val dndTitle: TextView
    private val dndSubtitle: TextView
    private val btnFlashlight: ImageButton
    private val btnTimer: ImageButton

    private val pillWifi: View
    private val pillWifiIcon: ImageView
    private val pillWifiTitle: TextView
    private val pillWifiSubtitle: TextView

    private val pillBluetooth: View
    private val pillBluetoothIcon: ImageView
    private val pillBluetoothTitle: TextView
    private val pillBluetoothSubtitle: TextView

    private val pillMobileData: View
    private val pillMobileDataIcon: ImageView
    private val pillMobileDataTitle: TextView
    private val pillMobileDataSubtitle: TextView

    private val pillHotspot: View
    private val hotspotIcon: ImageView
    private val hotspotTitle: TextView
    private val hotspotSubtitle: TextView

    private val btnCalculator: ImageButton
    private val btnCast: ImageButton
    private val btnDisplay: ImageButton
    private val btnSettings: ImageButton

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val mediaSessionManager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

    private var isShowing = false
    private var torchCameraId: String? = null
    private var isTorchOn = false
    private var torchCallbackRegistered = false
    private var stateReceiverRegistered = false
    private var sessionListenerRegistered = false
    private var activeMediaController: MediaController? = null
    private var pendingTileButton: View? = null
    private val delayedConnectivityRefresh = Runnable {
        if (isShowing && isAttachedToWindow) {
            refreshConnectivity()
        }
    }

    private var maxBrightness = resolveMaxBrightness()
    private var lastWrittenBrightness = -1
    private var lastWrittenVolume = -1
    private var lastBrightnessTouchUpMs = 0L
    private var lastVolumeTouchUpMs = 0L

    private var swipeDownX = 0f
    private var swipeDownY = 0f
    private var swipeOriginY = 0f
    private var swipingUp = false
    private var velocityTracker: VelocityTracker? = null

    init {
        LayoutInflater.from(context).inflate(R.layout.view_control_center, this, true)

        scrim = findViewById(R.id.ccScrim)
        backdrop = findViewById(R.id.ccBackdrop)
        scrimDim = findViewById(R.id.ccScrimDim)
        content = findViewById(R.id.ccContent)
        grid = findViewById(R.id.ccGrid)
        statusHeader = findViewById(R.id.ccStatusHeader)

        btnAirplane = findViewById(R.id.ccAirplane)
        btnMobileData = findViewById(R.id.ccMobileData)
        btnWifi = findViewById(R.id.ccWifi)
        btnBluetooth = findViewById(R.id.ccBluetooth)

        mediaCard = findViewById(R.id.ccMediaCard)
        mediaArt = findViewById(R.id.ccMediaArt)
        mediaTitle = findViewById(R.id.ccMediaTitle)
        mediaArtist = findViewById(R.id.ccMediaArtist)
        btnMediaPrev = findViewById(R.id.ccMediaPrev)
        btnMediaPlayPause = findViewById(R.id.ccMediaPlayPause)
        btnMediaNext = findViewById(R.id.ccMediaNext)

        btnRotation = findViewById(R.id.ccRotation)
        btnSilent = findViewById(R.id.ccSilent)
        btnLocation = findViewById(R.id.ccLocation)
        btnCamera = findViewById(R.id.ccCamera)

        brightnessSlider = findViewById(R.id.ccBrightnessSlider)
        volumeSlider = findViewById(R.id.ccVolumeSlider)

        pillDnd = findViewById(R.id.ccDnd)
        dndIconCircle = findViewById(R.id.ccDndIconCircle)
        dndIcon = findViewById(R.id.ccDndIcon)
        dndTitle = findViewById(R.id.ccDndTitle)
        dndSubtitle = findViewById(R.id.ccDndSubtitle)
        btnFlashlight = findViewById(R.id.ccFlashlight)
        btnTimer = findViewById(R.id.ccTimer)

        pillWifi = findViewById(R.id.ccPillWifi)
        pillWifiIcon = findViewById(R.id.ccPillWifiIcon)
        pillWifiTitle = findViewById(R.id.ccPillWifiTitle)
        pillWifiSubtitle = findViewById(R.id.ccPillWifiSubtitle)

        pillBluetooth = findViewById(R.id.ccPillBluetooth)
        pillBluetoothIcon = findViewById(R.id.ccPillBluetoothIcon)
        pillBluetoothTitle = findViewById(R.id.ccPillBluetoothTitle)
        pillBluetoothSubtitle = findViewById(R.id.ccPillBluetoothSubtitle)

        pillMobileData = findViewById(R.id.ccPillMobileData)
        pillMobileDataIcon = findViewById(R.id.ccPillMobileDataIcon)
        pillMobileDataTitle = findViewById(R.id.ccPillMobileDataTitle)
        pillMobileDataSubtitle = findViewById(R.id.ccPillMobileDataSubtitle)

        pillHotspot = findViewById(R.id.ccHotspot)
        hotspotIcon = findViewById(R.id.ccHotspotIcon)
        hotspotTitle = findViewById(R.id.ccHotspotTitle)
        hotspotSubtitle = findViewById(R.id.ccHotspotSubtitle)

        btnCalculator = findViewById(R.id.ccCalculator)
        btnCast = findViewById(R.id.ccCast)
        btnDisplay = findViewById(R.id.ccDisplay)
        btnSettings = findViewById(R.id.ccSettings)

        visibility = View.GONE
        isFocusable = true
        isFocusableInTouchMode = true
        setOnKeyListener { _, keyCode, event ->
            if (isShowing && keyCode == KeyEvent.KEYCODE_BACK) {
                if (isTileToggleBusy()) {
                    return@setOnKeyListener true
                }
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    hide()
                }
                true
            } else {
                false
            }
        }

        setupTypographyAndArt()
        setupInsets()
        setupSliders()
        setupClicks()
        applyBackdrop()
        torchCameraId = findTorchCameraId()
        grid.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitGridToViewport() }
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitGridToViewport() }
    }

    private fun fitGridToViewport() {
        val available = content.height - content.paddingTop - content.paddingBottom
        val needed = grid.height
        val scale = if (available > 0 && needed > available) available.toFloat() / needed else 1f
        if (grid.scaleY != scale) {
            grid.pivotX = grid.width / 2f
            grid.pivotY = 0f
            grid.scaleX = scale
            grid.scaleY = scale
        }
        if (scale < 1f && content.scrollY != 0) content.scrollTo(0, 0)
    }

    private fun canContentScrollDown(): Boolean = grid.scaleY >= 1f && content.canScrollVertically(1)

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (!isShowing) return
            when (intent?.action) {
                WifiManager.WIFI_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(
                        WifiManager.EXTRA_WIFI_STATE,
                        WifiManager.WIFI_STATE_UNKNOWN
                    )
                    when (state) {
                        WifiManager.WIFI_STATE_ENABLED, WifiManager.WIFI_STATE_ENABLING ->
                            applyWifiState(true)
                        WifiManager.WIFI_STATE_DISABLED, WifiManager.WIFI_STATE_DISABLING ->
                            applyWifiState(false)
                    }
                }
                WifiManager.NETWORK_STATE_CHANGED_ACTION -> {
                    applyWifiState(isWifiEnabled())
                }
                ACTION_WIFI_AP_STATE_CHANGED -> {
                    applyHotspotState(isHotspotEnabled())
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR
                    )
                    when (state) {
                        BluetoothAdapter.STATE_ON, BluetoothAdapter.STATE_TURNING_ON ->
                            applyBluetoothState(true)
                        BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF ->
                            applyBluetoothState(false)
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED,
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    applyBluetoothState(isBluetoothEnabled())
                }
                Intent.ACTION_AIRPLANE_MODE_CHANGED -> {
                    val airplaneOn = isAirplaneModeOn()
                    applyConnState(btnAirplane, airplaneOn, R.drawable.cc_conn_btn_airplane_on)
                    applyMobileDataState(!airplaneOn && isMobileDataEnabled())
                }
                ACTION_CONNECTIVITY_CHANGE -> {
                    val airplaneOn = isAirplaneModeOn()
                    applyMobileDataState(!airplaneOn && isMobileDataEnabled())
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION,
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    refreshSystemToggles()
                }
                LocationManager.MODE_CHANGED_ACTION,
                LocationManager.PROVIDERS_CHANGED_ACTION -> {
                    applyTileState(btnLocation, isLocationEnabled())
                }
                ACTION_VOLUME_CHANGED -> {
                    refreshVolumeSlider()
                }
            }
        }
    }

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener {
        uiHandler.post {
            if (isShowing) refreshMedia()
        }
    }

    private val mediaControllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            uiHandler.post {
                if (isShowing) updateMediaUi(activeMediaController)
            }
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            uiHandler.post {
                if (isShowing) updateMediaUi(activeMediaController)
            }
        }

        override fun onSessionDestroyed() {
            uiHandler.post {
                if (isShowing) refreshMedia()
            }
        }
    }

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (torchCameraId == null || cameraId == torchCameraId) {
                isTorchOn = enabled
                post { applyTileState(btnFlashlight, isTorchOn) }
            }
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == torchCameraId) {
                isTorchOn = false
                post { applyTileState(btnFlashlight, false) }
            }
        }
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!isShowing || !isAttachedToWindow) return
            refreshMedia()
            applyTileState(btnFlashlight, isTorchOn)
            refreshConnectivity()
            refreshSystemToggles()
            refreshSliders()
            uiHandler.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    fun show() {
        applyBackdrop()
        if (isShowing) {
            statusHeader.refresh()
            refreshAllStates()
            return
        }
        isShowing = true
        visibility = View.VISIBLE
        content.scrollTo(0, 0)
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
        registerStateReceiver()
        registerTorchCallback()
        registerMediaSessionListener()
        refreshAllStates()
        startRefreshLoop()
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
        clearPendingTileVisual()
        stopRefreshLoop()
        statusHeader.stopListening()
        unregisterStateReceiver()
        unregisterTorchCallback()
        unregisterMediaSessionListener()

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
        recycleVelocityTracker()
        clearPendingTileVisual()
        stopRefreshLoop()
        statusHeader.stopListening()
        unregisterStateReceiver()
        unregisterTorchCallback()
        unregisterMediaSessionListener()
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
            requestFocus()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && isShowing) {
            requestFocus()
            statusHeader.refresh()
            refreshAllStates()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isShowing && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (isTileToggleBusy()) {
                return true
            }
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
                swipingUp = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain()
                addRawMovement(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                addRawMovement(ev)
                val dx = ev.rawX - swipeDownX
                val dy = ev.rawY - swipeDownY
                if (dy < -touchSlop && abs(dy) > abs(dx) && !canContentScrollDown()) {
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
        clearPendingTileVisual()
        stopRefreshLoop()
        statusHeader.stopListening()
        unregisterStateReceiver()
        unregisterTorchCallback()
        unregisterMediaSessionListener()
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

    private fun setupTypographyAndArt() {
        val titleTypeface = Fonts.title(context)
        val bodyTypeface = Fonts.body(context)
        mediaTitle.typeface = titleTypeface
        mediaArtist.typeface = bodyTypeface
        dndTitle.typeface = titleTypeface
        dndSubtitle.typeface = bodyTypeface
        pillWifiTitle.typeface = titleTypeface
        pillWifiSubtitle.typeface = bodyTypeface
        pillBluetoothTitle.typeface = titleTypeface
        pillBluetoothSubtitle.typeface = bodyTypeface
        pillMobileDataTitle.typeface = titleTypeface
        pillMobileDataSubtitle.typeface = bodyTypeface
        hotspotTitle.typeface = titleTypeface
        hotspotSubtitle.typeface = bodyTypeface
        val radius = dp(12).toFloat()
        mediaArt.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        mediaArt.clipToOutline = true
    }

    private fun setupInsets() {
        val initialTop = getSystemStatusBarHeight()
        grid.setPadding(dp(18), initialTop, dp(18), dp(20))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val statusIgnored = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val topInset = maxOf(sys.top, statusIgnored.top, getSystemStatusBarHeight())
            grid.setPadding(
                dp(18),
                topInset,
                dp(18),
                sys.bottom + dp(16)
            )
            insets
        }
    }

    private fun getSystemStatusBarHeight(): Int {
        return try {
            val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
            if (resId > 0) resources.getDimensionPixelSize(resId) else dp(24)
        } catch (_: Throwable) {
            dp(24)
        }
    }

    private fun setupSliders() {
        brightnessSlider.setIcon(R.drawable.ic_cc_brightness)
        brightnessSlider.onInteractionStart = {
            if (!canWriteSettings()) {
                openWriteSettingsPermission()
                false
            } else {
                disableAutoBrightness()
                true
            }
        }
        brightnessSlider.onProgressChanged = { progress ->
            if (canWriteSettings()) {
                applyBrightness(progress)
            }
        }
        brightnessSlider.onInteractionEnd = {
            lastBrightnessTouchUpMs = SystemClock.uptimeMillis()
        }

        volumeSlider.setIcon(R.drawable.ic_cc_volume)
        volumeSlider.onProgressChanged = { progress ->
            applyVolume(progress)
        }
        volumeSlider.onInteractionEnd = {
            lastVolumeTouchUpMs = SystemClock.uptimeMillis()
        }
    }

    private fun setupClicks() {
        scrim.setOnClickListener { if (!isTileToggleBusy()) hide() }
        grid.setOnClickListener { if (!isTileToggleBusy()) hide() }

        setInteractiveClick(btnAirplane) { toggleAirplaneMode() }
        setInteractiveLongClick(btnAirplane) { openAirplaneSettings() }

        setInteractiveClick(btnMobileData) { toggleMobileData(btnMobileData) }
        setInteractiveLongClick(btnMobileData) { openMobileDataPanel() }

        setInteractiveClick(btnWifi) { toggleWifi() }
        setInteractiveLongClick(btnWifi) { openWifiPanel() }

        setInteractiveClick(btnBluetooth) { toggleBluetooth() }
        setInteractiveLongClick(btnBluetooth) { openBluetoothSettings() }

        setInteractiveClick(mediaCard) { onMediaCardClicked() }
        setInteractiveClick(btnMediaPrev) { handleMediaAction { it.transportControls.skipToPrevious() } }
        setInteractiveClick(btnMediaPlayPause) {
            handleMediaAction { controller ->
                val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
                if (playing) {
                    controller.transportControls.pause()
                    btnMediaPlayPause.setImageResource(R.drawable.ic_cc_play)
                } else {
                    controller.transportControls.play()
                    btnMediaPlayPause.setImageResource(R.drawable.ic_cc_pause)
                }
            }
        }
        setInteractiveClick(btnMediaNext) { handleMediaAction { it.transportControls.skipToNext() } }

        setInteractiveClick(btnRotation) { toggleRotationLock() }
        setInteractiveClick(btnSilent) { toggleSilentMode() }
        setInteractiveLongClick(btnSilent) {
            launchIntent(Intent(Settings.ACTION_SOUND_SETTINGS), closeAfter = true)
        }
        setInteractiveClick(btnLocation) { toggleLocation() }
        setInteractiveLongClick(btnLocation) {
            launchIntent(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), closeAfter = true)
        }
        setInteractiveClick(btnCamera) { openCamera() }

        setInteractiveClick(pillDnd) { toggleDnd() }
        setInteractiveLongClick(pillDnd) {
            if (!launchIntent(Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS), closeAfter = true)) {
                launchIntent(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), closeAfter = true)
            }
        }
        setInteractiveClick(btnFlashlight) { toggleFlashlight() }
        setInteractiveClick(btnTimer) { openTimer() }

        setInteractiveClick(pillWifi) { toggleWifi() }
        setInteractiveLongClick(pillWifi) { openWifiPanel() }

        setInteractiveClick(pillBluetooth) { toggleBluetooth() }
        setInteractiveLongClick(pillBluetooth) { openBluetoothSettings() }

        setInteractiveClick(pillMobileData) { toggleMobileData(pillMobileData) }
        setInteractiveLongClick(pillMobileData) { openMobileDataPanel() }

        setInteractiveClick(pillHotspot) { openHotspot() }
        setInteractiveLongClick(pillHotspot) { openHotspot() }

        setInteractiveClick(btnCalculator) { openCalculator() }
        setInteractiveClick(btnCast) {
            if (!launchIntent(Intent(Settings.ACTION_CAST_SETTINGS), closeAfter = true)) {
                launchIntent(Intent(Settings.ACTION_DISPLAY_SETTINGS), closeAfter = true)
            }
        }
        setInteractiveClick(btnDisplay) {
            launchIntent(Intent(Settings.ACTION_DISPLAY_SETTINGS), closeAfter = true)
        }
        setInteractiveClick(btnSettings) {
            launchIntent(Intent(Settings.ACTION_SETTINGS), closeAfter = true)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPressScale(view: View) {
        view.setOnTouchListener { v, event ->
            if (pendingTileButton === v) return@setOnTouchListener false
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

    private fun setInteractiveClick(view: View, action: () -> Unit) {
        attachPressScale(view)
        view.setOnClickListener { v ->
            try {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            } catch (_: Throwable) {
            }
            action()
        }
    }

    private fun setInteractiveLongClick(view: View, action: () -> Unit) {
        view.setOnLongClickListener { v ->
            try {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            } catch (_: Throwable) {
            }
            action()
            true
        }
    }

    private fun registerStateReceiver() {
        if (stateReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(ACTION_WIFI_AP_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(ACTION_CONNECTIVITY_CHANGE)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(LocationManager.MODE_CHANGED_ACTION)
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            addAction(ACTION_VOLUME_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(
                context,
                stateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            stateReceiverRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun unregisterStateReceiver() {
        if (!stateReceiverRegistered) return
        try {
            context.unregisterReceiver(stateReceiver)
        } catch (_: Throwable) {
        }
        stateReceiverRegistered = false
    }

    private fun registerMediaSessionListener() {
        if (sessionListenerRegistered) return
        if (!MediaListenerService.isNotificationAccessGranted(context)) return
        val msm = mediaSessionManager ?: return
        try {
            msm.addOnActiveSessionsChangedListener(
                activeSessionsListener,
                mediaListenerComponent,
                uiHandler
            )
            sessionListenerRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun unregisterMediaSessionListener() {
        if (sessionListenerRegistered) {
            try {
                mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener)
            } catch (_: Throwable) {
            }
            sessionListenerRegistered = false
        }
        bindMediaController(null)
    }

    private fun bindMediaController(controller: MediaController?) {
        if (activeMediaController?.sessionToken == controller?.sessionToken) {
            activeMediaController = controller
            return
        }
        try {
            activeMediaController?.unregisterCallback(mediaControllerCallback)
        } catch (_: Throwable) {
        }
        activeMediaController = controller
        if (controller != null) {
            try {
                controller.registerCallback(mediaControllerCallback, uiHandler)
            } catch (_: Throwable) {
            }
        }
    }

    private fun startRefreshLoop() {
        uiHandler.removeCallbacks(refreshRunnable)
        uiHandler.postDelayed(refreshRunnable, REFRESH_INTERVAL_MS)
    }

    private fun stopRefreshLoop() {
        uiHandler.removeCallbacks(refreshRunnable)
    }

    private fun refreshAllStates() {
        refreshConnectivity()
        refreshMedia()
        refreshSystemToggles()
        refreshSliders()
        applyTileState(btnFlashlight, isTorchOn)
    }

    private fun refreshConnectivity() {
        val airplaneOn = isAirplaneModeOn()
        applyConnState(btnAirplane, airplaneOn, R.drawable.cc_conn_btn_airplane_on)
        applyMobileDataState(!airplaneOn && isMobileDataEnabled())
        applyWifiState(isWifiEnabled())
        applyBluetoothState(isBluetoothEnabled())
        applyHotspotState(isHotspotEnabled())
        statusHeader.refreshConnectivity()
    }

    private fun refreshMedia() {
        val hasAccess = MediaListenerService.isNotificationAccessGranted(context)
        if (!hasAccess) {
            bindMediaController(null)
            mediaArt.setImageDrawable(null)
            mediaTitle.text = "Çalan yok"
            mediaArtist.text = "Bildirim izni ver"
            mediaArtist.visibility = View.VISIBLE
            btnMediaPlayPause.setImageResource(R.drawable.ic_cc_play)
            return
        }
        val controller = MediaListenerService.getActiveController(context)
        bindMediaController(controller)
        updateMediaUi(controller)
    }

    private fun updateMediaUi(controller: MediaController?) {
        if (controller == null) {
            mediaArt.setImageDrawable(null)
            mediaTitle.text = "Çalan yok"
            mediaArtist.text = ""
            mediaArtist.visibility = View.GONE
            btnMediaPlayPause.setImageResource(R.drawable.ic_cc_play)
            return
        }
        val metadata = try {
            controller.metadata
        } catch (_: Throwable) {
            null
        }
        val art = try {
            metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        } catch (_: Throwable) {
            null
        }
        if (art != null) {
            mediaArt.setImageBitmap(art)
        } else {
            mediaArt.setImageDrawable(null)
        }
        val title = try {
            metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim()?.takeIf { it.isNotEmpty() }
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        } ?: "Çalan yok"
        val artist = try {
            metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.trim()?.takeIf { it.isNotEmpty() }
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.trim()?.takeIf { it.isNotEmpty() }
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        } ?: MediaListenerService.getAppLabel(context, controller.packageName)

        mediaTitle.text = title
        if (artist.isNotBlank()) {
            mediaArtist.text = artist
            mediaArtist.visibility = View.VISIBLE
        } else {
            mediaArtist.text = ""
            mediaArtist.visibility = View.GONE
        }

        val state = try {
            controller.playbackState?.state
        } catch (_: Throwable) {
            null
        }
        val playing = state == PlaybackState.STATE_PLAYING
        btnMediaPlayPause.setImageResource(if (playing) R.drawable.ic_cc_pause else R.drawable.ic_cc_play)
    }

    private fun refreshSystemToggles() {
        applyRotationState(isRotationLocked())
        val silentActive = isSilentOrVibrate()
        btnSilent.setImageResource(if (silentActive) R.drawable.ic_cc_silent else R.drawable.ic_cc_ringer)
        applyTileState(btnSilent, silentActive)
        applyDndState(isDndActive())
        applyTileState(btnLocation, isLocationEnabled())
    }

    private fun refreshSliders() {
        val now = SystemClock.uptimeMillis()
        if (!brightnessSlider.isDragging && now - lastBrightnessTouchUpMs >= SLIDER_SETTLE_MS) {
            val brightness = try {
                Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            } catch (_: Throwable) {
                128
            }
            if (brightness > maxBrightness) {
                maxBrightness = brightness
            }
            lastWrittenBrightness = brightness
            val linear = ((brightness - 1).coerceAtLeast(0)).toFloat() / (maxBrightness - 1).coerceAtLeast(1).toFloat()
            brightnessSlider.setProgress(sqrt(linear.coerceIn(0f, 1f)))
        }
        refreshVolumeSlider()
    }

    private fun refreshVolumeSlider() {
        val now = SystemClock.uptimeMillis()
        if (volumeSlider.isDragging || now - lastVolumeTouchUpMs < SLIDER_SETTLE_MS) return
        val am = audioManager ?: return
        try {
            val min = getMinMusicVolume(am)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(min + 1)
            val current = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(min, max)
            lastWrittenVolume = current
            volumeSlider.setProgress((current - min).toFloat() / (max - min).toFloat())
        } catch (_: Throwable) {
        }
    }

    private fun applyConnState(button: ImageButton, active: Boolean, @DrawableRes activeBgRes: Int) {
        button.setBackgroundResource(if (active) activeBgRes else R.drawable.cc_conn_btn_off)
        val tint = if (active) COLOR_ICON_CONN_ACTIVE else COLOR_ICON_CONN_INACTIVE
        ImageViewCompat.setImageTintList(button, ColorStateList.valueOf(tint))
    }

    private fun applyTileState(button: ImageButton, active: Boolean) {
        button.setBackgroundResource(if (active) R.drawable.cc_tile_on else R.drawable.cc_tile_off)
        val iconColor = if (active) COLOR_ICON_ACTIVE else COLOR_ICON_INACTIVE
        ImageViewCompat.setImageTintList(button, ColorStateList.valueOf(iconColor))
    }

    private fun applyRotationState(active: Boolean) {
        btnRotation.setBackgroundResource(if (active) R.drawable.cc_tile_on else R.drawable.cc_tile_off)
        val iconColor = if (active) COLOR_ACCENT_RED else COLOR_ICON_INACTIVE
        ImageViewCompat.setImageTintList(btnRotation, ColorStateList.valueOf(iconColor))
    }

    private fun applyPillState(
        container: View,
        icon: ImageView,
        title: TextView,
        subtitle: TextView,
        active: Boolean,
        activeIconColor: Int,
        subtitleText: String
    ) {
        container.setBackgroundResource(if (active) R.drawable.cc_pill_on else R.drawable.cc_pill_off)
        ImageViewCompat.setImageTintList(
            icon,
            ColorStateList.valueOf(if (active) activeIconColor else COLOR_ICON_INACTIVE)
        )
        title.setTextColor(if (active) COLOR_TEXT_ACTIVE else COLOR_TEXT_INACTIVE)
        subtitle.setTextColor(if (active) COLOR_SUBTEXT_ACTIVE else COLOR_SUBTEXT_INACTIVE)
        subtitle.text = subtitleText
    }

    private fun applyDndState(active: Boolean) {
        dndIconCircle.setBackgroundResource(
            if (active) R.drawable.cc_pill_icon_circle_on else R.drawable.cc_pill_icon_circle_off
        )
        applyPillState(
            pillDnd,
            dndIcon,
            dndTitle,
            dndSubtitle,
            active,
            COLOR_ICON_ACTIVE,
            if (active) LABEL_ON else LABEL_OFF
        )
    }

    private fun applyWifiState(active: Boolean) {
        applyConnState(btnWifi, active, R.drawable.cc_conn_btn_blue_on)
        val subtitle = if (active) getConnectedWifiSsid() ?: LABEL_ON else LABEL_OFF
        applyPillState(
            pillWifi,
            pillWifiIcon,
            pillWifiTitle,
            pillWifiSubtitle,
            active,
            COLOR_ACCENT_BLUE,
            subtitle
        )
    }

    private fun applyBluetoothState(active: Boolean) {
        applyConnState(btnBluetooth, active, R.drawable.cc_conn_btn_blue_on)
        val subtitle = if (active) getConnectedBluetoothDeviceName() ?: LABEL_ON else LABEL_OFF
        applyPillState(
            pillBluetooth,
            pillBluetoothIcon,
            pillBluetoothTitle,
            pillBluetoothSubtitle,
            active,
            COLOR_ACCENT_BLUE,
            subtitle
        )
    }

    private fun applyMobileDataState(active: Boolean) {
        applyConnState(btnMobileData, active, R.drawable.cc_conn_btn_cellular_on)
        applyPillState(
            pillMobileData,
            pillMobileDataIcon,
            pillMobileDataTitle,
            pillMobileDataSubtitle,
            active,
            COLOR_ACCENT_GREEN,
            if (active) LABEL_ON else LABEL_OFF
        )
    }

    private fun applyHotspotState(active: Boolean) {
        applyPillState(
            pillHotspot,
            hotspotIcon,
            hotspotTitle,
            hotspotSubtitle,
            active,
            COLOR_ACCENT_GREEN,
            if (active) LABEL_ON else LABEL_OFF
        )
    }

    @Suppress("DEPRECATION")
    private fun getConnectedWifiSsid(): String? {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return null
            val info = wm.connectionInfo ?: return null
            if (info.networkId == -1) return null
            val raw = info.ssid?.trim() ?: return null
            if (raw.isEmpty() || raw.equals("<unknown ssid>", ignoreCase = true) || raw == "0x") {
                return null
            }
            val cleaned = if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                raw.substring(1, raw.length - 1).trim()
            } else {
                raw
            }
            if (cleaned.isEmpty() || cleaned.equals("<unknown ssid>", ignoreCase = true)) {
                null
            } else {
                cleaned
            }
        } catch (_: Throwable) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun getConnectedBluetoothDeviceName(): String? {
        if (!hasBluetoothConnectPermission()) return null
        val adapter = getBluetoothAdapter()
        if (adapter != null) {
            try {
                val bonded = adapter.bondedDevices
                if (bonded != null) {
                    for (device in bonded) {
                        val connected = try {
                            val method = device.javaClass.getMethod("isConnected")
                            (method.invoke(device) as? Boolean) == true
                        } catch (_: Throwable) {
                            false
                        }
                        if (connected) {
                            val name = device.name?.trim()
                            if (!name.isNullOrEmpty()) return name
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return try {
            val devices = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: return null
            for (device in devices) {
                if (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                ) {
                    val name = device.productName?.toString()?.trim()
                    if (!name.isNullOrEmpty()) return name
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun isHotspotEnabled(): Boolean {
        val wm = try {
            context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        } catch (_: Throwable) {
            null
        } ?: return false
        return try {
            val method = wm.javaClass.getDeclaredMethod("isWifiApEnabled")
            method.isAccessible = true
            (method.invoke(wm) as? Boolean) == true
        } catch (_: Throwable) {
            try {
                val method = wm.javaClass.getMethod("getWifiApState")
                val state = method.invoke(wm) as? Int ?: return false
                state == 13 || state == 12
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun isAirplaneModeOn(): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        } catch (_: Throwable) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun isWifiEnabled(): Boolean {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val state = wm?.wifiState ?: WifiManager.WIFI_STATE_UNKNOWN
            state == WifiManager.WIFI_STATE_ENABLED || state == WifiManager.WIFI_STATE_ENABLING
        } catch (_: Throwable) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun toggleWifi() {
        val wm = try {
            context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        } catch (_: Throwable) {
            null
        } ?: return
        val next = !isWifiEnabled()
        val ok = try {
            wm.setWifiEnabled(next)
        } catch (_: Throwable) {
            false
        }
        if (ok) {
            applyWifiState(next)
        }
    }

    private fun openWifiPanel() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }
        if (!launchIntent(intent, closeAfter = true)) {
            launchIntent(Intent(Settings.ACTION_WIFI_SETTINGS), closeAfter = true)
        }
    }

    private fun isTileToggleBusy(): Boolean {
        return pendingTileButton != null || ShadeAccessibilityService.isTileToggleInProgress()
    }

    private fun clearPendingTileVisual() {
        uiHandler.removeCallbacks(delayedConnectivityRefresh)
        pendingTileButton = null
        resetTileButtonVisual(btnAirplane)
        resetTileButtonVisual(btnMobileData)
        resetTileButtonVisual(pillMobileData)
    }

    private fun resetTileButtonVisual(button: View) {
        button.animate().cancel()
        button.alpha = 1f
        button.scaleX = 1f
        button.scaleY = 1f
    }

    private fun toggleAirplaneMode() {
        toggleSystemTileOrFallback(
            ShadeAccessibilityService.Tile.AIRPLANE,
            btnAirplane
        ) {
            openAirplaneSettings()
        }
    }

    private fun toggleMobileData(targetView: View) {
        toggleSystemTileOrFallback(
            ShadeAccessibilityService.Tile.MOBILE_DATA,
            targetView
        ) {
            openMobileDataPanel()
        }
    }

    private fun toggleSystemTileOrFallback(
        tile: ShadeAccessibilityService.Tile,
        button: View,
        fallback: () -> Unit
    ) {
        if (isTileToggleBusy()) return
        if (ShadeAccessibilityService.instance == null) {
            fallback()
            return
        }
        pendingTileButton = button
        button.animate().cancel()
        button.animate()
            .alpha(TILE_BUSY_ALPHA)
            .scaleX(TILE_BUSY_SCALE)
            .scaleY(TILE_BUSY_SCALE)
            .setDuration(PRESS_ANIM_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
        ShadeAccessibilityService.toggleSystemTile(tile) { success ->
            if (pendingTileButton === button) {
                pendingTileButton = null
            }
            button.animate().cancel()
            button.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(PRESS_ANIM_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
            if (!isShowing || !isAttachedToWindow) return@toggleSystemTile
            refreshConnectivity()
            if (success) {
                uiHandler.removeCallbacks(delayedConnectivityRefresh)
                uiHandler.postDelayed(delayedConnectivityRefresh, TILE_POST_REFRESH_MS)
                uiHandler.postDelayed(delayedConnectivityRefresh, TILE_LATE_REFRESH_MS)
            } else {
                fallback()
            }
        }
    }

    private fun openAirplaneSettings() {
        if (!launchIntent(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS), closeAfter = true)) {
            launchIntent(Intent(Settings.ACTION_WIRELESS_SETTINGS), closeAfter = true)
        }
    }

    private fun openMobileDataPanel() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        } else {
            Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
        }
        if (!launchIntent(intent, closeAfter = true)) {
            if (!launchIntent(Intent(Settings.ACTION_DATA_ROAMING_SETTINGS), closeAfter = true)) {
                launchIntent(Intent(Settings.ACTION_WIRELESS_SETTINGS), closeAfter = true)
            }
        }
    }

    private fun isMobileDataEnabled(): Boolean {
        val subId = try {
            android.telephony.SubscriptionManager.getDefaultDataSubscriptionId()
        } catch (_: Throwable) {
            -1
        }
        if (subId >= 0) {
            val perSub = try {
                Settings.Global.getInt(context.contentResolver, "mobile_data$subId", -1)
            } catch (_: Throwable) {
                -1
            }
            if (perSub == 0 || perSub == 1) return perSub == 1
        }
        val keys = arrayOf("mobile_data", "mobile_data0", "mobile_data1")
        for (key in keys) {
            val state = try {
                Settings.Global.getInt(context.contentResolver, key, -1)
            } catch (_: Throwable) {
                -1
            }
            if (state == 1) return true
            if (state == 0 && key == "mobile_data") return false
        }
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val active = cm.activeNetwork ?: return false
            cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun getBluetoothAdapter(): BluetoothAdapter? {
        return try {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        } catch (_: Throwable) {
            null
        }
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun isBluetoothEnabled(): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        return try {
            val state = getBluetoothAdapter()?.state ?: BluetoothAdapter.STATE_OFF
            state == BluetoothAdapter.STATE_ON || state == BluetoothAdapter.STATE_TURNING_ON
        } catch (_: Throwable) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun toggleBluetooth() {
        val adapter = getBluetoothAdapter() ?: return
        if (!hasBluetoothConnectPermission()) return
        val currentlyOn = isBluetoothEnabled()
        val ok = try {
            if (currentlyOn) adapter.disable() else adapter.enable()
        } catch (_: Throwable) {
            false
        }
        if (ok) {
            applyBluetoothState(!currentlyOn)
        }
    }

    private fun openBluetoothSettings() {
        launchIntent(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), closeAfter = true)
    }

    private fun onMediaCardClicked() {
        if (!MediaListenerService.isNotificationAccessGranted(context)) {
            launchIntent(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), closeAfter = true)
            return
        }
        val controller = activeMediaController ?: MediaListenerService.getActiveController(context) ?: return
        val sessionActivity = try {
            controller.sessionActivity
        } catch (_: Throwable) {
            null
        }
        if (sessionActivity != null) {
            try {
                hideImmediate()
                sessionActivity.send()
                return
            } catch (_: Throwable) {
            }
        }
        val pkg = controller.packageName ?: return
        val launch = try {
            context.packageManager.getLaunchIntentForPackage(pkg)
        } catch (_: Throwable) {
            null
        } ?: return
        launchIntent(launch, closeAfter = true)
    }

    private fun handleMediaAction(action: (MediaController) -> Unit) {
        if (!MediaListenerService.isNotificationAccessGranted(context)) {
            launchIntent(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), closeAfter = true)
            return
        }
        val controller = activeMediaController ?: MediaListenerService.getActiveController(context) ?: return
        try {
            action(controller)
            uiHandler.postDelayed({
                if (isShowing) refreshMedia()
            }, 220L)
        } catch (_: Throwable) {
        }
    }

    private fun canWriteSettings(): Boolean {
        return try {
            Settings.System.canWrite(context)
        } catch (_: Throwable) {
            false
        }
    }

    private fun isRotationLocked(): Boolean {
        return try {
            Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun toggleRotationLock() {
        if (!canWriteSettings()) {
            openWriteSettingsPermission()
            return
        }
        val nextAutoRotate = if (isRotationLocked()) 1 else 0
        try {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.ACCELEROMETER_ROTATION,
                nextAutoRotate
            )
            applyRotationState(nextAutoRotate == 0)
        } catch (_: Throwable) {
        }
    }

    private fun isSilentOrVibrate(): Boolean {
        return try {
            val mode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
            mode != AudioManager.RINGER_MODE_NORMAL
        } catch (_: Throwable) {
            false
        }
    }

    private fun toggleSilentMode() {
        val am = audioManager ?: return
        val nextMode = try {
            if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                AudioManager.RINGER_MODE_VIBRATE
            } else {
                AudioManager.RINGER_MODE_NORMAL
            }
        } catch (_: Throwable) {
            return
        }
        try {
            am.ringerMode = nextMode
            refreshSystemToggles()
        } catch (_: SecurityException) {
            launchIntent(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), closeAfter = true)
        } catch (_: Throwable) {
        }
    }

    private fun isDndActive(): Boolean {
        return try {
            val nm = notificationManager ?: return false
            nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        } catch (_: Throwable) {
            false
        }
    }

    private fun toggleDnd() {
        val nm = notificationManager ?: return
        val granted = try {
            nm.isNotificationPolicyAccessGranted
        } catch (_: Throwable) {
            false
        }
        if (!granted) {
            launchIntent(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), closeAfter = true)
            return
        }
        val nextFilter = if (isDndActive()) {
            NotificationManager.INTERRUPTION_FILTER_ALL
        } else {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
        try {
            nm.setInterruptionFilter(nextFilter)
            applyDndState(nextFilter != NotificationManager.INTERRUPTION_FILTER_ALL)
        } catch (_: SecurityException) {
            launchIntent(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), closeAfter = true)
        } catch (_: Throwable) {
        }
    }

    private fun disableAutoBrightness() {
        try {
            val cr = context.contentResolver
            val mode = Settings.System.getInt(
                cr,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            if (mode != Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL) {
                Settings.System.putInt(
                    cr,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
            }
        } catch (_: Throwable) {
        }
    }

    private fun applyBrightness(progress: Float) {
        val cr = context.contentResolver
        try {
            Settings.System.putInt(
                cr,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            val target = (1f + progress * progress * (maxBrightness - 1)).roundToInt().coerceIn(1, maxBrightness)
            if (target != lastWrittenBrightness) {
                lastWrittenBrightness = target
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, target)
            }
        } catch (_: Throwable) {
        }
    }

    private fun resolveMaxBrightness(): Int {
        val sys = Resources.getSystem()
        val configMax = try {
            val id = sys.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
            if (id > 0) sys.getInteger(id) else 255
        } catch (_: Throwable) {
            255
        }
        return try {
            val cr = context.contentResolver
            val current = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS)
            val currentFloat = Settings.System.getFloat(cr, "screen_brightness_float")
            if (current <= 1 || currentFloat <= 0f) return configMax.coerceAtLeast(255)
            val scale = current / currentFloat
            val maxFloat = try {
                val id = sys.getIdentifier("config_screenBrightnessSettingMaximumFloat", "dimen", "android")
                if (id > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) sys.getFloat(id) else 1f
            } catch (_: Throwable) {
                1f
            }.coerceIn(0.1f, 1f)
            (scale * maxFloat).roundToInt().coerceAtLeast(255)
        } catch (_: Throwable) {
            configMax.coerceAtLeast(255)
        }
    }

    private fun getMinMusicVolume(am: AudioManager): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                am.getStreamMinVolume(AudioManager.STREAM_MUSIC)
            } else {
                0
            }
        } catch (_: Throwable) {
            0
        }
    }

    private fun applyVolume(progress: Float) {
        val am = audioManager ?: return
        try {
            val min = getMinMusicVolume(am)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(min + 1)
            val target = (min + progress * (max - min)).roundToInt().coerceIn(min, max)
            if (target != lastWrittenVolume) {
                lastWrittenVolume = target
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            }
        } catch (_: Throwable) {
        }
    }

    private fun findTorchCameraId(): String? {
        val cm = cameraManager ?: return null
        return try {
            var fallback: String? = null
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!hasFlash) continue
                if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                    return id
                }
                if (fallback == null) fallback = id
            }
            fallback
        } catch (_: Throwable) {
            null
        }
    }

    private fun registerTorchCallback() {
        if (torchCallbackRegistered) return
        val cm = cameraManager ?: return
        try {
            cm.registerTorchCallback(torchCallback, uiHandler)
            torchCallbackRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun unregisterTorchCallback() {
        if (!torchCallbackRegistered) return
        val cm = cameraManager ?: return
        try {
            cm.unregisterTorchCallback(torchCallback)
        } catch (_: Throwable) {
        }
        torchCallbackRegistered = false
    }

    private fun toggleFlashlight() {
        val cm = cameraManager ?: return
        val id = torchCameraId ?: findTorchCameraId()?.also { torchCameraId = it } ?: return
        val next = !isTorchOn
        try {
            cm.setTorchMode(id, next)
            isTorchOn = next
            applyTileState(btnFlashlight, isTorchOn)
        } catch (_: Throwable) {
        }
    }

    private fun openTimer() {
        val pm = context.packageManager
        val showTimers = Intent(AlarmClock.ACTION_SHOW_TIMERS)
        if (showTimers.resolveActivity(pm) != null && launchIntent(showTimers, closeAfter = true)) {
            return
        }
        val setTimer = Intent(AlarmClock.ACTION_SET_TIMER)
        if (setTimer.resolveActivity(pm) != null && launchIntent(setTimer, closeAfter = true)) {
            return
        }
        val clockPackages = arrayOf(
            "com.google.android.deskclock",
            "com.android.deskclock",
            "com.sec.android.app.clockpackage",
            "com.oneplus.deskclock",
            "com.miui.clock",
            "com.coloros.alarmclock"
        )
        for (pkg in clockPackages) {
            val intent = try {
                pm.getLaunchIntentForPackage(pkg)
            } catch (_: Throwable) {
                null
            } ?: continue
            if (launchIntent(intent, closeAfter = true)) return
        }
    }

    private fun openCalculator() {
        val selector = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)
        if (launchIntent(selector, closeAfter = true)) return
        val pm = context.packageManager
        val calcPackages = arrayOf(
            "com.google.android.calculator",
            "com.android.calculator2",
            "com.sec.android.app.popupcalculator",
            "com.miui.calculator",
            "com.oneplus.calculator",
            "com.coloros.calculator",
            "com.asus.calculator",
            "com.huawei.calculator"
        )
        for (pkg in calcPackages) {
            val intent = try {
                pm.getLaunchIntentForPackage(pkg)
            } catch (_: Throwable) {
                null
            } ?: continue
            if (launchIntent(intent, closeAfter = true)) return
        }
    }

    private fun openCamera() {
        if (!launchIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), closeAfter = true)) {
            launchIntent(Intent(MediaStore.ACTION_IMAGE_CAPTURE), closeAfter = true)
        }
    }

    @Suppress("DEPRECATION")
    private fun isLocationEnabled(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && locationManager != null) {
                locationManager.isLocationEnabled
            } else {
                Settings.Secure.getInt(
                    context.contentResolver,
                    Settings.Secure.LOCATION_MODE,
                    Settings.Secure.LOCATION_MODE_OFF
                ) != Settings.Secure.LOCATION_MODE_OFF
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun toggleLocation() {
        val hasPerm = try {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_SECURE_SETTINGS
            ) == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
        if (!hasPerm) {
            launchIntent(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), closeAfter = true)
            return
        }
        val currentlyOn = isLocationEnabled()
        val nextMode = if (currentlyOn) {
            Settings.Secure.LOCATION_MODE_OFF
        } else {
            Settings.Secure.LOCATION_MODE_HIGH_ACCURACY
        }
        val written = try {
            Settings.Secure.putInt(
                context.contentResolver,
                Settings.Secure.LOCATION_MODE,
                nextMode
            )
        } catch (_: Throwable) {
            false
        }
        if (written) {
            applyTileState(btnLocation, !currentlyOn)
            uiHandler.postDelayed({
                if (isShowing) applyTileState(btnLocation, isLocationEnabled())
            }, 300L)
        } else {
            launchIntent(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), closeAfter = true)
        }
    }

    private fun openHotspot() {
        val intents = arrayOf(
            Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
            Intent().setClassName("com.android.settings", "com.android.settings.Settings\$TetherSettingsActivity"),
            Intent("android.settings.TETHER_SETTINGS"),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            if (launchIntent(intent, closeAfter = true)) return
        }
    }

    private fun openWriteSettingsPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )
        launchIntent(intent, closeAfter = true)
    }

    private fun launchIntent(intent: Intent, closeAfter: Boolean = true): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val shouldClose = closeAfter || closeOnExternalActivity
            val canResolve = try {
                intent.resolveActivity(context.packageManager) != null
            } catch (_: Throwable) {
                false
            }
            if (shouldClose && canResolve) {
                hideImmediate()
            }
            context.startActivity(intent)
            if (shouldClose && !canResolve) {
                hideImmediate()
            }
            true
        } catch (_: Throwable) {
            false
        }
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

    companion object {
        private const val SHOW_DURATION_MS = 240L
        private const val HIDE_DURATION_MS = 190L
        private const val REFRESH_INTERVAL_MS = 1000L
        private const val SLIDER_SETTLE_MS = 500L
        private const val PRESS_SCALE = 0.92f
        private const val PRESS_ANIM_MS = 120L
        private const val TILE_BUSY_ALPHA = 0.6f
        private const val TILE_BUSY_SCALE = 0.95f
        private const val TILE_POST_REFRESH_MS = 250L
        private const val TILE_LATE_REFRESH_MS = 650L
        private const val CLOSE_DRAG_RATIO = 0.30f
        private const val ACTION_CONNECTIVITY_CHANGE = "android.net.conn.CONNECTIVITY_CHANGE"
        private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        private const val ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        private const val LABEL_ON = "Açık"
        private const val LABEL_OFF = "Kapalı"
        private const val COLOR_ICON_ACTIVE = 0xFF111111.toInt()
        private const val COLOR_ICON_INACTIVE = 0xFFFFFFFF.toInt()
        private const val COLOR_ICON_CONN_ACTIVE = 0xFFFFFFFF.toInt()
        private const val COLOR_ICON_CONN_INACTIVE = 0xFFFFFFFF.toInt()
        private const val COLOR_TEXT_ACTIVE = 0xFF111111.toInt()
        private const val COLOR_TEXT_INACTIVE = 0xFFFFFFFF.toInt()
        private const val COLOR_SUBTEXT_ACTIVE = 0xFF636366.toInt()
        private const val COLOR_SUBTEXT_INACTIVE = 0xB3FFFFFF.toInt()
        private const val COLOR_ACCENT_BLUE = 0xFF0A84FF.toInt()
        private const val COLOR_ACCENT_GREEN = 0xFF30D158.toInt()
        private const val COLOR_ACCENT_RED = 0xFFFF3B30.toInt()
        private const val COLOR_SCRIM_WITH_BACKDROP = 0xB3000000.toInt()
        private const val COLOR_SCRIM_SOLID = 0xF00B0B0E.toInt()
    }
}

class VerticalSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onInteractionStart: (() -> Boolean)? = null
    var onProgressChanged: ((Float) -> Unit)? = null
    var onInteractionEnd: (() -> Unit)? = null
    var isDragging: Boolean = false
        private set

    private var progress = 0.5f
    private var iconDrawable: Drawable? = null
    private var lastTouchY = 0f
    private var edgeHapticSent = false

    private val density = resources.displayMetrics.density
    private val cornerRadius = 32f * density
    private val iconSize = (24f * density).roundToInt()
    private val iconBottomMargin = (18f * density).roundToInt()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x26FFFFFF
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF5FFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val boundsRect = RectF()
    private val strokeRect = RectF()
    private val clipPath = Path()
    private var resolvedCornerRadius = cornerRadius

    fun setIcon(@DrawableRes resId: Int) {
        iconDrawable = try {
            ContextCompat.getDrawable(context, resId)?.mutate()
        } catch (_: Throwable) {
            null
        }
        invalidate()
    }

    fun setProgress(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        if (abs(clamped - progress) > 0.001f) {
            progress = clamped
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        boundsRect.set(0f, 0f, w.toFloat(), h.toFloat())
        val halfStroke = strokePaint.strokeWidth * 0.5f
        strokeRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
        resolvedCornerRadius = minOf(cornerRadius, minOf(w, h) * 0.5f)
        clipPath.reset()
        clipPath.addRoundRect(boundsRect, resolvedCornerRadius, resolvedCornerRadius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val saveCount = canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        val fillTop = height * (1f - progress)
        canvas.drawRect(0f, fillTop, width.toFloat(), height.toFloat(), fillPaint)

        iconDrawable?.let { drawable ->
            val left = (width - iconSize) / 2
            val bottom = height - iconBottomMargin
            val top = bottom - iconSize
            drawable.setBounds(left, top, left + iconSize, bottom)
            if (fillTop > top) {
                val topSave = canvas.save()
                canvas.clipRect(0f, 0f, width.toFloat(), fillTop)
                DrawableCompat.setTint(drawable, 0xFFFFFFFF.toInt())
                drawable.draw(canvas)
                canvas.restoreToCount(topSave)
            }
            if (fillTop < bottom) {
                val bottomSave = canvas.save()
                canvas.clipRect(0f, fillTop, width.toFloat(), height.toFloat())
                DrawableCompat.setTint(drawable, 0xFF111111.toInt())
                drawable.draw(canvas)
                canvas.restoreToCount(bottomSave)
            }
        }
        canvas.restoreToCount(saveCount)
        canvas.drawRoundRect(strokeRect, resolvedCornerRadius, resolvedCornerRadius, strokePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val allowed = onInteractionStart?.invoke() ?: true
                if (!allowed) {
                    isDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                isDragging = true
                lastTouchY = event.y
                edgeHapticSent = false
                try {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                } catch (_: Throwable) {
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDragging || height <= 0) return true
                val dy = lastTouchY - event.y
                lastTouchY = event.y
                val next = (progress + dy / height.toFloat()).coerceIn(0f, 1f)
                if ((next == 0f || next == 1f) && !edgeHapticSent && next != progress) {
                    edgeHapticSent = true
                    try {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    } catch (_: Throwable) {
                    }
                } else if (next > 0.02f && next < 0.98f) {
                    edgeHapticSent = false
                }
                if (next != progress) {
                    progress = next
                    invalidate()
                    onProgressChanged?.invoke(next)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (isDragging) {
                    isDragging = false
                    onInteractionEnd?.invoke()
                    performClick()
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    isDragging = false
                    onInteractionEnd?.invoke()
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
