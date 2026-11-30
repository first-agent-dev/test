package io.github.firstagentdev.byezapret

import android.content.Context
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/** Persisted owner state shared by Activity and service processes for one contour run. */
internal enum class LifecycleOutcomePhase { STARTING, READY, STOPPING, STOPPED, FAILED }

internal data class LifecycleOutcomeRecord(
    val runId: Long,
    val phase: LifecycleOutcomePhase,
    val failureMessage: String? = null,
) {
    init {
        require(runId > 0L) { "runId must be positive" }
        require((phase == LifecycleOutcomePhase.FAILED) == (failureMessage != null)) {
            "Only FAILED records carry an error message"
        }
    }
}

internal enum class LifecycleContour(val fileName: String) {
    BYEDPI_ENGINE("byedpi-engine-lifecycle.bin"),
    HEV_VPN("hev-vpn-lifecycle.bin"),
}

/** Pure, bounded binary codec so corrupted or older records fail closed and are unit-testable. */
internal object LifecycleOutcomeCodec {
    private const val MAGIC = 0x425A4C43 // "BZLC"
    private const val VERSION = 1
    private const val MAX_MESSAGE_BYTES = 2048
    internal const val MAX_RECORD_BYTES = 24 + MAX_MESSAGE_BYTES

    fun encode(record: LifecycleOutcomeRecord): ByteArray {
        val message = record.failureMessage?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        require(message.size <= MAX_MESSAGE_BYTES) { "Lifecycle error message exceeds $MAX_MESSAGE_BYTES bytes" }
        return ByteArrayOutputStream().use { buffer ->
            DataOutputStream(buffer).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(VERSION)
                output.writeLong(record.runId)
                output.writeInt(record.phase.ordinal)
                output.writeInt(message.size)
                output.write(message)
            }
            buffer.toByteArray()
        }
    }

    @Throws(IOException::class)
    fun decode(bytes: ByteArray): LifecycleOutcomeRecord {
        if (bytes.size > MAX_RECORD_BYTES) throw IOException("Lifecycle record is oversized")
        try {
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                if (input.readInt() != MAGIC) throw IOException("Lifecycle record magic is invalid")
                if (input.readInt() != VERSION) throw IOException("Lifecycle record version is unsupported")
                val runId = input.readLong()
                val phaseOrdinal = input.readInt()
                val phase = LifecycleOutcomePhase.entries.getOrNull(phaseOrdinal)
                    ?: throw IOException("Lifecycle record phase is invalid")
                val messageSize = input.readInt()
                if (messageSize !in 0..MAX_MESSAGE_BYTES || messageSize != input.available()) {
                    throw IOException("Lifecycle record message length is invalid")
                }
                val messageBytes = ByteArray(messageSize)
                input.readFully(messageBytes)
                if (input.available() != 0) throw IOException("Lifecycle record has trailing bytes")
                val message = if (messageSize == 0) null else messageBytes.toString(Charsets.UTF_8)
                return try {
                    LifecycleOutcomeRecord(runId, phase, message)
                } catch (invalid: IllegalArgumentException) {
                    throw IOException("Lifecycle record fields are inconsistent", invalid)
                }
            }
        } catch (truncated: java.io.EOFException) {
            throw IOException("Lifecycle record is truncated", truncated)
        }
    }

    fun nextRunId(record: LifecycleOutcomeRecord?): Long {
        val previous = record?.runId ?: 0L
        if (previous == Long.MAX_VALUE) throw IOException("Lifecycle run id is exhausted")
        return previous + 1L
    }

}

internal sealed class LifecycleOutcomeRead {
    data object Missing : LifecycleOutcomeRead()
    data class Found(val record: LifecycleOutcomeRecord) : LifecycleOutcomeRead()
    data class Corrupt(val reason: String) : LifecycleOutcomeRead()
}

/** Atomic, no-backup storage; the caller owns policy for live-owner vs stale-owner records. */
internal class LifecycleOutcomeStore(context: Context, contour: LifecycleContour) {
    private val baseFile = File(context.noBackupFilesDir, contour.fileName)
    private val lockFile = File(context.noBackupFilesDir, "${contour.fileName}.lock")
    private val atomicFile = AtomicFile(baseFile)
    private val processMonitor = processMonitors.computeIfAbsent(lockFile.absolutePath) { Any() }

