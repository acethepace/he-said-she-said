package com.hesaidshesaid

import com.hesaidshesaid.core.AudioConfig
import com.hesaidshesaid.core.AudioSignalMetrics
import com.hesaidshesaid.core.SlidingWindowAudioBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class SlidingWindowAudioBufferTest {

    @Test
    fun `empty buffer returns empty snapshot and zero stats`() {
        val buffer = SlidingWindowAudioBuffer(capacitySamples = 100)
        assertEquals(0, buffer.currentSize())
        assertEquals(0L, buffer.totalWritten())
        assertFalse(buffer.isFull())
        assertEquals(0f, buffer.fillRatio(), 1e-6f)
        assertArrayEquals(ShortArray(0), buffer.snapshot())
        assertArrayEquals(ShortArray(0), buffer.snapshotLast(50))
    }

    @Test
    fun `partial fill preserves chronological sample order`() {
        val buffer = SlidingWindowAudioBuffer(capacitySamples = 10)
        buffer.write(shortArrayOf(10, 20, 30, 40))
        assertEquals(4, buffer.currentSize())
        assertFalse(buffer.isFull())
        assertEquals(0.4f, buffer.fillRatio(), 1e-6f)
        assertArrayEquals(shortArrayOf(10, 20, 30, 40), buffer.snapshot())
    }

    @Test
    fun `exact capacity fill sets isFull and retains all samples`() {
        val buffer = SlidingWindowAudioBuffer(capacitySamples = 5)
        buffer.write(shortArrayOf(1, 2, 3))
        buffer.write(shortArrayOf(4, 5))
        assertTrue(buffer.isFull())
        assertEquals(5, buffer.currentSize())
        assertArrayEquals(shortArrayOf(1, 2, 3, 4, 5), buffer.snapshot())
    }

    @Test
    fun `rolling wrap-around across prime chunk sizes keeps exact tail window`() {
        val capacity = 101 // prime capacity
        val buffer = SlidingWindowAudioBuffer(capacitySamples = capacity)
        val totalToWrite = 1000
        val primeChunks = intArrayOf(7, 13, 29, 37, 53)

        var cursor = 0
        var chunkIdx = 0
        while (cursor < totalToWrite) {
            val len = minOf(primeChunks[chunkIdx % primeChunks.size], totalToWrite - cursor)
            val chunk = ShortArray(len) { i -> (cursor + i).toShort() }
            buffer.write(chunk)
            cursor += len
            chunkIdx++
        }

        val expected = ShortArray(capacity) { i -> (totalToWrite - capacity + i).toShort() }
        assertTrue(buffer.isFull())
        assertEquals(totalToWrite.toLong(), buffer.totalWritten())
        assertArrayEquals(expected, buffer.snapshot())
    }

    @Test
    fun `write larger than capacity retains only final capacitySamples`() {
        val buffer = SlidingWindowAudioBuffer(capacitySamples = 6)
        buffer.write(shortArrayOf(1, 2, 3))

        val largeChunk = ShortArray(20) { i -> (100 + i).toShort() }
        buffer.write(largeChunk)

        assertTrue(buffer.isFull())
        assertEquals(23L, buffer.totalWritten())
        assertArrayEquals(shortArrayOf(114, 115, 116, 117, 118, 119), buffer.snapshot())
    }

    @Test
    fun `write with offset and length slices cleanly`() {
        val buffer = SlidingWindowAudioBuffer(capacitySamples = 5)
        val source = shortArrayOf(99, 98, 10, 20, 30, 97)
        buffer.write(source, offset = 2, length = 3)
        buffer.write(source, offset = 0, length = 0) // zero-length no-op

        assertArrayEquals(shortArrayOf(10, 20, 30), buffer.snapshot())
    }

    @Test
    fun `snapshotLast returns most recent samples across wrap-around boundary`() {
        val buffer = SlidingWindowAudioBuffer(capacitySamples = 6)
        buffer.write(shortArrayOf(1, 2, 3, 4))
        buffer.write(shortArrayOf(5, 6, 7, 8)) // buffer holds [3, 4, 5, 6, 7, 8], writePos=2

        assertArrayEquals(ShortArray(0), buffer.snapshotLast(0))
        assertArrayEquals(shortArrayOf(8), buffer.snapshotLast(1))
        assertArrayEquals(shortArrayOf(6, 7, 8), buffer.snapshotLast(3))
        assertArrayEquals(shortArrayOf(3, 4, 5, 6, 7, 8), buffer.snapshotLast(6))
        assertArrayEquals(shortArrayOf(3, 4, 5, 6, 7, 8), buffer.snapshotLast(99))
    }

    @Test
    fun `clear resets logical occupancy while allowing subsequent writes`() {
        val buffer = SlidingWindowAudioBuffer(capacitySamples = 4)
        buffer.write(shortArrayOf(1, 2, 3, 4, 5))
        buffer.clear()

        assertEquals(0, buffer.currentSize())
        assertFalse(buffer.isFull())
        assertArrayEquals(ShortArray(0), buffer.snapshot())

        buffer.write(shortArrayOf(42, 43))
        assertArrayEquals(shortArrayOf(42, 43), buffer.snapshot())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects non-positive capacity`() {
        SlidingWindowAudioBuffer(0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `write rejects out-of-bounds slice`() {
        val buffer = SlidingWindowAudioBuffer(10)
        buffer.write(shortArrayOf(1, 2, 3), offset = 2, length = 2)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `audioConfig rejects invalid dimensions`() {
        AudioConfig(sampleRateHz = -1)
    }

    @Test
    fun `concurrent writer and readers always observe contiguous monotonic snapshots`() {
        val capacity = 4_000
        val buffer = SlidingWindowAudioBuffer(capacitySamples = capacity)
        val running = AtomicBoolean(true)
        val failure = AtomicReference<Throwable?>(null)

        val executor = Executors.newFixedThreadPool(4)
        val startLatch = CountDownLatch(1)

        // Single writer pushing strictly increasing mod-30000 sequence encoded with epoch tags
        // Use simple wrapping mod 20000 where each consecutive step increments by +1 mod 20000.
        val writerFuture = executor.submit {
            startLatch.await()
            val chunk = ShortArray(317)
            var counter = 0
            try {
                for (iter in 0 until 2000) {
                    for (i in chunk.indices) {
                        chunk[i] = (counter % 20_000).toShort()
                        counter++
                    }
                    buffer.write(chunk)
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            } finally {
                running.set(false)
            }
        }

        val readerFutures = (0 until 3).map {
            executor.submit {
                startLatch.await()
                try {
                    var lastFirstSeen = -1
                    while (running.get()) {
                        val snap = buffer.snapshot()
                        for (i in 1 until snap.size) {
                            val prev = snap[i - 1].toInt()
                            val curr = snap[i].toInt()
                            val expected = (prev + 1) % 20_000
                            if (curr != expected) {
                                error("Torn buffer read at index $i: prev=$prev, curr=$curr (snapLen=${snap.size})")
                            }
                        }
                        if (snap.isNotEmpty() && lastFirstSeen == -1) {
                            lastFirstSeen = snap[0].toInt()
                        }
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }

        startLatch.countDown()
        writerFuture.get(15, TimeUnit.SECONDS)
        readerFutures.forEach { it.get(15, TimeUnit.SECONDS) }
        executor.shutdownNow()

        failure.get()?.let { throw it }
        assertTrue(buffer.isFull())
    }

    @Test
    fun `steady-state write throughput handles full 5-minute capacity rapidly with minimal overhead`() {
        val config = AudioConfig() // 4,800,000 samples (5 min @ 16 kHz)
        val buffer = SlidingWindowAudioBuffer(config.maxWindowSamples)
        val chunk = ShortArray(800) { i -> (i % 1000).toShort() }

        // Warm up JIT slightly, then stream 12,000 chunks = 9,600,000 samples (10 minutes of audio)
        val startNs = System.nanoTime()
        for (i in 0 until 12_000) {
            buffer.write(chunk)
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertEquals(config.maxWindowSamples, buffer.currentSize())
        assertEquals(9_600_000L, buffer.totalWritten())
        assertTrue("Expected 10 minutes of 16kHz writes in < 2000ms, took ${elapsedMs}ms", elapsedMs < 2000L)
    }

    @Test
    fun `signal metrics safely handles Short MIN_VALUE without overflow`() {
        val extreme = shortArrayOf(Short.MIN_VALUE, Short.MIN_VALUE, Short.MAX_VALUE)
        val metrics = AudioSignalMetrics.compute(extreme)
        assertEquals(1.0f, metrics.peakNormalized, 1e-4f)
        assertTrue(metrics.rmsNormalized in 0.99f..1.0f)

        val silence = AudioSignalMetrics.compute(shortArrayOf(0, 0, 0, 0))
        assertEquals(0f, silence.rmsNormalized, 1e-6f)
        assertEquals(0f, silence.peakNormalized, 1e-6f)

        val empty = AudioSignalMetrics.compute(ShortArray(0))
        assertEquals(0f, empty.rmsNormalized, 1e-6f)
        assertEquals(0f, empty.peakNormalized, 1e-6f)
    }
}
