package com.example.mcp

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

enum class EmbeddedTailscalePhase(val label: String) {
    UNAVAILABLE("Binary Belum Ada"),
    STOPPED("Mati"),
    STARTING("Menyalakan Daemon"),
    CONNECTING("Menghubungkan Node"),
    RUNNING("Funnel Aktif"),
    ERROR("Gagal")
}

data class EmbeddedTailscaleState(
    val hasDaemonBinary: Boolean = false,
    val hasCliBinary: Boolean = false,
    val hasSavedState: Boolean = false,
    val phase: EmbeddedTailscalePhase = EmbeddedTailscalePhase.UNAVAILABLE,
    val backendState: String = "",
    val dnsName: String? = null,
    val funnelUrl: String? = null,
    val funnelActive: Boolean = false,
    val funnelCapable: Boolean? = null,
    val statusMessage: String = "Menunggu pengecekan binary native...",
    val lastLogSnippet: String? = null,
    /** URL login interaktif Tailscale (https://login.tailscale.com/a/...) bila menunggu login browser. */
    val loginUrl: String? = null
)

data class EmbeddedNodeStatus(
    val backendState: String,
    val dnsName: String?,
    val funnelCapable: Boolean?,
    val authUrl: String? = null
)

data class TailscaleBinaryPair(
    val daemonFile: File?,
    val cliFile: File?
) {
    val hasDaemon: Boolean get() = daemonFile != null && daemonFile.exists()
    val hasCli: Boolean get() = cliFile != null && cliFile.exists()
}

/**
 * Manajer daemon Tailscale tertanam di dalam APK (`libtailscaled.so` + opsional `libtailscale.so`).
 * Keamanan & kestabilan:
 * - Memakai `ProcessBuilder` berparameter daftar (tanpa shell `sh -c`).
 * - Menyimpan state node di folder privat `filesDir/tailscale` agar restart berikutnya otomatis terhubung.
 * - Auth Key tidak pernah disimpan ke SharedPreferences/log; ditulis sementara dengan izin 0600 dan langsung dihapus.
 * - Funnel diarahkan hanya ke server MCP lokal `127.0.0.1:20129` (sehingga SafetyGuard & Bearer Token tetap wajib).
 */
