package io.github.firstagentdev.byezapret

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

/** Durable execution proof state; a matching pre-dispatch echo is never a commit. */
internal enum class DispatchCommitState { PREPARED, COMMITTED }

/**
 * CT-I06-1.4 (ADR §8.3): pre-dispatch identity and transaction proof for one engine run.
 *
 * The ticket is written as PREPARED before dispatch. Only a checked READY boundary may
 * atomically commit the matching run id. It remains recovery evidence, never config SSOT.
 */
internal data class DispatchTicket(
    val dispatchId: String,
    val operationId: String,
    val role: RunRole,
    val config: ConfigIdentity,
    val argsDigest: String,
    val createdAtMs: Long,
    val commitState: DispatchCommitState = DispatchCommitState.PREPARED,
    val committedRunId: Long? = null,
) {
    init {
        require(dispatchId.isNotBlank() && dispatchId.length <= MAX_TICKET_ID_CHARS)
        require(operationId.isNotBlank() && operationId.length <= MAX_TICKET_ID_CHARS)
        require(isHexDigest(argsDigest))
        require(createdAtMs >= 0L)
        require(
            (commitState == DispatchCommitState.PREPARED && committedRunId == null) ||
                (commitState == DispatchCommitState.COMMITTED && committedRunId != null && committedRunId > 0L),
        ) { "Dispatch ticket commit state and run id disagree" }
    }
}

internal interface DispatchTicketStore {
    fun read(): DispatchTicket?

    /** Checked atomic write of an uncommitted pre-dispatch record; false means no dispatch. */
    fun write(ticket: DispatchTicket): Boolean

    /**
     * Checked atomic state transition for exactly [dispatchId] and positive [runId].
     * Repeating the same commit is idempotent; stale, mismatched or ambiguous writes fail.
     */
    fun commit(dispatchId: String, runId: Long): Boolean
}

private const val DISPATCH_TICKET_SCHEMA_VERSION = 2
private const val MAX_TICKET_ID_CHARS = 128
private const val MAX_TICKET_BYTES = 8 * 1024

private val V1_TICKET_KEYS = setOf(
    "schemaVersion",
    "dispatchId",
    "operationId",
    "role",
    "configToken",
    "argsDigest",
    "createdAtMs",
)
private val V2_TICKET_KEYS = V1_TICKET_KEYS + setOf("commitState", "committedRunId")

/** JSON numbers must be exact integers; coercing 4.9 or an overflowing value could forge proof. */
private fun Number.toExactLongOrNull(): Long? = when (this) {
    is Byte, is Short, is Int, is Long -> toLong()
    else -> toString().toLongOrNull()
}

/** Encodes schema v2; a new ticket always starts PREPARED unless it is a read-back value. */
internal fun encodeDispatchTicket(ticket: DispatchTicket): String = JSONObject().apply {
    put("schemaVersion", DISPATCH_TICKET_SCHEMA_VERSION)
    put("dispatchId", ticket.dispatchId)
    put("operationId", ticket.operationId)
    put("role", ticket.role.name)
    put("configToken", configIdentityToken(ticket.config))
    put("argsDigest", ticket.argsDigest)
    put("createdAtMs", ticket.createdAtMs)
    put("commitState", ticket.commitState.name)
    put("committedRunId", ticket.committedRunId ?: JSONObject.NULL)
}.toString()

/**
 * Fail-closed decoder. A schema-v1 ticket is retained as PREPARED because it has no
 * committed-run proof; it can never authorize cold-start attribution.
 */
internal fun decodeDispatchTicket(raw: String?): DispatchTicket? {
    if (raw.isNullOrBlank() || raw.toByteArray(Charsets.UTF_8).size > MAX_TICKET_BYTES) return null
    return runCatching {
        val json = JSONObject(raw)
        val schema = (json.opt("schemaVersion") as? Number)?.toExactLongOrNull() ?: return@runCatching null
        val expectedKeys = when (schema) {
            1L -> V1_TICKET_KEYS
            DISPATCH_TICKET_SCHEMA_VERSION.toLong() -> V2_TICKET_KEYS
            else -> return@runCatching null
        }
        if (json.keys().asSequence().toSet() != expectedKeys) return@runCatching null
        val dispatchId = json.opt("dispatchId") as? String ?: return@runCatching null
        val operationId = json.opt("operationId") as? String ?: return@runCatching null
        val roleText = json.opt("role") as? String ?: return@runCatching null
        val configToken = json.opt("configToken") as? String ?: return@runCatching null
        val config = parseConfigIdentityToken(configToken) ?: return@runCatching null
        val argsDigest = json.opt("argsDigest") as? String ?: return@runCatching null
        val createdAtMs = (json.opt("createdAtMs") as? Number)?.toExactLongOrNull()
            ?: return@runCatching null
        if (dispatchId.isBlank() || dispatchId.length > MAX_TICKET_ID_CHARS ||
            operationId.isBlank() || operationId.length > MAX_TICKET_ID_CHARS ||
            !isHexDigest(argsDigest) || createdAtMs < 0L
        ) return@runCatching null

        val commitState: DispatchCommitState
        val committedRunId: Long?
        if (schema == 1L) {
            commitState = DispatchCommitState.PREPARED
            committedRunId = null
        } else {
            commitState = runCatching {
                DispatchCommitState.valueOf(json.opt("commitState") as? String ?: return@runCatching null)
            }.getOrNull() ?: return@runCatching null
            val rawRunId = json.opt("committedRunId")
            committedRunId = if (rawRunId == null || rawRunId == JSONObject.NULL) {
                null
            } else {
                (rawRunId as? Number)?.toExactLongOrNull() ?: return@runCatching null
            }
            if ((commitState == DispatchCommitState.PREPARED && committedRunId != null) ||
                (commitState == DispatchCommitState.COMMITTED && (committedRunId == null || committedRunId <= 0L))
            ) return@runCatching null
        }
        DispatchTicket(
            dispatchId = dispatchId,
            operationId = operationId,
            role = runCatching { RunRole.valueOf(roleText) }.getOrNull() ?: return@runCatching null,
            config = config,
            argsDigest = argsDigest,
            createdAtMs = createdAtMs,
            commitState = commitState,
            committedRunId = committedRunId,
        )
    }.getOrNull()
}

