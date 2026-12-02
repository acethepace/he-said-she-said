package com.hesaidshesaid.core

/**
 * Abstraction over wall-clock time to allow deterministic testing without Thread.sleep.
 */
fun interface Clock {
    fun nowMillis(): Long
}

object SystemClock : Clock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}
