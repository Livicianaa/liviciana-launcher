package me.liviciana.launcher

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import kotlin.math.abs
import kotlin.math.roundToInt

class ControlCenterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var onClosed: (() -> Unit)? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val swipeCloseThreshold = dp(56).toFloat()
    private val slideOffset = dp(64).toFloat()

    private val scrim: View
    private val content: View

    private val btnAirplane: ImageButton
    private val btnMobileData: ImageButton
    private val btnWifi: ImageButton
    private val btnBluetooth: ImageButton

    private val mediaCard: View
    private val mediaTitle: TextView
    private val mediaApp: TextView
    private val btnMediaPrev: ImageButton
    private val btnMediaPlayPause: ImageButton
    private val btnMediaNext: ImageButton

    private val btnRotation: ImageButton
    private val btnSilent: ImageButton
    private val btnDnd: ImageButton

    private val brightnessSlider: VerticalSliderView
    private val volumeSlider: VerticalSliderView

    private val btnFlashlight: ImageButton
    private val btnTimer: ImageButton
    private val btnNotes: ImageButton
    private val btnCamera: ImageButton

    private val btnCast: ImageButton
    private val btnCalculator: ImageButton
    private val btnScreenTimeout: ImageButton
    private val btnSettings: ImageButton

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    private var isShowing = false
    private var torchCameraId: String? = null
    private var isTorchOn = false
    private var torchCallbackRegistered = false
    private var lastWrittenBrightness = -1
    private var lastWrittenVolume = -1
    private var previousTimeoutMs = DEFAULT_SCREEN_TIMEOUT_MS
    private var resolvedNotesIntent: Intent? = null

    private var swipeDownX = 0f
    private var swipeDownY = 0f
    private var swipingUp = false
    private var velocityTracker: VelocityTracker? = null

    init {
        LayoutInflater.from(context).inflate(R.layout.view_control_center, this, true)

        scrim = findViewById(R.id.ccScrim)
        content = findViewById(R.id.ccContent)

        btnAirplane = findViewById(R.id.ccAirplane)
        btnMobileData = findViewById(R.id.ccMobileData)
        btnWifi = findViewById(R.id.ccWifi)
        btnBluetooth = findViewById(R.id.ccBluetooth)

        mediaCard = findViewById(R.id.ccMediaCard)
        mediaTitle = findViewById(R.id.ccMediaTitle)
        mediaApp = findViewById(R.id.ccMediaApp)
        btnMediaPrev = findViewById(R.id.ccMediaPrev)
        btnMediaPlayPause = findViewById(R.id.ccMediaPlayPause)
        btnMediaNext = findViewById(R.id.ccMediaNext)

        btnRotation = findViewById(R.id.ccRotation)
        btnSilent = findViewById(R.id.ccSilent)
        btnDnd = findViewById(R.id.ccDnd)

        brightnessSlider = findViewById(R.id.ccBrightnessSlider)
        volumeSlider = findViewById(R.id.ccVolumeSlider)

        btnFlashlight = findViewById(R.id.ccFlashlight)
        btnTimer = findViewById(R.id.ccTimer)
        btnNotes = findViewById(R.id.ccNotes)
        btnCamera = findViewById(R.id.ccCamera)

        btnCast = findViewById(R.id.ccCast)
        btnCalculator = findViewById(R.id.ccCalculator)
        btnScreenTimeout = findViewById(R.id.ccScreenTimeout)
        btnSettings = findViewById(R.id.ccSettings)

        visibility = View.GONE
        isFocusable = true
        isFocusableInTouchMode = true

        applyFonts()
        setupInsets()
        setupSliders()
        setupClicks()
        torchCameraId = findTorchCameraId()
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
        if (isShowing) {
            refreshAllStates()
            return
        }
        isShowing = true
        visibility = View.VISIBLE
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

        registerTorchCallback()
        refreshAllStates()
        startRefreshLoop()
    }

    fun hide() {
        if (!isShowing) return
        isShowing = false
        stopRefreshLoop()
        unregisterTorchCallback()

        scrim.animate().cancel()
        content.animate().cancel()

        scrim.animate()
            .alpha(0f)
            .setDuration(HIDE_DURATION_MS)
            .start()

        content.animate()
            .alpha(0f)
            .translationY(-slideOffset)
            .setDuration(HIDE_DURATION_MS)
            .setInterpolator(DecelerateInterpolator(1.5f))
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isShowing && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) {
                hide()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isShowing) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeDownX = ev.x
                swipeDownY = ev.y
                swipingUp = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.x - swipeDownX
                val dy = ev.y - swipeDownY
                if (dy < -touchSlop && abs(dy) > abs(dx)) {
                    swipingUp = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swipingUp = false
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isShowing) return false
        if (!swipingUp) return super.onTouchEvent(ev)
        velocityTracker?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = (ev.y - swipeDownY).coerceAtMost(0f)
                content.translationY = dy
                scrim.alpha = (1f - abs(dy) / dp(240).toFloat()).coerceIn(0.2f, 1f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dy = ev.y - swipeDownY
                velocityTracker?.computeCurrentVelocity(1000)
                val vy = velocityTracker?.yVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null
                swipingUp = false
                if (ev.actionMasked == MotionEvent.ACTION_UP &&
                    (dy < -swipeCloseThreshold || vy < -dp(600))
                ) {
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
        stopRefreshLoop()
        unregisterTorchCallback()
        velocityTracker?.recycle()
        velocityTracker = null
        scrim.animate().cancel()
        content.animate().cancel()
        super.onDetachedFromWindow()
    }

    private fun snapBack() {
        scrim.animate().cancel()
        content.animate().cancel()
        scrim.animate().alpha(1f).setDuration(160L).start()
        content.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(160L)
            .setInterpolator(DecelerateInterpolator(2f))
            .start()
    }

    private fun applyFonts() {
        val titleFont = try {
            ResourcesCompat.getFont(context, R.font.fredoka)
        } catch (_: Exception) {
            null
        } ?: Typeface.DEFAULT_BOLD
        val bodyFont = try {
            ResourcesCompat.getFont(context, R.font.inter)
        } catch (_: Exception) {
            null
        } ?: Typeface.DEFAULT
        mediaTitle.typeface = titleFont
        mediaApp.typeface = bodyFont
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            content.setPadding(
                dp(18),
                sys.top + dp(20),
                dp(18),
                sys.bottom + dp(20)
            )
            insets
        }
    }

    private fun setupSliders() {
        brightnessSlider.setIcon(R.drawable.ic_cc_brightness)
        brightnessSlider.onInteractionStart = {
            if (!Settings.System.canWrite(context)) {
                openWriteSettingsPermission()
                false
            } else {
                true
            }
        }
        brightnessSlider.onProgressChanged = { progress ->
            if (Settings.System.canWrite(context)) {
                applyBrightness(progress)
            }
        }

        volumeSlider.setIcon(R.drawable.ic_cc_volume)
        volumeSlider.onProgressChanged = { progress ->
            applyVolume(progress)
        }
    }

    private fun setupClicks() {
        scrim.setOnClickListener { hide() }

        btnAirplane.setOnClickListener {
            launchIntent(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS), closeAfter = false)
        }

        btnMobileData.setOnClickListener {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            } else {
                Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
            }
            launchIntent(intent, closeAfter = false)
        }

        btnWifi.setOnClickListener {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_WIFI)
            } else {
                Intent(Settings.ACTION_WIFI_SETTINGS)
            }
            launchIntent(intent, closeAfter = false)
        }

        btnBluetooth.setOnClickListener { toggleBluetooth() }

        mediaCard.setOnClickListener { onMediaCardClicked() }
        btnMediaPrev.setOnClickListener { handleMediaAction { it.transportControls.skipToPrevious() } }
        btnMediaPlayPause.setOnClickListener {
            handleMediaAction { controller ->
                if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
                    controller.transportControls.pause()
                } else {
                    controller.transportControls.play()
                }
            }
        }
        btnMediaNext.setOnClickListener { handleMediaAction { it.transportControls.skipToNext() } }

        btnRotation.setOnClickListener { toggleRotationLock() }
        btnSilent.setOnClickListener { toggleSilentMode() }
        btnDnd.setOnClickListener { toggleDnd() }

        btnFlashlight.setOnClickListener { toggleFlashlight() }
        btnTimer.setOnClickListener { openTimer() }
        btnNotes.setOnClickListener { openNotes() }
        btnCamera.setOnClickListener { openCamera() }

        btnCast.setOnClickListener {
            if (!launchIntent(Intent(Settings.ACTION_CAST_SETTINGS), closeAfter = true)) {
                launchIntent(Intent(Settings.ACTION_DISPLAY_SETTINGS), closeAfter = true)
            }
        }
        btnCalculator.setOnClickListener { openCalculator() }
        btnScreenTimeout.setOnClickListener { toggleScreenTimeout() }
        btnScreenTimeout.setOnLongClickListener {
            launchIntent(Intent(Settings.ACTION_DISPLAY_SETTINGS), closeAfter = true)
            true
        }
        btnSettings.setOnClickListener {
            launchIntent(Intent(Settings.ACTION_SETTINGS), closeAfter = true)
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
        refreshNotesVisibility()
    }

    private fun refreshConnectivity() {
        val airplaneOn = isAirplaneModeOn()
        applyTileState(btnAirplane, airplaneOn, isConnButton = true)
        applyTileState(btnMobileData, !airplaneOn && isMobileDataEnabled(), isConnButton = true)
        applyTileState(btnWifi, isWifiEnabled(), isConnButton = true)
        applyTileState(btnBluetooth, isBluetoothEnabled(), isConnButton = true)
    }

    private fun refreshMedia() {
        val hasAccess = MediaListenerService.isNotificationAccessGranted(context)
        if (!hasAccess) {
            mediaTitle.text = "Çalan yok"
            mediaApp.text = "Bildirim izni ver"
            btnMediaPlayPause.setImageResource(R.drawable.ic_cc_play)
            return
        }
        val controller = MediaListenerService.getActiveController(context)
        if (controller == null) {
            mediaTitle.text = "Çalan yok"
            mediaApp.text = "Medya"
            btnMediaPlayPause.setImageResource(R.drawable.ic_cc_play)
            return
        }
        val title = controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?.takeIf { it.isNotBlank() }
            ?: controller.metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?.takeIf { it.isNotBlank() }
            ?: "Çalan yok"
        mediaTitle.text = title
        mediaApp.text = MediaListenerService.getAppLabel(context, controller.packageName)
        val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
        btnMediaPlayPause.setImageResource(if (playing) R.drawable.ic_cc_pause else R.drawable.ic_cc_play)
    }

    private fun refreshSystemToggles() {
        val rotationLocked = isRotationLocked()
        applyTileState(btnRotation, rotationLocked)

        val silentActive = isSilentOrVibrate()
        btnSilent.setImageResource(if (silentActive) R.drawable.ic_cc_silent else R.drawable.ic_cc_ringer)
        applyTileState(btnSilent, silentActive)

        applyTileState(btnDnd, isDndActive())
        applyTileState(btnScreenTimeout, isScreenTimeoutExtended())
    }

    private fun refreshSliders() {
        if (!brightnessSlider.isDragging) {
            val brightness = try {
                Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            } catch (_: Exception) {
                128
            }
            lastWrittenBrightness = brightness
            brightnessSlider.setProgress((brightness.coerceIn(0, 255)) / 255f)
        }
        if (!volumeSlider.isDragging) {
            val am = audioManager
            if (am != null) {
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val current = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
                lastWrittenVolume = current
                volumeSlider.setProgress(current.toFloat() / max.toFloat())
            }
        }
    }

    private fun refreshNotesVisibility() {
        resolvedNotesIntent = resolveNotesIntent()
        btnNotes.visibility = if (resolvedNotesIntent != null) View.VISIBLE else View.GONE
    }

    private fun applyTileState(button: ImageButton, active: Boolean, isConnButton: Boolean = false) {
        val bgRes = when {
            isConnButton && active -> R.drawable.cc_conn_btn_on
            isConnButton -> R.drawable.cc_conn_btn_off
            active -> R.drawable.cc_tile_on
            else -> R.drawable.cc_tile_off
        }
        button.setBackgroundResource(bgRes)
        val iconColor = if (active) COLOR_ICON_ACTIVE else COLOR_ICON_INACTIVE
        ImageViewCompat.setImageTintList(button, ColorStateList.valueOf(iconColor))
    }

    private fun isAirplaneModeOn(): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        } catch (_: Exception) {
            false
        }
    }

    private fun isWifiEnabled(): Boolean {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.isWifiEnabled == true
        } catch (_: Exception) {
            false
        }
    }

    private fun isMobileDataEnabled(): Boolean {
        val globalState = try {
            Settings.Global.getInt(context.contentResolver, "mobile_data", -1)
        } catch (_: Exception) {
            -1
        }
        if (globalState == 1) return true
        if (globalState == 0) return false
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val active = cm.activeNetwork ?: return false
            cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun getBluetoothAdapter(): BluetoothAdapter? {
        return (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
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
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun toggleBluetooth() {
        val adapter = getBluetoothAdapter()
        if (adapter == null || !hasBluetoothConnectPermission()) {
            launchIntent(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), closeAfter = false)
            return
        }
        val currentlyOn = isBluetoothEnabled()
        val switched = try {
            if (currentlyOn) adapter.disable() else adapter.enable()
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
        if (switched) {
            applyTileState(btnBluetooth, !currentlyOn, isConnButton = true)
            uiHandler.postDelayed({
                if (isShowing) refreshConnectivity()
            }, 400L)
        } else {
            launchIntent(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), closeAfter = false)
        }
    }

    private fun onMediaCardClicked() {
        if (!MediaListenerService.isNotificationAccessGranted(context)) {
            launchIntent(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), closeAfter = false)
            return
        }
        val controller = MediaListenerService.getActiveController(context) ?: return
        val sessionActivity = controller.sessionActivity
        if (sessionActivity != null) {
            try {
                sessionActivity.send()
                hide()
                return
            } catch (_: Exception) {
            }
        }
        val pkg = controller.packageName ?: return
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
        launchIntent(launch, closeAfter = true)
    }

    private fun handleMediaAction(action: (android.media.session.MediaController) -> Unit) {
        if (!MediaListenerService.isNotificationAccessGranted(context)) {
            launchIntent(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), closeAfter = false)
            return
        }
        val controller = MediaListenerService.getActiveController(context) ?: return
        try {
            action(controller)
            uiHandler.postDelayed({
                if (isShowing) refreshMedia()
            }, 220L)
        } catch (_: Exception) {
        }
    }

    private fun isRotationLocked(): Boolean {
        return try {
            Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 0
        } catch (_: Exception) {
            false
        }
    }

    private fun toggleRotationLock() {
        if (!Settings.System.canWrite(context)) {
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
            applyTileState(btnRotation, nextAutoRotate == 0)
        } catch (_: Exception) {
        }
    }

    private fun isSilentOrVibrate(): Boolean {
        val mode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        return mode != AudioManager.RINGER_MODE_NORMAL
    }

    private fun toggleSilentMode() {
        val am = audioManager ?: return
        val nextMode = if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
            AudioManager.RINGER_MODE_VIBRATE
        } else {
            AudioManager.RINGER_MODE_NORMAL
        }
        try {
            am.ringerMode = nextMode
            refreshSystemToggles()
        } catch (_: SecurityException) {
            launchIntent(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), closeAfter = false)
        } catch (_: Exception) {
        }
    }

    private fun isDndActive(): Boolean {
        val nm = notificationManager ?: return false
        return nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    }

    private fun toggleDnd() {
        val nm = notificationManager ?: return
        if (!nm.isNotificationPolicyAccessGranted) {
            launchIntent(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), closeAfter = false)
            return
        }
        val nextFilter = if (isDndActive()) {
            NotificationManager.INTERRUPTION_FILTER_ALL
        } else {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
        try {
            nm.setInterruptionFilter(nextFilter)
            applyTileState(btnDnd, nextFilter != NotificationManager.INTERRUPTION_FILTER_ALL)
        } catch (_: SecurityException) {
            launchIntent(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), closeAfter = false)
        } catch (_: Exception) {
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
            val target = (progress * 255f).roundToInt().coerceIn(0, 255)
            if (target != lastWrittenBrightness) {
                lastWrittenBrightness = target
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, target)
            }
        } catch (_: Exception) {
        }
    }

    private fun applyVolume(progress: Float) {
        val am = audioManager ?: return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = (progress * max).roundToInt().coerceIn(0, max)
        if (target != lastWrittenVolume) {
            lastWrittenVolume = target
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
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
        } catch (_: Exception) {
            null
        }
    }

    private fun registerTorchCallback() {
        if (torchCallbackRegistered) return
        val cm = cameraManager ?: return
        try {
            cm.registerTorchCallback(torchCallback, uiHandler)
            torchCallbackRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterTorchCallback() {
        if (!torchCallbackRegistered) return
        val cm = cameraManager ?: return
        try {
            cm.unregisterTorchCallback(torchCallback)
        } catch (_: Exception) {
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
        } catch (_: Exception) {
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
            val intent = pm.getLaunchIntentForPackage(pkg) ?: continue
            if (launchIntent(intent, closeAfter = true)) return
        }
    }

    private fun resolveNotesIntent(): Intent? {
        val pm = context.packageManager
        val notePackages = arrayOf(
            "com.google.android.keep",
            "com.samsung.android.app.notes",
            "com.miui.notes",
            "com.coloros.note",
            "com.oneplus.note",
            "com.microsoft.office.onenote",
            "md.obsidian",
            "com.automattic.simplenote",
            "com.standardnotes",
            "com.evernote",
            "notion.id"
        )
        for (pkg in notePackages) {
            val intent = pm.getLaunchIntentForPackage(pkg)
            if (intent != null) return intent
        }
        val noteActions = arrayOf(
            "com.google.android.gms.actions.CREATE_NOTE",
            "android.intent.action.CREATE_NOTE"
        )
        for (action in noteActions) {
            val intent = Intent(action)
            if (intent.resolveActivity(pm) != null) return intent
        }
        return null
    }

    private fun openNotes() {
        val intent = resolvedNotesIntent ?: resolveNotesIntent() ?: return
        launchIntent(Intent(intent), closeAfter = true)
    }

    private fun openCamera() {
        if (!launchIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), closeAfter = true)) {
            launchIntent(Intent(MediaStore.ACTION_IMAGE_CAPTURE), closeAfter = true)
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
            val intent = pm.getLaunchIntentForPackage(pkg) ?: continue
            if (launchIntent(intent, closeAfter = true)) return
        }
    }

    private fun isScreenTimeoutExtended(): Boolean {
        val timeout = try {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_OFF_TIMEOUT,
                DEFAULT_SCREEN_TIMEOUT_MS
            )
        } catch (_: Exception) {
            DEFAULT_SCREEN_TIMEOUT_MS
        }
        return timeout >= EXTENDED_TIMEOUT_THRESHOLD_MS
    }

    private fun toggleScreenTimeout() {
        if (!Settings.System.canWrite(context)) {
            openWriteSettingsPermission()
            return
        }
        val cr = context.contentResolver
        val current = try {
            Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, DEFAULT_SCREEN_TIMEOUT_MS)
        } catch (_: Exception) {
            DEFAULT_SCREEN_TIMEOUT_MS
        }
        val target = if (current >= EXTENDED_TIMEOUT_THRESHOLD_MS) {
            previousTimeoutMs.coerceAtMost(120_000)
        } else {
            if (current in 15_000..120_000) previousTimeoutMs = current
            EXTENDED_SCREEN_TIMEOUT_MS
        }
        try {
            Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, target)
            applyTileState(btnScreenTimeout, target >= EXTENDED_TIMEOUT_THRESHOLD_MS)
        } catch (_: Exception) {
        }
    }

    private fun openWriteSettingsPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )
        launchIntent(intent, closeAfter = false)
    }

    private fun launchIntent(intent: Intent, closeAfter: Boolean): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            if (closeAfter) hide()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val SHOW_DURATION_MS = 240L
        private const val HIDE_DURATION_MS = 180L
        private const val REFRESH_INTERVAL_MS = 1000L
        private const val DEFAULT_SCREEN_TIMEOUT_MS = 60_000
        private const val EXTENDED_TIMEOUT_THRESHOLD_MS = 300_000
        private const val EXTENDED_SCREEN_TIMEOUT_MS = 600_000
        private const val COLOR_ICON_ACTIVE = 0xFF111111.toInt()
        private const val COLOR_ICON_INACTIVE = 0xFFFFFFFF.toInt()
    }
}

class VerticalSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onInteractionStart: (() -> Boolean)? = null
    var onProgressChanged: ((Float) -> Unit)? = null
    var isDragging: Boolean = false
        private set

    private var progress = 0.5f
    private var iconDrawable: Drawable? = null

    private val density = resources.displayMetrics.density
    private val cornerRadius = 28f * density
    private val iconSize = (24f * density).roundToInt()
    private val iconBottomMargin = (18f * density).roundToInt()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x59202020
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF2FFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val boundsRect = RectF()
    private val clipPath = Path()

    fun setIcon(@DrawableRes resId: Int) {
        iconDrawable = ContextCompat.getDrawable(context, resId)?.mutate()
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
        clipPath.reset()
        clipPath.addRoundRect(boundsRect, cornerRadius, cornerRadius, Path.Direction.CW)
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
            val iconCenterY = (top + bottom) / 2f
            val tint = if (fillTop <= iconCenterY) 0xFF111111.toInt() else 0xFFFFFFFF.toInt()
            DrawableCompat.setTint(drawable, tint)
            drawable.setBounds(left, top, left + iconSize, bottom)
            drawable.draw(canvas)
        }
        canvas.restoreToCount(saveCount)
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
                updateFromTouchY(event.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return true
                updateFromTouchY(event.y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (isDragging) {
                    updateFromTouchY(event.y)
                    isDragging = false
                    performClick()
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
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

    private fun updateFromTouchY(y: Float) {
        if (height <= 0) return
        val next = (1f - y / height.toFloat()).coerceIn(0f, 1f)
        progress = next
        invalidate()
        onProgressChanged?.invoke(next)
    }
}