    fun read(): LifecycleOutcomeRead = try {
        withCrossProcessLock {
            val bytes = atomicFile.openRead().use { input -> readBounded(input) }
            LifecycleOutcomeRead.Found(LifecycleOutcomeCodec.decode(bytes))
        }
    } catch (_: java.io.FileNotFoundException) {
        LifecycleOutcomeRead.Missing
    } catch (failure: IOException) {
        LifecycleOutcomeRead.Corrupt(failure.message ?: "Lifecycle record could not be read")
    } catch (failure: RuntimeException) {
        LifecycleOutcomeRead.Corrupt(failure.message ?: "Lifecycle record is invalid")
    }

    @Throws(IOException::class)
    fun write(record: LifecycleOutcomeRecord) = withCrossProcessLock {
        val bytes = LifecycleOutcomeCodec.encode(record)
        val stream = atomicFile.startWrite()
        try {
            stream.write(bytes)
            atomicFile.finishWrite(stream)
        } catch (failure: Exception) {
            atomicFile.failWrite(stream)
            if (failure is IOException) throw failure
            throw IOException("Lifecycle record write failed", failure)
        }
    }

    private fun readBounded(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(512)
        while (true) {
            val remaining = LifecycleOutcomeCodec.MAX_RECORD_BYTES + 1 - output.size()
            val count = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (count < 0) return output.toByteArray()
            output.write(buffer, 0, count)
            if (output.size() > LifecycleOutcomeCodec.MAX_RECORD_BYTES) {
                throw IOException("Lifecycle record is oversized")
            }
        }
    }

    private fun <T> withCrossProcessLock(block: () -> T): T = synchronized(processMonitor) {
        val parent = lockFile.parentFile
        if (parent == null || (!parent.isDirectory && !parent.mkdirs())) {
            throw IOException("Could not create lifecycle state directory")
        }
        RandomAccessFile(lockFile, "rw").use { file ->
            file.channel.lock().use { block() }
        }
    }

    companion object {
        private val processMonitors = java.util.concurrent.ConcurrentHashMap<String, Any>()
    }
}

internal sealed class LifecycleOwnerOutcome {
    data object NoPriorRun : LifecycleOwnerOutcome()
    data class Stopped(val runId: Long) : LifecycleOwnerOutcome()
    data class Failed(val runId: Long?, val message: String) : LifecycleOwnerOutcome()
}

/** Converts a dead owner record to a truthful outcome; active-phase leftovers are failures. */
internal fun LifecycleOwnerOutcome.toEngineStatus(): Pair<Int, String?> = when (this) {
    LifecycleOwnerOutcome.NoPriorRun -> ByedpiEngineService.RESULT_STOPPED to null
    is LifecycleOwnerOutcome.Stopped -> ByedpiEngineService.RESULT_STOPPED to null
    is LifecycleOwnerOutcome.Failed -> ByedpiEngineService.RESULT_FAILED to message
}

internal fun lifecycleOutcomeAfterOwnerExit(read: LifecycleOutcomeRead): LifecycleOwnerOutcome = when (read) {
    LifecycleOutcomeRead.Missing -> LifecycleOwnerOutcome.NoPriorRun
    is LifecycleOutcomeRead.Corrupt -> LifecycleOwnerOutcome.Failed(
        runId = null,
        message = "Не удалось прочитать сохранённое состояние контура: ${read.reason}",
    )
    is LifecycleOutcomeRead.Found -> when (read.record.phase) {
        LifecycleOutcomePhase.STOPPED -> LifecycleOwnerOutcome.Stopped(read.record.runId)
        LifecycleOutcomePhase.FAILED -> LifecycleOwnerOutcome.Failed(
            read.record.runId,
            read.record.failureMessage ?: "Неизвестная ошибка контура",
        )
        LifecycleOutcomePhase.STARTING, LifecycleOutcomePhase.READY, LifecycleOutcomePhase.STOPPING ->
            LifecycleOwnerOutcome.Failed(
                read.record.runId,
                "Процесс контура неожиданно завершился в состоянии ${read.record.phase}; повторите запуск",
            )
    }
}
