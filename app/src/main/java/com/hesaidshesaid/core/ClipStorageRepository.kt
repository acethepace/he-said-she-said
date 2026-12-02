package com.hesaidshesaid.core

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Metadata describing a persisted WAV audio clip on disk.
 */
data class SavedClip(
    val id: String,
    val file: File,
    val fileName: String,
    val createdAtMillis: Long,
    val durationMs: Long,
    val sampleCount: Int,
    val sampleRateHz: Int,
    val label: String,
    val fileSizeBytes: Long
)

/**
 * Storage contract for saving, listing, and deleting captured audio clips.
 */
interface ClipStorageRepository {
    fun saveClip(
        samples: ShortArray,
        sampleRateHz: Int,
        label: String = ""
    ): Result<SavedClip>

    fun listClips(): List<SavedClip>

    fun getClipById(id: String): SavedClip? = listClips().firstOrNull { it.id == id }

    fun saveTranscript(clipId: String, transcript: ClipTranscript) {}

    fun loadTranscript(clipId: String): ClipTranscript? = null

    fun renameClip(id: String, newLabel: String): Result<SavedClip> =
        Result.failure(UnsupportedOperationException("Rename not supported"))

    fun deleteClip(id: String): Boolean

    fun deleteAll()
}

/**
 * Disk-backed [ClipStorageRepository] that writes atomic RIFF/WAVE files and lightweight
 * optional `.meta` label sidecars so clips persist cleanly across process restarts.
 */
