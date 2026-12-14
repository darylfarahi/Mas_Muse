package com.masmuse.app.net

import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.Session
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors

/**
 * Proxy HTTP sederhana di 127.0.0.1. Setiap koneksi diteruskan lewat channel SSH
 * (direct-tcpip) dari sesi yang aktif.
 */
class HttpProxyServer(
    private val port: Int,
    private val session: Session,
    private val logger: (String) -> Unit = {}
) {

    private companion object {
        const val BIND_ATTEMPTS = 4
        const val BIND_RETRY_DELAY_MS = 250L
    }

    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    @Volatile
    var isRunning: Boolean = false
        private set

    /**
     * Buka listener di 127.0.0.1:port. Port yang baru ditutup kadang masih sibuk
     * sebentar, jadi bind dicoba beberapa kali dulu sebelum dianggap gagal.
     */
    fun start() {
        var bindError: BindException? = null
        for (attempt in 1..BIND_ATTEMPTS) {
            val socket = ServerSocket()
            socket.reuseAddress = true
            try {
                socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
                serverSocket = socket
                isRunning = true
                logger("Listener proxy aktif di 127.0.0.1:$port")
                executor.execute { acceptLoop(socket) }
                return
            } catch (e: BindException) {
                bindError = e
                try {
                    socket.close()
                } catch (_: Exception) {
                }
                if (attempt < BIND_ATTEMPTS) {
                    logger("Port $port masih sibuk, coba lagi ($attempt/$BIND_ATTEMPTS)")
                    try {
                        Thread.sleep(BIND_RETRY_DELAY_MS)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            } catch (e: Exception) {
                try {
                    socket.close()
                } catch (_: Exception) {
                }
                logger("Listener 127.0.0.1:$port gagal dibuka: ${e.message}")
                throw e
            }
        }
        logger("Port $port dipakai proses lain, listener tidak dibuka")
        throw bindError ?: BindException("Port $port tidak bisa dibuka")
    }

    fun stop() {
        isRunning = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        executor.shutdownNow()
        logger("Listener 127.0.0.1:$port ditutup")
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (isRunning && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: Exception) {
                break
            }
            executor.execute {
                try {
                    handle(client)
                } catch (_: Exception) {
                } finally {
                    try {
                        client.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 30_000
        val input = BufferedInputStream(client.getInputStream())
        val output = BufferedOutputStream(client.getOutputStream())
        val head = readHead(input) ?: return
        val lines = head.split("\r\n")
        val requestLine = lines.firstOrNull() ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 3) return
        val method = parts[0]
        val target = parts[1]
        val headers = lines.drop(1).filter { it.isNotBlank() && !it.startsWith("Proxy-", true) }

        if (method.equals("CONNECT", ignoreCase = true)) {
            val host = target.substringBeforeLast(':')
            val targetPort = target.substringAfterLast(':').toIntOrNull() ?: 443
            val tunnel = openTunnel(host, targetPort) ?: run {
                output.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                output.flush()
                return
            }
            logger("CONNECT $host:$targetPort")
            output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            output.flush()
            pump(tunnel, input, output)
        } else {
            val url = try {
                URL(target)
            } catch (e: Exception) {
                output.write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray())
                output.flush()
                return
            }
            val host = url.host
            val targetPort = if (url.port == -1) 80 else url.port
            val tunnel = openTunnel(host, targetPort) ?: run {
                output.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                output.flush()
                return
            }
            val request = StringBuilder()
            request.append(method).append(' ')
                .append(if (url.file.isEmpty()) "/" else url.file)
                .append(" HTTP/1.1\r\n")
            headers.forEach { request.append(it).append("\r\n") }
            request.append("Connection: close\r\n\r\n")
            tunnel.output.write(request.toString().toByteArray())
            tunnel.output.flush()
            pump(tunnel, input, output)
        }
    }

    private class Tunnel(
        val channel: ChannelDirectTCPIP,
        val input: InputStream,
        val output: OutputStream
    )

    private fun openTunnel(host: String, targetPort: Int): Tunnel? {
        return try {
            if (!session.isConnected) return null
            val channel = session.openChannel("direct-tcpip") as ChannelDirectTCPIP
            channel.setHost(host)
            channel.setPort(targetPort)
            val channelInput = channel.inputStream
            val channelOutput = channel.outputStream
            channel.connect(15_000)
            Tunnel(channel, channelInput, channelOutput)
        } catch (e: Exception) {
            logger("Tunnel ke $host:$targetPort gagal: ${e.message}")
            null
        }
    }

    private fun pump(tunnel: Tunnel, clientInput: InputStream, clientOutput: OutputStream) {
        val upstream = Thread {
            try {
                val buffer = ByteArray(8192)
                while (true) {
                    val read = clientInput.read(buffer)
                    if (read < 0) break
                    tunnel.output.write(buffer, 0, read)
                    tunnel.output.flush()
                }
            } catch (_: Exception) {
            }
        }
        upstream.isDaemon = true
        upstream.start()

        try {
            val buffer = ByteArray(8192)
            while (true) {
                val read = tunnel.input.read(buffer)
                if (read < 0) break
                clientOutput.write(buffer, 0, read)
                clientOutput.flush()
            }
        } catch (_: Exception) {
        } finally {
            try {
                tunnel.channel.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun readHead(input: InputStream): String? {
        val builder = StringBuilder()
        try {
            while (true) {
                val value = input.read()
                if (value < 0) break
                builder.append(value.toChar())
                if (builder.length >= 4 && builder.endsWith("\r\n\r\n")) break
                if (builder.length > 32_768) break
            }
        } catch (_: Exception) {
        }
        return if (builder.isEmpty()) null else builder.toString()
    }
}
