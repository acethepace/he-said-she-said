package com.hesaidshesaid.core

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Pure Kotlin RFC-compliant 44-byte RIFF/WAVE PCM 16-bit Little-Endian encoder and decoder.
 */
object WavCodec {
    const val HEADER_SIZE_BYTES = 44
    private const val PCM_FORMAT: Short = 1
    private const val BITS_PER_SAMPLE: Short = 16
    private const val STREAM_CHUNK_SAMPLES = 16_384 // 32 KB scratch buffer

    data class DecodedWav(
        val sampleRateHz: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val samples: ShortArray
    ) {
        val dataSizeBytes: Int get() = samples.size * (bitsPerSample / 8)
    }

    data class WavHeader(
        val sampleRateHz: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val dataSizeBytes: Int
    ) {
        val sampleCount: Int get() = dataSizeBytes / (bitsPerSample / 8)
    }

    /**
     * Encodes 16-bit PCM [samples] into a complete RIFF/WAVE byte array.
     */
    fun encodeToWavBytes(
        samples: ShortArray,
        sampleRateHz: Int,
        channels: Int = 1
    ): ByteArray {
        validateParams(sampleRateHz, channels, samples.size)
        val dataSizeBytes = samples.size * 2
        val byteBuffer = ByteBuffer.allocate(HEADER_SIZE_BYTES + dataSizeBytes)
            .order(ByteOrder.LITTLE_ENDIAN)

        writeHeaderToBuffer(byteBuffer, sampleRateHz, channels, dataSizeBytes)
        for (sample in samples) {
            byteBuffer.putShort(sample)
        }
        return byteBuffer.array()
    }

