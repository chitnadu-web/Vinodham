package com.devxrohan.nuvora

internal fun trackingRetryDelayMs(attempts: Int): Long =
    (30_000L shl attempts.coerceIn(0, 8)).coerceAtMost(7_200_000L)
