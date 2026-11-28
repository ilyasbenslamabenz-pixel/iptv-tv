package ch.ilyas.iptvtv.ui

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup

/** Un onglet de l'écran principal (Accueil, Direct, Guide…). */
abstract class Screen(protected val main: MainActivity, layout: Int, parent: ViewGroup) {

    val root: View = LayoutInflater.from(main).inflate(layout, parent, false)

    /** true tant que l'onglet est affiché (sert à ignorer les réponses réseau tardives). */
    var visible = false
        private set

    fun show() { visible = true; onShow() }
    fun hide() { visible = false; onHide() }

    protected open fun onShow() {}
    protected open fun onHide() {}

    /** Donne le focus au premier élément utile. */
    abstract fun focusDefault()

    /** Touche Retour : true si l'onglet l'a gérée (ex. revenir à la colonne de gauche). */
    open fun onBack(): Boolean = false

    open fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = false

    /** Retour sur l'app après le plein écran. */
    open fun onResume() {}

    protected fun <T : View> find(id: Int): T = root.findViewById(id)
}
