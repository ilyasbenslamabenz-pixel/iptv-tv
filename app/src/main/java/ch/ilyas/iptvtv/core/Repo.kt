package ch.ilyas.iptvtv.core

import android.content.Context
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * Données de l'app gardées en mémoire pendant la session :
 * compte, chaînes, catégories, guide TV (avec cache et limitation des requêtes).
 */
object Repo {
    const val CAT_ALL = "__all__"
    const val CAT_FAV = "__fav__"

    lateinit var api: Xtream
        private set
    private lateinit var appContext: Context

    @Volatile var account: Account? = null
    @Volatile var channels: List<Channel> = emptyList()
        private set
    @Volatile var liveCategories: List<Category> = emptyList()
        private set
    private var byId: Map<Int, Channel> = emptyMap()
    private var byCategory: Map<String, List<Channel>> = emptyMap()

    /** Liste utilisée pour zapper (haut/bas) dans le lecteur. */
    @Volatile var zapList: List<Channel> = emptyList()

    val serverTz: TimeZone get() = account?.serverTimeZone ?: TimeZone.getDefault()

    fun init(context: Context) {
        appContext = context.applicationContext
        val p = Prefs.get(appContext)
        api = Xtream(p.serverUrl, p.username, p.password, appContext.cacheDir)
    }

    /** Données chargées (même si l'abonnement n'a aucune chaîne, ex. films uniquement). */
    @Volatile var loaded = false
        private set
    val isReady get() = loaded

    /** Charge compte + chaînes. À appeler hors du thread principal. */
    fun loadLive() {
        val acc = try { api.account() } catch (e: Exception) {
            // Hors ligne mais listes en cache : on continue quand même.
            if (account == null && !hasLiveCache()) throw e else account
        }
        account = acc
        if (acc != null && !acc.active) throw IllegalStateException("Abonnement inactif (${acc.status.ifBlank { "refusé" }})")
        val cats = api.liveCategories()
        val list = api.liveStreams()
        setLive(cats, list)
    }

    private fun hasLiveCache() = java.io.File(appContext.cacheDir, "api_live_streams.json").exists()

    private fun setLive(cats: List<Category>, list: List<Channel>) {
        val grouped = list.groupBy { it.categoryId }
        byCategory = grouped
        byId = list.associateBy { it.id }
        // On ne garde que les catégories qui contiennent des chaînes.
        liveCategories = cats.filter { grouped[it.id]?.isNotEmpty() == true }
        channels = list
        loaded = true
    }

    fun channel(id: Int): Channel? = byId[id]

    fun channelsIn(categoryId: String): List<Channel> = when (categoryId) {
        CAT_ALL -> channels
        CAT_FAV -> {
            val favs = Prefs.get(appContext).favorites()
            channels.filter { it.id in favs }
        }
        else -> byCategory[categoryId] ?: emptyList()
    }

    fun categoryName(id: String): String = when (id) {
        CAT_ALL -> "Toutes les chaînes"
        CAT_FAV -> "Favoris"
        else -> liveCategories.firstOrNull { it.id == id }?.name ?: ""
    }

    fun recentChannels(): List<Channel> =
        Prefs.get(appContext).recentChannels().mapNotNull { byId[it] }

    fun favoriteChannels(): List<Channel> = channelsIn(CAT_FAV)

    /**
     * Format du direct : TS par défaut (une seule connexion continue, le plus stable sur Xtream),
     * HLS si le serveur n'autorise que lui. En cas de souci, le lecteur bascule tout seul sur l'autre.
     */
    fun preferredLiveExt(): String {
        val pref = Prefs.get(appContext).liveFormat
        if (pref == "m3u8" || pref == "ts") return pref
        val formats = account?.formats ?: emptyList()
        return if (formats.isEmpty() || "ts" in formats) "ts" else "m3u8"
    }

    // ---------- Guide TV ----------

    private class Cached(val programs: List<Program>, val at: Long)

    private val shortEpg = ConcurrentHashMap<Int, Cached>()
    private val fullEpg = ConcurrentHashMap<Int, Cached>()
    /** Guide TV : sa propre file (3 requêtes max en parallèle), pour ne jamais bloquer le reste de l'app. */
    private val epgPool = java.util.concurrent.Executors.newFixedThreadPool(3) { r ->
        Thread(r, "epg").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    private const val SHORT_TTL = 10 * 60 * 1000L
    private const val FULL_TTL = 45 * 60 * 1000L
    private const val RETRY_DELAY = 3 * 60 * 1000L

    fun cachedNowNext(id: Int): List<Program>? {
        val c = fullEpg[id]?.takeIf { fresh(it, FULL_TTL) } ?: shortEpg[id]?.takeIf { fresh(it, SHORT_TTL) }
        return c?.programs?.filter { it.end > System.currentTimeMillis() }?.take(3)
    }

    fun cachedFull(id: Int): List<Program>? = fullEpg[id]?.takeIf { fresh(it, FULL_TTL) }?.programs

    /** Dernier guide reçu pour la chaîne, même périmé (null si jamais chargé). */
    fun peekFull(id: Int): List<Program>? = fullEpg[id]?.programs

    private fun fresh(c: Cached, ttl: Long): Boolean {
        val now = System.currentTimeMillis()
        // Périmé aussi si l'émission "en cours" connue est terminée.
        return now - c.at < ttl && c.programs.any { it.end > now }
    }

    /** Programme en cours/suivant. [done] est appelé sur le thread principal. */
    fun nowNext(id: Int, done: (List<Program>) -> Unit) {
        cachedNowNext(id)?.let { done(it); return }
        // Réponse récente mais vide (chaîne sans guide, ou erreur) : on ne redemande pas tout de suite.
        shortEpg[id]?.takeIf { System.currentTimeMillis() - it.at < RETRY_DELAY }?.let { c ->
            val now = System.currentTimeMillis()
            done(c.programs.filter { it.end > now }.take(3)); return
        }
        fetch("s$id", { api.shortEpg(id, 4) }, shortEpg, id) { list ->
            val now = System.currentTimeMillis()
            done(list.filter { it.end > now }.take(3))
        }
    }

    /** Guide complet d'une chaîne (passé + futur). */
    fun full(id: Int, done: (List<Program>) -> Unit) {
        cachedFull(id)?.let { done(it); return }
        fullEpg[id]?.takeIf { System.currentTimeMillis() - it.at < RETRY_DELAY }?.let { done(it.programs); return }
        fetch("f$id", { api.fullEpg(id) }, fullEpg, id, done)
    }

    private val waiters = HashMap<String, MutableList<(List<Program>) -> Unit>>()

    /** Regroupe les demandes identiques : une seule requête réseau, tous les demandeurs servis. */
    private fun fetch(
        key: String,
        loader: () -> List<Program>,
        store: ConcurrentHashMap<Int, Cached>,
        id: Int,
        done: (List<Program>) -> Unit
    ) {
        synchronized(waiters) {
            val pending = waiters[key]
            if (pending != null) { pending.add(done); return }
            waiters[key] = mutableListOf(done)
        }
        epgPool.execute {
            val list = try { loader() } catch (e: Exception) { emptyList() }
            store[id] = Cached(list, System.currentTimeMillis())
            val callbacks = synchronized(waiters) { waiters.remove(key) } ?: emptyList()
            Async.main.post { callbacks.forEach { it(list) } }
        }
    }

    /** Après changement d'identifiants. */
    fun reset(context: Context) {
        api.clearCache()
        shortEpg.clear(); fullEpg.clear()
        channels = emptyList(); liveCategories = emptyList(); account = null; loaded = false
        init(context)
    }
}
