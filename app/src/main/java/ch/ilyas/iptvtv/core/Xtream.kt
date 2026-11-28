package ch.ilyas.iptvtv.core

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// ---------- Modèles ----------

data class Category(val id: String, val name: String)

data class Channel(
    val id: Int,
    val num: Int,
    val name: String,
    val logo: String?,
    val categoryId: String,
    val archive: Boolean,
    val archiveDays: Int
)

data class Program(
    val title: String,
    val description: String,
    val start: Long,          // ms epoch
    val end: Long,            // ms epoch
    val hasArchive: Boolean,
    val startServer: String?  // "yyyy-MM-dd HH:mm:ss" à l'heure du serveur, pour le replay
) {
    fun isNow(now: Long = System.currentTimeMillis()) = now in start until end
    fun progress(now: Long = System.currentTimeMillis()): Float =
        if (end <= start) 0f else ((now - start).toFloat() / (end - start)).coerceIn(0f, 1f)
}

data class Movie(
    val id: Int, val name: String, val poster: String?, val categoryId: String,
    val rating: String, val ext: String
)

data class Series(
    val id: Int, val name: String, val cover: String?, val categoryId: String,
    val rating: String, val plot: String
)

data class Episode(
    val id: String, val season: Int, val number: Int, val title: String,
    val ext: String, val plot: String, val image: String?, val durationSec: Int
)

data class MovieInfo(
    val plot: String, val genre: String, val year: String, val duration: String,
    val rating: String, val backdrop: String?, val poster: String?, val cast: String, val director: String,
    val ext: String
)

data class SeriesInfo(
    val plot: String, val genre: String, val year: String, val rating: String,
    val backdrop: String?, val cover: String?, val seasons: Map<Int, List<Episode>>
)

data class Account(
    val active: Boolean, val status: String, val expires: Long?, val maxConnections: Int,
    val formats: List<String>, val serverTimeZone: TimeZone
)

