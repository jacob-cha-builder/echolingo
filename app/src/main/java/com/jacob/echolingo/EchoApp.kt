package com.jacob.echolingo

import android.app.Application
import com.jacob.echolingo.work.PatternWorker

class EchoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PatternWorker.schedule(this)
    }
}
