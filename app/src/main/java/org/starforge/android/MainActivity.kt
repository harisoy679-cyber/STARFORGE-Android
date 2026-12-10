
package org.starforge.android

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 48, 32, 48)
            setBackgroundColor(Color.rgb(12, 16, 28))
        }

        val title = TextView(this).apply {
            text = "STARFORGE"
            textSize = 30f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val subtitle = TextView(this).apply {
            text = "Android Astrophotography Engine"
            textSize = 15f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }

        val compatible = NativeBridge.isCompatible()

        val status = TextView(this).apply {
            text = if (compatible) {
                "Native Core: CONNECTED"
            } else {
                "Native Core: NOT AVAILABLE"
            }
            textSize = 16f
            setTextColor(
                if (compatible) Color.rgb(100, 220, 150)
                else Color.rgb(255, 100, 100)
            )
            gravity = Gravity.CENTER
        }

        val version = TextView(this).apply {
            text = if (compatible) {
                "Native API Version: ${NativeBridge.nativeApiVersion()}"
            } else {
                "Native API Version: Unknown"
            }
            textSize = 14f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }

        val engineInfo = TextView(this).apply {
            text = try {
                NativeBridge.engineStatus()
            } catch (error: Exception) {
                "Native engine status unavailable."
            }
            textSize = 13f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(status)
        root.addView(version)
        root.addView(engineInfo)

        setContentView(root)
    }
}
