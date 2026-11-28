package ch.ilyas.iptvtv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Channel
import ch.ilyas.iptvtv.core.Fmt
import ch.ilyas.iptvtv.core.Images
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Program
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.core.dp
import ch.ilyas.iptvtv.core.getColorCompat
import ch.ilyas.iptvtv.core.scaleOnFocus
import ch.ilyas.iptvtv.player.PlayerActivity

/**
 * Accueil plein écran : la chaîne sélectionnée joue en fond (muette),
 * le programme en cours s'affiche en grand, les rangées de vignettes sont en bas.
 */
class HomeScreen(main: MainActivity, parent: ViewGroup) : Screen(main, R.layout.screen_home, parent) {

    private val previewView: PlayerView = find(R.id.home_preview)
    private val backdrop: ImageView = find(R.id.home_backdrop)
    private val bigLogo: ImageView = find(R.id.home_logo_big)
    private val badge: TextView = find(R.id.home_badge)
    private val title: TextView = find(R.id.home_title)
    private val meta: TextView = find(R.id.home_meta)
    private val progress: ProgressBar = find(R.id.home_progress)
    private val rows: LinearLayout = find(R.id.home_rows)

    private sealed class Entry(val key: String) {
        class Live(val channel: Channel, val list: List<Channel>, val categoryId: String) : Entry("c${channel.id}")
        class Resume(val r: Prefs.Resume) : Entry("r${r.key}")
        class Fav(val f: Prefs.VodFav) : Entry("f${f.key}")
    }

    private var focusedKey: String? = null
    private var heroChannelId = -1
    private val tileLogoPx = main.dp(140)

    init {
        previewView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        previewView.setShutterBackgroundColor(0)
    }

    override fun onShow() {
        main.preview.attach(previewView)
        main.preview.onVideoVisible = { v ->
            if (visible) bigLogo.animate().alpha(if (v) 0f else 0.18f).setDuration(300).start()
        }
        buildRows()
    }

    override fun onHide() {
        main.preview.stop()
        main.preview.detach(previewView)
    }

    override fun onResume() {
        // Retour du plein écran : les récents ont pu changer.
        main.preview.attach(previewView)
        buildRows()
        heroChannelId = -1
        root.post { focusKey(focusedKey) || focusFirst() }
    }

    override fun focusDefault() {
        if (!focusKey(focusedKey)) focusFirst()
    }

    private fun focusFirst(): Boolean {
        val row = (0 until rows.childCount).map { rows.getChildAt(it) }.firstOrNull { it is HorizontalScrollView }
        val strip = (row as? HorizontalScrollView)?.getChildAt(0) as? LinearLayout ?: return false
        return strip.getChildAt(0)?.requestFocus() ?: false
    }

    private fun focusKey(key: String?): Boolean {
        if (key == null) return false
        return rows.findViewWithTag<View>(key)?.requestFocus() ?: false
    }

    // ---------------- Rangées ----------------

    private fun buildRows() {
        rows.removeAllViews()
        val recents = Repo.recentChannels()
        val favs = Repo.favoriteChannels()
        if (recents.isNotEmpty()) addRow("Reprendre", recents.take(20).map { Entry.Live(it, recents, Repo.CAT_ALL) })
        if (favs.isNotEmpty()) addRow("Favoris", favs.take(40).map { Entry.Live(it, favs, Repo.CAT_FAV) })
        val resumes = main.prefs.resumeList()
        if (resumes.isNotEmpty()) addRow("Films et séries en cours", resumes.take(20).map { Entry.Resume(it) })
        val vodFavs = main.prefs.vodFavorites()
        if (vodFavs.isNotEmpty()) addRow("Mes films et séries favoris", vodFavs.take(30).map { Entry.Fav(it) })

        // Puis les catégories : la dernière utilisée en premier.
        val cats = Repo.liveCategories
        val last = main.prefs.lastCategoryId
        val ordered = cats.sortedByDescending { it.id == last }
        ordered.take(if (recents.isEmpty() && favs.isEmpty()) 6 else 4).forEach { c ->
            val list = Repo.channelsIn(c.id)
            if (list.isNotEmpty()) addRow(c.name, list.take(30).map { Entry.Live(it, list, c.id) })
        }
        if (rows.childCount == 0 && Repo.channels.isNotEmpty()) {
            addRow("Chaînes", Repo.channels.take(30).map { Entry.Live(it, Repo.channels, Repo.CAT_ALL) })
        }
    }

    private fun addRow(label: String, entries: List<Entry>) {
        val inflater = LayoutInflater.from(main)
        val header = inflater.inflate(R.layout.home_row_label, rows, false) as TextView
        header.text = label
        rows.addView(header)
        val scroller = inflater.inflate(R.layout.home_row, rows, false) as HorizontalScrollView
        val strip = scroller.getChildAt(0) as LinearLayout
        entries.forEach { e -> strip.addView(tile(inflater, strip, e)) }
        // Bouts de rangée : gauche/droite ne sautent pas en diagonale vers une autre rangée.
        if (strip.childCount > 0) {
            val first = strip.getChildAt(0)
            val last = strip.getChildAt(strip.childCount - 1)
            first.id = View.generateViewId(); first.nextFocusLeftId = first.id
            if (last.id == View.NO_ID) last.id = View.generateViewId()
            last.nextFocusRightId = last.id
        }
        rows.addView(scroller)
    }

