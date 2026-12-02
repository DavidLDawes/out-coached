package com.outcoached.app.data.repository

import com.google.firebase.firestore.FirebaseFirestoreException
import com.outcoached.app.util.Obs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen

private const val TAG = "ListenerRetry"

private const val BASE_DELAY_MILLIS = 1_000L
private const val MAX_TRANSIENT_DELAY_MILLIS = 30_000L

/**
 * Errors a retry can't fix (rules denial, bad path, missing index). They
 * still retry, slowly, rather than terminating the flow: a terminal error
 * would propagate into a ViewModel's `stateIn` and crash, and a rules or
 * index deploy *can* fix these mid-session. They're just not worth a
 * Crashlytics non-fatal on every attempt.
 */
private val PERMANENT_CODES = setOf(
    FirebaseFirestoreException.Code.PERMISSION_DENIED,
    FirebaseFirestoreException.Code.INVALID_ARGUMENT,
    FirebaseFirestoreException.Code.FAILED_PRECONDITION,
    FirebaseFirestoreException.Code.UNAUTHENTICATED,
)
private const val PERMANENT_DELAY_MILLIS = 60_000L

internal fun isPermanentListenerError(cause: Throwable): Boolean =
    (cause as? FirebaseFirestoreException)?.code in PERMANENT_CODES

/** Delay before retry number [failureStreak] (0-based) of the current failure streak. */
internal fun listenerRetryDelayMillis(failureStreak: Int, permanent: Boolean): Long =
    if (permanent) {
        PERMANENT_DELAY_MILLIS
    } else {
        (BASE_DELAY_MILLIS shl failureStreak.coerceAtMost(5)).coerceAtMost(MAX_TRANSIENT_DELAY_MILLIS)
    }

/** How a failure gets reported; injectable so the policy is testable on the plain JVM. */
internal fun interface ListenerFailureReporter {
    fun report(message: String, cause: Throwable, firstOfStreak: Boolean)
}

private val obsReporter = ListenerFailureReporter { message, cause, firstOfStreak ->
    // One non-fatal per failure *streak*, not per attempt — a listener stuck
    // on a permanent error would otherwise record one every retry, forever.
    if (firstOfStreak) Obs.warn(TAG, message, cause) else Obs.breadcrumb(TAG, message, cause)
}

/**
 * A raw snapshot-listener Flow calls `close(error)` on any Firestore error,
 * which — left alone — permanently cancels whatever `stateIn`/`combine` a
 * ViewModel built on top of it: the screen silently freezes on its last
 * value. Retry instead, with capped exponential backoff for transient
 * errors and a slow fixed retry for permanent ones.
 *
 * The backoff resets as soon as the listener delivers a value again
 * (`retryWhen`'s own attempt counter never resets, so a long game's tenth
 * transient blip would otherwise always wait the full cap).
 */
internal fun <T> Flow<T>.withListenerRetry(
    tag: String,
    reporter: ListenerFailureReporter = obsReporter,
): Flow<T> {
    val upstream = this
    return flow {
        // Per-collection state: each collector gets its own streak.
        var failureStreak = 0
        emitAll(
            upstream
                .onEach { failureStreak = 0 }
                .retryWhen { cause, _ ->
                    val permanent = isPermanentListenerError(cause)
                    val delayMillis = listenerRetryDelayMillis(failureStreak, permanent)
                    reporter.report(
                        "$tag: listener failed (streak ${failureStreak + 1}${if (permanent) ", permanent" else ""}), " +
                            "retrying in ${delayMillis}ms",
                        cause,
                        firstOfStreak = failureStreak == 0,
                    )
                    failureStreak++
                    delay(delayMillis)
                    true
                },
        )
    }
}
