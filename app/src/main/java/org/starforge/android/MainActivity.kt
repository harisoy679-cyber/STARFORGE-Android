package org.starforge.android

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val title = TextView(this).apply {
            text = "STARFORGE"
            textSize = 28f
        }
        val subtitle = TextView(this).apply {
            text = "Android astrophotography stacking"
            textSize = 16f
        }
        val status = TextView(this).apply {
            text = NativeBridge.engineStatus()
            textSize = 14f
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
            addView(title)
            addView(subtitle)
            addView(status)
        })
    }
}