    private fun tile(inflater: LayoutInflater, parent: ViewGroup, e: Entry): View {
        val v = inflater.inflate(R.layout.item_tile, parent, false)
        v.tag = e.key
        val logo = v.findViewById<ImageView>(R.id.tile_logo)
        val image = v.findViewById<ImageView>(R.id.tile_image)
        val name = v.findViewById<TextView>(R.id.tile_name)
        val num = v.findViewById<TextView>(R.id.tile_num)
        val bar = v.findViewById<ProgressBar>(R.id.tile_progress)
        when (e) {
            is Entry.Live -> {
                name.text = e.channel.name
                num.text = e.channel.num.toString()
                image.visibility = View.GONE
                bar.visibility = View.GONE
                Images.load(logo, e.channel.logo, tileLogoPx)
            }
            is Entry.Fav -> {
                name.text = e.f.title
                num.visibility = View.GONE
                logo.visibility = View.GONE
                bar.visibility = View.GONE
                Images.load(image, e.f.image, main.dp(240))
            }
            is Entry.Resume -> {
                name.text = e.r.title
                num.visibility = View.GONE
                logo.visibility = View.GONE
                Images.load(image, e.r.image, main.dp(240))
                bar.max = 1000
                bar.progress = if (e.r.duration > 0) (e.r.position * 1000 / e.r.duration).toInt() else 0
            }
        }
        v.scaleOnFocus(1.08f)
        val scale = v.onFocusChangeListener
        v.setOnFocusChangeListener { view, has ->
            scale?.onFocusChange(view, has)
            if (has) { focusedKey = e.key; onFocus(e) }
        }
        v.setOnClickListener { open(e) }
        return v
    }

    // ---------------- Affiche (partie haute) ----------------

    private fun onFocus(e: Entry) {
        when (e) {
            is Entry.Live -> showChannel(e.channel)
            is Entry.Resume -> showResume(e.r)
            is Entry.Fav -> showFav(e.f)
        }
    }

    private fun showChannel(ch: Channel) {
        backdrop.visibility = View.GONE
        bigLogo.visibility = View.VISIBLE
        if (heroChannelId != ch.id) {
            heroChannelId = ch.id
            Images.load(bigLogo, ch.logo, main.dp(320))
            bigLogo.alpha = 0.18f
            fillProgram(ch, Repo.cachedNowNext(ch.id))
            Repo.nowNext(ch.id) { list -> if (visible && heroChannelId == ch.id) fillProgram(ch, list) }
        }
        main.preview.show(ch)
    }

    private fun fillProgram(ch: Channel, list: List<Program>?) {
        badge.text = "●  DIRECT  ·  ${ch.name}"
        badge.setTextColor(main.getColorCompat(R.color.live))
        val now = list?.firstOrNull { it.isNow() }
        val next = list?.firstOrNull { now != null && it.start >= now.end }
        if (now != null) {
            title.text = now.title
            meta.text = Fmt.range(now.start, now.end) + (next?.let { "    Ensuite  ${Fmt.time(it.start)}  ${it.title}" } ?: "")
            progress.visibility = View.VISIBLE
            progress.max = 1000
            progress.progress = (now.progress() * 1000).toInt()
        } else {
            title.text = ch.name
            meta.text = if (ch.archive) "Replay disponible" else ""
            progress.visibility = View.INVISIBLE
        }
    }

    private fun showResume(r: Prefs.Resume) {
        heroChannelId = -1
        main.preview.stop()
        bigLogo.visibility = View.GONE
        backdrop.visibility = View.VISIBLE
        Images.load(backdrop, r.image, main.dp(480))
        badge.text = "REPRENDRE"
        badge.setTextColor(main.getColorCompat(R.color.text))
        title.text = r.title
        meta.text = "Encore ${Fmt.duration(r.duration - r.position)}"
        progress.visibility = View.VISIBLE
        progress.max = 1000
        progress.progress = if (r.duration > 0) (r.position * 1000 / r.duration).toInt() else 0
    }

    private fun showFav(f: Prefs.VodFav) {
        heroChannelId = -1
        main.preview.stop()
        bigLogo.visibility = View.GONE
        backdrop.visibility = View.VISIBLE
        Images.load(backdrop, f.image, main.dp(480))
        badge.text = if (f.kind == "movie") "★  FILM FAVORI" else "★  SÉRIE FAVORITE"
        badge.setTextColor(main.getColorCompat(R.color.live))
        title.text = f.title
        meta.text = "OK pour ouvrir la fiche"
        progress.visibility = View.INVISIBLE
    }

    private fun open(e: Entry) {
        when (e) {
            is Entry.Fav -> main.openDetail(
                if (e.f.kind == "movie") VodScreen.Kind.MOVIES else VodScreen.Kind.SERIES,
                e.f.id, e.f.title, e.f.image, e.f.ext
            )
            is Entry.Live -> main.openLive(e.channel, e.list, e.categoryId)
            is Entry.Resume -> main.openMedia(listOf(PlayerActivity.Item(e.r.title, "", e.r.url, e.r.image, e.r.key)))
        }
    }
}
