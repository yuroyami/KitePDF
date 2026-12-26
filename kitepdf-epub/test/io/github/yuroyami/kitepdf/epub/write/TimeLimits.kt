package io.github.yuroyami.kitepdf.epub.write

import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

/**
 * Runs [block] and asserts that it ends within [limit]. A slow machine may take longer: there [reference],
 * work of a known size, runs too, and [block] may take [times] as long. Work that is linear in its size takes
 * 4 times as long as a quarter of it, and work that grows with the square takes 16 times.
 */
internal fun <T> endsWithin(limit: Duration, name: String = "it", times: Int = 8, reference: () -> Unit, block: () -> T): T {
    val (value, took) = measureTimedValue(block)
    if (took >= limit) {
        val known = measureTime(reference)
        assertTrue(took < known * times, "$name took $took, more than $limit and more than $times times the $known of the reference")
    }
    return value
}
