package com.motonav.bridge

import android.app.Application
import com.mappls.sdk.maps.Mappls

class MotoNavApp : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            Mappls.getInstance(applicationContext)
        } catch (_: Throwable) {}
    }
}