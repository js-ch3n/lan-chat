package com.lanchat.app.network

import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * 指数退避：delay = min(base * 2^(attempt-1), max) + 随机抖动。
 * attempt 从 1 开始计数。
 */
object Backoff {
    const val DEFAULT_BASE_MS = 1_000L
    const val DEFAULT_MAX_MS = 30_000L
    const val DEFAULT_JITTER = 0.2

    fun delayMillis(
        attempt: Int,
        baseMs: Long = DEFAULT_BASE_MS,
        maxMs: Long = DEFAULT_MAX_MS,
        jitterFraction: Double = DEFAULT_JITTER,
        random: Random = Random.Default,
    ): Long {
        val a = attempt.coerceIn(1, 30)
        val exp = baseMs.toDouble() * 2.0.pow(a - 1)
        val capped = min(exp, maxMs.toDouble())
        val jitter = capped * jitterFraction.coerceIn(0.0, 1.0) * random.nextDouble()
        return (capped + jitter).toLong().coerceIn(0, maxMs)
    }
}
