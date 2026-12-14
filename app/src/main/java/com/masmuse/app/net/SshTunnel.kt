package com.masmuse.app.net

import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.masmuse.app.data.SshConfig
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Membuka sesi SSH lalu menjalankan proxy HTTP lokal yang meneruskan trafik lewat tunnel.
 * Browser (WebView) diarahkan ke proxy 127.0.0.1:<proxyPort>.
 * Setiap langkah koneksi dicatat ke log yang bisa dilihat di layar SSH.
 */
object SshTunnel {

    private const val MAX_LOG_LINES = 300

    @Volatile
    private var session: Session? = null

    @Volatile
    private var proxy: HttpProxyServer? = null

    /** Konfigurasi tunnel yang sedang aktif, dipakai untuk memakai ulang tunnel yang sama. */
    @Volatile
    private var activeConfig: SshConfig? = null

    /** Port listener milik proses lain yang dipinjam saat port sendiri tidak bisa dibuka. */
    @Volatile
    private var sharedListenerPort: Int = 0

    @Volatile
    var localPort: Int = 0
        private set

    @Volatile
    var statusMessage: String = "Terputus"
        private set

    val isRunning: Boolean
        get() = session?.isConnected == true &&
            (proxy?.isRunning == true || sharedListenerPort != 0)

    /** True bila ada sesuatu yang menerima koneksi di 127.0.0.1:port. */
    fun isListenerActive(port: Int): Boolean {
        if (port !in 1..65535) return false
        return try {
            Socket().use { it.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 400) }
            true
        } catch (_: Exception) {
            false
        }
    }

    private val logLock = Any()
    private val logLines = ArrayDeque<String>()

    fun log(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        synchronized(logLock) {
            logLines.addLast("$time  $message")
            while (logLines.size > MAX_LOG_LINES) logLines.removeFirst()
        }
    }

    fun logText(): String = synchronized(logLock) { logLines.joinToString("\n") }

    fun clearLog() {
        synchronized(logLock) { logLines.clear() }
    }

    /** Blokir thread ini. Panggil dari thread latar belakang. */
    @Synchronized
    fun connect(config: SshConfig): String {
        if (!config.isComplete) {
            statusMessage = "Data SSH belum lengkap"
            log("Batal: host, user, atau port belum lengkap")
            return statusMessage
        }
        val running = activeConfig
        if (isRunning && running != null &&
            running.proxyPort == config.proxyPort &&
            running.host == config.host && running.port == config.port &&
            running.user == config.user
        ) {
            // Listener dan sesi yang sama sudah hidup: pakai lagi, jangan tutup lalu bind ulang.
            statusMessage = "Tersambung ke ${config.host}:${config.port} (listener ${config.proxyPort})"
            log("Listener 127.0.0.1:${config.proxyPort} sudah aktif, tunnel dipakai ulang")
            return statusMessage
        }
        disconnect()
        val started = System.currentTimeMillis()
        log("Menyambung ke ${config.host}:${config.port} sebagai ${config.user}")
        return try {
            val jsch = JSch()
            val newSession = jsch.getSession(config.user, config.host, config.port)
            newSession.setPassword(config.password)
            newSession.setConfig("StrictHostKeyChecking", "no")
            newSession.setConfig("PreferredAuthentications", "password,keyboard-interactive")
            newSession.serverAliveInterval = 30_000
            newSession.serverAliveCountMax = 3
            newSession.connect(15_000)
            log("Sesi SSH terbuka (${System.currentTimeMillis() - started} ms)")

            val server = HttpProxyServer(config.proxyPort, newSession) { log(it) }
            try {
                server.start()
                proxy = server
                sharedListenerPort = 0
            } catch (bind: BindException) {
                // Port sudah dipakai (mis. tunnel proses :browser atau proses lain):
                // sesi SSH tetap dibuka dan listener yang ada dipakai bersama.
                if (!isListenerActive(config.proxyPort)) throw bind
                sharedListenerPort = config.proxyPort
                proxy = null
                log("Port ${config.proxyPort} sudah dipakai listener lain, memakai listener itu")
            }

            session = newSession
            activeConfig = config
            localPort = config.proxyPort
            statusMessage = "Tersambung ke ${config.host}:${config.port} (listener ${config.proxyPort})"
            log(statusMessage)
            statusMessage
        } catch (e: Exception) {
            try {
                session?.disconnect()
            } catch (_: Exception) {
            }
            session = null
            proxy = null
            sharedListenerPort = 0
            activeConfig = null
            localPort = 0
            statusMessage = "Gagal: ${e.message ?: e.javaClass.simpleName}"
            log("Gagal setelah ${System.currentTimeMillis() - started} ms: ${e.javaClass.simpleName}: ${e.message}")
            statusMessage
        }
    }

    @Synchronized
    fun disconnect() {
        val wasRunning = isRunning
        try {
            proxy?.stop()
        } catch (_: Exception) {
        }
        try {
            session?.disconnect()
        } catch (_: Exception) {
        }
        proxy = null
        session = null
        sharedListenerPort = 0
        activeConfig = null
        localPort = 0
        statusMessage = "Terputus"
        if (wasRunning) log("Tunnel diputus")
    }
}
