package com.emmanueldebrah.padelbuddy.sync

import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Exponential backoff with jitter: the wait doubles after each failed attempt,
 * up to [max], and is randomised between half and all of that so many phones
 * coming back online at once don't retry in step.
 */
class RetryPolicy(
    private val base: Duration = 2.seconds,
    private val max: Duration = 5.minutes,
    private val random: Random = Random.Default,
) {
    init {
        require(base.isPositive() && max >= base) { "need 0 < base <= max" }
    }

    fun delayFor(previousAttempts: Int): Duration {
        val grown = base * 2.0.pow(min(previousAttempts.coerceAtLeast(0), 30))
        val capped = minOf(grown, max)
        val half = capped / 2
        return half + half * random.nextDouble()
    }
}