/**
 * File-backed ticket store: `noBackupFilesDir/engine-dispatch-ticket.json`, sibling tmp
 * + file sync + atomic rename + bounded read-back. A cross-process lock fences commit and
 * replacement so an old READY callback cannot commit a newer dispatch.
 */
internal class FileDispatchTicketStore(private val dir: File) : DispatchTicketStore {
    private val file: File get() = File(dir, FILE_NAME)
    private val lockFile: File get() = File(dir, LOCK_FILE_NAME)

    override fun read(): DispatchTicket? = withExclusiveLock(onFailure = { null }) {
        readUnlocked()
    }

    override fun write(ticket: DispatchTicket): Boolean {
        if (ticket.commitState != DispatchCommitState.PREPARED || ticket.committedRunId != null) return false
        return withExclusiveLock(onFailure = { false }) {
            val current = readUnlocked()
            if (current?.dispatchId == ticket.dispatchId) {
                return@withExclusiveLock current == ticket
            }
            writeAtomic(ticket)
        }
    }

    override fun commit(dispatchId: String, runId: Long): Boolean {
        if (dispatchId.isBlank() || runId <= 0L) return false
        return withExclusiveLock(onFailure = { false }) {
            val current = readUnlocked() ?: return@withExclusiveLock false
            if (current.dispatchId != dispatchId) return@withExclusiveLock false
            if (current.commitState == DispatchCommitState.COMMITTED) {
                return@withExclusiveLock current.committedRunId == runId
            }
            val committed = current.copy(
                commitState = DispatchCommitState.COMMITTED,
                committedRunId = runId,
            )
            writeAtomic(committed)
            when (readUnlocked()) {
                committed -> true // checked durable proof, including an ambiguous rename result
                current -> false // the failed transition left the original PREPARED proof intact
                else -> {
                    // Never leave a readable but ambiguous COMMITTED marker after returning false.
                    if (writeAtomic(current) && readUnlocked() == current) {
                        false
                    } else {
                        file.delete() // fail closed if restoration itself cannot be verified
                        false
                    }
                }
            }
        }
    }

    private fun readUnlocked(): DispatchTicket? {
        val raw = readBounded(file) ?: return null
        return decodeDispatchTicket(raw)
    }

    private fun writeAtomic(ticket: DispatchTicket): Boolean {
        val bytes = encodeDispatchTicket(ticket).toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_TICKET_BYTES) return false
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return false
        val tmp = File(dir, "$FILE_NAME.tmp-${UUID.randomUUID()}")
        return try {
            FileOutputStream(tmp).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            // Replace the existing ticket atomically; File.renameTo is platform-dependent
            // and may refuse to replace an existing target on the Windows JVM test host.
            Files.move(
                tmp.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            val rawBack = readBounded(file) ?: return false
            rawBack.toByteArray(Charsets.UTF_8).contentEquals(bytes) && decodeDispatchTicket(rawBack) == ticket
        } catch (_: Exception) {
            false
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun readBounded(source: File): String? {
        if (!source.isFile) return null
        return try {
            source.inputStream().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_TICKET_BYTES) return null
                    output.write(buffer, 0, count)
                }
                output.toByteArray().toString(Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        }
    }

    private inline fun <T> withExclusiveLock(onFailure: () -> T, block: () -> T): T {
        val lockPath = lockFile.absolutePath
        val monitor = processMonitors.computeIfAbsent(lockPath) { Any() }
        synchronized(monitor) {
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return onFailure()
            return try {
                RandomAccessFile(lockFile, "rw").use { lockHandle ->
                    val channel: FileChannel = lockHandle.channel
                    channel.lock().use { block() }
                }
            } catch (_: Exception) {
                // A lock failure must not authorize a write or adoption.
                onFailure()
            }
        }
    }

    companion object {
        const val FILE_NAME = "engine-dispatch-ticket.json"
        const val LOCK_FILE_NAME = "engine-dispatch-ticket.lock"
        private val processMonitors = ConcurrentHashMap<String, Any>()
    }
}
