package ch.ilyas.iptvtv.ui

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import ch.ilyas.iptvtv.core.Channel
import ch.ilyas.iptvtv.core.Debouncer
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.player.PlayerFactory
import ch.ilyas.iptvtv.player.Reconnector

/**
 * Aperçu vidéo muet partagé (accueil et direct).
 * Un seul lecteur pour toute l'app = une seule connexion au serveur.
 * Le changement de chaîne attend que la sélection se stabilise (évite de
 * multiplier les connexions quand on fait défiler la liste).
 */
class Preview(private val context: Context) {

    private var player: ExoPlayer? = null
    private var reconnector: Reconnector? = null
    private var target: PlayerView? = null
    private var current: Channel? = null
    private var ext = "m3u8"
    private val debounce = Debouncer(700)

    /** Appelé quand l'image apparaît (true) ou disparaît (false). */
    var onVideoVisible: ((Boolean) -> Unit)? = null

    val enabled get() = Prefs.get(context).previewEnabled

    fun attach(view: PlayerView) {
        if (target === view) return
        target?.player = null
        target = view
        view.useController = false
        view.player = player
    }

    fun detach(view: PlayerView) {
        if (target === view) {
            view.player = null
            target = null
        }
    }

    /** Lance l'aperçu de [ch] après une courte attente. */
    fun show(ch: Channel) {
        if (!enabled) return
        if (current?.id == ch.id && player != null) return
        debounce.submit { start(ch) }
    }

    private fun start(ch: Channel) {
        val p = player ?: create()
        current = ch
        ext = Repo.preferredLiveExt()
        reconnector?.resetAttempts()
        onVideoVisible?.invoke(false)
        p.setMediaItem(PlayerFactory.item(Repo.api.liveUrl(ch.id, ext), live = true))
        p.prepare()
        p.play()
    }

    private fun create(): ExoPlayer {
        val p = PlayerFactory.create(context, PlayerFactory.Mode.PREVIEW)
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { onVideoVisible?.invoke(true) }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_IDLE) onVideoVisible?.invoke(false)
                if (state == Player.STATE_ENDED) reconnector?.onUnexpectedEnd() // coupure côté serveur
            }
        })
        reconnector = Reconnector(context, p, { _, _ -> }) reload@{ attempt ->
            val ch = current ?: return@reload
            if (attempt >= 3) { stop(); return@reload } // l'aperçu n'insiste pas
            if (attempt == 2) ext = if (ext == "m3u8") "ts" else "m3u8"
            p.setMediaItem(PlayerFactory.item(Repo.api.liveUrl(ch.id, ext), live = true))
            p.prepare()
        }
        target?.player = p
        player = p
        return p
    }

    /** Coupe l'aperçu et libère la connexion (avant le plein écran, en quittant l'app…). */
    fun stop() {
        debounce.cancel()
        reconnector?.release()
        reconnector = null
        target?.player = null
        player?.release()
        player = null
        current = null
        onVideoVisible?.invoke(false)
    }
}
