package me.liviciana.launcher

import android.app.ActivityOptions
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

class LauncherApp : Application() {

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_SCREEN_OFF) return
            if (shouldSkipLockScreen()) return
            val lockIntent = Intent(this@LauncherApp, LockActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
            }
            try {
                val options = ActivityOptions.makeCustomAnimation(this@LauncherApp, 0, 0).toBundle()
                startActivity(lockIntent, options)
            } catch (_: Exception) {
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        ContextCompat.registerReceiver(
            this,
            screenOffReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    @Suppress("DEPRECATION")
    private fun shouldSkipLockScreen(): Boolean {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                if (am.mode != AudioManager.MODE_NORMAL) {
                    return true
                }
                val alarmOrRingtoneActive = am.activePlaybackConfigurations.any { cfg ->
                    val usage = cfg.audioAttributes.usage
                    usage == AudioAttributes.USAGE_ALARM ||
                        usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE
                }
                if (alarmOrRingtoneActive) {
                    return true
                }
            }
        } catch (_: Exception) {
        }
        try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            if (tm != null && tm.callState != TelephonyManager.CALL_STATE_IDLE) {
                return true
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        return false
    }
}
