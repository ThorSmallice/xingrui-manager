package com.xingrui.manager

import android.app.Application

class ManagerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Storage.configure(this)
    }
}
