package com.outcoached.app.data.repository

import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ListenerRetryTest {

    private class Report(val message: String, val firstOfStreak: Boolean)

    @Test
    fun `transient failures back off exponentially up to the cap`() {
        assertEquals(1_000L, listenerRetryDelayMillis(0, permanent = false))
        assertEquals(2_000L, listenerRetryDelayMillis(1, permanent = false))
        assertEquals(16_000L, listenerRetryDelayMillis(4, permanent = false))
        assertEquals(30_000L, listenerRetryDelayMillis(5, permanent = false))
        assertEquals(30_000L, listenerRetryDelayMillis(50, permanent = false))
    }

    @Test
    fun `permanent Firestore errors are recognized and retried slowly`() {
        val denied = FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val unavailable = FirebaseFirestoreException("blip", FirebaseFirestoreException.Code.UNAVAILABLE)
        assertTrue(isPermanentListenerError(denied))
        assertFalse(isPermanentListenerError(unavailable))
        assertFalse(isPermanentListenerError(RuntimeException("other")))
        assertEquals(60_000L, listenerRetryDelayMillis(0, permanent = true))
    }

    @Test
    fun `the backoff resets after the listener delivers a value again`() = runTest {
        // Two failures, a value, then one more failure: the third failure
        // starts a new streak (1s), rather than continuing the old one (4s).
        var subscription = 0
        val reports = mutableListOf<Report>()
        val source = flow {
            subscription++
            when (subscription) {
                1, 2 -> throw IllegalStateException("blip $subscription")
                3 -> {
                    emit("recovered")
                    throw IllegalStateException("blip again")
                }
                else -> emit("steady")
            }
        }

        val values = source
            .withListenerRetry("test") { message, _, first -> reports += Report(message, first) }
            .take(2)
            .toList()

        assertEquals(listOf("recovered", "steady"), values)
        // Delays: 1s + 2s for the first streak, then 1s (reset) for the new streak.
        assertEquals(4_000L, currentTime)
        assertEquals(listOf(true, false, true), reports.map { it.firstOfStreak })
    }

    @Test
    fun `a permanent error is reported as a non-fatal once per streak, not once per attempt`() = runTest {
        var subscription = 0
        val reports = mutableListOf<Report>()
        val source = flow {
            subscription++
            if (subscription <= 3) {
                throw FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
            }
            emit(1)
        }

        source.withListenerRetry("test") { message, _, first -> reports += Report(message, first) }
            .take(1)
            .toList()

        assertEquals(3, reports.size)
        assertEquals(1, reports.count { it.firstOfStreak })
        assertTrue(reports.all { "permanent" in it.message })
        assertEquals(180_000L, currentTime)
    }
}
