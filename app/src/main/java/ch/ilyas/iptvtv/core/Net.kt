package ch.ilyas.iptvtv.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

object Net {
    /** User-Agent largement accepté par les serveurs IPTV. */
    const val USER_AGENT = "VLC/3.0.20 LibVLC/3.0.20"

    class HttpException(val code: Int) : IOException("HTTP $code")

    /** GET avec suivi des redirections (y compris http → https) et quelques essais. */
    fun getBytes(url: String, attempts: Int = 3, timeoutMs: Int = 15_000): ByteArray {
        var last: Exception? = null
        repeat(attempts) { attempt ->
            try {
                return getOnce(url, timeoutMs)
            } catch (e: HttpException) {
                // Erreur d'identifiants ou ressource absente : inutile d'insister.
                if (e.code in 400..499) throw e
                last = e
            } catch (e: IOException) {
                last = e
            }
            if (attempt < attempts - 1) Thread.sleep(600L * (attempt + 1))
        }
        throw last ?: IOException("Échec réseau")
    }

    fun getString(url: String, attempts: Int = 3, timeoutMs: Int = 15_000): String =
        String(getBytes(url, attempts, timeoutMs), Charsets.UTF_8)

    /** Ouvre la réponse en flux (sans tout charger en mémoire). Suit les redirections. */
    fun openStream(start: String, timeoutMs: Int = 20_000): InputStream {
        var url = start
        repeat(6) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs * 2
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept-Encoding", "gzip")
            }
            val code = try { conn.responseCode } catch (e: IOException) { conn.disconnect(); throw e }
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc == null) throw HttpException(code)
                url = URL(URL(url), loc).toString()
                return@repeat
            }
            if (code !in 200..299) { conn.disconnect(); throw HttpException(code) }
            val raw: InputStream = conn.inputStream
            return if ("gzip".equals(conn.contentEncoding, true)) GZIPInputStream(raw) else raw
        }
        throw IOException("Trop de redirections")
    }

    private fun getOnce(start: String, timeoutMs: Int): ByteArray {
        var url = start
        repeat(6) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs * 2
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept-Encoding", "gzip")
                setRequestProperty("Connection", "keep-alive")
            }
            // Pas de disconnect() en cas de succès : la connexion reste réutilisable (keep-alive).
            val code = try { conn.responseCode } catch (e: IOException) { conn.disconnect(); throw e }
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc == null) throw HttpException(code)
                url = URL(URL(url), loc).toString()
                return@repeat
            }
            if (code !in 200..299) { conn.disconnect(); throw HttpException(code) }
            val raw: InputStream = conn.inputStream
            val input = if ("gzip".equals(conn.contentEncoding, true)) GZIPInputStream(raw) else raw
            input.use { return readAll(it) }
        }
        throw IOException("Trop de redirections")
    }

    private fun readAll(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream(64 * 1024)
        val buf = ByteArray(32 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
