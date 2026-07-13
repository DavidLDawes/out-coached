package com.outcoached.app.util

import android.util.Log
import com.google.firebase.crashlytics.FirebaseCrashlytics

/**
 * Crashlytics is wired into the build (see app/build.gradle.kts) but was
 * only ever recording automatic crash reports — every caught-and-logged
 * failure elsewhere in the app was invisible to it. Route observability
 * through here instead of a bare `Log.*` call so non-fatal failures on key
 * flows (listeners, billing, ads, consent) actually show up in Crashlytics,
 * not just logcat.
 */
object Obs {
    fun warn(tag: String, message: String, throwable: Throwable? = null) {
        Log.w(tag, message, throwable)
        val crashlytics = FirebaseCrashlytics.getInstance()
        crashlytics.log("$tag: $message")
        if (throwable != null) crashlytics.recordException(throwable)
    }

    fun info(tag: String, message: String) {
        Log.d(tag, message)
        FirebaseCrashlytics.getInstance().log("$tag: $message")
    }
}