class EmbeddedTailscaleManager(
    private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nativeLibDir = File(context.applicationInfo.nativeLibraryDir)
    private val stateDir = File(context.filesDir, "tailscale")
    private val stateFile = File(stateDir, "tailscaled.state")
    private val socketFile = File(stateDir, "tailscaled.sock")
    private val logFile = File(stateDir, "tailscaled.log")

    @Volatile
    private var daemonProcess: Process? = null
    private var logPumpJob: Job? = null

    private val _state = MutableStateFlow(EmbeddedTailscaleState())
    val state: StateFlow<EmbeddedTailscaleState> = _state.asStateFlow()

    init {
        refreshAvailability()
    }

    fun refreshAvailability() {
        val pair = detectBinaries(nativeLibDir)
        val saved = stateFile.exists() && stateFile.length() > 16
        val procAlive = isProcessAlive(daemonProcess)
        _state.update { cur ->
            val phase = when {
                !pair.hasDaemon -> EmbeddedTailscalePhase.UNAVAILABLE
                procAlive && cur.phase == EmbeddedTailscalePhase.RUNNING -> EmbeddedTailscalePhase.RUNNING
                procAlive -> cur.phase
                else -> EmbeddedTailscalePhase.STOPPED
            }
            val msg = when {
                !pair.hasDaemon ->
                    "libtailscaled.so belum ada di nativeLibraryDir APK. Taruh binary 9Router di jniLibs/arm64-v8a/ atau build via GitHub Actions."
                saved && !procAlive ->
                    "Binary siap · state login tersimpan di HP (ketuk Nyalakan tanpa Auth Key lagi)."
                !procAlive ->
                    "Binary siap · ketuk Nyalakan lalu Login lewat Browser (atau masukkan Auth Key)."
                else -> cur.statusMessage
            }
            cur.copy(
                hasDaemonBinary = pair.hasDaemon,
                hasCliBinary = pair.hasCli,
                hasSavedState = saved,
                phase = phase,
                statusMessage = msg
            )
        }
    }

    /**
     * Menyalakan daemon tailscaled lokal -> login/up node anonim -> mengaktifkan Funnel ke 127.0.0.1:[mcpPort].
     */
    suspend fun startNodeAndFunnel(
        hostname: String,
        authKey: String,
        mcpPort: Int
    ): Result<String> = withContext(Dispatchers.IO) {
        // Hostname tersimpan node-brush-1/node-1 dimigrasi, bukan dipakai apa adanya.
        val safeHost = McpFunnelConfig(nodeHostname = hostname).normalizedHostname
            .takeIf { McpFunnelConfig.sanitizeHostname(hostname) != null }
            ?: return@withContext Result.failure(
                IllegalArgumentException("Hostname tidak valid. Gunakan huruf kecil, angka, atau tanda '-' (mis. node-brush).")
            )
        if (mcpPort !in 1..65535) {
            return@withContext Result.failure(IllegalArgumentException("Port MCP tidak valid: $mcpPort"))
        }

        val pair = detectBinaries(nativeLibDir)
        val daemonBin = pair.daemonFile
        if (daemonBin == null || !daemonBin.exists()) {
            refreshAvailability()
            return@withContext Result.failure(
                IllegalStateException("libtailscaled.so belum dibundel dalam APK ini.")
            )
        }

        val trimmedKey = authKey.trim()
        if (trimmedKey.isNotEmpty()) {
            val keyErr = validateAuthKey(trimmedKey)
            if (keyErr != null) {
                return@withContext Result.failure(IllegalArgumentException(keyErr))
            }
        }

        stateDir.mkdirs()
        _state.update {
            it.copy(
                phase = EmbeddedTailscalePhase.STARTING,
                statusMessage = "Menyalakan tailscaled userspace..."
            )
        }

        val startedDaemon = ensureDaemonRunning(daemonBin)
        if (startedDaemon.isFailure) {
            val err = startedDaemon.exceptionOrNull()?.message ?: "Gagal menjalankan libtailscaled.so"
            _state.update {
                it.copy(
                    phase = EmbeddedTailscalePhase.ERROR,
                    statusMessage = err,
                    lastLogSnippet = readTailLogSnippet()
                )
            }
            return@withContext Result.failure(IllegalStateException(err))
        }

        _state.update {
            it.copy(
                phase = EmbeddedTailscalePhase.CONNECTING,
                statusMessage = "Menghubungkan node '$safeHost'..."
            )
        }

        val currentStatus = queryStatus(pair.cliFile)
        val alreadyRunning = currentStatus?.backendState == "Running"
        // Node jalan tapi terdaftar dengan nama lain (mis. suffix duplikat
        // node-brush-1 yang tidak resolve): rename lewat up --hostname agar
        // hostname terdaftar sama dengan yang diverifikasi funnel.
        val registeredLabel = currentStatus?.dnsName?.substringBefore('.')
        val needsRename = alreadyRunning && !registeredLabel.isNullOrBlank() && registeredLabel != safeHost
        if (!alreadyRunning || needsRename) {
            // Tanpa auth key & tanpa state: login interaktif lewat browser.
            // URL login ditangkap dari output CLI / LocalAPI AuthURL dan ditampilkan di UI.
            val loginRes = bringNodeUp(pair.cliFile, safeHost, trimmedKey.ifEmpty { null })
            if (loginRes.isFailure) {
                val err = loginRes.exceptionOrNull()?.message ?: "Gagal login node '$safeHost'."
                _state.update {
                    it.copy(
                        phase = EmbeddedTailscalePhase.ERROR,
                        statusMessage = err,
                        lastLogSnippet = readTailLogSnippet()
                    )
                }
                return@withContext Result.failure(IllegalStateException(err))
            }
        }

        // Tunggu DNSName *.ts.net muncul. Login browser butuh waktu manusia: maks 180 detik.
        val waitAttempts = if (trimmedKey.isEmpty()) 180 else 25
        var readyStatus: EmbeddedNodeStatus? = null
        var mismatchWaits = 0
        for (attempt in 0 until waitAttempts) {
            val st = queryStatus(pair.cliFile)
            if (st != null && st.backendState == "Running" && !st.dnsName.isNullOrBlank()) {
                // Hanya terima hostname yang benar-benar diminta; suffix
                // duplikat diberi waktu rename menyebar, lalu error jelas.
                if (st.dnsName.substringBefore('.') == safeHost) {
                    readyStatus = st
                    break
                }
                if (++mismatchWaits > 15) {
                    readyStatus = st
                    break
                }
            }
            if (st?.backendState == "NeedsLogin" || st?.backendState == "NeedsMachineAuth") {
                val url = st.authUrl ?: _state.value.loginUrl
                _state.update {
                    it.copy(
                        phase = EmbeddedTailscalePhase.CONNECTING,
                        backendState = st.backendState,
                        loginUrl = url,
                        statusMessage = if (url != null) {
                            "Menunggu login — ketuk tombol Login lewat Browser, setujui node '$safeHost', lalu kembali ke sini."
                        } else {
                            "Menunggu URL login Tailscale muncul..."
                        }
                    )
                }
            }
            delay(1000)
        }

        val finalStatus = readyStatus ?: queryStatus(pair.cliFile)
        val dns = finalStatus?.dnsName
        if (!dns.isNullOrBlank() && dns.substringBefore('.') != safeHost) {
            val err = "Node terdaftar sebagai '${dns.substringBefore('.')}' bukan '$safeHost' " +
                "(hostname bentrok dengan node lama). Endpoint suffix itu tidak dipakai. " +
                "Pemulihan: hapus node lama '$safeHost'/'${dns.substringBefore('.')}' yang tidak dipakai " +
                "di admin Tailscale, lalu nyalakan Funnel lagi; atau ganti Hostname Node di aplikasi."
            _state.update {
                it.copy(
                    phase = EmbeddedTailscalePhase.ERROR,
                    backendState = finalStatus.backendState,
                    dnsName = dns,
                    statusMessage = err,
                    lastLogSnippet = readTailLogSnippet()
                )
            }
            return@withContext Result.failure(IllegalStateException(err))
        }
        if (dns.isNullOrBlank()) {
            val err = "Node '$safeHost' belum mendapat domain *.ts.net (BackendState=${finalStatus?.backendState ?: "?"})."
            _state.update {
                it.copy(
                    phase = EmbeddedTailscalePhase.ERROR,
                    backendState = finalStatus?.backendState.orEmpty(),
                    statusMessage = err,
                    lastLogSnippet = readTailLogSnippet()
                )
            }
            return@withContext Result.failure(IllegalStateException(err))
        }

        // Jangan langsung menyerah bila status awal belum mencantumkan capability (sering null/delay di v1.78+);
        // tetap coba aktifkan Funnel dan beri jeda singkat bila netmap baru sinkron.
        var funnelRes = enableFunnelProxy(pair.cliFile, dns, mcpPort)
        if (funnelRes.isFailure) {
            delay(2000)
            funnelRes = enableFunnelProxy(pair.cliFile, dns, mcpPort)
        }
        if (funnelRes.isFailure) {
            val err = funnelRes.exceptionOrNull()?.message ?: "Gagal mengaktifkan Tailscale Funnel ke port $mcpPort."
            _state.update {
                it.copy(
                    phase = EmbeddedTailscalePhase.ERROR,
                    backendState = finalStatus.backendState,
                    dnsName = dns,
                    funnelCapable = finalStatus.funnelCapable,
                    statusMessage = err,
                    lastLogSnippet = readTailLogSnippet()
                )
            }
            return@withContext Result.failure(IllegalStateException(err))
        }

        val origin = "https://$dns"
        _state.update {
            it.copy(
                hasSavedState = stateFile.exists(),
                phase = EmbeddedTailscalePhase.RUNNING,
                backendState = finalStatus.backendState,
                dnsName = dns,
                funnelUrl = origin,
                funnelActive = true,
                funnelCapable = finalStatus.funnelCapable ?: true,
                loginUrl = null,
                statusMessage = "Funnel aktif di $origin/mcp -> 127.0.0.1:$mcpPort",
                lastLogSnippet = readTailLogSnippet()
            )
        }
        Result.success(origin)
    }

    suspend fun stopNodeAndFunnel(): Result<Unit> = withContext(Dispatchers.IO) {
        val pair = detectBinaries(nativeLibDir)
        if (socketFile.exists()) {
            try {
                disableFunnelProxy(pair.cliFile)
            } catch (_: Exception) {
            }
        }
        logPumpJob?.cancel()
        logPumpJob = null
        daemonProcess?.let { proc ->
            proc.destroy()
            if (!proc.waitFor(2, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
            }
        }
        daemonProcess = null
        if (socketFile.exists()) {
            socketFile.delete()
        }
        refreshAvailability()
        _state.update {
            it.copy(
                phase = if (it.hasDaemonBinary) EmbeddedTailscalePhase.STOPPED else EmbeddedTailscalePhase.UNAVAILABLE,
                funnelActive = false,
                loginUrl = null,
                statusMessage = if (it.hasDaemonBinary) "Node Funnel dihentikan (state login tetap tersimpan)." else it.statusMessage
            )
        }
        Result.success(Unit)
    }

    suspend fun clearSavedState(): Result<Unit> = withContext(Dispatchers.IO) {
        stopNodeAndFunnel()
        if (stateDir.exists()) {
            stateDir.deleteRecursively()
        }
        refreshAvailability()
        Result.success(Unit)
    }

    private suspend fun ensureDaemonRunning(daemonBin: File): Result<Unit> {
        if (isProcessAlive(daemonProcess) && socketFile.exists()) {
            return Result.success(Unit)
        }
        daemonProcess?.destroyForcibly()
        daemonProcess = null
        if (socketFile.exists()) socketFile.delete()
        if (!daemonBin.canExecute()) {
            daemonBin.setExecutable(true, true)
        }

        val args = buildDaemonArgs(daemonBin, socketFile, stateDir, stateFile)
        return try {
            val pb = ProcessBuilder(args)
                .directory(stateDir)
                .redirectErrorStream(true)
            val env = pb.environment()
            env["HOME"] = stateDir.absolutePath
            env["TMPDIR"] = context.cacheDir.absolutePath
            env["XDG_STATE_HOME"] = stateDir.absolutePath
            env["XDG_CONFIG_HOME"] = stateDir.absolutePath
            env["SSL_CERT_DIR"] = "/system/etc/security/cacerts"
            env["TS_NO_LOGS_NO_SUPPORT"] = "true"

            val proc = pb.start()
            daemonProcess = proc
            logPumpJob?.cancel()
            logPumpJob = scope.launch {
                try {
                    logFile.writeText("")
                    proc.inputStream.bufferedReader().use { reader ->
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            val clean = redactSecrets(line)
                            logFile.appendText(clean + "\n")
                        }
                    }
                } catch (_: Exception) {
                }
            }

            // Tunggu socket tailscaled muncul (maks 10 detik)
            for (i in 0 until 20) {
                if (!isProcessAlive(proc)) {
                    return Result.failure(
                        IllegalStateException(
                            "tailscaled langsung berhenti: ${readTailLogSnippet() ?: "exit ${proc.exitValue()}"}"
                        )
                    )
                }
                if (socketFile.exists()) {
                    return Result.success(Unit)
                }
                delay(500)
            }
            Result.failure(
                IllegalStateException("Socket tailscaled belum muncul dalam 10 detik. Log: ${readTailLogSnippet().orEmpty()}")
            )
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Gagal start libtailscaled.so: ${e.message}"))
        }
    }

    private fun bringNodeUp(cliBin: File?, hostname: String, authKey: String?): Result<Unit> {
        if (cliBin != null && cliBin.exists()) {
            var tempKeyFile: File? = null
            try {
                if (!authKey.isNullOrBlank()) {
                    tempKeyFile = File(context.cacheDir, "ts_ak_${System.nanoTime()}.key").apply {
                        writeText(authKey, StandardCharsets.UTF_8)
                        setReadable(false, false)
                        setWritable(false, false)
                        setExecutable(false, false)
                        setReadable(true, true)
                        setWritable(true, true)
                    }
                }
                val args = buildUpArgs(cliBin, socketFile, hostname, tempKeyFile)
                return if (authKey.isNullOrBlank()) {
                    // Login browser: `tailscale up` mencetak URL login lalu menunggu
                    // sampai pengguna menyetujui di browser. Baca output per baris,
                    // tampilkan URL-nya di UI, tunggu maks 300 detik.
                    runCliStreamingLogin(args, timeoutSec = 300)
                } else {
                    runCli(args, timeoutSec = 45).toUnit()
                }
            } finally {
                tempKeyFile?.let { f ->
                    if (f.exists()) {
                        try {
                            f.writeText("0".repeat(32))
                        } catch (_: Exception) {
                        }
                        f.delete()
                    }
                }
            }
        }

        // Fallback via Tailscale LocalAPI Unix socket bila hanya libtailscaled.so tunggal yang dibundel
        val body = JSONObject().apply {
            val prefs = JSONObject()
                .put("Hostname", hostname)
                .put("HostnameSet", true)
                .put("WantRunning", true)
                .put("WantRunningSet", true)
            put("UpdatePrefs", prefs)
            if (!authKey.isNullOrBlank()) {
                put("AuthKey", authKey)
            }
        }.toString()
        val resp = callLocalApi("POST", "/localapi/v0/start", body)
        if (authKey.isNullOrBlank() && resp.isSuccess) {
            // Minta daemon memulai login interaktif; URL-nya muncul sebagai AuthURL di status.
            callLocalApi("POST", "/localapi/v0/login-interactive", null)
        }
        return if (resp.isFailure) {
            Result.failure(resp.exceptionOrNull() ?: IllegalStateException("LocalAPI /start gagal"))
        } else {
            val (code, text) = resp.getOrThrow()
            if (code in 200..299) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("LocalAPI start HTTP $code: ${redactSecrets(text)}"))
            }
        }
    }

    private fun queryStatus(cliBin: File?): EmbeddedNodeStatus? {
        val raw = if (cliBin != null && cliBin.exists()) {
            runCli(listOf(cliBin.absolutePath, "--socket=${socketFile.absolutePath}", "status", "--json"), timeoutSec = 10)
                .getOrNull()
        } else {
            callLocalApi("GET", "/localapi/v0/status", null)
                .getOrNull()
                ?.takeIf { it.first in 200..299 }
                ?.second
        } ?: return null
        return parseStatusJson(raw)
    }

    private fun enableFunnelProxy(cliBin: File?, dnsName: String, mcpPort: Int): Result<Unit> {
        var cliErr: Throwable? = null
        if (cliBin != null && cliBin.exists()) {
            val args = buildFunnelArgs(cliBin, socketFile, mcpPort)
            val cliRes = runCli(args, timeoutSec = 25)
            if (cliRes.isSuccess) return Result.success(Unit)
            cliErr = cliRes.exceptionOrNull()
        }
        val serveBody = buildLocalApiServeConfigJson(dnsName, mcpPort, enableFunnel = true)
        val resp = callLocalApi("POST", "/localapi/v0/serve-config", serveBody)
        return if (resp.isFailure) {
            Result.failure(cliErr ?: resp.exceptionOrNull() ?: IllegalStateException("LocalAPI serve-config gagal"))
        } else {
            val (code, text) = resp.getOrThrow()
            if (code in 200..299) {
                Result.success(Unit)
            } else {
                val baseMsg = cliErr?.message?.let { "$it | " }.orEmpty()
                Result.failure(IllegalStateException("${baseMsg}LocalAPI serve-config HTTP $code: ${redactSecrets(text)}"))
            }
        }
    }

    private fun disableFunnelProxy(cliBin: File?): Result<Unit> {
        if (cliBin != null && cliBin.exists()) {
            return runCli(buildFunnelOffArgs(cliBin, socketFile), timeoutSec = 15).toUnit()
        }
        val resp = callLocalApi("POST", "/localapi/v0/serve-config", "{}")
        return resp.toUnit()
    }

    private fun <T> Result<T>.toUnit(): Result<Unit> =
        fold(onSuccess = { Result.success(Unit) }, onFailure = { Result.failure(it) })

    /**
     * Jalankan `tailscale up` tanpa auth key: tangkap URL login dari output,
     * publikasikan ke state agar UI menampilkan tombol Login lewat Browser,
     * lalu tunggu proses selesai (login disetujui) sampai timeout.
     */
    private fun runCliStreamingLogin(args: List<String>, timeoutSec: Long): Result<Unit> {
        val bin = File(args.first())
        if (!bin.canExecute()) bin.setExecutable(true, true)
        return try {
            val pb = ProcessBuilder(args).redirectErrorStream(true)
            pb.environment()["HOME"] = stateDir.absolutePath
            pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
            val proc = pb.start()
            val output = StringBuilder()
            val reader = Thread {
                try {
                    proc.inputStream.bufferedReader().forEachLine { line ->
                        synchronized(output) { output.appendLine(line) }
                        extractLoginUrl(line)?.let { url ->
                            _state.update {
                                it.copy(
                                    phase = EmbeddedTailscalePhase.CONNECTING,
                                    loginUrl = url,
                                    statusMessage = "Menunggu login — ketuk tombol Login lewat Browser, setujui node, lalu kembali ke sini."
                                )
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            reader.isDaemon = true
            reader.start()
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return Result.failure(
                    IllegalStateException("Login browser belum selesai dalam $timeoutSec detik. Ketuk Nyalakan lagi untuk URL login baru.")
                )
            }
            reader.join(2000)
            val cleanOut = redactSecrets(synchronized(output) { output.toString() }.trim())
            if (proc.exitValue() == 0) {
                _state.update { it.copy(loginUrl = null) }
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("${bin.name} exit ${proc.exitValue()}: $cleanOut"))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Gagal menjalankan login browser: ${e.message}"))
        }
    }

    private fun runCli(args: List<String>, timeoutSec: Long): Result<String> {
        val bin = File(args.first())
        if (!bin.canExecute()) bin.setExecutable(true, true)
        return try {
            val pb = ProcessBuilder(args).redirectErrorStream(true)
            pb.environment()["HOME"] = stateDir.absolutePath
            pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return Result.failure(IllegalStateException("Timeout menjalankan ${bin.name}"))
            }
            val cleanOut = redactSecrets(out.trim())
            if (proc.exitValue() == 0) {
                Result.success(cleanOut)
            } else {
                Result.failure(IllegalStateException("${bin.name} exit ${proc.exitValue()}: $cleanOut"))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Gagal menjalankan CLI: ${e.message}"))
        }
    }

    private fun callLocalApi(method: String, path: String, jsonBody: String?): Result<Pair<Int, String>> {
        return try {
            LocalSocket(LocalSocket.SOCKET_STREAM).use { sock ->
                sock.soTimeout = 10_000
                sock.connect(LocalSocketAddress(socketFile.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
                val bodyBytes = jsonBody?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
                val reqHeader = buildString {
                    append("$method $path HTTP/1.1\r\n")
                    append("Host: local-tailscaled.sock\r\n")
                    append("Connection: close\r\n")
                    if (jsonBody != null) {
                        append("Content-Type: application/json\r\n")
                        append("Content-Length: ${bodyBytes.size}\r\n")
                    }
                    append("\r\n")
                }
                val out = sock.outputStream
                out.write(reqHeader.toByteArray(StandardCharsets.US_ASCII))
                if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
                out.flush()

                val buf = ByteArrayOutputStream()
                val tmp = ByteArray(4096)
                val inp = sock.inputStream
                while (true) {
                    val n = inp.read(tmp)
                    if (n < 0) break
                    buf.write(tmp, 0, n)
                    if (buf.size() > 512 * 1024) break
                }
                val raw = buf.toString(StandardCharsets.UTF_8.name())
                val splitIdx = raw.indexOf("\r\n\r\n")
                val head = if (splitIdx >= 0) raw.substring(0, splitIdx) else raw
                val body = if (splitIdx >= 0) raw.substring(splitIdx + 4) else ""
                val statusCode = head.lineSequence().firstOrNull()
                    ?.split(" ")
                    ?.getOrNull(1)
                    ?.toIntOrNull() ?: 500
                Result.success(statusCode to body)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun readTailLogSnippet(): String? {
        if (!logFile.exists()) return null
        return try {
            val lines = logFile.readLines().takeLast(6)
            if (lines.isEmpty()) null else redactSecrets(lines.joinToString("\n"))
        } catch (_: Exception) {
            null
        }
    }

    private fun isProcessAlive(proc: Process?): Boolean {
        if (proc == null) return false
        return try {
            proc.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }
    }

    companion object {
        fun detectBinaries(nativeLibDir: File): TailscaleBinaryPair {
            val daemon = File(nativeLibDir, "libtailscaled.so").takeIf { it.exists() }
            val cli = File(nativeLibDir, "libtailscale.so").takeIf { it.exists() }
            return TailscaleBinaryPair(daemonFile = daemon, cliFile = cli)
        }

        fun validateAuthKey(raw: String): String? {
            val key = raw.trim()
            if (!key.startsWith("tskey-")) {
                return "Auth Key Tailscale wajib diawali 'tskey-'."
            }
            if (key.length < 16) {
                return "Auth Key terlalu pendek."
            }
            if (key.any { it.isWhitespace() || it.code < 32 }) {
                return "Auth Key mengandung karakter spasi/kontrol yang tidak valid."
            }
            return null
        }

        fun buildDaemonArgs(
            daemonBin: File,
            socketFile: File,
            stateDir: File,
            stateFile: File
        ): List<String> = listOf(
            daemonBin.absolutePath,
            "--tun=userspace-networking",
            "--statedir=${stateDir.absolutePath}",
            "--state=${stateFile.absolutePath}",
            "--socket=${socketFile.absolutePath}",
            "--port=0"
        )

        fun buildUpArgs(
            cliBin: File,
            socketFile: File,
            hostname: String,
            authKeyFile: File?
        ): List<String> = buildList {
            add(cliBin.absolutePath)
            add("--socket=${socketFile.absolutePath}")
            add("up")
            add("--hostname=$hostname")
            add("--accept-dns=false")
            if (authKeyFile != null) {
                add("--authkey=file:${authKeyFile.absolutePath}")
            }
        }

        fun buildFunnelArgs(cliBin: File, socketFile: File, mcpPort: Int): List<String> = listOf(
            cliBin.absolutePath,
            "--socket=${socketFile.absolutePath}",
            "funnel",
            "--bg",
            mcpPort.toString()
        )

        fun buildFunnelOffArgs(cliBin: File, socketFile: File): List<String> = listOf(
            cliBin.absolutePath,
            "--socket=${socketFile.absolutePath}",
            "funnel",
            "--bg",
            "off"
        )

        fun buildLocalApiServeConfigJson(
            dnsName: String,
            mcpPort: Int,
            enableFunnel: Boolean
        ): String {
            val hostPort = "$dnsName:443"
            val tcp = JSONObject().put("443", JSONObject().put("HTTPS", true))
            val handlers = JSONObject().put(
                "/",
                JSONObject().put("Proxy", "http://127.0.0.1:$mcpPort")
            )
            val web = JSONObject().put(hostPort, JSONObject().put("Handlers", handlers))
            val root = JSONObject()
                .put("TCP", tcp)
                .put("Web", web)
            if (enableFunnel) {
                root.put("AllowFunnel", JSONObject().put(hostPort, true))
            }
            return root.toString()
        }

        fun parseStatusJson(rawJson: String): EmbeddedNodeStatus? {
            return try {
                val root = JSONObject(rawJson)
                val backend = root.optString("BackendState", "")
                val self = root.optJSONObject("Self")
                val rawDns = self?.optString("DNSName", "").orEmpty().trim().trimEnd('.').lowercase()
                val dns = rawDns.takeIf { it.endsWith(".ts.net") && it.length > ".ts.net".length && !it.contains("..") }

                val caps = self?.optJSONArray("Capabilities")
                val capMap = self?.optJSONObject("CapMap")
                var hasFunnelCap = false
                if (caps != null) {
                    for (i in 0 until caps.length()) {
                        val c = caps.optString(i, "")
                        if (c == "https://tailscale.com/cap/funnel" || c == "funnel") {
                            hasFunnelCap = true
                            break
                        }
                    }
                }
                if (!hasFunnelCap && capMap != null) {
                    hasFunnelCap = capMap.has("https://tailscale.com/cap/funnel") || capMap.has("funnel")
                }

                // Di Tailscale v1.78+, Capabilities bisa kosong/null sementara CapMap berisi capability aktif.
                val capKnown = hasFunnelCap ||
                    (caps != null && caps.length() > 0 && capMap == null) ||
                    (capMap != null && capMap.length() > 0)
                EmbeddedNodeStatus(
                    backendState = backend,
                    dnsName = dns,
                    funnelCapable = if (capKnown) hasFunnelCap else null,
                    authUrl = extractLoginUrl(root.optString("AuthURL", ""))
                )
            } catch (_: Exception) {
                null
            }
        }

        private val LOGIN_URL_REGEX = Regex("https://login\\.tailscale\\.com/a/[A-Za-z0-9_-]+")

        /** Ambil URL login interaktif Tailscale dari teks output/status, atau null. */
        fun extractLoginUrl(text: String): String? =
            LOGIN_URL_REGEX.find(text)?.value

        fun redactSecrets(text: String): String =
            text
                .replace(Regex("tskey-[A-Za-z0-9_-]+"), "tskey-***REDACTED***")
                .replace(Regex("Bearer\\s+[A-Za-z0-9._-]+", RegexOption.IGNORE_CASE), "Bearer ***REDACTED***")
    }
}
