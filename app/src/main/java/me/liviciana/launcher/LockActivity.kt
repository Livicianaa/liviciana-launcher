package me.liviciana.launcher

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.media.MediaPlayer
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import me.liviciana.launcher.databinding.ActivityLockBinding
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

class LockActivity : AppCompatActivity(), TextureView.SurfaceTextureListener {

    private lateinit var binding: ActivityLockBinding
    private lateinit var ioExecutor: ExecutorService

    private val trLocale = Locale("tr", "TR")
    private val clockFormat = SimpleDateFormat("HH:mm", trLocale)
    private val dateFormat = SimpleDateFormat("EEEE, d MMMM", trLocale)

    private var mediaPlayer: MediaPlayer? = null
    private var videoSurface: Surface? = null
    private var videoWidth = 0
    private var videoHeight = 0
    private var isActivityResumed = false
    private var triedFallbackDefault = false
    private var defaultAssetCopying = false
    private var receiversRegistered = false

    private var lastBatteryPercent = -1
    private var touchSlop = 0
    private var downX = 0f
    private var downY = 0f
    private var isDragging = false
    private var isUnlocking = false
    private var awaitingSecureKeyguard = false
    private var velocityTracker: VelocityTracker? = null

    private val unlockFallbackRunnable = Runnable { finishUnlockImmediate() }

