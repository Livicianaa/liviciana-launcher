package me.liviciana.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyManager
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StatusHeaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr) {

    private val trLocale = Locale("tr", "TR")
    private val clockFormat = SimpleDateFormat("HH:mm", trLocale)
    private val dateFormat = SimpleDateFormat("EEEE, d MMMM", trLocale)

    private val clockView: TextView
    private val dateView: TextView
    private val wifiIcon: ImageView
    private val cellularIcon: ImageView
    private val batteryText: TextView
    private val batteryIcon: ImageView

    private val cellularDrawable = CellularSignalDrawable(resources.displayMetrics.density)
    private val batteryDrawable = BatteryIconDrawable(resources.displayMetrics.density)

    private var receiverRegistered = false
    private var batteryPercent = -1
    private var isCharging = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_DATE_CHANGED -> {
                    refreshClockAndDate()
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    applyBatteryIntent(intent)
                    renderBattery()
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    isCharging = true
                    renderBattery()
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    isCharging = false
                    renderBattery()
                }
                WifiManager.WIFI_STATE_CHANGED_ACTION,
                WifiManager.NETWORK_STATE_CHANGED_ACTION,
                Intent.ACTION_AIRPLANE_MODE_CHANGED,
                ACTION_CONNECTIVITY_CHANGE -> {
                    refreshConnectivity()
                }
            }
        }
    }

    init {
        LayoutInflater.from(context).inflate(R.layout.view_status_header, this, true)

        clockView = findViewById(R.id.statusHeaderClock)
        dateView = findViewById(R.id.statusHeaderDate)
        wifiIcon = findViewById(R.id.statusHeaderWifi)
        cellularIcon = findViewById(R.id.statusHeaderCellular)
        batteryText = findViewById(R.id.statusHeaderBatteryText)
        batteryIcon = findViewById(R.id.statusHeaderBatteryIcon)

        clockView.typeface = Fonts.clock(context)
        dateView.typeface = Fonts.title(context)
        batteryText.typeface = Fonts.body(context)

        ImageViewCompat.setImageTintList(wifiIcon, ColorStateList.valueOf(COLOR_ICON_ACTIVE))
        cellularIcon.setImageDrawable(cellularDrawable)
        batteryIcon.setImageDrawable(batteryDrawable)

        refresh()
    }

    fun startListening() {
        refresh()
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(ACTION_CONNECTIVITY_CHANGE)
        }
        try {
            ContextCompat.registerReceiver(
                context,
                statusReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        } catch (_: Throwable) {
        }
    }

    fun stopListening() {
        if (!receiverRegistered) return
        try {
            context.unregisterReceiver(statusReceiver)
        } catch (_: Throwable) {
        }
        receiverRegistered = false
    }

    fun refresh() {
        refreshClockAndDate()
        readBatteryState()
        renderBattery()
        refreshConnectivity()
    }

    fun refreshConnectivity() {
        wifiIcon.visibility = if (isWifiConnected()) View.VISIBLE else View.GONE
        val airplaneOn = isAirplaneModeOn()
        if (airplaneOn) {
            cellularIcon.visibility = View.GONE
        } else {
            cellularIcon.visibility = View.VISIBLE
            cellularDrawable.updateLevel(readCellularLevel())
        }
    }

    override fun onDetachedFromWindow() {
        stopListening()
        super.onDetachedFromWindow()
    }

    private fun refreshClockAndDate() {
        val now = Date()
        clockView.text = clockFormat.format(now)
        dateView.text = formatTurkishDate(now)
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
        val sticky = try {
            ContextCompat.registerReceiver(
                context,
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (_: Throwable) {
            null
        }
        if (sticky != null) {
            applyBatteryIntent(sticky)
            return
        }
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return
        val capacity = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (capacity in 0..100) {
            batteryPercent = capacity
        }
        isCharging = bm.isCharging
    }

    private fun applyBatteryIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level >= 0 && scale > 0) {
            batteryPercent = ((level * 100) / scale).coerceIn(0, 100)
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            (status == BatteryManager.BATTERY_STATUS_FULL && plugged != 0)
    }

    private fun renderBattery() {
        if (batteryPercent in 0..100) {
            batteryText.text = "$batteryPercent%"
            batteryText.visibility = View.VISIBLE
            batteryIcon.visibility = View.VISIBLE
            batteryDrawable.updateState(batteryPercent, isCharging)
        } else {
            batteryText.text = ""
            batteryText.visibility = View.GONE
            batteryIcon.visibility = View.GONE
        }
    }

    @Suppress("DEPRECATION")
    private fun isWifiConnected(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                if (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    return true
                }
                val anyWifi = cm.allNetworks.any { net ->
                    cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                }
                if (anyWifi) return true
            }
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val info = wm?.connectionInfo
            wm?.isWifiEnabled == true &&
                info != null &&
                info.networkId != -1 &&
                info.supplicantState == SupplicantState.COMPLETED
        } catch (_: Throwable) {
            false
        }
    }

    private fun isAirplaneModeOn(): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun readCellularLevel(): Int {
        val tm = try {
            context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        } catch (_: Throwable) {
            null
        } ?: return 0

        val simAbsent = try {
            tm.simState == TelephonyManager.SIM_STATE_ABSENT
        } catch (_: Throwable) {
            false
        }
        if (simAbsent) return 0

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val strength = tm.signalStrength
                if (strength != null) {
                    return strength.level.coerceIn(0, 4)
                }
            } catch (_: Throwable) {
            }
        }

        return try {
            if (tm.simState == TelephonyManager.SIM_STATE_READY) 4 else 0
        } catch (_: Throwable) {
            0
        }
    }

    private class CellularSignalDrawable(density: Float) : Drawable() {

        private var level = 0

        private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_ICON_ACTIVE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 2.0f * density
        }

        private val inactivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_ICON_DIM
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 2.0f * density
        }

        fun updateLevel(newLevel: Int) {
            val clamped = newLevel.coerceIn(0, 4)
            if (level != clamped) {
                level = clamped
                invalidateSelf()
            }
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val sx = w / 24f
            val sy = h / 24f
            val stroke = 2.1f * minOf(sx, sy)
            activePaint.strokeWidth = stroke
            inactivePaint.strokeWidth = stroke

            val xs = floatArrayOf(4.5f, 9.5f, 14.5f, 19.5f)
            val tops = floatArrayOf(14.5f, 11.5f, 8.5f, 5.5f)
            val bottom = b.top + 19f * sy

            for (i in 0 until 4) {
                val x = b.left + xs[i] * sx
                val top = b.top + tops[i] * sy
                val paint = if (i < level) activePaint else inactivePaint
                canvas.drawLine(x, bottom, x, top, paint)
            }
        }

        override fun setAlpha(alpha: Int) {
            activePaint.alpha = alpha
            inactivePaint.alpha = (alpha * 0.30f).toInt()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            activePaint.colorFilter = colorFilter
            inactivePaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class BatteryIconDrawable(private val density: Float) : Drawable() {

        private var percent = 100
        private var charging = false

        private val bodyRect = RectF()
        private val fillRect = RectF()
        private val capRect = RectF()
        private val boltPath = Path()

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BATTERY_STROKE
            style = Paint.Style.STROKE
            strokeWidth = 1.25f * density
        }

        private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BATTERY_STROKE
            style = Paint.Style.FILL
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_ICON_ACTIVE
            style = Paint.Style.FILL
        }

        private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BOLT
            style = Paint.Style.FILL
        }

        private val boltOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BOLT_OUTLINE
            style = Paint.Style.STROKE
            strokeWidth = 1.1f * density
            strokeJoin = Paint.Join.ROUND
        }

        fun updateState(newPercent: Int, newCharging: Boolean) {
            val clamped = newPercent.coerceIn(0, 100)
            if (percent != clamped || charging != newCharging) {
                percent = clamped
                charging = newCharging
                invalidateSelf()
            }
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return

            val stroke = 1.25f * density
            val capW = 1.8f * density
            val capGap = 1.2f * density
            val bodyRight = b.right - capW - capGap
            val halfStroke = stroke * 0.5f

            bodyRect.set(
                b.left + halfStroke,
                b.top + halfStroke + 0.5f * density,
                bodyRight - halfStroke,
                b.bottom - halfStroke - 0.5f * density
            )
            val bodyRadius = 3.2f * density
            strokePaint.strokeWidth = stroke
            strokePaint.color = if (charging) COLOR_CHARGING_STROKE else COLOR_BATTERY_STROKE
            canvas.drawRoundRect(bodyRect, bodyRadius, bodyRadius, strokePaint)

            val capH = bodyRect.height() * 0.42f
            val capTop = bodyRect.centerY() - capH * 0.5f
            capRect.set(
                bodyRight + capGap * 0.4f,
                capTop,
                b.right.toFloat(),
                capTop + capH
            )
            capPaint.color = if (charging) COLOR_CHARGING_STROKE else COLOR_BATTERY_STROKE
            canvas.drawRoundRect(capRect, capW, capW, capPaint)

            val inset = halfStroke + 1.2f * density
            val innerLeft = bodyRect.left + inset
            val innerTop = bodyRect.top + inset
            val innerRight = bodyRect.right - inset
            val innerBottom = bodyRect.bottom - inset
            val maxFillW = (innerRight - innerLeft).coerceAtLeast(0f)

            if (percent > 0 && maxFillW > 0f && innerBottom > innerTop) {
                val fillW = (maxFillW * (percent / 100f)).coerceAtLeast(2f * density).coerceAtMost(maxFillW)
                fillRect.set(innerLeft, innerTop, innerLeft + fillW, innerBottom)
                fillPaint.color = when {
                    charging -> COLOR_CHARGING_GREEN
                    percent <= LOW_BATTERY_THRESHOLD -> COLOR_LOW_RED
                    else -> COLOR_ICON_ACTIVE
                }
                val fillRadius = 1.6f * density
                canvas.drawRoundRect(fillRect, fillRadius, fillRadius, fillPaint)
            }

            if (charging) {
                val cx = bodyRect.centerX()
                val cy = bodyRect.centerY()
                val bh = bodyRect.height() * 0.84f
                val bw = bh * 0.62f
                boltPath.reset()
                boltPath.moveTo(cx + bw * 0.14f, cy - bh * 0.52f)
                boltPath.lineTo(cx - bw * 0.46f, cy + bh * 0.06f)
                boltPath.lineTo(cx - bw * 0.04f, cy + bh * 0.06f)
                boltPath.lineTo(cx - bw * 0.16f, cy + bh * 0.52f)
                boltPath.lineTo(cx + bw * 0.46f, cy - bh * 0.06f)
                boltPath.lineTo(cx + bw * 0.04f, cy - bh * 0.06f)
                boltPath.close()
                canvas.drawPath(boltPath, boltOutlinePaint)
                canvas.drawPath(boltPath, boltPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            strokePaint.alpha = alpha
            capPaint.alpha = alpha
            fillPaint.alpha = alpha
            boltPaint.alpha = alpha
            boltOutlinePaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            strokePaint.colorFilter = colorFilter
            capPaint.colorFilter = colorFilter
            fillPaint.colorFilter = colorFilter
            boltPaint.colorFilter = colorFilter
            boltOutlinePaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        private const val ACTION_CONNECTIVITY_CHANGE = "android.net.conn.CONNECTIVITY_CHANGE"
        private const val LOW_BATTERY_THRESHOLD = 15
        private const val COLOR_ICON_ACTIVE = 0xFFF5F6F8.toInt()
        private const val COLOR_ICON_DIM = 0x4DF5F6F8
        private const val COLOR_BATTERY_STROKE = 0xB8F5F6F8.toInt()
        private const val COLOR_CHARGING_STROKE = 0xCC30D158.toInt()
        private const val COLOR_CHARGING_GREEN = 0xFF30D158.toInt()
        private const val COLOR_LOW_RED = 0xFFFF3B30.toInt()
        private const val COLOR_BOLT = 0xFFFFFFFF.toInt()
        private const val COLOR_BOLT_OUTLINE = 0x80000000.toInt()
    }
}
