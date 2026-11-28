package ch.ilyas.iptvtv.ui

import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ImageView
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.ui.PlayerView
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Channel
import ch.ilyas.iptvtv.core.Debouncer
import ch.ilyas.iptvtv.core.Fmt
import ch.ilyas.iptvtv.core.Images
import ch.ilyas.iptvtv.core.Program
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.core.dp

/** Direct : catégories | chaînes | aperçu vidéo + programme. */
class LiveScreen(main: MainActivity, parent: ViewGroup) : Screen(main, R.layout.screen_live, parent) {

    private val catList: ListView = find(R.id.live_cats)
    private val chList: ListView = find(R.id.live_channels)
    private val previewView: PlayerView = find(R.id.live_preview)
    private val previewLogo: ImageView = find(R.id.live_preview_logo)
    private val name: TextView = find(R.id.live_name)
    private val nowTitle: TextView = find(R.id.live_now)
    private val nowTime: TextView = find(R.id.live_now_time)
    private val progress: ProgressBar = find(R.id.live_progress)
    private val desc: TextView = find(R.id.live_desc)
    private val next: TextView = find(R.id.live_next)

    private val catAdapter = TextListAdapter(main)
    private val chAdapter = ChannelRowAdapter(main)
    private var catIds: List<String> = emptyList()
    private var currentCat: String = Repo.CAT_ALL
    private var selected: Channel? = null
    private val catDebounce = Debouncer(220)

    init {
        TvList.setup(catList)
        TvList.setup(chList)
        catList.adapter = catAdapter
        chList.adapter = chAdapter

        TvList.onSelected(catList) { pos ->
            val id = catIds.getOrNull(pos) ?: return@onSelected
            if (id != currentCat) catDebounce.submit { showCategory(id) }
        }
        catList.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            catIds.getOrNull(pos)?.let { catDebounce.cancel(); showCategory(it); chList.requestFocus() }
        }
        TvList.onSelected(chList) { pos -> chAdapter.items.getOrNull(pos)?.let { select(it) } }
        chList.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            chAdapter.items.getOrNull(pos)?.let { main.openLive(it, chAdapter.items, currentCat) }
        }
        chList.onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, pos, _ ->
            val ch = chAdapter.items.getOrNull(pos) ?: return@OnItemLongClickListener true
            val fav = main.prefs.toggleFavorite(ch.id)
            if (currentCat == Repo.CAT_FAV) {
                showCategory(Repo.CAT_FAV, keepSelection = true)
                if (chAdapter.count == 0) {
                    // Plus aucun favori : on retire la catégorie et on remet le focus à gauche.
                    main.prefs.lastCategoryId = null
                    currentCat = Repo.CAT_ALL
                    buildCategories()
                    catList.requestFocus()
                }
            } else chAdapter.notifyDataSetChanged()
            Dialogs.message(main, ch.name, if (fav) "Ajoutée aux favoris" else "Retirée des favoris")
            true
        }
        catList.setOnKeyListener { _, keyCode, event ->
            // Droite : applique la catégorie choisie et va sur la chaîne mémorisée (pas la voisine à l'écran).
            if (event.action == android.view.KeyEvent.ACTION_DOWN && keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) {
                catDebounce.cancel()
                catIds.getOrNull(catList.selectedItemPosition)?.let { if (it != currentCat) showCategory(it) }
                if (chAdapter.count > 0) {
                    val idx = chAdapter.items.indexOfFirst { it.id == selected?.id }.coerceAtLeast(0)
                    chList.requestFocus()
                    chList.setSelection(idx)
                }
                true
            } else false
        }
        chList.setOnKeyListener { _, keyCode, event ->
            // Gauche depuis les chaînes : retour aux catégories.
            if (event.action == android.view.KeyEvent.ACTION_DOWN && keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) {
                catList.requestFocus(); true
            } else false
        }
        previewView.useController = false
    }

    override fun onShow() {
        buildCategories()
        main.preview.attach(previewView)
        main.preview.onVideoVisible = { v -> if (visible) previewLogo.visibility = if (v) View.GONE else View.VISIBLE }
        selected?.let { main.preview.show(it) }
    }

    override fun onHide() {
        main.preview.stop()
        main.preview.detach(previewView)
    }

    override fun onResume() {
        main.preview.attach(previewView)
        chAdapter.notifyDataSetChanged()
        selected?.let { main.preview.show(it) }
    }

    override fun focusDefault() {
        if (chAdapter.count > 0) chList.requestFocus() else catList.requestFocus()
    }

    override fun onBack(): Boolean {
        if (chList.hasFocus()) { catList.requestFocus(); return true }
        return false
    }

    private fun buildCategories() {
        val ids = ArrayList<String>()
        val rows = ArrayList<TextListAdapter.Row>()
        if (main.prefs.favorites().isNotEmpty()) {
            ids += Repo.CAT_FAV; rows += TextListAdapter.Row("★  Favoris")
        }
        ids += Repo.CAT_ALL; rows += TextListAdapter.Row("Toutes les chaînes", Repo.channels.size.toString())
        Repo.liveCategories.forEach { c ->
            ids += c.id; rows += TextListAdapter.Row(c.name, Repo.channelsIn(c.id).size.toString())
        }
        catIds = ids
        catAdapter.items = rows
        val start = main.prefs.lastCategoryId?.takeIf { it in ids } ?: currentCat.takeIf { it in ids } ?: Repo.CAT_ALL
        TvList.activate(catList, ids.indexOf(start))
        showCategory(start, keepSelection = true)
    }

    private fun showCategory(id: String, keepSelection: Boolean = false) {
        val previous = selected?.id
        currentCat = id
        if (id != Repo.CAT_FAV && id != Repo.CAT_ALL) main.prefs.lastCategoryId = id
        TvList.activate(catList, catIds.indexOf(id))
        val list = Repo.channelsIn(id)
        chAdapter.items = list
        var idx = 0
        if (keepSelection) {
            val a = list.indexOfFirst { it.id == previous }
            val b = list.indexOfFirst { it.id == main.prefs.lastChannelId }
            idx = if (a >= 0) a else if (b >= 0) b else 0
        }
        if (list.isNotEmpty()) {
            chList.setSelection(idx)
            select(list[idx])
        }
    }

    private fun select(ch: Channel) {
        if (selected?.id != ch.id) {
            selected = ch
            name.text = "${ch.num}   ${ch.name}"
            Images.load(previewLogo, ch.logo, main.dp(200))
            fillProgram(Repo.cachedNowNext(ch.id))
            Repo.nowNext(ch.id) { list -> if (visible && selected?.id == ch.id) fillProgram(list) }
        }
        if (visible) main.preview.show(ch)
    }

    private fun fillProgram(list: List<Program>?) {
        val now = list?.firstOrNull { it.isNow() }
        val nx = list?.firstOrNull { now != null && it.start >= now.end }
        if (now == null) {
            nowTitle.text = "Pas d'information de programme"
            nowTime.text = ""
            desc.text = ""
            progress.visibility = View.INVISIBLE
        } else {
            nowTitle.text = now.title
            nowTime.text = Fmt.range(now.start, now.end)
            desc.text = now.description
            progress.visibility = View.VISIBLE
            progress.max = 1000
            progress.progress = (now.progress() * 1000).toInt()
        }
        next.text = nx?.let { "Ensuite   ${Fmt.time(it.start)}   ${it.title}" } ?: ""
    }
}