/** Client de l'API Xtream Codes (player_api.php). */
class Xtream(
    base: String,
    private val user: String,
    private val pass: String,
    private val cacheDir: java.io.File? = null
) {

    val base: String = base.trim().trimEnd('/').let {
        if (it.startsWith("http://", true) || it.startsWith("https://", true)) it else "http://$it"
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    /** Encodage pour un segment de chemin (espace = %20, pas "+"). */
    private fun seg(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun api(action: String?, vararg params: Pair<String, Any>): String {
        val sb = StringBuilder("$base/player_api.php?username=${enc(user)}&password=${enc(pass)}")
        if (action != null) sb.append("&action=").append(action)
        params.forEach { (k, v) -> sb.append('&').append(k).append('=').append(enc(v.toString())) }
        return sb.toString()
    }

    /**
     * Télécharge du JSON. Avec [cacheKey], la réponse est gardée sur disque :
     * réutilisée tant qu'elle a moins de [maxAgeMs], et en secours si le réseau échoue.
     */
    private fun getJson(url: String, cacheKey: String? = null, maxAgeMs: Long = 0, attempts: Int = 3, timeoutMs: Int = 15_000): Any {
        val file = if (cacheKey != null && cacheDir != null) java.io.File(cacheDir, "api_$cacheKey.json") else null
        if (file != null && file.exists() && System.currentTimeMillis() - file.lastModified() < maxAgeMs) {
            try { return parse(file.readText()) } catch (e: Exception) { file.delete() }
        }
        val text: String
        val json: Any
        try {
            text = Net.getString(url, attempts, timeoutMs).trim()
            json = parse(text) // une page HTML ou vide déclenche aussi le secours
        } catch (e: Exception) {
            if (file != null && file.exists()) return parse(file.readText())
            throw e
        }
        if (file != null && text.length > 2) {
            try {
                val tmp = java.io.File(file.path + ".tmp")
                tmp.writeText(text)
                tmp.renameTo(file)
            } catch (e: Exception) { /* cache facultatif */ }
        }
        return json
    }

    private fun parse(raw: String): Any {
        val text = raw.trim()
        if (text.isEmpty() || text == "null") return JSONArray()
        return if (text.startsWith("[")) JSONArray(text) else JSONObject(text)
    }

    private fun getArray(url: String, cacheKey: String? = null, maxAgeMs: Long = 0): JSONArray =
        getJson(url, cacheKey, maxAgeMs) as? JSONArray ?: JSONArray()

    /** Efface le cache disque des listes (après un changement d'identifiants ou sur demande). */
    fun clearCache() {
        cacheDir?.listFiles { f -> f.name.startsWith("api_") }?.forEach { it.delete() }
    }

    // ---------- Compte ----------

    fun account(): Account {
        val o = getJson(api(null)) as? JSONObject ?: throw IllegalStateException("Réponse serveur invalide")
        val ui = o.optJSONObject("user_info") ?: throw IllegalStateException("Identifiants refusés")
        val auth = ui.optInt("auth", 0) == 1
        val status = ui.s("status")
        val exp = ui.s("exp_date").toLongOrNull()?.times(1000)
        val formats = ui.optJSONArray("allowed_output_formats")?.let { a ->
            (0 until a.length()).map { a.s(it) }
        } ?: emptyList()
        val tzName = o.optJSONObject("server_info")?.s("timezone").orEmpty()
        // getTimeZone renvoie GMT sans prévenir pour un nom inconnu : on garde alors l'heure de la TV.
        val tz = TimeZone.getTimeZone(tzName).takeIf { tzName.isNotBlank() && (it.id != "GMT" || tzName == "GMT") }
            ?: TimeZone.getDefault()
        return Account(
            active = auth && (status.isEmpty() || status.equals("Active", true)),
            status = status, expires = exp,
            maxConnections = ui.s("max_connections").ifBlank { "1" }.toIntOrNull() ?: 1,
            formats = formats, serverTimeZone = tz
        )
    }

    // ---------- Catégories ----------

    private fun categories(action: String): List<Category> {
        val a = getArray(api(action), action, LIST_TTL)
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            Category(o.s("category_id"), o.s("category_name").trim())
        }
    }

    fun liveCategories() = categories("get_live_categories")
    fun movieCategories() = categories("get_vod_categories")
    fun seriesCategories() = categories("get_series_categories")

    // ---------- Direct ----------

    fun liveStreams(): List<Channel> {
        val a = getArray(api("get_live_streams"), "live_streams", LIST_TTL)
        val out = ArrayList<Channel>(a.length())
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.s("stream_id").toIntOrNull() ?: continue
            out += Channel(
                id = id,
                num = o.s("num").toIntOrNull() ?: (i + 1),
                name = o.s("name").trim(),
                logo = o.s("stream_icon").cleanUrl(),
                categoryId = o.s("category_id"),
                archive = o.s("tv_archive").let { it == "1" || it.equals("true", true) },
                archiveDays = o.s("tv_archive_duration").toIntOrNull() ?: 0
            )
        }
        return out
    }

    // ---------- Guide (EPG) ----------

    /** Programme en cours + suivants (léger). */
    fun shortEpg(streamId: Int, limit: Int = 4): List<Program> =
        parseEpg(getJson(api("get_short_epg", "stream_id" to streamId, "limit" to limit), attempts = 2, timeoutMs = 8_000))

    /** Grille complète : passé (replay) + à venir. */
    fun fullEpg(streamId: Int): List<Program> =
        parseEpg(getJson(api("get_simple_data_table", "stream_id" to streamId), attempts = 2, timeoutMs = 10_000))

    private fun parseEpg(json: Any): List<Program> {
        val a = (json as? JSONObject)?.optJSONArray("epg_listings") ?: (json as? JSONArray) ?: return emptyList()
        val out = ArrayList<Program>(a.length())
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val start = o.s("start_timestamp").toLongOrNull()?.times(1000) ?: continue
            val end = (o.s("stop_timestamp").ifBlank { o.s("end_timestamp") })
                .toLongOrNull()?.times(1000) ?: continue
            if (end <= start) continue
            out += Program(
                title = b64(o.s("title")).ifBlank { "Programme" },
                description = b64(o.s("description")),
                start = start, end = end,
                hasArchive = o.s("has_archive").let { it == "1" || it.equals("true", true) },
                startServer = o.s("start").takeIf { it.length >= 16 }
            )
        }
        out.sortBy { it.start }
        // Supprime les doublons (même heure de début) que certains serveurs renvoient.
        return out.distinctBy { it.start }
    }

    // ---------- Films ----------

    fun movies(categoryId: String?): List<Movie> {
        val url = if (categoryId == null) api("get_vod_streams") else api("get_vod_streams", "category_id" to categoryId)
        val a = getArray(url, "vod_" + (categoryId ?: "all").filter { it.isLetterOrDigit() }, LIST_TTL)
        val out = ArrayList<Movie>(a.length())
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.s("stream_id").toIntOrNull() ?: continue
            out += Movie(
                id, o.s("name").trim(), o.s("stream_icon").cleanUrl(),
                o.s("category_id"), o.s("rating").cleanRating(),
                o.s("container_extension").ifBlank { "mp4" }
            )
        }
        return out
    }

    /**
     * Parcourt tout le catalogue films ([series] = false) ou séries au fil du téléchargement,
     * en ne gardant que l'essentiel : la mémoire reste faible même avec 100 000 titres.
     * [onItem] reçoit (id, nom, image, catégorie, note, extension).
     */
    fun forEachVod(series: Boolean, onItem: (Int, String, String?, String, String, String) -> Unit) {
        val url = if (series) api("get_series") else api("get_vod_streams")
        Net.openStream(url, 30_000).use { input ->
            val r = android.util.JsonReader(java.io.InputStreamReader(input, Charsets.UTF_8))
            r.isLenient = true
            if (r.peek() != android.util.JsonToken.BEGIN_ARRAY) return
            r.beginArray()
            while (r.hasNext()) {
                if (r.peek() != android.util.JsonToken.BEGIN_OBJECT) { r.skipValue(); continue }
                r.beginObject()
                var id = -1; var name = ""; var icon: String? = null
                var cat = ""; var rating = ""; var ext = ""
                while (r.hasNext()) {
                    val key = r.nextName()
                    if (r.peek() == android.util.JsonToken.NULL) { r.nextNull(); continue }
                    when (key) {
                        "stream_id", "series_id" -> id = readText(r).toIntOrNull() ?: -1
                        "name" -> name = readText(r).trim()
                        "stream_icon", "cover" -> icon = readText(r).cleanUrl() ?: icon
                        "category_id" -> cat = readText(r)
                        "rating" -> rating = readText(r).cleanRating()
                        "container_extension" -> ext = readText(r)
                        else -> r.skipValue()
                    }
                }
                r.endObject()
                if (id >= 0 && name.isNotEmpty()) onItem(id, name, icon, cat, rating, ext.ifBlank { if (series) "" else "mp4" })
            }
        }
    }

    private fun readText(r: android.util.JsonReader): String = when (r.peek()) {
        android.util.JsonToken.STRING, android.util.JsonToken.NUMBER -> r.nextString()
        android.util.JsonToken.BOOLEAN -> r.nextBoolean().toString()
        else -> { r.skipValue(); "" }
    }

    fun movieInfo(id: Int): MovieInfo {
        val o = getJson(api("get_vod_info", "vod_id" to id)) as? JSONObject ?: JSONObject()
        val info = o.optJSONObject("info") ?: JSONObject()
        val data = o.optJSONObject("movie_data") ?: JSONObject()
        return MovieInfo(
            plot = info.s("plot").ifBlank { info.s("description") }.trim(),
            genre = info.s("genre"),
            year = info.s("releasedate").take(4).ifBlank { info.s("year") },
            duration = info.s("duration"),
            rating = info.s("rating").cleanRating(),
            backdrop = firstUrl(info.opt("backdrop_path")),
            poster = info.s("movie_image").cleanUrl() ?: info.s("cover_big").cleanUrl(),
            cast = info.s("cast").ifBlank { info.s("actors") },
            director = info.s("director"),
            ext = data.s("container_extension").ifBlank { "mp4" }
        )
    }

    // ---------- Séries ----------

    fun series(categoryId: String?): List<Series> {
        val url = if (categoryId == null) api("get_series") else api("get_series", "category_id" to categoryId)
        val a = getArray(url, "series_" + (categoryId ?: "all").filter { it.isLetterOrDigit() }, LIST_TTL)
        val out = ArrayList<Series>(a.length())
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.s("series_id").toIntOrNull() ?: continue
            out += Series(
                id, o.s("name").trim(), o.s("cover").cleanUrl(),
                o.s("category_id"), o.s("rating").cleanRating(), o.s("plot")
            )
        }
        return out
    }

    fun seriesInfo(id: Int): SeriesInfo {
        val o = getJson(api("get_series_info", "series_id" to id)) as? JSONObject ?: JSONObject()
        val info = o.optJSONObject("info") ?: JSONObject()
        val seasons = sortedMapOf<Int, MutableList<Episode>>()
        fun addEpisodes(arr: JSONArray?, seasonHint: Int) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                val eid = e.s("id")
                if (eid.isBlank()) continue
                val season = e.s("season").toIntOrNull() ?: seasonHint
                val ei = e.optJSONObject("info") ?: JSONObject()
                seasons.getOrPut(season) { ArrayList() } += Episode(
                    id = eid, season = season,
                    number = e.s("episode_num").toIntOrNull() ?: (i + 1),
                    title = e.s("title").trim(),
                    ext = e.s("container_extension").ifBlank { "mp4" },
                    plot = ei.s("plot"),
                    image = ei.s("movie_image").cleanUrl(),
                    durationSec = ei.s("duration_secs").toIntOrNull() ?: 0
                )
            }
        }
        when (val eps = o.opt("episodes")) {
            is JSONObject -> eps.keys().forEach { k -> addEpisodes(eps.optJSONArray(k), k.toIntOrNull() ?: 1) }
            is JSONArray -> for (i in 0 until eps.length()) {
                when (val item = eps.opt(i)) {
                    is JSONArray -> addEpisodes(item, i + 1)
                    is JSONObject -> addEpisodes(JSONArray().put(item), 1)
                }
            }
        }
        seasons.values.forEach { list -> list.sortBy { it.number } }
        return SeriesInfo(
            plot = info.s("plot").trim(), genre = info.s("genre"),
            year = info.s("releaseDate").ifBlank { info.s("release_date") }.take(4),
            rating = info.s("rating").cleanRating(),
            backdrop = firstUrl(info.opt("backdrop_path")), cover = info.s("cover").cleanUrl(),
            seasons = seasons
        )
    }

    // ---------- Adresses de lecture ----------

    fun liveUrl(id: Int, ext: String) = "$base/live/${seg(user)}/${seg(pass)}/$id.$ext"
    fun movieUrl(m: Movie) = movieUrl(m.id, m.ext)
    fun movieUrl(id: Int, ext: String) = "$base/movie/${seg(user)}/${seg(pass)}/$id.$ext"
    fun episodeUrl(e: Episode) = "$base/series/${seg(user)}/${seg(pass)}/${e.id}.${e.ext}"

    /** Replay (timeshift) d'une émission passée. */
    fun replayUrl(channelId: Int, p: Program, serverTz: TimeZone): String {
        val start = p.startServer?.let { s ->
            // "2026-11-28 20:00:00" -> "2026-11-28:20-00"
            s.substring(0, 10) + ":" + s.substring(11, 13) + "-" + s.substring(14, 16)
        } ?: SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = serverTz }.format(Date(p.start))
        val minutes = ((p.end - p.start) / 60_000L).toInt().coerceAtLeast(1) + 2
        return "$base/timeshift/${seg(user)}/${seg(pass)}/$minutes/$start/$channelId.ts"
    }

    // ---------- Aides ----------

    companion object {
        /** Durée de validité du cache des listes (chaînes, films, séries). */
        const val LIST_TTL = 6 * 60 * 60 * 1000L
    }

    private fun b64(s: String): String {
        if (s.isBlank()) return ""
        val t = s.trim()
        if (!BASE64.matches(t)) return t
        return try {
            val decoded = String(Base64.decode(t, Base64.DEFAULT), Charsets.UTF_8).trim()
            // Texte non encodé qui "ressemble" à du base64 : le décodage donne du charabia.
            if (decoded.any { it == '\uFFFD' || (it < ' ' && it != '\n' && it != '\r' && it != '\t') }) t else decoded
        } catch (e: IllegalArgumentException) {
            t
        }
    }

    private fun firstUrl(v: Any?): String? = when (v) {
        is JSONArray -> (0 until v.length()).asSequence().map { v.s(it).cleanUrl() }.firstOrNull { it != null }
        is String -> v.cleanUrl()
        else -> null
    }
}

/** Comme optString, mais une valeur JSON null donne "" (et pas le texte "null"). */
private fun JSONObject.s(key: String): String = if (isNull(key)) "" else optString(key).trim()
private fun JSONArray.s(index: Int): String = if (isNull(index)) "" else optString(index).trim()

private val BASE64 = Regex("^[A-Za-z0-9+/\\r\\n]+={0,2}$")

private fun String.cleanUrl(): String? {
    val s = trim()
    return if (s.startsWith("http", true)) s else null
}

private fun String.cleanRating(): String {
    val d = trim().replace(',', '.').toDoubleOrNull() ?: return ""
    if (d <= 0.0) return ""
    return String.format(Locale.US, "%.1f", d)
}
