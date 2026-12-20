package com.hdev.umbral

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale

data class AppEntry(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
)

data class UmbralUiState(
    val loadingApps: Boolean = true,
    val apps: List<AppEntry> = emptyList(),
    val selected: Set<String> = emptySet(),
    val rootGranted: Boolean = false,
    val daemonInstalled: Boolean = false,
    val daemonRunning: Boolean = false,
    val busy: Boolean = false,
    val query: String = "",
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        UmbralUiState(
            selected = prefs.getStringSet(KEY_TARGETS, emptySet()).orEmpty().toSet(),
        ),
    )
    val state: StateFlow<UmbralUiState> = _state.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private data class DaemonStatus(
        val root: Boolean,
        val installed: Boolean,
        val running: Boolean,
    )

    init {
        loadApps()
        refreshStatus()
    }

    // ------------------------------------------------------------------ Apps

    fun loadApps() {
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) {
                val app = getApplication<Application>()
                val pm = app.packageManager
                val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val collator = Collator.getInstance(Locale.getDefault())
                pm.queryIntentActivities(launcherIntent, 0)
                    .asSequence()
                    .mapNotNull { it.activityInfo?.applicationInfo }
                    .distinctBy { it.packageName }
                    .filter { it.packageName != app.packageName }
                    .map { info ->
                        val label = info.loadLabel(pm).toString().ifBlank { info.packageName }
                        val icon = runCatching {
                            info.loadIcon(pm)
                                .toBitmap(width = 96, height = 96)
                                .asImageBitmap()
                        }.getOrNull()
                        AppEntry(info.packageName, label, icon)
                    }
                    .sortedWith { a, b -> collator.compare(a.label, b.label) }
                    .toList()
            }
            _state.update { it.copy(apps = apps, loadingApps = false) }
        }
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
    }

    fun toggleApp(pkg: String) {
        if (!RootShell.isValidPackage(pkg)) return
        val current = _state.value.selected
        val next = if (pkg in current) current - pkg else current + pkg
        prefs.edit().putStringSet(KEY_TARGETS, HashSet(next)).apply()
        _state.update { it.copy(selected = next) }

        // Si el guardián ya está instalado y tenemos root, aplicamos la lista al
        // momento (el guardián la relee en cada cambio de app, sin reiniciarse).
        if (_state.value.rootGranted && _state.value.daemonInstalled) {
            viewModelScope.launch {
                val ok = withContext(Dispatchers.IO) { syncTargets(next) }
                if (!ok) _messages.trySend("No se pudo actualizar la lista en el guardián.")
            }
        }
    }

    // ---------------------------------------------------------------- Estado

    fun refreshStatus() {
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) { readStatus() }
            _state.update {
                it.copy(
                    rootGranted = status.root,
                    daemonInstalled = status.installed,
                    daemonRunning = status.running,
                )
            }
        }
    }

    private fun readStatus(): DaemonStatus {
        val root = RootShell.isRootGranted()
        if (!root) return DaemonStatus(root = false, installed = false, running = false)

        val installed = RootShell.run("test -x '${RootShell.DAEMON_SCRIPT}'").ok
        val running = installed &&
            RootShell.run("'${RootShell.DAEMON_SCRIPT}' status").output
                .lineSequence()
                .any { it.trim() == "activo" }
        return DaemonStatus(root = true, installed = installed, running = running)
    }

    // --------------------------------------------------------------- Acciones

    /** Instala/actualiza el guardián en /data/adb, sincroniza apps y lo arranca. */
    fun activate() {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val message = withContext(Dispatchers.IO) { doActivate() }
            _messages.trySend(message)
            val status = withContext(Dispatchers.IO) { readStatus() }
            _state.update {
                it.copy(
                    busy = false,
                    rootGranted = status.root,
                    daemonInstalled = status.installed,
                    daemonRunning = status.running,
                )
            }
        }
    }

    /**
     * Abre Magisk en la pestaña Superusuario. Desde Magisk 31 el acceso root se
     * concede manualmente ahí (botón +), sin diálogo reactivo al pedir `su`.
     */
    fun openMagiskSuperuser() {
        val app = getApplication<Application>()
        val intents = listOf(
            Intent().apply {
                setClassName("com.topjohnwu.magisk", "com.topjohnwu.magisk.ui.MainActivity")
                putExtra("section", "superuser")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            app.packageManager.getLaunchIntentForPackage("com.topjohnwu.magisk")?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
        for (intent in intents) {
            if (intent == null) continue
            if (runCatching { app.startActivity(intent) }.isSuccess) return
        }
        _messages.trySend("Ábrela tú: Magisk → Superusuario → botón + → Umbral.")
    }

    private fun doActivate(): String {
        if (!RootShell.isRootGranted()) {
            return "Sin root. En Magisk abre Superusuario, pulsa + y activa Umbral; después vuelve aquí."
        }
        val app = getApplication<Application>()
        val script = runCatching {
            app.assets.open("umbrald.sh").bufferedReader().use { it.readText() }
        }.getOrNull() ?: return "No se pudo leer el guardián de los assets."

        // Detener la versión anterior antes de sobrescribir su script.
        if (RootShell.run("test -x '${RootShell.DAEMON_SCRIPT}'").ok) {
            RootShell.run("'${RootShell.DAEMON_SCRIPT}' stop > /dev/null 2>&1")
        }

        if (!RootShell.writeFile(RootShell.DAEMON_SCRIPT, script, "755")) {
            return "No se pudo escribir ${RootShell.DAEMON_SCRIPT}."
        }

        val bootScript = buildString {
            append("#!/system/bin/sh\n")
            append("# Umbral: arranque automático con el sistema (Magisk service.d)\n")
            append("'${RootShell.DAEMON_SCRIPT}' start > /dev/null 2>&1\n")
        }
        if (!RootShell.writeFile(RootShell.SERVICE_SCRIPT, bootScript, "755")) {
            return "No se pudo instalar el arranque automático en service.d."
        }

        if (!syncTargets(_state.value.selected)) {
            return "No se pudo escribir la lista de apps vigiladas."
        }

        val start = RootShell.run("'${RootShell.DAEMON_SCRIPT}' start")
        return if (start.ok) {
            if (_state.value.selected.isEmpty()) {
                "Guardián activo. Elige alguna app para vigilar."
            } else {
                "Guardián activo. Vigilando ${_state.value.selected.size} app(s)."
            }
        } else {
            "No se pudo iniciar el guardián: ${start.output.lineSequence().lastOrNull().orEmpty()}"
        }
    }

    fun stopDaemon() {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val message = withContext(Dispatchers.IO) {
                if (!RootShell.isRootGranted()) {
                    "Root no disponible."
                } else {
                    val result = RootShell.run("'${RootShell.DAEMON_SCRIPT}' stop")
                    if (result.ok) "Guardián detenido." else "No se pudo detener el guardián."
                }
            }
            _messages.trySend(message)
            val status = withContext(Dispatchers.IO) { readStatus() }
            _state.update {
                it.copy(
                    busy = false,
                    rootGranted = status.root,
                    daemonInstalled = status.installed,
                    daemonRunning = status.running,
                )
            }
        }
    }

    fun uninstallDaemon() {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val message = withContext(Dispatchers.IO) {
                if (!RootShell.isRootGranted()) {
                    "Root no disponible."
                } else {
                    val result = RootShell.run(
                        "'${RootShell.DAEMON_SCRIPT}' stop > /dev/null 2>&1; " +
                            "rm -f '${RootShell.SERVICE_SCRIPT}'; " +
                            "rm -rf '${RootShell.DIR}'",
                    )
                    if (result.ok) "Guardián desinstalado." else "No se pudo desinstalar el guardián."
                }
            }
            _messages.trySend(message)
            val status = withContext(Dispatchers.IO) { readStatus() }
            _state.update {
                it.copy(
                    busy = false,
                    rootGranted = status.root,
                    daemonInstalled = status.installed,
                    daemonRunning = status.running,
                )
            }
        }
    }

    private fun syncTargets(selected: Set<String>): Boolean {
        val valid = selected
            .filter { RootShell.isValidPackage(it) }
            .sorted()
        val content = if (valid.isEmpty()) "" else valid.joinToString("\n", postfix = "\n")
        return RootShell.writeFile(RootShell.TARGETS_FILE, content, "644")
    }

    companion object {
        const val PREFS = "umbral"
        const val KEY_TARGETS = "targets"
    }
}