    private val lockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_DATE_CHANGED -> updateClockAndDate()
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    if (level >= 0 && scale > 0) {
                        lastBatteryPercent = (level * 100) / scale
                    }
                    updateBattery()
                }
                Intent.ACTION_SCREEN_ON -> {
                    updateClockAndDate()
                    updateBattery()
                    if (isActivityResumed && mediaPlayer == null) {
                        ensureVideoSurface()
                        startVideo()
                    }
                }
                Intent.ACTION_SCREEN_OFF -> {
                    releaseVideoResources()
                    if (!isFinishing && !isDestroyed) {
                        binding.root.removeCallbacks(unlockFallbackRunnable)
                        isUnlocking = false
                        awaitingSecureKeyguard = false
                        resetContentImmediate()
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                    if (awaitingSecureKeyguard && km?.isKeyguardLocked == false) {
                        finishUnlockImmediate()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setWindowAnimations(0)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(false)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        binding = ActivityLockBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ioExecutor = Executors.newSingleThreadExecutor()
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        applyImmersiveMode()
        setupInsets()
        setupTypography()
        setupBackPress()
        binding.videoTexture.surfaceTextureListener = this
        updateClockAndDate()
        updateBattery()
    }

    override fun onStart() {
        super.onStart()
        binding.videoTexture.surfaceTextureListener = this
        if (!isUnlocking) {
            resetContentImmediate()
        }
        updateClockAndDate()
        updateBattery()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        binding.root.removeCallbacks(unlockFallbackRunnable)
        isUnlocking = false
        awaitingSecureKeyguard = false
        lastBatteryPercent = -1
        resetContentImmediate()
        updateClockAndDate()
        updateBattery()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        applyImmersiveMode()
        registerReceivers()
        updateClockAndDate()
        updateBattery()

        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (awaitingSecureKeyguard) {
            if (km == null || !km.isKeyguardLocked) {
                finishUnlockImmediate()
                return
            }
            awaitingSecureKeyguard = false
            isUnlocking = false
            resetContentPosition()
        }

        ensureVideoSurface()
        startVideo()
    }

    override fun onPause() {
        isActivityResumed = false
        unregisterReceivers()
        stopAndReleaseVideo()
        super.onPause()
    }

    override fun onStop() {
        binding.root.removeCallbacks(unlockFallbackRunnable)
        unregisterReceivers()
        releaseVideoResources()
        binding.videoTexture.surfaceTextureListener = null
        lastBatteryPercent = -1
        if (!isFinishing && !isDestroyed && !awaitingSecureKeyguard) {
            if (isScreenInteractive()) {
                finishAndRemoveTask()
            } else {
                isUnlocking = false
                resetContentImmediate()
            }
        }
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
        }
    }

    override fun onDestroy() {
        binding.root.removeCallbacks(unlockFallbackRunnable)
        binding.contentContainer.animate().cancel()
        velocityTracker?.recycle()
        velocityTracker = null
        unregisterReceivers()
        releaseVideoResources()
        binding.videoTexture.surfaceTextureListener = null
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (isUnlocking) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                binding.contentContainer.animate().cancel()
                downX = ev.rawX
                downY = ev.rawY
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (!isDragging && dy < -touchSlop && abs(dy) > abs(dx)) {
                    isDragging = true
                }
                if (isDragging) {
                    val offset = dy.coerceAtMost(0f)
                    val screenH = screenHeightPx().toFloat()
                    val progress = (-offset / (screenH * 0.35f)).coerceIn(0f, 1f)
                    binding.contentContainer.translationY = offset
                    binding.contentContainer.alpha = 1f - progress * 0.65f
                }
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(ev)
                velocityTracker?.computeCurrentVelocity(1000)
                val velocityY = velocityTracker?.yVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                val screenH = screenHeightPx().toFloat()
                val distanceThreshold = screenH * 0.20f
                val flingThreshold = 650f * resources.displayMetrics.density
                val isUpwardGesture = isDragging || (dy < -touchSlop && abs(dy) > abs(dx))
                val passedDistance = -dy >= distanceThreshold
                val passedFling = velocityY < -flingThreshold && dy < -dp(24)

                isDragging = false
                if (isUpwardGesture && (passedDistance || passedFling)) {
                    triggerUnlock()
                } else if (binding.contentContainer.translationY != 0f || binding.contentContainer.alpha != 1f) {
                    resetContentPosition()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                isDragging = false
                if (binding.contentContainer.translationY != 0f || binding.contentContainer.alpha != 1f) {
                    resetContentPosition()
                }
            }
        }
        return true
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        videoSurface?.release()
        videoSurface = if (!surface.isReleased) Surface(surface) else null
        if (isActivityResumed) {
            startVideo()
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        applyCenterCropTransform()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        releaseVideoResources()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
    }

    private fun applyImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val topPad = maxOf(dp(16), cutout.top + dp(6))
            val bottomPad = maxOf(dp(36), cutout.bottom + dp(20))
            binding.topBar.setPadding(
                dp(22) + cutout.left,
                topPad,
                dp(22) + cutout.right,
                0
            )
            val hintLp = binding.unlockHint.layoutParams as? ViewGroup.MarginLayoutParams
            if (hintLp != null && hintLp.bottomMargin != bottomPad) {
                hintLp.bottomMargin = bottomPad
                binding.unlockHint.layoutParams = hintLp
            }
            insets
        }
    }

    private fun setupTypography() {
        val topTypeface = loadInterSemiBold()
        binding.brandText.typeface = topTypeface
        binding.batteryText.typeface = topTypeface
        binding.clockText.typeface = Fonts.clock(this)
        binding.dateText.typeface = Fonts.title(this)
        binding.unlockLabel.typeface = Fonts.body(this)
    }

    private fun loadInterSemiBold(): Typeface {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val font = Font.Builder(resources, R.font.inter)
                    .setWeight(600)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .setFontVariationSettings("'wght' 600")
                    .build()
                return Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build())
                    .setSystemFallback("sans-serif")
                    .setStyle(FontStyle(600, FontStyle.FONT_SLANT_UPRIGHT))
                    .build()
            } catch (_: Exception) {
            }
        }
        return Fonts.body(this)
    }

    private fun setupBackPress() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                }
            }
        )
    }

    private fun triggerUnlock() {
        if (isUnlocking) return
        isUnlocking = true
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km != null && km.isKeyguardSecure && km.isKeyguardLocked) {
            awaitingSecureKeyguard = true
            val currentY = binding.contentContainer.translationY
            val targetY = minOf(currentY - dp(64).toFloat(), -screenHeightPx() * 0.25f)
            binding.contentContainer.animate().cancel()
            binding.contentContainer.animate()
                .translationY(targetY)
                .alpha(0f)
                .setDuration(UNLOCK_ANIM_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
            try {
                km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        runOnUiThread { finishUnlockImmediate() }
                    }

                    override fun onDismissCancelled() {
                        runOnUiThread {
                            awaitingSecureKeyguard = false
                            isUnlocking = false
                            resetContentPosition()
                            applyImmersiveMode()
                        }
                    }

                    override fun onDismissError() {
                        runOnUiThread { finishUnlockImmediate() }
                    }
                })
            } catch (_: Exception) {
                finishUnlockImmediate()
            }
            return
        }
        animateAndFinishUnlock()
    }

    private fun animateAndFinishUnlock() {
        val currentY = binding.contentContainer.translationY
        val targetY = minOf(currentY - dp(64).toFloat(), -screenHeightPx() * 0.25f)
        binding.root.removeCallbacks(unlockFallbackRunnable)
        binding.root.postDelayed(unlockFallbackRunnable, UNLOCK_ANIM_MS + 50L)
        binding.contentContainer.animate().cancel()
        binding.contentContainer.animate()
            .translationY(targetY)
            .alpha(0f)
            .setDuration(UNLOCK_ANIM_MS)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { finishUnlockImmediate() }
            .start()
    }

    private fun finishUnlockImmediate() {
        binding.root.removeCallbacks(unlockFallbackRunnable)
        awaitingSecureKeyguard = false
        if (isFinishing || isDestroyed) return
        isUnlocking = true
        releaseVideoResources()
        finishAndRemoveTask()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun resetContentPosition() {
        binding.contentContainer.animate().cancel()
        binding.contentContainer.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun resetContentImmediate() {
        binding.contentContainer.animate().cancel()
        binding.contentContainer.translationY = 0f
        binding.contentContainer.alpha = 1f
    }

    private fun startVideo() {
        if (!isActivityResumed || isFinishing || isDestroyed || !isScreenInteractive()) return
        if (videoSurface == null) return
        triedFallbackDefault = false
        val customFile = File(filesDir, CUSTOM_LOCK_WALLPAPER_FILE)
        if (customFile.isFile && customFile.length() > 0L) {
            prepareVideoWithSource(isFallback = false) { mp ->
                mp.setDataSource(customFile.absolutePath)
            }
        } else {
            prepareDefaultAssetVideo()
        }
    }

    private fun prepareDefaultAssetVideo() {
        if (!isActivityResumed || isFinishing || isDestroyed || videoSurface == null) return
        val afd = try {
            assets.openFd(DEFAULT_LOCK_ASSET)
        } catch (_: Exception) {
            null
        }
        if (afd != null) {
            prepareVideoWithSource(isFallback = true) { mp ->
                afd.use { fd ->
                    mp.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                }
            }
            return
        }
        val cachedFile = File(filesDir, DEFAULT_LOCK_ASSET)
        if (cachedFile.isFile && cachedFile.length() > 0L) {
            prepareVideoWithSource(isFallback = true) { mp ->
                mp.setDataSource(cachedFile.absolutePath)
            }
            return
        }
        if (defaultAssetCopying) return
        defaultAssetCopying = true
        ioExecutor.execute {
            try {
                val temp = File(filesDir, "$DEFAULT_LOCK_ASSET.tmp")
                assets.open(DEFAULT_LOCK_ASSET).use { input ->
                    FileOutputStream(temp).use { output ->
                        input.copyTo(output)
                    }
                }
                if (temp.exists() && temp.length() > 0L) {
                    if (cachedFile.exists()) cachedFile.delete()
                    temp.renameTo(cachedFile)
                }
            } catch (_: Exception) {
            } finally {
                defaultAssetCopying = false
                runOnUiThread {
                    if (isActivityResumed && !isFinishing && !isDestroyed &&
                        isScreenInteractive() && mediaPlayer == null &&
                        cachedFile.isFile && cachedFile.length() > 0L
                    ) {
                        prepareVideoWithSource(isFallback = true) { mp ->
                            mp.setDataSource(cachedFile.absolutePath)
                        }
                    }
                }
            }
        }
    }

    private fun prepareVideoWithSource(isFallback: Boolean, configureSource: (MediaPlayer) -> Unit) {
        val surface = videoSurface ?: return
        stopAndReleaseVideo()
        binding.videoTexture.visibility = View.VISIBLE
        try {
            val mp = MediaPlayer()
            mediaPlayer = mp
            mp.setSurface(surface)
            configureSource(mp)
            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) {
                    videoWidth = w
                    videoHeight = h
                    applyCenterCropTransform()
                }
            }
            mp.setOnPreparedListener { prepared ->
                if (mediaPlayer !== prepared || !isActivityResumed || !isScreenInteractive()) {
                    return@setOnPreparedListener
                }
                prepared.isLooping = true
                prepared.setVolume(0f, 0f)
                if (prepared.videoWidth > 0 && prepared.videoHeight > 0) {
                    videoWidth = prepared.videoWidth
                    videoHeight = prepared.videoHeight
                    applyCenterCropTransform()
                }
                try {
                    prepared.start()
                } catch (_: Exception) {
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                stopAndReleaseVideo()
                if (!isFallback && !triedFallbackDefault) {
                    triedFallbackDefault = true
                    prepareDefaultAssetVideo()
                } else {
                    binding.videoTexture.visibility = View.INVISIBLE
                }
                true
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            stopAndReleaseVideo()
            if (!isFallback && !triedFallbackDefault) {
                triedFallbackDefault = true
                prepareDefaultAssetVideo()
            } else {
                binding.videoTexture.visibility = View.INVISIBLE
            }
        }
    }

    private fun applyCenterCropTransform() {
        val viewWidth = binding.videoTexture.width
        val viewHeight = binding.videoTexture.height
        if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return
        val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
        val videoRatio = videoWidth.toFloat() / videoHeight.toFloat()
        val scaleX: Float
        val scaleY: Float
        if (videoRatio > viewRatio) {
            scaleX = videoRatio / viewRatio
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewRatio / videoRatio
        }
        val matrix = Matrix()
        matrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
        binding.videoTexture.setTransform(matrix)
    }

    private fun ensureVideoSurface() {
        if (videoSurface == null && binding.videoTexture.isAvailable) {
            val st = binding.videoTexture.surfaceTexture
            if (st != null && !st.isReleased) {
                videoSurface = Surface(st)
            }
        }
    }

    private fun releaseVideoResources() {
        stopAndReleaseVideo()
        videoSurface?.release()
        videoSurface = null
    }

    private fun stopAndReleaseVideo() {
        val mp = mediaPlayer ?: return
        mediaPlayer = null
        try {
            mp.setSurface(null)
        } catch (_: Exception) {
        }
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

    private fun isScreenInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    private fun updateClockAndDate() {
        val now = Date()
        binding.clockText.text = clockFormat.format(now)
        binding.dateText.text = formatTurkishDate(now)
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

    private fun updateBattery() {
        val pct = readBatteryPercent()
        binding.batteryText.text = if (pct in 0..100) "$pct%" else ""
    }

    private fun readBatteryPercent(): Int {
        if (lastBatteryPercent in 0..100) return lastBatteryPercent
        val bm = getSystemService(BATTERY_SERVICE) as? BatteryManager
        val capacity = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        if (capacity in 0..100) {
            lastBatteryPercent = capacity
            return capacity
        }
        val sticky = ContextCompat.registerReceiver(
            this,
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) {
            lastBatteryPercent = (level * 100) / scale
            return lastBatteryPercent
        }
        return -1
    }

    private fun registerReceivers() {
        if (receiversRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(
            this,
            lockReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiversRegistered = true
    }

    private fun unregisterReceivers() {
        if (!receiversRegistered) return
        try {
            unregisterReceiver(lockReceiver)
        } catch (_: Exception) {
        }
        receiversRegistered = false
    }

    private fun screenHeightPx(): Int {
        return binding.root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val DEFAULT_LOCK_ASSET = "lock_default.mp4"
        private const val CUSTOM_LOCK_WALLPAPER_FILE = "lock_wallpaper.mp4"
        private const val UNLOCK_ANIM_MS = 200L
    }
}
