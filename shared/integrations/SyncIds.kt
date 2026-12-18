package com.devxrohan.nuvora

internal fun sameTrackerIdentity(firstTmdb: Int?, firstImdb: String?, secondTmdb: Int?, secondImdb: String?): Boolean {
    if (firstTmdb != null && secondTmdb != null && firstTmdb != secondTmdb) return false
    if (firstImdb != null && secondImdb != null && !firstImdb.equals(secondImdb, true)) return false
    return firstTmdb != null && firstTmdb == secondTmdb || firstImdb != null && firstImdb.equals(secondImdb, true)
}

internal fun resumePositionFromProgress(fraction: Double?, duration: Long): Long? {
    if (duration <= 0 || fraction == null || !fraction.isFinite() || fraction <= 0 || fraction >= 1) return null
    return (duration * fraction).toLong().coerceIn(0, duration).takeIf { it > 0 }
}
