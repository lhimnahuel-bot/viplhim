package com.viplhim.app.alert

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.viplhim.app.service.MeshRadioService

class AlertActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private var flip = false
    private lateinit var root: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val name = intent.getStringExtra("name") ?: "?"
        val verified = intent.getBooleanExtra("verified", false)
        val urgent = intent.getBooleanExtra("urgent", true)
        val hasGps = intent.getBooleanExtra("hasGps", false)
        val lat = intent.getDoubleExtra("lat", 0.0)
        val lon = intent.getDoubleExtra("lon", 0.0)

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 32, 24, 24)
        }

        root.addView(TextView(this).apply {
            text = if (urgent) "ALERTA URGENTE" else "TE LLAMAN"
            textSize = 42f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
        })

        root.addView(TextView(this).apply {
            text = if (verified) name else "$name (sin verificar)"
            textSize = 36f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
        })

        if (hasGps) {
            val coords = String.format("%.5f, %.5f", lat, lon)
            root.addView(Button(this).apply {
                text = "UBICACIÓN: $coords (Abrir mapa)"
                textSize = 18f
                setOnClickListener {
                    val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon($name)")
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: Exception) {}
                }
            })
        }

        root.addView(Button(this).apply {
            text = "CONFIRMAR"
            textSize = 38f
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            setOnClickListener {
                MeshRadioService.instance?.fieldAlert?.confirm()
                finish()
            }
        })

        setContentView(root)

        h.post(object : Runnable {
            override fun run() {
                flip = !flip
                val color = if (!urgent || flip) Color.rgb(255, 214, 0) else Color.rgb(255, 60, 60)
                root.setBackgroundColor(color)
                h.postDelayed(this, 400)
            }
        })
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
