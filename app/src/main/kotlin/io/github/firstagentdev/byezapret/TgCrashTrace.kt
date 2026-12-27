package io.github.firstagentdev.byezapret

import java.io.File
import java.io.FileOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * F-rc10-1 (owner's test 2026-12-27): the app died three times in eight minutes and left **nothing** -
 * no journal line, no file, no hint. On Android an uncaught `Throwable` in *any* thread ends the
 * process, and the default handler does that silently from the app's point of view: the relay's own
 * `run=stop` is never written, and a reader cannot tell a crash from the system killing the process.
 *
 * This installs the smallest thing that makes the difference visible on the phone, because the owner
 * triages from the phone: one `fatal` line in the same journal file the owner already sends, written
 * through a path that cannot throw (a crash handler that throws loses the evidence it was installed
 * for), then the platform's own handler runs as before - the process still dies, it just stops dying
 * anonymously.
 *
 * Shape-only (INV3): thread name, exception class, a censored message and up to [MAX_FRAMES] frame
 * names. No payload, no secret, no domain.
 */
object TgCrashTrace {
    /** Frames kept: enough to name the code path, short enough to stay greppable. */
    const val MAX_FRAMES = 3

    /** The `fatal` marker's field name in a journal line. */
    const val FATAL_FIELD = "fatal"

    /**
     * Installs the handler for the current process. [previous] is what the platform had installed
     * (normally `RuntimeInit.KillApplicationHandler`) - it is called after the line is on disk, so the
     * app's behaviour is unchanged and only the evidence is new. Returns true when the handler is ours.
     */
    fun install(
        directory: File,
        secrets: () -> Collection<String> = { emptyList() },
        sensitiveDomains: () -> Collection<String> = { emptyList() },
        previous: Thread.UncaughtExceptionHandler? = Thread.getDefaultUncaughtExceptionHandler(),
        clock: () -> Long = System::currentTimeMillis,
    ): Boolean = runCatching {
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            runCatching {
                appendLine(
                    directory,
                    lineFor(
                        threadName = thread?.name ?: "?",
                        failure = failure,
                        atMs = clock(),
                        secrets = secrets(),
                        sensitiveDomains = sensitiveDomains(),
                    ),
                )
            }
            // The evidence is written; hand the process back to the platform unchanged.
            // L6 (round-2 review): "unchanged" includes dying. If the platform had no handler installed,
            // the old `previous?.` form swallowed the failure and left the process alive in an unknown
            // state - the one thing a crash trace must never do.
            val delegate = previous
            if (delegate != null && delegate !== Thread.getDefaultUncaughtExceptionHandler()) {
                delegate.uncaughtException(thread, failure)
            } else {
                // Ourselves, or nothing: kill it the way the platform would.
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
        true
    }.getOrDefault(false)

    /** One journal line for a fatal throwable. Pure: what is written is decided here, testable on the JVM. */
    internal fun lineFor(
        threadName: String,
        failure: Throwable,
        atMs: Long,
        secrets: Collection<String> = emptyList(),
        sensitiveDomains: Collection<String> = emptyList(),
    ): String {
        val frames = JSONArray()
        runCatching {
            failure.stackTrace.take(MAX_FRAMES).forEach { element ->
                frames.put(
                    "${element.className.substringAfterLast('.')}.${element.methodName}" +
                        (if (element.lineNumber > 0) ":${element.lineNumber}" else ""),
                )
            }
        }
        val message = runCatching { failure.message ?: "" }.getOrDefault("")
        val body = JSONObject()
            .put("thread", threadName.take(64))
            .put("type", failure.javaClass.simpleName.take(80))
            .put(
                "msg",
                runCatching {
                    TgLogCensor.censor(
                        message,
                        secrets = secrets,
                        sensitiveDomains = sensitiveDomains,
                    ).take(160)
                }.getOrDefault(""),
            )
            .put("frames", frames)
        // A cause is often the honest answer ("caused by: SocketTimeoutException"): name its type only.
        failure.cause?.takeIf { it !== failure }?.let { cause ->
            body.put("cause", cause.javaClass.simpleName.take(80))
        }
        return JSONObject().put("t", atMs).put(FATAL_FIELD, body).toString()
    }

    /**
     * Appends a line to the journal file without taking the journal's lock and without allocating a
     * journal instance: a crash may happen inside that lock, and a crash handler must never wait.
     * A missing legend is written first, so the file stays self-describing for a reader.
     */
    internal fun appendLine(directory: File, line: String) {
        runCatching {
            directory.mkdirs()
            val file = File(directory, TgJournal.FILE_NAME)
            val needsLegend = !file.isFile || file.length() == 0L
            FileOutputStream(file, true).use { out ->
                if (needsLegend) out.write((TgJournal.META_LINE + "\n").toByteArray(Charsets.UTF_8))
                out.write((line + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
                // A dying process does not guarantee the buffer reaches the disk by itself.
                runCatching { out.fd.sync() }
            }
        }
    }
}
