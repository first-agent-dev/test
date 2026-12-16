package io.github.firstagentdev.byezapret

import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject

/**
 * CT-I06-1.4 (ADR §8.3): pre-dispatch ticket for one engine start.
 *
 * The ticket is written (commit-checked) before dispatch; `:engine` echoes
 * `dispatchId + argsDigest` on every result. Cold start may adopt a live engine only
 * when the echo matches the stored ticket; otherwise attribution is UNVERIFIED.
 * The ticket is never config SSOT — `SessionState`/`EnginePlanStore` remain truth.
 */
internal data class DispatchTicket(
    val dispatchId: String,
    val operationId: String,
    val role: RunRole,
    val config: ConfigIdentity,
    val argsDigest: String,
    val createdAtMs: Long,
)

internal interface DispatchTicketStore {
    fun read(): DispatchTicket?
    /** Commit-checked atomic write; `false` must leave prior state intact. */
    fun write(ticket: DispatchTicket): Boolean
}

internal fun encodeDispatchTicket(ticket: DispatchTicket): String = JSONObject().apply {
    put("schemaVersion", 1)
    put("dispatchId", ticket.dispatchId)
    put("operationId", ticket.operationId)
    put("role", ticket.role.name)
    put("configToken", configIdentityToken(ticket.config))
    put("argsDigest", ticket.argsDigest)
    put("createdAtMs", ticket.createdAtMs)
}.toString()

/** Fail-closed inverse of [encodeDispatchTicket]; null = missing/corrupt ticket. */
internal fun decodeDispatchTicket(raw: String?): DispatchTicket? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val json = JSONObject(raw)
        if (json.optInt("schemaVersion", -1) != 1) return@runCatching null
        val config = parseConfigIdentityToken(json.getString("configToken")) ?: return@runCatching null
        val argsDigest = json.getString("argsDigest")
        if (!isHexDigest(argsDigest)) return@runCatching null
        DispatchTicket(
            dispatchId = json.getString("dispatchId"),
            operationId = json.getString("operationId"),
            role = RunRole.valueOf(json.getString("role")),
            config = config,
            argsDigest = argsDigest,
            createdAtMs = json.getLong("createdAtMs"),
        )
    }.getOrNull()
}

/**
 * File-backed ticket store: `noBackupFilesDir/engine-dispatch-ticket.json`,
 * unique sibling tmp → flush + `FileDescriptor.sync()` → same-directory rename.
 */
internal class FileDispatchTicketStore(private val dir: File) : DispatchTicketStore {
    private val file: File get() = File(dir, FILE_NAME)

    override fun read(): DispatchTicket? {
        val target = file
        if (!target.isFile) return null
        val raw = runCatching { target.readBytes().toString(Charsets.UTF_8) }.getOrNull() ?: return null
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        return decodeDispatchTicket(raw)
    }

    override fun write(ticket: DispatchTicket): Boolean {
        val bytes = encodeDispatchTicket(ticket).toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) return false
        val target = file
        val tmp = File(dir, "$FILE_NAME.tmp-${System.nanoTime()}")
        return try {
            dir.mkdirs()
            FileOutputStream(tmp).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return false
            }
            true
        } catch (_: Exception) {
            runCatching { tmp.delete() }
            false
        }
    }

    companion object {
        const val FILE_NAME = "engine-dispatch-ticket.json"
        private const val MAX_BYTES = 8 * 1024
    }
}
