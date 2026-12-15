package com.inknotes.app.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock

/**
 * What has been unlocked with a password in this visit: protected notebooks and notes, and
 * the hidden shelf. Kept in memory only, and forgotten once the app has been away from the
 * screen for a minute, so passwords are asked again next time.
 */
object Vault {
    private val unlocked = HashSet<String>()

    /** The hidden shelf is open. */
    var hiddenShelf = false

    fun isUnlocked(id: String) = id in unlocked
    fun unlock(id: String) { unlocked += id }

    fun lockAll() {
        unlocked.clear()
        hiddenShelf = false
    }

    /**
     * How long the app may be away before everything locks again. Short trips (picking a
     * photo, a share sheet, the camera) don't ask for passwords again.
     */
    const val GRACE_MS = 60_000L

    /** Lock everything once the app has been in the background for longer than [GRACE_MS]. */
    fun watch(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var started = 0
            private var awaySince = 0L
            override fun onActivityStarted(a: Activity) {
                if (started == 0 && awaySince > 0 && SystemClock.elapsedRealtime() - awaySince > GRACE_MS) lockAll()
                awaySince = 0L
                started++
            }
            override fun onActivityStopped(a: Activity) {
                started--
                if (started <= 0 && !a.isChangingConfigurations) {
                    started = 0
                    awaySince = SystemClock.elapsedRealtime()
                }
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
}
