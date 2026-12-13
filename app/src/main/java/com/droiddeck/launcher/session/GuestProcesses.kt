package com.droiddeck.launcher.session

import android.os.SystemClock
import java.io.File

/** The guest's process tree under the session, read from the host's own /proc entries. */
object GuestProcesses {
    class Proc(
        val pid: Int, val name: String, val cpuPercent: Int, val memoryKb: Long, val depth: Int,
        val system: Boolean, internal val started: Long,
    )

    private class Stat(val parent: Int, val started: Long, val ticks: Long)

    private const val PAGE_KB = 4L

    private val PRETTY = mapOf(
        "wineserver" to "wine server",
        "wine" to "wine",
        "wine-preloader" to "wine",
        "wine64-preloader" to "wine",
        "steam" to "Steam",
        "steamwebhelper" to "Steam web helper",
        "reaper" to "Steam reaper",
        "pv-bwrap" to "pressure-vessel",
        "droiddeck-agent" to "agent",
        "droiddeck-session" to "session",
        "droiddeck-game-env" to "game environment",
        "droiddeck-esync" to "esync",
    )

    private val SYSTEM = setOf(
        "gamescope", "xwayland", "steam", "steamwebhelper", "reaper", "pv-bwrap",
        "droiddeck-session", "droiddeck-agent", "droiddeck-clipboard", "droiddeck-gpu-window",
        "pulseaudio", "dbus-daemon", "kwin_wayland", "plasmashell", "pcmanfm",
    )

    private var previous = emptyMap<Int, Pair<Long, Long>>()
    private var sampledAt = 0L

    @Synchronized
    fun snapshot(rootPid: Int): List<Proc> {
        val now = SystemClock.elapsedRealtime()
        val elapsed = if (sampledAt == 0L) 0L else (now - sampledAt).coerceAtLeast(1L)
        val stats = stats()
        val children = HashMap<Int, MutableList<Int>>()
        for ((pid, stat) in stats) children.getOrPut(stat.parent) { ArrayList() }.add(pid)
        val out = ArrayList<Proc>()
        val samples = HashMap<Int, Pair<Long, Long>>()
        val queue = ArrayDeque<Pair<Int, Int>>()
        queue.add(rootPid to 0)
        while (queue.isNotEmpty()) {
            val (pid, depth) = queue.removeFirst()
            val kids = children[pid] ?: continue
            for (child in kids) {
                val stat = stats[child] ?: continue
                samples[child] = stat.started to stat.ticks
                val prior = previous[child]?.takeIf { it.first == stat.started }
                val percent = if (prior == null || elapsed <= 0L) 0 else
                    ((stat.ticks - prior.second) * 1000L / elapsed).toInt().coerceIn(0, 1000)
                val cmdline = cmdline(child)
                val base = baseName(cmdline, exeName(child))
                val name = PRETTY[base.lowercase()] ?: base.ifEmpty { "?" }
                out.add(Proc(child, name, percent, memoryKb(child), depth, child == rootPid || base.lowercase() in SYSTEM, stat.started))
                queue.add(child to depth + 1)
            }
        }
        previous = samples
        sampledAt = now
        return out
    }

    fun kill(proc: Proc) {
        if (proc.system) return
        val targets = ArrayList<Pair<Int, Long>>()
        targets.add(proc.pid to proc.started)
        val stats = stats()
        val children = HashMap<Int, MutableList<Int>>()
        for ((pid, stat) in stats) children.getOrPut(stat.parent) { ArrayList() }.add(pid)
        val queue = ArrayDeque<Int>().apply { add(proc.pid) }
        while (queue.isNotEmpty()) {
            val kids = children[queue.removeFirst()] ?: continue
            for (child in kids) {
                val stat = stats[child] ?: continue
                targets.add(child to stat.started)
                queue.add(child)
            }
        }
        val signal = { pid: Int, started: Long, value: Int ->
            val stat = readStat(pid)
            if (stat != null && stat.second == started) runCatching { android.os.Process.sendSignal(pid, value) }
        }
        for ((pid, started) in targets.reversed()) signal(pid, started, 15)
        val deadline = SystemClock.elapsedRealtime() + 1_500L
        while (SystemClock.elapsedRealtime() < deadline && targets.any { File("/proc/${it.first}").exists() }) SystemClock.sleep(50)
        for ((pid, started) in targets.reversed()) if (File("/proc/$pid").exists()) signal(pid, started, 9)
    }

    private fun stats(): Map<Int, Stat> {
        val out = HashMap<Int, Stat>()
        for (entry in File("/proc").listFiles() ?: return out) {
            val pid = entry.name.toIntOrNull() ?: continue
            val text = runCatching { File(entry, "stat").readText() }.getOrNull() ?: continue
            val close = text.lastIndexOf(')')
            if (close < 0 || close + 2 >= text.length) continue
            val fields = text.substring(close + 2).split(Regex("\\s+"))
            if (fields.size < 20) continue
            val parent = fields[1].toIntOrNull() ?: continue
            val ticks = (fields[11].toLongOrNull() ?: 0L) + (fields[12].toLongOrNull() ?: 0L)
            val started = fields[19].toLongOrNull() ?: 0L
            out[pid] = Stat(parent, started, ticks)
        }
        return out
    }

    private fun readStat(pid: Int): Pair<Int, Long>? {
        val text = runCatching { File("/proc/$pid/stat").readText() }.getOrNull() ?: return null
        val close = text.lastIndexOf(')')
        if (close < 0 || close + 2 >= text.length) return null
        val fields = text.substring(close + 2).split(Regex("\\s+"))
        if (fields.size < 20) return null
        val parent = fields[1].toIntOrNull() ?: return null
        val started = fields[19].toLongOrNull() ?: return null
        return parent to started
    }

    private fun cmdline(pid: Int): String =
        runCatching { File("/proc/$pid/cmdline").readBytes().toString(Charsets.UTF_8).replace('\u0000', ' ').trim() }
            .getOrDefault("")

    private fun exeName(pid: Int): String? =
        runCatching { File("/proc/$pid/exe").canonicalPath }.getOrNull()?.substringAfterLast('/')

    private fun memoryKb(pid: Int): Long = runCatching {
        val fields = File("/proc/$pid/statm").readText().trim().split(Regex("\\s+"))
        (fields[1].toLongOrNull() ?: 0L) * PAGE_KB
    }.getOrDefault(0L)

    private fun baseName(cmdline: String, exe: String?): String {
        val tokens = cmdline.split(' ').filter { it.isNotEmpty() }
        val windows = tokens.firstOrNull { it.trim('"', '\'').endsWith(".exe", true) }
        val raw = windows ?: tokens.firstOrNull() ?: exe ?: "?"
        return raw.replace('\\', '/').substringAfterLast('/').trim('"', '\'')
    }
}
