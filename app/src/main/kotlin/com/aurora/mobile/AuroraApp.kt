package com.aurora.mobile

import android.app.Application

class AuroraApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: AuroraApp
            private set
    }
}
