package ch.ilyas.iptvtv.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import ch.ilyas.iptvtv.R

/**
 * Réglages communs des listes pilotées à la télécommande :
 * barre blanche sur l'élément sélectionné uniquement quand la liste a le focus,
 * élément "actif" (catégorie choisie) en gris quand le focus est ailleurs.
 */
object TvList {
    fun setup(list: AbsListView) {
        list.setSelector(R.drawable.list_selector)
        list.isVerticalScrollBarEnabled = false
        list.isFocusable = true
        if (list is ListView) {
            list.itemsCanFocus = false
            list.divider = null
            list.dividerHeight = 0
            list.choiceMode = AbsListView.CHOICE_MODE_SINGLE
        }
        val previous = list.onFocusChangeListener
        list.setOnFocusChangeListener { v, has ->
            val lv = v as AbsListView
            if (!has) {
                // Évite un texte noir sur fond transparent quand le focus part.
                for (i in 0 until lv.childCount) lv.getChildAt(i).isSelected = false
            } else {
                lv.requestLayout()
            }
            previous?.onFocusChange(v, has)
        }
    }

    /** Marque [position] comme élément actif et le rend visible. */
    fun activate(list: AbsListView, position: Int) {
        if (position < 0) return
        list.setItemChecked(position, true)
        list.setSelection(position)
    }

    fun onSelected(list: AdapterView<*>, action: (Int) -> Unit) {
        list.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = action(position)
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }
}

/** Liste de textes simple (catégories, jours, saisons…), avec un sous-texte optionnel. */
class TextListAdapter(private val context: Context) : BaseAdapter() {
    data class Row(val title: String, val subtitle: String? = null, val enabled: Boolean = true, val tag: Any? = null)

    var items: List<Row> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun hasStableIds() = false
    override fun isEnabled(position: Int) = items.getOrNull(position)?.enabled ?: false
    override fun areAllItemsEnabled() = false

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_text_row, parent, false)
        val row = items[position]
        val title = v.findViewById<TextView>(R.id.row_title)
        val sub = v.findViewById<TextView>(R.id.row_subtitle)
        title.text = row.title
        title.alpha = if (row.enabled) 1f else 0.45f
        if (row.subtitle.isNullOrBlank()) sub.visibility = View.GONE else {
            sub.visibility = View.VISIBLE
            sub.text = row.subtitle
        }
        return v
    }
}
