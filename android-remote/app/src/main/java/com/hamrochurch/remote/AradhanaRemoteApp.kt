package com.hamrochurch.remote

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.hamrochurch.remote.data.ProfileStore
import com.hamrochurch.remote.network.MobileRuntimeTracker

class AradhanaRemoteApp : Application() {
    val profileStore: ProfileStore by lazy { ProfileStore(this) }
    val runtimeTracker: MobileRuntimeTracker by lazy {
        MobileRuntimeTracker.createDefault(this, profileStore)
    }

    private var startedActivityCount = 0
    private var isActivityChangingConfigurations = false

    override fun onCreate() {
        super.onCreate()
        // Initialize local UUID early (strictly offline; zero network requests unless opted in)
        runtimeTracker

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

            override fun onActivityStarted(activity: Activity) {
                if (isActivityChangingConfigurations) {
                    isActivityChangingConfigurations = false
                    return
                }
                val wasBackground = startedActivityCount == 0
                startedActivityCount += 1
                if (wasBackground) {
                    runtimeTracker.onAppForegrounded()
                }
            }

            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivityStopped(activity: Activity) {
                if (activity.isChangingConfigurations) {
                    isActivityChangingConfigurations = true
                    return
                }
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                if (startedActivityCount == 0) {
                    runtimeTracker.onAppBackgrounded()
                }
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
