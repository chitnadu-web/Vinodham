package com.devxrohan.nuvora

import android.os.SystemClock

internal fun androidStallClock() = StallClock(SystemClock::elapsedRealtime)
internal fun androidFirstFrameWatch() = FirstFrameWatch(SystemClock::elapsedRealtime)
