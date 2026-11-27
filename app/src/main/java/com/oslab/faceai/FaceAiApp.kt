package com.oslab.faceai

import android.app.Application
import android.os.Process
import android.util.Log

class FaceAiApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Application started in pid=${Process.myPid()} process=${getProcessName()}")
    }

    companion object {
        private const val TAG = "FaceAiApp"
    }
}
