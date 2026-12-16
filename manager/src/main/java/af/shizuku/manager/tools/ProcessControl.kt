package af.shizuku.manager.tools

import androidx.compose.runtime.Immutable
import java.util.LinkedHashSet

/**
 * Processes as the ShizukuX server sees them: toybox `ps` for the table, `/proc` for details and
 * `kill` for signals. Every read and signal is simply attempted; SELinux or kernel refusals come
 * back as the command's own error, so shell and root each expose what they can actually reach.
 */
object ProcessControl {

    @Immutable
    data class Proc(
        val pid: Int,
        val ppid: Int,
        val pgid: Int,
        val uid: Int,
        val user: String,
        val state: String,
        val policy: String?,
        val priority: Int?,
        val nice: Int?,
        val rss: Long,
        val vsz: Long,
        val cpu: Float?,
        val time: String?,
        val elapsed: String?,
        val label: String?,
        val comm: String?,
        val args: String
    ) {
        val name: String = args.substringBefore(' ').let {
            if (it.startsWith('[')) args else it.substringAfterLast('/')
        }.ifEmpty { comm?.let { "[$it]" } ?: "?" }

        val isUserApp: Boolean get() = uid >= 10_000
    }

    data class Outcome(val ok: Boolean, val text: String)

    enum class Signal { TERM, KILL, INT, HUP, QUIT, STOP, CONT, USR1, USR2 }

    data class Limit(val name: String, val soft: String, val hard: String, val unit: String)
    data class Fd(val fd: Int, val target: String)

    internal val FULL = listOf(
        "PID", "PPID", "PGID", "UID", "USER", "S", "PCY", "PRI", "NI",
        "RSS", "VSZ", "%CPU", "TIME", "ELAPSED", "LABEL", "CMD", "CMDLINE"
    )
    internal val BASIC = listOf("PID", "PPID", "PGID", "UID", "USER", "S", "RSS", "VSZ", "CMDLINE")

    private val WHITESPACE = Regex("\\s+")

    suspend fun list(): Result<List<Proc>> {
        val errors = LinkedHashSet<String>()
        // Try the normal `ps` first, then toybox by name: some ROMs put a BusyBox ps on PATH
        // that does not understand these options.
        for (ps in listOf(listOf("ps"), listOf("toybox", "ps"))) {
            for (fields in listOf(FULL, BASIC)) {
                val result = PrivilegedShell.run(ps + listOf("-A", "-w", "-o", fields.joinToString(",")))
                val procs = parse(result.stdout, fields)
                if (result.ok && procs.isNotEmpty()) return Result.success(procs)
                errors += ps.joinToString(" ") + ": " +
                    result.errorText.trim().ifBlank { "exit ${result.exitCode}" }
            }
        }
        return Result.failure(IllegalStateException(errors.joinToString("\n")))
    }

    internal fun parse(output: String, fields: List<String>): List<Proc> =
        output.lineSequence().drop(1).mapNotNull { line ->
            val parts = line.trimStart().split(WHITESPACE, limit = fields.size)
            if (parts.size < fields.size - 1) return@mapNotNull null
            fun col(name: String): String? =
                fields.indexOf(name).takeIf { it >= 0 }?.let(parts::getOrNull)

            Proc(
                pid = col("PID")?.toIntOrNull() ?: return@mapNotNull null,
                ppid = col("PPID")?.toIntOrNull() ?: 0,
                pgid = col("PGID")?.toIntOrNull() ?: 0,
                uid = col("UID")?.toIntOrNull() ?: -1,
                user = col("USER").orEmpty(),
                state = col("S").orEmpty(),
                policy = col("PCY")?.takeIf { it != "-" },
                priority = col("PRI")?.toIntOrNull(),
                nice = col("NI")?.toIntOrNull(),
                rss = col("RSS")?.toLongOrNull() ?: 0,
                vsz = col("VSZ")?.toLongOrNull() ?: 0,
                cpu = col("%CPU")?.toFloatOrNull(),
                time = col("TIME"),
                elapsed = col("ELAPSED"),
                label = col("LABEL"),
                comm = col("CMD"),
                args = col("CMDLINE")?.trim().orEmpty()
            )
        }.toList()

    suspend fun readProc(pid: Int, entry: String): Outcome =
        outcome(PrivilegedShell.run(listOf("cat", "/proc/$pid/$entry")))
            .let {
                if (it.ok) it.copy(text = it.text.trimEnd('\u0000').replace('\u0000', '\n')) else it
            }

    suspend fun readLink(pid: Int, link: String): Outcome =
        outcome(PrivilegedShell.run(listOf("readlink", "/proc/$pid/$link")))

    suspend fun fds(pid: Int): Outcome =
        outcome(PrivilegedShell.run(listOf("ls", "-l", "/proc/$pid/fd")))

    suspend fun signal(pid: Int, signal: Signal): Outcome =
        outcome(PrivilegedShell.run(listOf("kill", "-s", signal.name, "$pid")))

    suspend fun signalGroup(pgid: Int, signal: Signal): Outcome =
        outcome(PrivilegedShell.run(listOf("sh", "-c", "kill -s ${signal.name} -- -$pgid")))

    fun parseStatus(text: String): Map<String, String> =
        text.lineSequence().mapNotNull { line ->
            val i = line.indexOf(':')
            if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
        }.toMap(LinkedHashMap())

    fun parseLimits(text: String): List<Limit> {
        val lines = text.lines().filter { it.isNotBlank() }
        val header = lines.firstOrNull() ?: return emptyList()
        val soft = header.indexOf("Soft Limit")
        val hard = header.indexOf("Hard Limit")
        val units = header.indexOf("Units")
        if (soft < 0 || hard < 0 || units < 0) return emptyList()

        fun String.cut(from: Int, to: Int) =
            if (from >= length) "" else substring(from, minOf(to, length)).trim()

        return lines.drop(1).map {
            Limit(it.cut(0, soft), it.cut(soft, hard), it.cut(hard, units), it.cut(units, it.length))
        }
    }

    fun parseEnviron(text: String): List<Pair<String, String>> = text.lines().filter { it.isNotEmpty() }.map {
        val i = it.indexOf('=')
        if (i < 0) it to "" else it.substring(0, i) to it.substring(i + 1)
    }

    fun parseFds(text: String): List<Fd> = text.lines().mapNotNull { line ->
        val arrow = line.indexOf(" -> ")
        if (arrow < 0) return@mapNotNull null
        val fd = line.substring(0, arrow).trimEnd().substringAfterLast(' ').toIntOrNull()
            ?: return@mapNotNull null
        Fd(fd, line.substring(arrow + 4))
    }.sortedBy { it.fd }

    fun parseCgroup(text: String): List<Pair<String, String>> =
        text.lines().filter { it.isNotBlank() }.map {
            val parts = it.split(':', limit = 3)
            if (parts.size < 3) it to "" else parts[1].ifEmpty { "v2" } to parts[2]
        }

    private fun outcome(result: ShellResult): Outcome = when {
        result.ok -> Outcome(true, result.stdout)
        else -> Outcome(false, result.errorText)
    }
}
