package com.viplhim.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class VolumeKeyService : AccessibilityService() {
    private val h = Handler(Looper.getMainLooper())
    private var alertTriggered = false
    private val alertHold = Runnable {
        alertTriggered = true
        sendAction(MeshRadioService.ACTION_ALERT)
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (MeshRadioService.instance == null) return false
        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    sendAction(MeshRadioService.ACTION_PTT_DOWN)
                } else if (event.action == KeyEvent.ACTION_UP) {
                    sendAction(MeshRadioService.ACTION_PTT_UP)
                }
                return true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    alertTriggered = false
                    h.postDelayed(alertHold, 1500)
                } else if (event.action == KeyEvent.ACTION_UP) {
                    h.removeCallbacks(alertHold)
                }
                return alertTriggered
            }
        }
        return false
    }

    private fun sendAction(action: String) {
        try {
            startService(Intent(this, MeshRadioService::class.java).setAction(action))
        } catch (_: Exception) {}
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo.apply {
            eventTypes = 0
            flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        }
    }
    override fun onInterrupt() {
        h.removeCallbacks(alertHold)
    }
}
