package com.hesaidshesaid

import com.hesaidshesaid.core.WavCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavCodecTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `encodeToWavBytes writes RFC-compliant 44-byte RIFF WAVE header and round-trips extremes`() {
        val samples = shortArrayOf(Short.MIN_VALUE, -12345, -1, 0, 1, 12345, Short.MAX_VALUE)
        val wavBytes = WavCodec.encodeToWavBytes(samples, sampleRateHz = 16_000, channels = 1)

        assertEquals(44 + samples.size * 2, wavBytes.size)
        assertEquals("RIFF", String(wavBytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wavBytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wavBytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wavBytes, 36, 4, Charsets.US_ASCII))

        val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + samples.size * 2, buf.getInt(4))
        assertEquals(16, buf.getInt(16)) // PCM fmt size
        assertEquals(1, buf.getShort(20).toInt()) // PCM format
        assertEquals(1, buf.getShort(22).toInt()) // channels
        assertEquals(16_000, buf.getInt(24)) // sample rate
        assertEquals(32_000, buf.getInt(28)) // byte rate
        assertEquals(2, buf.getShort(32).toInt()) // block align
        assertEquals(16, buf.getShort(34).toInt()) // bits per sample
        assertEquals(samples.size * 2, buf.getInt(40)) // data size

        val decoded = WavCodec.decodeWavBytes(wavBytes)
        assertEquals(16_000, decoded.sampleRateHz)
        assertEquals(1, decoded.channels)
        assertEquals(16, decoded.bitsPerSample)
        assertArrayEquals(samples, decoded.samples)
    }

    @Test
    fun `writeWavFileAtomically streams large payload cleanly with no leftover tmp files`() {
        val samples = ShortArray(40_000) { i -> ((i * 17) % 30_000 - 15_000).toShort() }
        val target = File(tempFolder.root, "nested/output.wav")

        WavCodec.writeWavFileAtomically(target, samples, sampleRateHz = 16_000)

        val header = WavCodec.readWavHeader(target)
        assertEquals(16_000, header.sampleRateHz)
        assertEquals(1, header.channels)
        assertEquals(16, header.bitsPerSample)
        assertEquals(samples.size, header.sampleCount)

        val decoded = WavCodec.readWavFile(target)
        assertArrayEquals(samples, decoded.samples)

        val tmpFiles = target.parentFile!!.listFiles { f -> f.name.endsWith(".tmp") } ?: emptyArray()
        assertFalse("No .tmp files should remain after atomic write", tmpFiles.isNotEmpty())
    }

    @Test
    fun `decodeWavBytes supports extra RIFF subchunk before data chunk`() {
        val samples = shortArrayOf(111, -222, 333)
        val base = WavCodec.encodeToWavBytes(samples, sampleRateHz = 16_000)

        // Inject a 4-byte JUNK chunk between fmt (ends at 36) and data (starts at 36)
        val out = ByteArrayOutputStream()
        out.write(base, 0, 36)
        out.write("JUNK".toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4).array())
        out.write(byteArrayOf(0, 0, 0, 0))
        out.write(base, 36, base.size - 36)

        val modified = out.toByteArray()
        ByteBuffer.wrap(modified).order(ByteOrder.LITTLE_ENDIAN).putInt(4, modified.size - 8)

        val decoded = WavCodec.decodeWavBytes(modified)
        assertArrayEquals(samples, decoded.samples)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decodeWavBytes rejects truncated header`() {
        WavCodec.decodeWavBytes(byteArrayOf(1, 2, 3, 4))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decodeWavBytes rejects non-RIFF payload`() {
        val bad = ByteArray(44)
        "NOPE".toByteArray(Charsets.US_ASCII).copyInto(bad, 0)
        WavCodec.decodeWavBytes(bad)
    }
}
