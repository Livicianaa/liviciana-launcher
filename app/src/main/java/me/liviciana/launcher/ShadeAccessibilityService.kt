package me.liviciana.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

class ShadeAccessibilityService : AccessibilityService() {

    private var overlay: ShadeOverlay? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlay?.destroy()
        overlay = ShadeOverlay(this).also { it.attach() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfigurationChanged()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        overlay?.destroy()
        overlay = null
        if (instance === this) {
            instance = null
        }
    }

    private fun openControlCenterInternal() {
        overlay?.openControlCenter()
    }

    private fun openNotificationsInternal() {
        overlay?.openNotifications()
    }

    companion object {
        @Volatile
        var instance: ShadeAccessibilityService? = null

        private val mainHandler = Handler(Looper.getMainLooper())

        fun openControlCenter() {
            val service = instance ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                service.openControlCenterInternal()
            } else {
                mainHandler.post { instance?.openControlCenterInternal() }
            }
        }

        fun openNotifications() {
            val service = instance ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                service.openNotificationsInternal()
            } else {
                mainHandler.post { instance?.openNotificationsInternal() }
            }
        }
    }
}
