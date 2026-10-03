package com.happy.xiangqi

import android.app.Application

class AdvisorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: AdvisorApp
            private set
    }
}
