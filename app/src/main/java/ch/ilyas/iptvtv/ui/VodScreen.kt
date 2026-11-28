package ch.ilyas.iptvtv.ui

import android.content.Context
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Async
import ch.ilyas.iptvtv.core.Category
import ch.ilyas.iptvtv.core.Debouncer
import ch.ilyas.iptvtv.core.Images
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.core.dp
import ch.ilyas.iptvtv.player.PlayerActivity

/** Films ou Séries : catégories à gauche, affiches en grille à droite. */
class VodScreen(main: MainActivity, parent: ViewGroup, private val kind: Kind) :
    Screen(main, R.layout.screen_vod, parent) {

    enum class Kind { MOVIES, SERIES }

    data class Poster(
        val id: Int, val title: String, val image: String?, val rating: String,
        val resume: Prefs.Resume? = null, val ext: String = ""
    )

    private val cats: ListView = find(R.id.vod_cats)
    private val grid: GridView = find(R.id.vod_grid)
    private val header: TextView = find(R.id.vod_header)
    private val empty: TextView = find(R.id.vod_empty)
    private val loading: ProgressBar = find(R.id.vod_loading)

    private val catAdapter = TextListAdapter(main)
    private val posterAdapter = PosterAdapter(main)
    private var categories: List<Category> = emptyList()
    private var catIds: List<String> = emptyList()
    private var currentCat: String? = null
    private val cache = HashMap<String, List<Poster>>()
    private val catDebounce = Debouncer(350)
    private var lastSelected: View? = null
    private var loadedCategories = false

    init {
        TvList.setup(cats)
        cats.adapter = catAdapter
        grid.adapter = posterAdapter
        grid.setSelector(android.R.color.transparent)
        grid.isVerticalScrollBarEnabled = false

        TvList.onSelected(cats) { pos ->
            val id = catIds.getOrNull(pos) ?: return@onSelected
            if (id != currentCat) catDebounce.submit { showCategory(id) }
        }
        cats.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            catIds.getOrNull(pos)?.let { catDebounce.cancel(); if (it != currentCat) showCategory(it) }
            if (posterAdapter.count > 0) grid.requestFocus()
        }
        cats.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                catDebounce.cancel()
                catIds.getOrNull(cats.selectedItemPosition)?.let { if (it != currentCat) showCategory(it) }
                if (posterAdapter.count > 0) grid.requestFocus()
                true
            } else false
        }
        grid.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                lastSelected?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(120)?.start()
                if (grid.hasFocus()) view?.animate()?.scaleX(1.06f)?.scaleY(1.06f)?.setDuration(140)?.start()
                lastSelected = view
                // Précharge les affiches de la rangée suivante.
                val cols = grid.numColumns.coerceAtLeast(1)
                for (i in position + 1..position + cols * 2) posterAdapter.items.getOrNull(i)?.let { Images.prefetch(it.image, main.dp(200)) }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {
                lastSelected?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(120)?.start()
                lastSelected = null
            }
        }
        grid.setOnFocusChangeListener { _, has ->
            if (!has) {
                lastSelected?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(120)?.start()
                for (i in 0 until grid.childCount) grid.getChildAt(i).isSelected = false
            } else {
                grid.requestLayout()
                grid.post { if (grid.hasFocus()) grid.selectedView?.let { v -> lastSelected = v; v.animate().scaleX(1.06f).scaleY(1.06f).setDuration(140).start() } }
            }
        }
        grid.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            posterAdapter.items.getOrNull(pos)?.let { open(it) }
        }
        grid.setOnKeyListener { _, keyCode, event ->
            // Gauche sur la première colonne : retour aux catégories.
            val cols = grid.numColumns.coerceAtLeast(1)
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                grid.selectedItemPosition % cols == 0
            ) { cats.requestFocus(); true } else false
        }
    }

    override fun onShow() {
        if (!loadedCategories) loadCategories()
        else if (currentCat == RESUME) showCategory(RESUME) // la liste "en cours" a pu changer
    }

    override fun onResume() {
        if (currentCat == RESUME) showCategory(RESUME)
    }

    override fun focusDefault() {
        if (posterAdapter.count > 0) grid.requestFocus() else cats.requestFocus()
    }

    override fun onBack(): Boolean {
        if (grid.hasFocus()) { cats.requestFocus(); return true }
        return false
    }

    private fun resumeItems(): List<Prefs.Resume> {
        val prefix = if (kind == Kind.MOVIES) "movie:" else "episode:"
        return main.prefs.resumeList().filter { it.key.startsWith(prefix) }
    }

    private fun loadCategories() {
        loading.visibility = View.VISIBLE
        Async.run({ true }, {
            if (kind == Kind.MOVIES) Repo.api.movieCategories() else Repo.api.seriesCategories()
        }) { r ->
            loading.visibility = View.GONE
            r.onSuccess { list ->
                loadedCategories = true
                categories = list
                val ids = ArrayList<String>()
                val rows = ArrayList<TextListAdapter.Row>()
                if (resumeItems().isNotEmpty()) { ids += RESUME; rows += TextListAdapter.Row("En cours") }
                list.forEach { ids += it.id; rows += TextListAdapter.Row(it.name) }
                catIds = ids
                catAdapter.items = rows
                if (ids.isEmpty()) {
                    empty.visibility = View.VISIBLE
                    empty.text = if (kind == Kind.MOVIES) "Aucun film dans ton abonnement." else "Aucune série dans ton abonnement."
                } else showCategory(ids.first())
            }.onFailure {
                empty.visibility = View.VISIBLE
                empty.text = "Impossible de charger la liste. Vérifie la connexion puis reviens sur cet onglet."
            }
        }
    }

    private fun showCategory(id: String) {
        currentCat = id
        TvList.activate(cats, catIds.indexOf(id))
        header.text = if (id == RESUME) "En cours" else categories.firstOrNull { it.id == id }?.name ?: ""
        empty.visibility = View.GONE
        if (id == RESUME) {
            setPosters(resumeItems().mapIndexed { i, r -> Poster(i, r.title, r.image, "", r) })
            return
        }
        cache[id]?.let { setPosters(it); return }
        posterAdapter.items = emptyList()
        loading.visibility = View.VISIBLE
        Async.run({ currentCat == id }, {
            if (kind == Kind.MOVIES) Repo.api.movies(id).map { Poster(it.id, it.name, it.poster, it.rating, ext = it.ext) }
            else Repo.api.series(id).map { Poster(it.id, it.name, it.cover, it.rating) }
        }) { r ->
            loading.visibility = View.GONE
            r.onSuccess { list -> cache[id] = list; setPosters(list) }
                .onFailure {
                    empty.visibility = View.VISIBLE
                    empty.text = "Impossible de charger cette catégorie."
                }
        }
    }

    private fun setPosters(list: List<Poster>) {
        posterAdapter.items = list
        header.text = header.text.toString().substringBefore("  ·") + "  ·  ${list.size}"
        lastSelected = null
        grid.setSelection(0)
        if (list.isEmpty()) {
            empty.visibility = View.VISIBLE
            empty.text = "Catégorie vide."
        }
    }

    private fun open(p: Poster) {
        val r = p.resume
        if (r != null) {
            main.openMedia(listOf(PlayerActivity.Item(r.title, "", r.url, r.image, r.key)))
            return
        }
        main.openDetail(kind, p.id, p.title, p.image, p.ext)
    }

    companion object {
        private const val RESUME = "__resume__"
    }
}

/** Affiches (films / séries) dans la grille. */
class PosterAdapter(private val context: Context) : BaseAdapter() {
    var items: List<VodScreen.Poster> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }

    private val maxPx = context.dp(200)

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()

    private class Holder(v: View) {
        val image: ImageView = v.findViewById(R.id.poster_image)
        val title: TextView = v.findViewById(R.id.poster_title)
        val rating: TextView = v.findViewById(R.id.poster_rating)
        val progress: ProgressBar = v.findViewById(R.id.poster_progress)
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_poster, parent, false).also { it.tag = Holder(it) }
        val h = v.tag as Holder
        val p = items[position]
        v.scaleX = 1f; v.scaleY = 1f
        h.title.text = p.title
        if (p.rating.isBlank()) h.rating.visibility = View.GONE else { h.rating.visibility = View.VISIBLE; h.rating.text = "★ ${p.rating}" }
        val r = p.resume
        if (r != null && r.duration > 0) {
            h.progress.visibility = View.VISIBLE
            h.progress.max = 1000
            h.progress.progress = (r.position * 1000 / r.duration).toInt()
        } else h.progress.visibility = View.GONE
        Images.load(h.image, p.image, maxPx, R.drawable.poster_placeholder)
        return v
    }
}
