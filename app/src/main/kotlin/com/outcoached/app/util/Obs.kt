package com.outcoached.app.util

import android.util.Log
import com.google.firebase.crashlytics.FirebaseCrashlytics

/**
 * Crashlytics is wired into the build (see app/build.gradle.kts) but was
 * only ever recording automatic crash reports — every caught-and-logged
 * failure elsewhere in the app was invisible to it. Route observability
 * through here instead of a bare `Log.*` call so non-fatal failures on key
 * flows (listeners, billing, ads, consent, operator/player actions) actually
 * show up in Crashlytics, not just logcat.
 *
 * Observability must never itself be a failure: if Crashlytics isn't
 * available (no FirebaseApp — e.g. plain-JVM unit tests), the logcat line
 * still happens and the Crashlytics half is skipped.
 */
object Obs {
    fun warn(tag: String, message: String, throwable: Throwable? = null) {
        Log.w(tag, message, throwable)
        crashlytics { crashlytics ->
            crashlytics.log("$tag: $message")
            if (throwable != null) crashlytics.recordException(throwable)
        }
    }

    /** A logcat + Crashlytics breadcrumb, deliberately without recordException (for repeats of a known failure). */
    fun breadcrumb(tag: String, message: String, throwable: Throwable? = null) {
        Log.w(tag, message, throwable)
        crashlytics { it.log("$tag: $message${throwable?.let { t -> " (${t.javaClass.simpleName}: ${t.message})" }.orEmpty()}") }
    }

    fun info(tag: String, message: String) {
        Log.d(tag, message)
        crashlytics { it.log("$tag: $message") }
    }

    private inline fun crashlytics(block: (FirebaseCrashlytics) -> Unit) {
        runCatching { block(FirebaseCrashlytics.getInstance()) }
    }
}
