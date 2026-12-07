package com.prism.music

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import org.robolectric.Shadows.shadowOf

/** Gives Compose a host activity when Robolectric runs the TV tests against a release APK. */
class TvComposeTestApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val packages = shadowOf(packageManager)
        val host = packages.addActivityIfNotPresent(ComponentName(this, ComponentActivity::class.java))
        host.theme = android.R.style.Theme_Material_Light_NoActionBar
        host.exported = true
        packages.addOrUpdateActivity(host)
    }
}
