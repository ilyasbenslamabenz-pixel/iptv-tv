package ch.ilyas.iptvtv.ui

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Async
import ch.ilyas.iptvtv.core.Episode
import ch.ilyas.iptvtv.core.Fmt
import ch.ilyas.iptvtv.core.Images
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.core.SeriesInfo
import ch.ilyas.iptvtv.core.dp
import ch.ilyas.iptvtv.core.scaleOnFocus
import ch.ilyas.iptvtv.player.PlayerActivity

/** Fiche d'un film ou d'une série (saisons + épisodes). */
class DetailActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var kind: VodScreen.Kind
    private var id = 0
    private var name = ""
    private var image: String? = null
    private var alive = true

    private lateinit var backdrop: ImageView
    private lateinit var poster: ImageView
    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var plot: TextView
    private lateinit var extra: TextView
    private lateinit var play: TextView
    private lateinit var restart: TextView
    private lateinit var favButton: TextView
    private lateinit var seasonsBox: View
    private lateinit var seasonTabs: LinearLayout
    private lateinit var episodes: ListView
    private lateinit var loading: ProgressBar

    private var movieUrl: String? = null
    private var series: SeriesInfo? = null
    private var season = 0
    private val episodeAdapter by lazy { TextListAdapter(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Repo.isReady) { finish(); return }
        setContentView(R.layout.activity_detail)
        prefs = Prefs.get(this)
        kind = VodScreen.Kind.valueOf(intent.getStringExtra(EXTRA_KIND) ?: VodScreen.Kind.MOVIES.name)
        id = intent.getIntExtra(EXTRA_ID, 0)
        name = intent.getStringExtra(EXTRA_TITLE) ?: ""
        image = intent.getStringExtra(EXTRA_IMAGE)

        backdrop = findViewById(R.id.detail_backdrop)
        poster = findViewById(R.id.detail_poster)
        title = findViewById(R.id.detail_title)
        meta = findViewById(R.id.detail_meta)
        plot = findViewById(R.id.detail_plot)
        extra = findViewById(R.id.detail_extra)
        play = findViewById(R.id.detail_play)
        restart = findViewById(R.id.detail_restart)
        favButton = findViewById(R.id.detail_fav)
        seasonsBox = findViewById(R.id.detail_seasons_box)
        seasonTabs = findViewById(R.id.detail_seasons)
        episodes = findViewById(R.id.detail_episodes)
        loading = findViewById(R.id.detail_loading)

        title.text = name
        Images.load(poster, image, dp(240), R.drawable.poster_placeholder)
        Images.load(backdrop, image, dp(480))
        play.scaleOnFocus(1.05f)
        restart.scaleOnFocus(1.05f)
        favButton.scaleOnFocus(1.05f)
        refreshFavButton()
        favButton.setOnClickListener {
            val fav = if (kind == VodScreen.Kind.MOVIES)
                Favorites.toggleMovie(this, id, name, image, movieUrl?.substringAfterLast('.') ?: intent.getStringExtra(EXTRA_EXT).orEmpty())
            else Favorites.toggleSeries(this, id, name, image)
            Favorites.toast(this, name, fav)
            refreshFavButton()
        }
        play.visibility = View.INVISIBLE
        restart.visibility = View.GONE
        seasonsBox.visibility = View.GONE

        TvList.setup(episodes)
        episodes.adapter = episodeAdapter
        episodes.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ -> playEpisode(pos) }
        episodes.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP && episodes.selectedItemPosition == 0) {
                seasonTabs.getChildAt(season)?.requestFocus(); true
            } else false
        }

        if (kind == VodScreen.Kind.SERIES) {
            // Série : en-tête plus compact pour laisser de la place à la liste des épisodes.
            plot.maxLines = 2
            extra.visibility = View.GONE
            poster.layoutParams = poster.layoutParams.apply { width = dp(110); height = dp(165) }
            title.textSize = 30f
            val toSeasons = View.OnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN && seasonTabs.childCount > 0) {
                    seasonTabs.getChildAt(season)?.requestFocus(); true
                } else false
            }
            play.setOnKeyListener(toSeasons)
            favButton.setOnKeyListener(toSeasons)
        }
        if (kind == VodScreen.Kind.MOVIES) loadMovie() else loadSeries()
    }

    override fun onResume() {
        super.onResume()
        if (::play.isInitialized) refreshResumeButtons()
    }

    override fun onDestroy() {
        alive = false
        super.onDestroy()
    }

    private fun refreshFavButton() {
        val key = if (kind == VodScreen.Kind.MOVIES) Favorites.movieKey(id) else Favorites.seriesKey(id)
        favButton.text = if (prefs.isVodFavorite(key)) "★   Dans mes favoris" else "☆   Ajouter aux favoris"
    }

    // ---------------- Film ----------------

    private fun loadMovie() {
        loading.visibility = View.VISIBLE
        Async.run({ alive }, { Repo.api.movieInfo(id) }) { r ->
            loading.visibility = View.GONE
            r.onSuccess { info ->
                meta.text = listOf(info.year, info.genre, info.duration, info.rating.takeIf { it.isNotBlank() }?.let { "★ $it" })
                    .filter { !it.isNullOrBlank() }.joinToString("   ·   ")
                plot.text = info.plot
                extra.text = listOf(
                    info.director.takeIf { it.isNotBlank() }?.let { "Réalisation : $it" },
                    info.cast.takeIf { it.isNotBlank() }?.let { "Avec : $it" }
                ).filterNotNull().joinToString("\n")
                info.backdrop?.let { Images.load(backdrop, it, dp(640)) }
                if (image == null) info.poster?.let { Images.load(poster, it, dp(240)) }
                val known = intent.getStringExtra(EXTRA_EXT).orEmpty()
                movieUrl = Repo.api.movieUrl(id, if (info.ext == "mp4" && known.isNotBlank()) known else info.ext)
            }.onFailure {
                // Sans fiche, on peut quand même lancer le film (extension la plus courante).
                plot.text = "Fiche indisponible."
                movieUrl = Repo.api.movieUrl(id, intent.getStringExtra(EXTRA_EXT).orEmpty().ifBlank { "mp4" })
            }
            play.visibility = View.VISIBLE
            refreshResumeButtons()
            play.setOnClickListener { playMovie(fromStart = false) }
            restart.setOnClickListener { playMovie(fromStart = true) }
            play.requestFocus()
        }
    }

    private fun movieKey() = "movie:$id"

    private fun playMovie(fromStart: Boolean) {
        val url = movieUrl ?: return
        if (fromStart) prefs.saveResume(Prefs.Resume(movieKey(), name, image, url, 0, 1, System.currentTimeMillis()))
        PlayerActivity.startMedia(this, listOf(PlayerActivity.Item(name, meta.text.toString(), url, image, movieKey())))
    }

    private fun refreshResumeButtons() {
        if (kind == VodScreen.Kind.MOVIES) {
            val pos = prefs.resumePosition(movieKey())
            if (pos > 0) {
                play.text = "▶   Reprendre à ${Fmt.duration(pos)}"
                restart.visibility = View.VISIBLE
            } else {
                play.text = "▶   Lecture"
                restart.visibility = View.GONE
            }
        } else {
            series?.let { showSeason(season, keepFocus = true) }
            val (ep, pos) = continueEpisode() ?: return
            play.text = if (pos > 0) "▶   Reprendre S${ep.season} E${ep.number}" else "▶   Lecture S${ep.season} E${ep.number}"
        }
    }

    // ---------------- Série ----------------

    private fun loadSeries() {
        loading.visibility = View.VISIBLE
        Async.run({ alive }, { Repo.api.seriesInfo(id) }) { r ->
            loading.visibility = View.GONE
            r.onSuccess { info ->
                series = info
                meta.text = listOf(info.year, info.genre, info.rating.takeIf { it.isNotBlank() }?.let { "★ $it" },
                    "${info.seasons.size} saison" + if (info.seasons.size > 1) "s" else "")
                    .filter { !it.isNullOrBlank() }.joinToString("   ·   ")
                plot.text = info.plot
                info.backdrop?.let { Images.load(backdrop, it, dp(640)) }
                if (info.seasons.isEmpty()) {
                    extra.text = "Aucun épisode disponible."
                    return@onSuccess
                }
                buildSeasonTabs(info)
                val cont = continueEpisode()
                season = cont?.let { (ep, _) -> info.seasons.keys.indexOf(ep.season) }?.coerceAtLeast(0) ?: 0
                showSeason(season, keepFocus = false)
                seasonsBox.visibility = View.VISIBLE
                play.visibility = View.VISIBLE
                play.setOnClickListener { continueEpisode()?.let { (ep, _) -> playFrom(ep) } }
                refreshResumeButtons()
                play.requestFocus()
            }.onFailure {
                plot.text = "Impossible de charger les épisodes. Réessaie dans un instant."
            }
        }
    }

    private fun buildSeasonTabs(info: SeriesInfo) {
        seasonTabs.removeAllViews()
        info.seasons.keys.forEachIndexed { index, s ->
            val tab = LayoutInflater.from(this).inflate(R.layout.item_season_tab, seasonTabs, false) as TextView
            tab.text = "Saison $s"
            tab.setOnFocusChangeListener { _, has -> if (has && season != index) showSeason(index, keepFocus = true) }
            tab.setOnClickListener { episodes.requestFocus() }
            tab.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN && episodeAdapter.count > 0) {
                    episodes.requestFocus(); true
                } else false
            }
            seasonTabs.addView(tab)
        }
    }

    private fun showSeason(index: Int, keepFocus: Boolean) {
        val info = series ?: return
        val key = info.seasons.keys.elementAtOrNull(index) ?: return
        season = index
        for (i in 0 until seasonTabs.childCount) seasonTabs.getChildAt(i).isActivated = i == index
        val list = info.seasons[key] ?: emptyList()
        val resumes = prefs.resumeList().associateBy { it.key }
        episodeAdapter.items = list.map { e ->
            val r = resumes[episodeKey(e)]
            val state = when {
                r != null && r.duration > 0 -> "En cours  ·  encore ${Fmt.duration(r.duration - r.position)}"
                e.durationSec > 0 -> "${e.durationSec / 60} min"
                else -> null
            }
            val sub = listOfNotNull(state, e.plot.takeIf { it.isNotBlank() }).joinToString("   ·   ")
            TextListAdapter.Row("${e.number}.  ${e.title.ifBlank { "Épisode ${e.number}" }}", sub, tag = e)
        }
        if (!keepFocus) episodes.setSelection(0)
    }

    private fun episodeKey(e: Episode) = "episode:${e.id}"

    /** Épisode à reprendre (le dernier commencé), sinon le premier. */
    private fun continueEpisode(): Pair<Episode, Long>? {
        val info = series ?: return null
        val all = info.seasons.values.flatten()
        if (all.isEmpty()) return null
        val resumes = prefs.resumeList()
        val latest = resumes.firstOrNull { r -> all.any { episodeKey(it) == r.key } }
        if (latest != null) {
            val ep = all.first { episodeKey(it) == latest.key }
            return ep to latest.position
        }
        return all.first() to 0L
    }

    private fun playEpisode(position: Int) {
        val e = episodeAdapter.items.getOrNull(position)?.tag as? Episode ?: return
        playFrom(e)
    }

    /** Lance l'épisode puis enchaîne automatiquement les suivants. */
    private fun playFrom(e: Episode) {
        val info = series ?: return
        val all = info.seasons.values.flatten()
        val start = all.indexOfFirst { it.id == e.id }.coerceAtLeast(0)
        val queue = all.drop(start).take(50).map { ep ->
            PlayerActivity.Item(
                title = "$name  ·  S${ep.season} E${ep.number}",
                subtitle = ep.title,
                url = Repo.api.episodeUrl(ep),
                image = ep.image ?: image,
                resumeKey = episodeKey(ep)
            )
        }
        PlayerActivity.startMedia(this, queue, 0)
    }

    companion object {
        const val EXTRA_KIND = "kind"
        const val EXTRA_ID = "id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_IMAGE = "image"
        const val EXTRA_EXT = "ext"
    }
}
