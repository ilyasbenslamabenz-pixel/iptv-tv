package ch.ilyas.iptvtv.ui

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Debouncer
import ch.ilyas.iptvtv.core.Images
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.core.Repo.SearchItem
import ch.ilyas.iptvtv.core.dp

/** Recherche dans les chaînes, films et séries (clavier de la TV ou dictée vocale). */
class SearchScreen(main: MainActivity, parent: ViewGroup) : Screen(main, R.layout.screen_search, parent) {

    private val input: EditText = find(R.id.search_input)
    private val voice: TextView = find(R.id.search_voice)
    private val status: TextView = find(R.id.search_status)
    private val list: ListView = find(R.id.search_results)
    private val adapter = SearchAdapter(main)
    private val debounce = Debouncer(200)
    private var searchGen = 0
    private var indexState = "idle" // idle, loading, ready, failed

    init {
        TvList.setup(list)
        list.adapter = adapter
        list.isFocusable = false
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { debounce.submit { runSearch() } }
        })
        input.setOnEditorActionListener { _, actionId, event ->
            val enterKey = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || enterKey) {
                debounce.cancel(); runSearch(focusResults = true); hideKeyboard()
                true
            } else false
        }
        input.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN && adapter.hasResults()) {
                hideKeyboard(); list.requestFocus(); list.setSelection(adapter.firstEnabled()); true
            } else false
        }
        voice.setOnClickListener { main.startVoiceSearch() }
        list.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            (adapter.getItem(pos) as? SearchItem)?.let { open(it) }
        }
        // Appui long sur OK : ajouter / retirer des favoris (chaîne, film ou série).
        list.onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, pos, _ ->
            val item = adapter.getItem(pos) as? SearchItem ?: return@OnItemLongClickListener true
            val fav = Favorites.toggle(main, item)
            adapter.notifyDataSetChanged()
            Favorites.toast(main, item.name, fav)
            true
        }
        list.setOnKeyListener { _, keyCode, event ->
            // Haut sur le premier résultat : retour au champ de recherche.
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                list.selectedItemPosition <= adapter.firstEnabled()
            ) { input.requestFocus(); true } else false
        }
    }

    override fun onShow() {
        if (Repo.vodIndex != null) indexState = "ready"
        if (indexState == "idle" || indexState == "failed") loadIndex()
        if (input.text.isNotBlank()) runSearch() else updateStatus()
    }

    override fun focusDefault() {
        if (adapter.hasResults()) list.requestFocus() else input.requestFocus()
    }

    override fun onBack(): Boolean {
        if (list.hasFocus()) { input.requestFocus(); return true }
        return false
    }

    /** Texte reconnu par la dictée vocale. */
    fun setQuery(text: String) {
        input.setText(text)
        input.setSelection(text.length)
        debounce.cancel()
        runSearch(focusResults = true)
    }

    private fun loadIndex() {
        indexState = "loading"
        updateStatus()
        Repo.loadVodIndex { ok ->
            indexState = if (ok) "ready" else "failed"
            if (visible) { updateStatus(); if (input.text.isNotBlank()) runSearch() }
        }
    }

    /** La recherche tourne en arrière-plan : la saisie reste fluide même avec des milliers de titres. */
    private fun runSearch(focusResults: Boolean = false) {
        val q = input.text.toString()
        val gen = ++searchGen
        if (q.isBlank()) { showResults(emptyList(), focusResults); return }
        ch.ilyas.iptvtv.core.Async.run({ gen == searchGen }, { Repo.search(q) }) { r ->
            showResults(r.getOrDefault(emptyList()), focusResults)
        }
    }

    private fun showResults(results: List<SearchItem>, focusResults: Boolean) {
        adapter.setResults(results)
        list.isFocusable = adapter.hasResults()
        list.setSelection(0)
        updateStatus()
        if (focusResults && adapter.hasResults()) { list.requestFocus(); list.setSelection(adapter.firstEnabled()) }
    }

    private fun updateStatus() {
        val q = input.text.toString().trim()
        status.text = when {
            q.isEmpty() && indexState == "loading" -> "Préparation de la recherche dans les films et séries…"
            q.isEmpty() -> "Tape un nom de chaîne, de film ou de série. Ou appuie sur « Dicter »."
            !adapter.hasResults() && indexState == "loading" -> "Aucune chaîne trouvée. Recherche dans les films et séries en cours de préparation…"
            !adapter.hasResults() -> "Aucun résultat pour « $q »."
            indexState == "loading" -> "${adapter.count()} résultats (films et séries encore en préparation…)"
            indexState == "failed" -> "${adapter.count()} résultats (films et séries indisponibles pour le moment)"
            else -> "${adapter.count()} résultats"
        }
    }

    private fun open(item: SearchItem) {
        when (item.kind) {
            SearchItem.Kind.CHANNEL -> {
                val ch = Repo.channel(item.id) ?: return
                main.openLive(ch, Repo.channelsIn(ch.categoryId), ch.categoryId)
            }
            SearchItem.Kind.MOVIE -> main.openDetail(VodScreen.Kind.MOVIES, item.id, item.name, item.image, item.ext)
            SearchItem.Kind.SERIES -> main.openDetail(VodScreen.Kind.SERIES, item.id, item.name, item.image)
        }
    }

    private fun hideKeyboard() {
        val imm = main.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(input.windowToken, 0)
    }
}

