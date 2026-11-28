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

    private val DECOR = Regex("-{3,}|#{3,}|={3,}|\\*{3,}|_{3,}|~{3,}")
    private const val DECOR_CHARS = "▼▲►◄★☆●○◆◇■□▪▫═━─│║▬♦♥♠♣✦✧✪✯"

    /**
     * Fausses chaînes "séparateurs" que certains fournisseurs ajoutent dans la liste
     * (ex. "▼●★ --- |FR| TNT FHD |FR| --- ★●▼") : elles n'ont pas de flux, on les masque.
     */
    fun isSeparator(name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty() || DECOR.containsMatchIn(n)) return true
        if (n.count { it in DECOR_CHARS } >= 2) return true
        return n.none { it.isLetterOrDigit() }
    }

    private fun setLive(cats: List<Category>, all: List<Channel>) {
        val list = all.filter { !isSeparator(it.name) }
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

    // ---------- Recherche ----------

    /** Élément cherchable (chaîne, film ou série), avec son nom simplifié (sans accents, minuscules). */
    data class SearchItem(
        val kind: Kind, val id: Int, val name: String, val image: String?,
        val subtitle: String, val ext: String, val norm: String
    ) { enum class Kind { CHANNEL, MOVIE, SERIES } }

    @Volatile var vodIndex: List<SearchItem>? = null
        private set
    /** Résultats partiels (films ou séries seulement) utilisés en attendant un index complet. */
    @Volatile private var partialIndex: List<SearchItem>? = null
    @Volatile private var vodIndexLoading = false
    @Volatile private var indexGen = 0
    private val indexWaiters = ArrayList<(Boolean) -> Unit>()

    private val ACCENTS = Regex("\\p{Mn}+")
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    fun normalize(s: String): String =
        NON_ALNUM.replace(
            ACCENTS.replace(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD), "")
                .lowercase(java.util.Locale.ROOT), " "
        ).trim()

    /** Noms de chaînes déjà simplifiés (recalculés seulement si la liste change). */
    private var normChannelsFor: List<Channel>? = null
    private var normChannels: List<Pair<Channel, String>> = emptyList()
    private fun normalizedChannels(): List<Pair<Channel, String>> {
        val list = channels
        if (normChannelsFor !== list) {
            normChannels = list.map { it to normalize(it.name) }
            normChannelsFor = list
        }
        return normChannels
    }

    /**
     * Charge une fois la liste complète des films et séries (gardée 6 h en cache disque).
     * [done] sur le thread principal ; false si le serveur n'a pas répondu.
     */
    private val indexFile get() = java.io.File(appContext.cacheDir, "search_index.tsv")

    /** Relit l'index léger enregistré (quelques dixièmes de seconde, même avec des dizaines de milliers de titres). */
    private fun readIndexFile(): List<SearchItem>? = try {
        val f = indexFile
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 24 * 3600_000L) null
        else f.bufferedReader().useLines { lines ->
            lines.mapNotNull { l ->
                val c = l.split('\t')
                if (c.size < 7) null else SearchItem(
                    if (c[0] == "M") SearchItem.Kind.MOVIE else SearchItem.Kind.SERIES,
                    c[1].toIntOrNull() ?: return@mapNotNull null, c[2], c[3].ifBlank { null }, c[4], c[5], c[6]
                )
            }.toList()
        }.takeIf { it.isNotEmpty() }
    } catch (e: Exception) { null }

    private fun writeIndexFile(items: List<SearchItem>) {
        try {
            fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
            val tmp = java.io.File(indexFile.path + ".tmp")
            tmp.bufferedWriter().use { w ->
                items.forEach { i ->
                    w.append(if (i.kind == SearchItem.Kind.MOVIE) "M" else "S").append('\t')
                        .append(i.id.toString()).append('\t').append(clean(i.name)).append('\t')
                        .append(i.image ?: "").append('\t').append(clean(i.subtitle)).append('\t')
                        .append(i.ext).append('\t').append(i.norm).append('\n')
                }
            }
            tmp.renameTo(indexFile)
        } catch (e: Exception) { /* facultatif */ }
    }

    /** Prépare la recherche en arrière-plan (appelé au démarrage). */
    fun preloadSearch() {
        if (vodIndex == null) loadVodIndex { }
    }

    fun loadVodIndex(done: (Boolean) -> Unit) {
        if (vodIndex != null) { done(true); return }
        synchronized(indexWaiters) { indexWaiters.add(done) }
        if (vodIndexLoading) return
        vodIndexLoading = true
        val gen = indexGen
        Async.io.execute {
            // 1) Index déjà enregistré : disponible tout de suite.
            readIndexFile()?.let { saved ->
                if (gen != indexGen) return@execute
                vodIndex = saved
                vodIndexLoading = false
                val waiters = synchronized(indexWaiters) { indexWaiters.toList().also { indexWaiters.clear() } }
                Async.main.post { waiters.forEach { it(true) } }
                return@execute
            }
            val out = ArrayList<SearchItem>()
            var ok = true
            // Lecture au fil du téléchargement : jamais tout le catalogue brut en mémoire.
            try {
                val mc = api.movieCategories().associate { it.id to it.name }
                api.forEachVod(series = false) { id, name, icon, cat, rating, ext ->
                    out += SearchItem(SearchItem.Kind.MOVIE, id, name, icon,
                        listOfNotNull("Film", mc[cat], rating.takeIf { it.isNotBlank() }?.let { "★ $it" }).joinToString("  ·  "),
                        ext, normalize(name))
                }
            } catch (e: Throwable) { ok = false }
            try {
                val sc = api.seriesCategories().associate { it.id to it.name }
                api.forEachVod(series = true) { id, name, icon, cat, rating, _ ->
                    out += SearchItem(SearchItem.Kind.SERIES, id, name, icon,
                        listOfNotNull("Série", sc[cat], rating.takeIf { it.isNotBlank() }?.let { "★ $it" }).joinToString("  ·  "),
                        "", normalize(name))
                }
            } catch (e: Throwable) { ok = false }
            if (gen != indexGen) return@execute // identifiants changés entre-temps : résultat périmé
            // Index complet seulement : si films ou séries ont échoué, on réessaiera plus tard.
            if (ok && out.isNotEmpty()) { vodIndex = out; writeIndexFile(out) }
            vodIndexLoading = false
            val waiters = synchronized(indexWaiters) { indexWaiters.toList().also { indexWaiters.clear() } }
            val partial = out.toList()
            Async.main.post {
                if (!ok && partial.isNotEmpty() && vodIndex == null) partialIndex = partial
                waiters.forEach { it(ok || partial.isNotEmpty()) }
            }
        }
    }

    /** Recherche : tous les mots tapés doivent apparaître (début de mot en priorité). */
    fun search(query: String, limitPerKind: Int = 60): List<SearchItem> {
        val words = normalize(query).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        fun score(norm: String): Int {
            var s = 0
            for (w in words) {
                val i = norm.indexOf(w)
                if (i < 0) return -1
                s += if (i == 0) 0 else if (norm[i - 1] == ' ') 1 else 3
            }
            return s * 1000 + norm.length
        }
        val chans = normalizedChannels().asSequence().mapNotNull { (c, n) ->
            val sc = score(n)
            if (sc < 0) null else sc to SearchItem(SearchItem.Kind.CHANNEL, c.id, c.name, c.logo,
                "Chaîne ${c.num}  ·  ${categoryName(c.categoryId)}", "", n)
        }.sortedBy { it.first }.take(limitPerKind).map { it.second }.toList()
        val vod = vodIndex ?: partialIndex.orEmpty()
        fun pick(kind: SearchItem.Kind) = vod.asSequence().filter { it.kind == kind }
            .mapNotNull { item -> score(item.norm).takeIf { it >= 0 }?.let { it to item } }
            .sortedBy { it.first }.take(limitPerKind).map { it.second }.toList()
        return chans + pick(SearchItem.Kind.MOVIE) + pick(SearchItem.Kind.SERIES)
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
        vodIndex = null
        partialIndex = null
        try { java.io.File(context.applicationContext.cacheDir, "search_index.tsv").delete() } catch (e: Exception) { }
        indexGen++
        vodIndexLoading = false
        synchronized(indexWaiters) { indexWaiters.clear() }
        init(context)
    }
}
