package ch.ilyas.iptvtv.core

import android.content.Context
import android.content.SharedPreferences
import ch.ilyas.iptvtv.BuildConfig
import org.json.JSONArray
import org.json.JSONObject

/** Réglages persistants : identifiants, favoris, récents, positions de reprise. */
class Prefs private constructor(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("noatv", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = sp.getString("xt_url", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.XT_URL
        set(v) = sp.edit().putString("xt_url", v.trim()).apply()

    var username: String
        get() = sp.getString("xt_user", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.XT_USER
        set(v) = sp.edit().putString("xt_user", v.trim()).apply()

    var password: String
        get() = sp.getString("xt_pass", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.XT_PASS
        set(v) = sp.edit().putString("xt_pass", v.trim()).apply()

    /**
     * Enregistre sur la box les identifiants intégrés à l'APK (s'il y en a) : les mises à jour,
     * publiées sans identifiants, continuent ainsi de fonctionner.
     */
    fun persistBuiltInCredentials() {
        if (sp.getString("xt_url", null).isNullOrBlank() && BuildConfig.XT_URL.isNotBlank()) {
            sp.edit().putString("xt_url", BuildConfig.XT_URL)
                .putString("xt_user", BuildConfig.XT_USER)
                .putString("xt_pass", BuildConfig.XT_PASS)
                .apply()
        }
    }

    /** "auto", "m3u8" ou "ts". */
    var liveFormat: String
        get() = sp.getString("live_format", "auto") ?: "auto"
        set(v) = sp.edit().putString("live_format", v).apply()

    /** Aperçu vidéo en fond sur l'accueil et dans le direct. */
    var previewEnabled: Boolean
        get() = sp.getBoolean("preview", true)
        set(v) = sp.edit().putBoolean("preview", v).apply()

    /** Synchro son/image par la puce vidéo (tunneling) : plus précise sur les TV compatibles. */
    var hardwareSync: Boolean
        get() = sp.getBoolean("hw_sync", false)
        set(v) = sp.edit().putBoolean("hw_sync", v).apply()

    var lastCategoryId: String?
        get() = sp.getString("last_cat", null)
        set(v) = sp.edit().putString("last_cat", v).apply()

    var lastChannelId: Int
        get() = sp.getInt("last_channel", -1)
        set(v) = sp.edit().putInt("last_channel", v).apply()

    // ---- Favoris (ids de chaînes) ----
    fun favorites(): Set<Int> =
        sp.getStringSet("favs", emptySet())!!.mapNotNull { it.toIntOrNull() }.toSet()

    fun isFavorite(id: Int) = id in favorites()

    /** @return true si la chaîne est maintenant en favori. */
    fun toggleFavorite(id: Int): Boolean {
        val set = favorites().toMutableSet()
        val now = if (id in set) { set.remove(id); false } else { set.add(id); true }
        sp.edit().putStringSet("favs", set.map { it.toString() }.toSet()).apply()
        return now
    }

    // ---- Favoris films et séries ----
    data class VodFav(val key: String, val kind: String, val id: Int, val title: String, val image: String?, val ext: String)

    fun vodFavorites(): List<VodFav> {
        val arr = try { JSONArray(sp.getString("vod_favs", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            VodFav(o.optString("k"), o.optString("kind"), o.optInt("id"), o.optString("t"),
                o.optString("i").ifBlank { null }, o.optString("e"))
        }
    }

    fun isVodFavorite(key: String) = vodFavorites().any { it.key == key }

    /** @return true si l'élément est maintenant en favori (les plus récents en premier). */
    fun toggleVodFavorite(f: VodFav): Boolean {
        val list = vodFavorites().toMutableList()
        val removed = list.removeAll { it.key == f.key }
        if (!removed) list.add(0, f)
        val arr = JSONArray()
        list.take(300).forEach {
            arr.put(JSONObject().apply {
                put("k", it.key); put("kind", it.kind); put("id", it.id); put("t", it.title)
                put("i", it.image ?: ""); put("e", it.ext)
            })
        }
        sp.edit().putString("vod_favs", arr.toString()).apply()
        return !removed
    }

    // ---- Épisode -> série (pour enchaîner la suite quand on reprend un épisode) ----
    data class SeriesRef(val id: Int, val name: String, val image: String?)

    fun rememberSeries(episodeIds: List<String>, ref: SeriesRef) {
        val o = try { JSONObject(sp.getString("ep_series", "{}")) } catch (e: Exception) { JSONObject() }
        val value = "${ref.id}\u0001${ref.name}\u0001${ref.image ?: ""}"
        episodeIds.forEach { o.put(it, value) }
        // Limite la taille : on repart de zéro au-delà de 3000 épisodes mémorisés.
        val out = if (o.length() > 3000) JSONObject().apply { episodeIds.forEach { put(it, value) } } else o
        sp.edit().putString("ep_series", out.toString()).apply()
    }

    fun seriesOfEpisode(episodeId: String): SeriesRef? {
        val o = try { JSONObject(sp.getString("ep_series", "{}")) } catch (e: Exception) { return null }
        val parts = o.optString(episodeId).split('\u0001')
        val id = parts.getOrNull(0)?.toIntOrNull() ?: return null
        return SeriesRef(id, parts.getOrElse(1) { "" }, parts.getOrNull(2)?.ifBlank { null })
    }

    // ---- Chaînes récentes (les plus récentes d'abord) ----
    fun recentChannels(): List<Int> =
        sp.getString("recents", "")!!.split(',').mapNotNull { it.toIntOrNull() }

    fun pushRecentChannel(id: Int) {
        val list = recentChannels().toMutableList()
        list.remove(id)
        list.add(0, id)
        sp.edit().putString("recents", list.take(20).joinToString(",")).apply()
    }

    // ---- Reprise films / épisodes ----
    data class Resume(
        val key: String, val title: String, val image: String?, val url: String,
        val position: Long, val duration: Long, val updated: Long
    )

    fun resumeList(): List<Resume> {
        val arr = try { JSONArray(sp.getString("resume", "[]")) } catch (e: Exception) { JSONArray() }
        val out = ArrayList<Resume>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out += Resume(
                o.optString("k"), o.optString("t"), o.optString("i").ifBlank { null },
                o.optString("u"), o.optLong("p"), o.optLong("d"), o.optLong("w")
            )
        }
        return out.sortedByDescending { it.updated }
    }

    fun resumePosition(key: String): Long =
        resumeList().firstOrNull { it.key == key }?.position ?: 0L

    fun saveResume(r: Resume) {
        val list = resumeList().filter { it.key != r.key }.toMutableList()
        val nearEnd = r.duration > 0 && r.position > r.duration * 0.95
        if (!nearEnd && r.position > 30_000) list.add(0, r)
        val arr = JSONArray()
        list.take(30).forEach {
            arr.put(JSONObject().apply {
                put("k", it.key); put("t", it.title); put("i", it.image ?: "")
                put("u", it.url); put("p", it.position); put("d", it.duration); put("w", it.updated)
            })
        }
        sp.edit().putString("resume", arr.toString()).apply()
    }

    companion object {
        @Volatile private var instance: Prefs? = null
        fun get(context: Context): Prefs =
            instance ?: synchronized(this) { instance ?: Prefs(context).also { instance = it } }
    }
}
