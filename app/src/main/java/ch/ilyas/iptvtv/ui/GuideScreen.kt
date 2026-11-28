package ch.ilyas.iptvtv.ui

import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ListView
import android.widget.TextView
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Channel
import ch.ilyas.iptvtv.core.Debouncer
import ch.ilyas.iptvtv.core.Fmt
import ch.ilyas.iptvtv.core.Program
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.player.PlayerActivity

/** Guide TV : détail de l'émission en haut, catégories à gauche, grille à droite. */
class GuideScreen(main: MainActivity, parent: ViewGroup) : Screen(main, R.layout.screen_guide, parent) {

    private val cats: ListView = find(R.id.guide_cats)
    private val grid: EpgGridView = find(R.id.guide_grid)
    private val dChannel: TextView = find(R.id.guide_channel)
    private val dTitle: TextView = find(R.id.guide_title)
    private val dTime: TextView = find(R.id.guide_time)
    private val dDesc: TextView = find(R.id.guide_desc)

    private val catAdapter = TextListAdapter(main)
    private var catIds: List<String> = emptyList()
    private var currentCat: String? = null
    private val catDebounce = Debouncer(300)

    init {
        TvList.setup(cats)
        cats.adapter = catAdapter
        TvList.onSelected(cats) { pos ->
            val id = catIds.getOrNull(pos) ?: return@onSelected
            if (id != currentCat) catDebounce.submit { showCategory(id) }
        }
        cats.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            catIds.getOrNull(pos)?.let { catDebounce.cancel(); showCategory(it); grid.requestFocus() }
        }
        cats.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                catDebounce.cancel()
                catIds.getOrNull(cats.selectedItemPosition)?.let { if (it != currentCat) showCategory(it) }
                grid.requestFocus(); true
            } else false
        }
        grid.onFocusChanged = { ch, p -> showDetail(ch, p) }
        grid.onClick = { ch, p -> open(ch, p) }
        grid.onLongClick = { ch ->
            val fav = main.prefs.toggleFavorite(ch.id)
            Dialogs.message(main, ch.name, if (fav) "Ajoutée aux favoris" else "Retirée des favoris")
        }
    }

    override fun onShow() {
        if (catIds.isEmpty()) buildCategories()
        grid.jumpToNow()
    }

    override fun focusDefault() { grid.requestFocus() }

    override fun onBack(): Boolean {
        if (grid.hasFocus()) { cats.requestFocus(); return true }
        return false
    }

    private fun buildCategories() {
        val ids = ArrayList<String>()
        val rows = ArrayList<TextListAdapter.Row>()
        if (main.prefs.favorites().isNotEmpty()) { ids += Repo.CAT_FAV; rows += TextListAdapter.Row("★  Favoris") }
        ids += Repo.CAT_ALL; rows += TextListAdapter.Row("Toutes")
        Repo.liveCategories.forEach { ids += it.id; rows += TextListAdapter.Row(it.name) }
        catIds = ids
        catAdapter.items = rows
        val start = main.prefs.lastCategoryId?.takeIf { it in ids } ?: Repo.CAT_ALL
        showCategory(start)
    }

    private fun showCategory(id: String) {
        currentCat = id
        TvList.activate(cats, catIds.indexOf(id))
        grid.channels = Repo.channelsIn(id)
        val last = main.prefs.lastChannelId
        if (last >= 0) grid.selectChannel(last)
    }

    private fun showDetail(ch: Channel, p: Program?) {
        dChannel.text = "${ch.num}  ${ch.name}"
        if (p == null) {
            dTitle.text = "Pas d'information de programme"
            dTime.text = ""
            dDesc.text = ""
            return
        }
        dTitle.text = p.title
        val now = System.currentTimeMillis()
        val state = when {
            p.isNow(now) -> "En ce moment  ·  OK pour regarder"
            p.end < now && p.hasArchive && ch.archive -> "Replay disponible  ·  OK pour revoir"
            p.end < now -> "Déjà diffusé"
            else -> "À venir"
        }
        dTime.text = "${Fmt.dayLabel(p.start)}  ${Fmt.range(p.start, p.end)}    $state"
        dDesc.text = p.description
    }

    private fun open(ch: Channel, p: Program?) {
        val now = System.currentTimeMillis()
        val list = Repo.channelsIn(currentCat ?: Repo.CAT_ALL)
        when {
            p == null || p.isNow(now) -> main.openLive(ch, list, currentCat ?: Repo.CAT_ALL)
            p.end < now && p.hasArchive && ch.archive -> main.openMedia(
                listOf(
                    PlayerActivity.Item(
                        title = p.title,
                        subtitle = "${ch.name}  ·  ${Fmt.dayLabel(p.start)} ${Fmt.range(p.start, p.end)}",
                        url = Repo.api.replayUrl(ch.id, p, Repo.serverTz),
                        image = ch.logo,
                        resumeKey = null,
                        expectedMs = p.end - p.start
                    )
                )
            )
            p.end < now -> dTime.text = "Cette émission n'est pas disponible en replay"
            else -> dTime.text = "${Fmt.dayLabel(p.start)}  ${Fmt.range(p.start, p.end)}    Pas encore diffusé"
        }
    }
}
