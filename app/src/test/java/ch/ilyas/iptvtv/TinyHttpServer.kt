package ch.ilyas.iptvtv

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Serveur HTTP minimal pour les tests (com.sun.net.httpserver n'existe pas côté Android).
 * [handler] reçoit la requête brute (ex. "/player_api.php?...") et renvoie (code, corps).
 */
class TinyHttpServer(private val handler: (String) -> Pair<Int, String>) {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort
    @Volatile private var running = true

    init {
        thread(isDaemon = true, name = "tiny-http") {
            while (running) {
                val s = try { socket.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) { serve(s) }
            }
        }
    }

    private fun serve(s: Socket) = s.use {
        val reader = it.getInputStream().bufferedReader()
        val requestLine = reader.readLine() ?: return@use
        while (true) { val l = reader.readLine() ?: break; if (l.isEmpty()) break }
        val path = requestLine.split(' ').getOrNull(1) ?: "/"
        val (code, body) = handler(path)
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        it.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
    }

    fun stop() { running = false; socket.close() }
}
