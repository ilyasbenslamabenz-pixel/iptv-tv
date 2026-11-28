package ch.ilyas.iptvtv.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Async
import ch.ilyas.iptvtv.core.Channel
import ch.ilyas.iptvtv.core.Images
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.core.dp

/** Ligne de chaîne : numéro, logo, nom, émission en cours, favori. */
class ChannelRowAdapter(private val context: Context, private val compact: Boolean = false) : BaseAdapter() {

    var items: List<Channel> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }

    private val prefs = Prefs.get(context)
    private var favs: Set<Int> = prefs.favorites()
    private val logoPx = context.dp(96)
    private val refresh = Runnable { notifyDataSetChanged() }
    private val asked = HashMap<Int, Long>()

    override fun notifyDataSetChanged() {
        favs = prefs.favorites()
        super.notifyDataSetChanged()
    }

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = items[position].id.toLong()
    override fun hasStableIds() = true

    private class Holder(v: View) {
        val num: TextView = v.findViewById(R.id.ch_num)
        val logo: ImageView = v.findViewById(R.id.ch_logo)
        val name: TextView = v.findViewById(R.id.ch_name)
        val now: TextView = v.findViewById(R.id.ch_now)
        val fav: View = v.findViewById(R.id.ch_fav)
        val replay: View = v.findViewById(R.id.ch_replay)
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_channel_row, parent, false).also {
            it.tag = Holder(it)
        }
        val h = v.tag as Holder
        val ch = items[position]
        h.num.text = ch.num.toString()
        h.name.text = ch.name
        Images.load(h.logo, ch.logo, logoPx)
        h.fav.visibility = if (ch.id in favs) View.VISIBLE else View.GONE
        h.replay.visibility = if (ch.archive) View.VISIBLE else View.GONE
        if (compact) {
            h.now.visibility = View.GONE
        } else {
            h.now.visibility = View.VISIBLE
            val cached = Repo.cachedNowNext(ch.id)
            if (cached != null) {
                h.now.text = cached.firstOrNull { it.isNow() }?.title ?: ""
            } else {
                h.now.text = ""
                val t = System.currentTimeMillis()
                if (t - (asked[ch.id] ?: 0L) > 3 * 60_000L) {
                    asked[ch.id] = t
                    Repo.nowNext(ch.id) { list ->
                        if (list.isEmpty()) return@nowNext
                    // Regroupe les rafraîchissements pour ne pas redessiner à chaque réponse.
                        Async.main.removeCallbacks(refresh)
                        Async.main.postDelayed(refresh, 350)
                    }
                }
            }
        }
        return v
    }
}
