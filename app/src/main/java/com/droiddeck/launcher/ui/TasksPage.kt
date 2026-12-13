package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.agent.AgentGuest
import com.droiddeck.launcher.session.GuestProcesses
import com.droiddeck.launcher.session.NoSteamLaunch
import com.droiddeck.launcher.session.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TasksPage(track: (String) -> Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var processes by remember { mutableStateOf<List<GuestProcesses.Proc>>(emptyList()) }
    var runOpen by remember { mutableStateOf(false) }
    var runError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            val pid = SessionState.guestPid
            val list = if (SessionState.running && pid > 1) withContext(Dispatchers.IO) {
                runCatching { GuestProcesses.snapshot(pid) }.getOrDefault(emptyList())
            } else emptyList()
            processes = list
            delay(1_000)
        }
    }

    SettingsGroup(pluralStringResource(R.plurals.tasks_processes, processes.size, processes.size)) {
        if (processes.isEmpty()) {
            Text(
                stringResource(R.string.tasks_empty), fontSize = 12.sp, color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            )
        }
        for (proc in processes) key(proc.pid) {
            val indent = "   ".repeat((proc.depth - 1).coerceAtLeast(0))
            val detail = "PID ${proc.pid} · ${memory(proc.memoryKb)}" + if (proc.cpuPercent > 0) " · ${proc.cpuPercent}%" else ""
            SettingsRow(indent + proc.name, detail) {
                if (proc.system) Text(stringResource(R.string.tasks_system), fontSize = 12.sp, color = colors.onSurfaceVariant)
                else SecondaryButton(stringResource(R.string.tasks_end), compact = true, modifier = track("end:${proc.pid}")) {
                    scope.launch { withContext(Dispatchers.IO) { GuestProcesses.kill(proc) } }
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        SecondaryButton(stringResource(R.string.tasks_run), modifier = track("run").fillMaxWidth()) { runOpen = true }
    }
    runError?.let {
        Text(it, fontSize = 12.sp, color = colors.error, modifier = Modifier.padding(start = 14.dp, top = 8.dp))
    }
    if (runOpen) TextEntryDialog(stringResource(R.string.tasks_run_title), "", onDismiss = { runOpen = false }) { value ->
        runOpen = false
        val command = value.trim()
        if (command.isEmpty()) return@TextEntryDialog
        val attach = NoSteamLaunch.attach(SessionState.program, SessionState.programArgs)
        runError = null
        scope.launch {
            runError = withContext(Dispatchers.IO) {
                runCatching { AgentGuest.launch(app, command, attach?.appId, attach?.dir) }
                    .exceptionOrNull()?.message
            }
        }
    }
}

private fun memory(kb: Long): String {
    val mb = kb / 1024.0
    return if (mb >= 1024.0) String.format(java.util.Locale.ROOT, "%.1f GB", mb / 1024.0)
    else String.format(java.util.Locale.ROOT, "%.0f MB", mb)
}
