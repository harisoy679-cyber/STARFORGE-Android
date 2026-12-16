package org.starforge.android

import android.app.Application

class StarforgeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
    }
}