class FileClipStorageRepository(
    private val storageDir: File,
    private val clock: Clock = SystemClock
) : ClipStorageRepository {

    private val sequence = AtomicInteger(0)
    private val writeLock = Any()

    override fun saveClip(
        samples: ShortArray,
        sampleRateHz: Int,
        label: String
    ): Result<SavedClip> {
        return try {
            require(samples.isNotEmpty()) { "Cannot save empty PCM sample array" }
            require(sampleRateHz > 0) { "sampleRateHz must be positive, got $sampleRateHz" }

            if (storageDir.exists() && !storageDir.isDirectory) {
                throw IOException("Storage path is not a directory: ${storageDir.path}")
            }
            if (!storageDir.exists() && !storageDir.mkdirs() && !storageDir.exists()) {
                throw IOException("Could not create clip storage directory: ${storageDir.path}")
            }

            val createdAt = clock.nowMillis()
            val clipTarget = synchronized(writeLock) {
                allocateUniqueClipFile(createdAt)
            }
            val clipId = clipTarget.nameWithoutExtension
            val resolvedLabel = label.trim().ifEmpty { DEFAULT_CLIP_LABEL }

            WavCodec.writeWavFileAtomically(
                targetFile = clipTarget,
                samples = samples,
                sampleRateHz = sampleRateHz,
                channels = 1
            )

            if (resolvedLabel != DEFAULT_CLIP_LABEL) {
                val metaFile = File(storageDir, "$clipId$META_EXTENSION")
                synchronized(writeLock) {
                    if (clipTarget.isFile) {
                        writeTextAtomically(metaFile, resolvedLabel)
                    }
                }
            }

            val durationMs = (samples.size.toLong() * 1000L) / sampleRateHz.toLong()
            Result.success(
                SavedClip(
                    id = clipId,
                    file = clipTarget,
                    fileName = clipTarget.name,
                    createdAtMillis = createdAt,
                    durationMs = durationMs,
                    sampleCount = samples.size,
                    sampleRateHz = sampleRateHz,
                    label = resolvedLabel,
                    fileSizeBytes = clipTarget.length()
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override fun listClips(): List<SavedClip> {
        return synchronized(writeLock) {
            if (!storageDir.exists() || !storageDir.isDirectory) return@synchronized emptyList()
            val files = storageDir.listFiles { file ->
                file.isFile && file.name.endsWith(WAV_EXTENSION, ignoreCase = true)
            } ?: return@synchronized emptyList()

            files.mapNotNull { file -> parseSavedClip(file) }
                .sortedWith(compareByDescending<SavedClip> { it.createdAtMillis }.thenByDescending { it.id })
        }
    }

    override fun renameClip(id: String, newLabel: String): Result<SavedClip> {
        return synchronized(writeLock) {
            try {
                val wavFile = File(storageDir, "$id$WAV_EXTENSION")
                if (!wavFile.isFile) {
                    return@synchronized Result.failure(IllegalArgumentException("Clip not found: $id"))
                }
                val resolvedLabel = newLabel.trim().ifEmpty { DEFAULT_CLIP_LABEL }
                val metaFile = File(storageDir, "$id$META_EXTENSION")
                if (resolvedLabel == DEFAULT_CLIP_LABEL) {
                    if (metaFile.exists()) {
                        metaFile.delete()
                    }
                } else {
                    writeTextAtomically(metaFile, resolvedLabel)
                }
                parseSavedClip(wavFile)?.let { Result.success(it) }
                    ?: Result.failure(IOException("Failed to reload clip $id"))
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    override fun deleteClip(id: String): Boolean {
        return synchronized(writeLock) {
            val wavFile = File(storageDir, "$id$WAV_EXTENSION")
            val metaFile = File(storageDir, "$id$META_EXTENSION")
            val metaTmp = File(storageDir, "$id$META_EXTENSION.tmp")
            val transcriptFile = File(storageDir, "$id$TRANSCRIPT_EXTENSION")
            val transcriptTmp = File(storageDir, "$id$TRANSCRIPT_EXTENSION.tmp")
            listOf(metaFile, metaTmp, transcriptFile, transcriptTmp).forEach { sidecar ->
                if (sidecar.exists()) sidecar.delete()
            }
            if (wavFile.exists()) wavFile.delete() else false
        }
    }

    override fun deleteAll() {
        synchronized(writeLock) {
            if (!storageDir.exists() || !storageDir.isDirectory) return
            storageDir.listFiles()?.forEach { file ->
                if (file.isFile && (file.name.endsWith(WAV_EXTENSION) ||
                        file.name.endsWith(META_EXTENSION) ||
                        file.name.endsWith(TRANSCRIPT_EXTENSION) ||
                        file.name.endsWith(".tmp"))
                ) {
                    file.delete()
                }
            }
        }
    }

    override fun saveTranscript(clipId: String, transcript: ClipTranscript) {
        synchronized(writeLock) {
            runCatching {
                val wavFile = File(storageDir, "$clipId$WAV_EXTENSION")
                if (!wavFile.isFile) return@synchronized
                if (!storageDir.exists()) storageDir.mkdirs()
                val file = File(storageDir, "$clipId$TRANSCRIPT_EXTENSION")
                val content = transcript.segments.joinToString("\n") { seg ->
                    val cleanSpeaker = seg.speaker.replace("|", "/").replace("\r", " ").replace("\n", " ")
                    val cleanText = seg.text.replace("\r", " ").replace("\n", " ")
                    "${seg.startTimeMs}|${seg.endTimeMs}|$cleanSpeaker|${seg.confidence}|$cleanText"
                }
                writeTextAtomically(file, content)
            }
        }
    }

    override fun loadTranscript(clipId: String): ClipTranscript? {
        return synchronized(writeLock) {
            val file = File(storageDir, "$clipId$TRANSCRIPT_EXTENSION")
            if (!file.isFile) return@synchronized null
            runCatching {
                val segments = file.readLines(Charsets.UTF_8)
                    .filter { it.isNotBlank() }
                    .mapNotNull { line ->
                        val parts = line.split("|", limit = 5)
                        if (parts.size < 5) return@mapNotNull null
                        val startMs = parts[0].toLongOrNull() ?: return@mapNotNull null
                        val endMs = parts[1].toLongOrNull() ?: return@mapNotNull null
                        val confidence = parts[3].toFloatOrNull() ?: 0.85f
                        TranscriptSegment(
                            startTimeMs = startMs,
                            endTimeMs = endMs,
                            speaker = parts[2],
                            text = parts[4],
                            confidence = confidence
                        )
                    }
                val fullText = segments.joinToString("\n") { seg ->
                    "[${HeSaidSheSaidEngine.formatDurationMs(seg.startTimeMs)}] ${seg.speaker}: ${seg.text}"
                }
                ClipTranscript(clipId = clipId, fullText = fullText, segments = segments)
            }.getOrNull()
        }
    }

    private fun writeTextAtomically(targetFile: File, content: String) {
        val tempFile = File(storageDir, "${targetFile.name}.tmp")
        tempFile.writeText(content, Charsets.UTF_8)
        if (!tempFile.renameTo(targetFile)) {
            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tempFile.renameTo(targetFile)) {
                targetFile.writeText(content, Charsets.UTF_8)
                tempFile.delete()
            }
        }
    }

    private fun allocateUniqueClipFile(timestampMs: Long): File {
        while (true) {
            val seq = sequence.incrementAndGet()
            val seqFormatted = seq.toString().padStart(4, '0')
            val fileName = "${CLIP_PREFIX}_${timestampMs}_$seqFormatted$WAV_EXTENSION"
            val candidate = File(storageDir, fileName)
            if (!candidate.exists()) {
                return candidate
            }
        }
    }

    private fun parseSavedClip(file: File): SavedClip? {
        return try {
            val header = WavCodec.readWavHeader(file)
            val clipId = file.nameWithoutExtension
            val createdAt = parseTimestamp(clipId) ?: file.lastModified()
            val metaFile = File(storageDir, "$clipId$META_EXTENSION")
            val customLabel = if (metaFile.isFile) {
                runCatching { metaFile.readText(Charsets.UTF_8).trim() }.getOrNull()
            } else {
                null
            }
            val sampleCount = header.sampleCount
            val durationMs = if (header.sampleRateHz > 0) {
                (sampleCount.toLong() * 1000L) / header.sampleRateHz.toLong()
            } else {
                0L
            }
            SavedClip(
                id = clipId,
                file = file,
                fileName = file.name,
                createdAtMillis = createdAt,
                durationMs = durationMs,
                sampleCount = sampleCount,
                sampleRateHz = header.sampleRateHz,
                label = customLabel?.ifEmpty { DEFAULT_CLIP_LABEL } ?: DEFAULT_CLIP_LABEL,
                fileSizeBytes = file.length()
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseTimestamp(nameWithoutExt: String): Long? {
        val match = FILENAME_REGEX.matchEntire(nameWithoutExt) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    companion object {
        const val DEFAULT_CLIP_LABEL = "Saved Clip"
        private const val CLIP_PREFIX = "clip"
        private const val WAV_EXTENSION = ".wav"
        private const val META_EXTENSION = ".meta"
        private const val TRANSCRIPT_EXTENSION = ".transcript"
        private val FILENAME_REGEX = Regex("""^clip_(-?\d+)(?:_[a-z_]+)?_(\d+)$""")
    }
}
