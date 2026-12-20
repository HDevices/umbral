package com.hdev.umbral

import java.util.concurrent.TimeUnit

/**
 * Capa mínima sobre `su` (Magisk).
 *
 * Todos los comandos que se construyen aquí usan rutas constantes o nombres de
 * paquete previamente validados con [isValidPackage], nunca texto del usuario.
 */
object RootShell {

    const val DIR = "/data/adb/umbral"
    const val DAEMON_SCRIPT = "$DIR/umbrald.sh"
    const val SERVICE_SCRIPT = "/data/adb/service.d/umbral.sh"
    const val TARGETS_FILE = "$DIR/targets"
    const val GATE_FILE = "$DIR/gate"

    private val PACKAGE_REGEX = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*$")

    data class Result(val ok: Boolean, val output: String)

    fun isValidPackage(pkg: String): Boolean =
        pkg.length in 1..255 && PACKAGE_REGEX.matches(pkg)

    fun run(command: String, stdin: String? = null, timeoutSeconds: Long = 30): Result {
        return try {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            process.outputStream.use { out ->
                if (stdin != null) out.write(stdin.toByteArray(Charsets.UTF_8))
            }
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroy()
                return Result(false, "tiempo agotado")
            }
            val output = process.inputStream.bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
                .trim()
            Result(process.exitValue() == 0, output)
        } catch (t: Throwable) {
            Result(false, t.message ?: "error")
        }
    }

    fun isRootGranted(): Boolean {
        val result = run("id")
        return result.ok && Regex("\\buid=0\\b").containsMatchIn(result.output)
    }

    /** Escribe un archivo como root pasando el contenido por stdin (sin comillas frágiles). */
    fun writeFile(path: String, content: String, mode: String = "644"): Boolean {
        if (!path.startsWith("/") || path.contains('\'') || path.contains(' ')) return false
        val dir = path.substringBeforeLast('/', "")
        if (dir.isEmpty()) return false
        val command = "mkdir -p '$dir' && cat > '$path' && chmod $mode '$path'"
        return run(command, stdin = content).ok
    }

    /**
     * Concede una gracia de [seconds] segundos para [pkg]: el próximo evento que
     * devuelva ese paquete a primer plano se consumirá sin mostrar la ventana.
     */
    fun allowTarget(pkg: String, seconds: Long): Boolean {
        if (!isValidPackage(pkg)) return false
        val expiry = System.currentTimeMillis() / 1000L + seconds
        val command = buildString {
            append("mkdir -p '$DIR' && ")
            append("printf 'allow %s %s\\n' '$pkg' '$expiry' > '$GATE_FILE.tmp' && ")
            append("chmod 644 '$GATE_FILE.tmp' && ")
            append("mv -f '$GATE_FILE.tmp' '$GATE_FILE'")
        }
        return run(command).ok
    }

    fun forceStop(pkg: String): Boolean {
        if (!isValidPackage(pkg)) return false
        return run("am force-stop --user 0 '$pkg'").ok
    }
}
