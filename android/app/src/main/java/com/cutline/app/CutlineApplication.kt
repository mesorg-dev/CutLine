package com.cutline.app

import android.app.Application
import com.cutline.app.logging.CutlineLogger

class CutlineApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CutlineLogger.init(this)
    }
}
