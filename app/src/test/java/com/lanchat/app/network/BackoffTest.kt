package com.lanchat.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BackoffTest {

    @Test
    fun `delays grow exponentially up to the cap`() {
        val r = Random(1)
        val noJitter = { attempt: Int -> Backoff.delayMillis(attempt, jitterFraction = 0.0, random = r) }
        assertEquals(1_000L, noJitter(1))
        assertEquals(2_000L, noJitter(2))
        assertEquals(4_000L, noJitter(3))
        assertEquals(16_000L, noJitter(5))
        assertEquals(30_000L, noJitter(6))
        assertEquals(30_000L, noJitter(20))
        assertEquals(1_000L, noJitter(0))
    }

    @Test
    fun `jitter stays within bounds`() {
        val r = Random(42)
        for (attempt in 1..10) {
            val base = minOf(Backoff.DEFAULT_BASE_MS * (1L shl (attempt - 1)), Backoff.DEFAULT_MAX_MS)
            val d = Backoff.delayMillis(attempt, random = r)
            assertTrue("attempt $attempt: $d not in [$base, ${base * 1.2}]", d in base..((base * 1.2).toLong()))
            assertTrue(d <= Backoff.DEFAULT_MAX_MS)
        }
    }
}