/** Résultats groupés : en-têtes « Chaînes », « Films », « Séries » puis les éléments. */
class SearchAdapter(private val context: Context) : BaseAdapter() {
    private var rows: List<Any> = emptyList() // String = en-tête, SearchItem = résultat
    private var total = 0

    fun setResults(items: List<SearchItem>) {
        val out = ArrayList<Any>()
        fun group(kind: SearchItem.Kind, label: String) {
            val g = items.filter { it.kind == kind }
            if (g.isNotEmpty()) { out += "$label  ·  ${g.size}"; out.addAll(g) }
        }
        group(SearchItem.Kind.CHANNEL, "Chaînes")
        group(SearchItem.Kind.MOVIE, "Films")
        group(SearchItem.Kind.SERIES, "Séries")
        rows = out
        total = items.size
        notifyDataSetChanged()
    }

    fun hasResults() = total > 0
    fun count() = total
    fun firstEnabled() = rows.indexOfFirst { it is SearchItem }.coerceAtLeast(0)

    override fun getCount() = rows.size
    override fun getItem(position: Int): Any = rows[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getViewTypeCount() = 2
    override fun getItemViewType(position: Int) = if (rows[position] is String) 0 else 1
    override fun isEnabled(position: Int) = rows.getOrNull(position) is SearchItem
    override fun areAllItemsEnabled() = false

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = rows[position]
        if (row is String) {
            val v = (convertView as? TextView)
                ?: LayoutInflater.from(context).inflate(R.layout.item_search_header, parent, false) as TextView
            v.text = row
            return v
        }
        val item = row as SearchItem
        val v = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_search_row, parent, false)
        val img = v.findViewById<ImageView>(R.id.sr_image)
        v.findViewById<TextView>(R.id.sr_title).text = item.name
        v.findViewById<View>(R.id.sr_fav).visibility = if (Favorites.isFavorite(context, item)) View.VISIBLE else View.GONE
        v.findViewById<TextView>(R.id.sr_subtitle).text = item.subtitle
        val lp = img.layoutParams
        if (item.kind == SearchItem.Kind.CHANNEL) {
            lp.width = context.dp(72); lp.height = context.dp(44)
            img.scaleType = ImageView.ScaleType.FIT_CENTER
        } else {
            lp.width = context.dp(44); lp.height = context.dp(64)
            img.scaleType = ImageView.ScaleType.CENTER_CROP
        }
        img.layoutParams = lp
        Images.load(img, item.image, context.dp(120), if (item.kind == SearchItem.Kind.CHANNEL) 0 else R.drawable.poster_placeholder)
        return v
    }
}