    /**
     * Streams [samples] into a temporary `.tmp` file and atomically replaces [targetFile],
     * avoiding large duplicate heap allocations and preventing partially written corrupt WAVs.
     */
    @Throws(IOException::class)
    fun writeWavFileAtomically(
        targetFile: File,
        samples: ShortArray,
        sampleRateHz: Int,
        channels: Int = 1
    ) {
        validateParams(sampleRateHz, channels, samples.size)
        val parentDir = targetFile.parentFile
            ?: throw IOException("Target file must have a parent directory: ${targetFile.path}")

        if (!parentDir.exists() && !parentDir.mkdirs() && !parentDir.exists()) {
            throw IOException("Failed to create directory: ${parentDir.path}")
        }

        val tempFile = File(parentDir, "${targetFile.name}.${UUID.randomUUID()}.tmp")
        var moved = false
        try {
            val dataSizeBytes = samples.size * 2
            val headerBytes = ByteArray(HEADER_SIZE_BYTES)
            val headerBuffer = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
            writeHeaderToBuffer(headerBuffer, sampleRateHz, channels, dataSizeBytes)

            BufferedOutputStream(FileOutputStream(tempFile), STREAM_CHUNK_SAMPLES * 2).use { out ->
                out.write(headerBytes)

                val chunkBytes = ByteArray(STREAM_CHUNK_SAMPLES * 2)
                var index = 0
                while (index < samples.size) {
                    val count = minOf(STREAM_CHUNK_SAMPLES, samples.size - index)
                    var byteOffset = 0
                    for (i in 0 until count) {
                        val s = samples[index + i].toInt()
                        chunkBytes[byteOffset++] = (s and 0xFF).toByte()
                        chunkBytes[byteOffset++] = ((s ushr 8) and 0xFF).toByte()
                    }
                    out.write(chunkBytes, 0, count * 2)
                    index += count
                }
                out.flush()
            }

            moveAtomically(tempFile, targetFile)
            moved = true
        } finally {
            if (!moved && tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    /**
     * Reads only the WAV header (without loading PCM audio samples into memory).
     */
    @Throws(IOException::class)
    fun readWavHeader(file: File): WavHeader {
        if (!file.exists()) {
            throw IOException("WAV file does not exist: ${file.path}")
        }
        val header = ByteArray(HEADER_SIZE_BYTES)
        file.inputStream().use { input ->
            var totalRead = 0
            while (totalRead < HEADER_SIZE_BYTES) {
                val read = input.read(header, totalRead, HEADER_SIZE_BYTES - totalRead)
                if (read <= 0) break
                totalRead += read
            }
            require(totalRead == HEADER_SIZE_BYTES) {
                "WAV header too small ($totalRead bytes < $HEADER_SIZE_BYTES)"
            }
        }
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val riffTag = readAsciiTag(header, 0)
        require(riffTag == "RIFF") { "Invalid RIFF header: '$riffTag'" }
        val waveTag = readAsciiTag(header, 8)
        require(waveTag == "WAVE") { "Invalid WAVE format tag: '$waveTag'" }

        val fmtTag = readAsciiTag(header, 12)
        if (fmtTag == "fmt " && readAsciiTag(header, 36) == "data") {
            val audioFormat = buf.getShort(20).toInt() and 0xFFFF
            val channels = buf.getShort(22).toInt() and 0xFFFF
            val sampleRateHz = buf.getInt(24)
            val bitsPerSample = buf.getShort(34).toInt() and 0xFFFF
            val dataSizeBytes = buf.getInt(40)
            require(audioFormat == PCM_FORMAT.toInt()) { "Unsupported audio format: $audioFormat" }
            require(channels == 1 || channels == 2) { "Unsupported channel count: $channels" }
            require(sampleRateHz > 0) { "Invalid sample rate: $sampleRateHz" }
            require(bitsPerSample == BITS_PER_SAMPLE.toInt()) { "Unsupported bits per sample: $bitsPerSample" }
            require(dataSizeBytes >= 0 && dataSizeBytes % 2 == 0) { "Invalid data size: $dataSizeBytes" }
            return WavHeader(
                sampleRateHz = sampleRateHz,
                channels = channels,
                bitsPerSample = bitsPerSample,
                dataSizeBytes = dataSizeBytes
            )
        }

        // Fallback to full chunk scan for WAV files with non-standard extra chunks before data.
        val decoded = readWavFile(file)
        return WavHeader(
            sampleRateHz = decoded.sampleRateHz,
            channels = decoded.channels,
            bitsPerSample = decoded.bitsPerSample,
            dataSizeBytes = decoded.dataSizeBytes
        )
    }

    /**
     * Reads and validates a WAV file from disk.
     */
    @Throws(IOException::class)
    fun readWavFile(file: File): DecodedWav {
        if (!file.exists()) {
            throw IOException("WAV file does not exist: ${file.path}")
        }
        return decodeWavBytes(file.readBytes())
    }

    /**
     * Parses and validates RIFF/WAVE bytes into header metadata and 16-bit PCM samples.
     */
    fun decodeWavBytes(bytes: ByteArray): DecodedWav {
        require(bytes.size >= HEADER_SIZE_BYTES) {
            "WAV payload too small (${bytes.size} bytes < $HEADER_SIZE_BYTES)"
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        val riffTag = readAsciiTag(bytes, 0)
        require(riffTag == "RIFF") { "Invalid RIFF header: '$riffTag'" }

        val riffChunkSize = buf.getInt(4)
        require(riffChunkSize >= 36) { "Invalid RIFF chunk size: $riffChunkSize" }

        val waveTag = readAsciiTag(bytes, 8)
        require(waveTag == "WAVE") { "Invalid WAVE format tag: '$waveTag'" }

        var offset = 12
        var foundFmt = false
        var audioFormat = 0
        var channels = 0
        var sampleRateHz = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataSizeBytes = 0

        while (offset + 8 <= bytes.size) {
            val chunkId = readAsciiTag(bytes, offset)
            val chunkSize = buf.getInt(offset + 4)
            require(chunkSize >= 0) { "Negative WAV chunk size for '$chunkId': $chunkSize" }
            val payloadStart = offset + 8
            require(payloadStart.toLong() + chunkSize.toLong() <= bytes.size.toLong()) {
                "Truncated WAV chunk '$chunkId': declares $chunkSize bytes at offset $payloadStart, total=${bytes.size}"
            }

            when (chunkId) {
                "fmt " -> {
                    require(chunkSize >= 16) { "Invalid fmt chunk size: $chunkSize" }
                    audioFormat = buf.getShort(payloadStart).toInt() and 0xFFFF
                    channels = buf.getShort(payloadStart + 2).toInt() and 0xFFFF
                    sampleRateHz = buf.getInt(payloadStart + 4)
                    bitsPerSample = buf.getShort(payloadStart + 14).toInt() and 0xFFFF
                    foundFmt = true
                }
                "data" -> {
                    dataOffset = payloadStart
                    dataSizeBytes = chunkSize
                    break
                }
            }

            // RIFF chunks are word-aligned (padded to even byte boundary).
            val paddedSize = chunkSize + (chunkSize and 1)
            offset = payloadStart + paddedSize
        }

        require(foundFmt) { "Missing 'fmt ' chunk in WAV payload" }
        require(audioFormat == PCM_FORMAT.toInt()) { "Unsupported audio format: $audioFormat (expected PCM=1)" }
        require(channels == 1 || channels == 2) { "Unsupported channel count: $channels" }
        require(sampleRateHz > 0) { "Invalid sample rate in WAV header: $sampleRateHz" }
        require(bitsPerSample == BITS_PER_SAMPLE.toInt()) {
            "Unsupported bits per sample: $bitsPerSample (expected 16)"
        }
        require(dataOffset >= 0) { "Missing 'data' chunk in WAV payload" }
        require(dataSizeBytes % 2 == 0) {
            "Invalid 16-bit PCM data chunk byte length: $dataSizeBytes"
        }

        val sampleCount = dataSizeBytes / 2
        val samples = ShortArray(sampleCount)
        buf.position(dataOffset)
        for (i in 0 until sampleCount) {
            samples[i] = buf.short
        }

        return DecodedWav(
            sampleRateHz = sampleRateHz,
            channels = channels,
            bitsPerSample = bitsPerSample,
            samples = samples
        )
    }

    private fun validateParams(sampleRateHz: Int, channels: Int, sampleCount: Int) {
        require(sampleRateHz > 0) { "sampleRateHz must be positive, got $sampleRateHz" }
        require(channels == 1 || channels == 2) { "channels must be 1 or 2, got $channels" }
        val dataSizeLong = sampleCount.toLong() * 2L
        require(dataSizeLong + HEADER_SIZE_BYTES <= Int.MAX_VALUE) {
            "WAV file exceeds 2 GB RIFF Int limit: $dataSizeLong bytes"
        }
    }

    private fun writeHeaderToBuffer(
        buf: ByteBuffer,
        sampleRateHz: Int,
        channels: Int,
        dataSizeBytes: Int
    ) {
        val byteRate = sampleRateHz * channels * 2
        val blockAlign = (channels * 2).toShort()
        val totalDataLen = dataSizeBytes + 36

        buf.put('R'.code.toByte())
        buf.put('I'.code.toByte())
        buf.put('F'.code.toByte())
        buf.put('F'.code.toByte())
        buf.putInt(totalDataLen)
        buf.put('W'.code.toByte())
        buf.put('A'.code.toByte())
        buf.put('V'.code.toByte())
        buf.put('E'.code.toByte())

        // fmt sub-chunk
        buf.put('f'.code.toByte())
        buf.put('m'.code.toByte())
        buf.put('t'.code.toByte())
        buf.put(' '.code.toByte())
        buf.putInt(16) // PCM sub-chunk size
        buf.putShort(PCM_FORMAT)
        buf.putShort(channels.toShort())
        buf.putInt(sampleRateHz)
        buf.putInt(byteRate)
        buf.putShort(blockAlign)
        buf.putShort(BITS_PER_SAMPLE)

        // data sub-chunk
        buf.put('d'.code.toByte())
        buf.put('a'.code.toByte())
        buf.put('t'.code.toByte())
        buf.put('a'.code.toByte())
        buf.putInt(dataSizeBytes)
    }

    private fun readAsciiTag(bytes: ByteArray, offset: Int): String {
        return String(bytes, offset, 4, Charsets.US_ASCII)
    }

    private fun moveAtomically(source: File, target: File) {
        val srcPath = source.toPath()
        val dstPath = target.toPath()
        try {
            Files.move(srcPath, dstPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(srcPath, dstPath, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
