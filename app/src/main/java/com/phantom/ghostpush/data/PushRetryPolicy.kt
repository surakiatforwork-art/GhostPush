package com.phantom.ghostpush.data

enum class FailureKind {
    ALREADY_EXISTS,
    AUTH_REFRESH,
    TRANSIENT_RETRY,
    FATAL_DATA
}

object PushRetryPolicy {
    const val MAX_AUTO_ATTEMPTS = 5
    private val BACKOFF_SECONDS = longArrayOf(10L, 30L, 60L, 120L, 180L)

    fun backoffDelayMs(attemptNumber: Int): Long {
        val idx = (attemptNumber - 1).coerceIn(0, BACKOFF_SECONDS.lastIndex)
        return BACKOFF_SECONDS[idx] * 1000L
    }

    fun classify(httpStatus: Int, errorDescription: String, isTimeout: Boolean = false): FailureKind {
        val msg = errorDescription.lowercase()

        // Idempotent primary-key confirmation: AppSheet already saved this exact idService!
        if (msg.contains("already a row with the key") ||
            msg.contains("already exists") ||
            msg.contains("duplicate key") ||
            msg.contains("duplicate row")
        ) {
            return FailureKind.ALREADY_EXISTS
        }

        // Stale syncToken, outdated appTemplateVersion, or AppSheet HTTP 200 "please restart app"
        if (httpStatus == 401 || httpStatus == 403 ||
            msg.contains("synctoken") ||
            msg.contains("sync token") ||
            msg.contains("unauthorized") ||
            msg.contains("session expired") ||
            msg.contains("sign in") ||
            msg.contains("restart") ||
            msg.contains("รีสตาร์ท") ||
            msg.contains("reload") ||
            msg.contains("newer version") ||
            msg.contains("new version") ||
            msg.contains("app version") ||
            msg.contains("template version") ||
            msg.contains("version mismatch") ||
            msg.contains("out of date") ||
            msg.contains("outdated")
        ) {
            return FailureKind.AUTH_REFRESH
        }

        // Transient server / network / lock contention errors
        if (isTimeout ||
            httpStatus == 0 ||
            httpStatus == 408 ||
            httpStatus == 429 ||
            httpStatus in 500..599 ||
            msg.contains("failed to fetch") ||
            msg.contains("networkerror") ||
            msg.contains("network") ||
            msg.contains("timeout") ||
            msg.contains("timed out") ||
            msg.contains("disconnected") ||
            msg.contains("lock") ||
            msg.contains("busy") ||
            msg.contains("temporarily") ||
            msg.contains("rate limit")
        ) {
            return FailureKind.TRANSIENT_RETRY
        }

        return FailureKind.FATAL_DATA
    }
}
