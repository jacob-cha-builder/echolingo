package com.jacob.echolingo

import android.app.Application
import android.content.ComponentCallbacks2
import com.jacob.echolingo.llm.LocalLlmEngine
import com.jacob.echolingo.work.PatternWorker
import com.jacob.echolingo.work.ReminderWorker

class EchoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PatternWorker.schedule(this)
        ReminderWorker.schedule(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            LocalLlmEngine.unload()
        }
    }
}
