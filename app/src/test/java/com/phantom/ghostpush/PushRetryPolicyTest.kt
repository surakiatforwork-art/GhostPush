package com.phantom.ghostpush

import com.phantom.ghostpush.data.FailureKind
import com.phantom.ghostpush.data.PushRetryPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class PushRetryPolicyTest {

    @Test
    fun classifiesDuplicateKeyAsAlreadyExists() {
        assertEquals(
            FailureKind.ALREADY_EXISTS,
            PushRetryPolicy.classify(200, "There is already a row with the key 'a1b2c3d4'.")
        )
        assertEquals(
            FailureKind.ALREADY_EXISTS,
            PushRetryPolicy.classify(400, "Duplicate key violation on RAW DATA PUSH")
        )
    }

    @Test
    fun classifiesAuthErrorsForTokenRefresh() {
        assertEquals(FailureKind.AUTH_REFRESH, PushRetryPolicy.classify(401, "Unauthorized"))
        assertEquals(FailureKind.AUTH_REFRESH, PushRetryPolicy.classify(403, "Invalid syncToken"))
        assertEquals(FailureKind.AUTH_REFRESH, PushRetryPolicy.classify(200, "Please restart the app to get the newer version."))
        assertEquals(FailureKind.AUTH_REFRESH, PushRetryPolicy.classify(200, "App template version mismatch"))
        assertEquals(FailureKind.AUTH_REFRESH, PushRetryPolicy.classify(200, "Your app is out of date, reload required"))
    }

    @Test
    fun classifiesNetworkAndServerErrorsAsTransient() {
        assertEquals(FailureKind.TRANSIENT_RETRY, PushRetryPolicy.classify(0, "Failed to fetch"))
        assertEquals(FailureKind.TRANSIENT_RETRY, PushRetryPolicy.classify(503, "Service Unavailable"))
        assertEquals(FailureKind.TRANSIENT_RETRY, PushRetryPolicy.classify(200, "", isTimeout = true))
        assertEquals(FailureKind.TRANSIENT_RETRY, PushRetryPolicy.classify(500, "Google Sheets lock timeout"))
    }

    @Test
    fun classifiesSchemaValidationAsFatal() {
        assertEquals(
            FailureKind.FATAL_DATA,
            PushRetryPolicy.classify(400, "Column count mismatch in RAW DATA PUSH")
        )
    }

    @Test
    fun computesExpectedExponentialBackoff() {
        assertEquals(10_000L, PushRetryPolicy.backoffDelayMs(1))
        assertEquals(30_000L, PushRetryPolicy.backoffDelayMs(2))
        assertEquals(60_000L, PushRetryPolicy.backoffDelayMs(3))
        assertEquals(120_000L, PushRetryPolicy.backoffDelayMs(4))
        assertEquals(180_000L, PushRetryPolicy.backoffDelayMs(5))
    }
}
