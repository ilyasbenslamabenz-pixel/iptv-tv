package ch.ilyas.iptvtv.ui

import android.content.Context
import android.widget.Toast
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Repo.SearchItem

/** Favoris communs : chaînes, films et séries. */
object Favorites {
    fun movieKey(id: Int) = "fav:movie:$id"
    fun seriesKey(id: Int) = "fav:series:$id"

    fun isFavorite(context: Context, item: SearchItem): Boolean {
        val p = Prefs.get(context)
        return when (item.kind) {
            SearchItem.Kind.CHANNEL -> p.isFavorite(item.id)
            SearchItem.Kind.MOVIE -> p.isVodFavorite(movieKey(item.id))
            SearchItem.Kind.SERIES -> p.isVodFavorite(seriesKey(item.id))
        }
    }

    /** @return true si l'élément est maintenant en favori. */
    fun toggle(context: Context, item: SearchItem): Boolean {
        val p = Prefs.get(context)
        return when (item.kind) {
            SearchItem.Kind.CHANNEL -> p.toggleFavorite(item.id)
            SearchItem.Kind.MOVIE -> p.toggleVodFavorite(Prefs.VodFav(movieKey(item.id), "movie", item.id, item.name, item.image, item.ext))
            SearchItem.Kind.SERIES -> p.toggleVodFavorite(Prefs.VodFav(seriesKey(item.id), "series", item.id, item.name, item.image, ""))
        }
    }

    fun toggleMovie(context: Context, id: Int, title: String, image: String?, ext: String): Boolean =
        Prefs.get(context).toggleVodFavorite(Prefs.VodFav(movieKey(id), "movie", id, title, image, ext))

    fun toggleSeries(context: Context, id: Int, title: String, image: String?): Boolean =
        Prefs.get(context).toggleVodFavorite(Prefs.VodFav(seriesKey(id), "series", id, title, image, ""))

    fun toast(context: Context, name: String, nowFavorite: Boolean) {
        Toast.makeText(context, if (nowFavorite) "★  $name ajouté aux favoris" else "$name retiré des favoris", Toast.LENGTH_SHORT).show()
    }
}
