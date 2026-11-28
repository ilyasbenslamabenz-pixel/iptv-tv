package ch.ilyas.iptvtv.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import ch.ilyas.iptvtv.core.Async

/**
 * Garde la lecture en vie :
 * - réessaie automatiquement après une erreur, avec des délais croissants ;
 * - attend plus longtemps quand le serveur refuse (limite d'écrans) pour ne pas faire bloquer le compte ;
 * - recolle au direct quand le flux a trop de retard ;
 * - relance tout de suite quand le réseau revient.
 *
 * Le compteur d'essais n'est remis à zéro qu'après [STABLE_MS] de lecture continue,
 * pour éviter une boucle infinie sur un flux qui démarre puis coupe aussitôt.
 */
class Reconnector(
    context: Context,
    private val player: ExoPlayer,
    private val onStatus: (reconnecting: Boolean, message: String?) -> Unit,
    private val reload: (attempt: Int) -> Unit
) : Player.Listener {

    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var attempt = 0
    private var maxAttempts = MAX_ATTEMPTS
    private var behindLive = 0
    private var pending: Runnable? = null
    private var released = false
    private var inError = false

    private val stable = Runnable {
        attempt = 0
        behindLive = 0
        maxAttempts = MAX_ATTEMPTS
    }

    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Async.main.post { if (inError && !released) retryNow() }
        }
    }

    init {
        player.addListener(this)
        try {
            val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            cm.registerNetworkCallback(req, netCallback)
        } catch (e: Exception) { /* sans importance */ }
    }

    /** À appeler quand on change volontairement de flux (zapping). */
    fun resetAttempts() {
        cancelPending()
        Async.main.removeCallbacks(stable)
        attempt = 0
        behindLive = 0
        maxAttempts = MAX_ATTEMPTS
        inError = false
        onStatus(false, null)
    }

    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_READY) {
            if (inError) onStatus(false, null)
            inError = false
            Async.main.removeCallbacks(stable)
            Async.main.postDelayed(stable, STABLE_MS)
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        if (released) return
        inError = true
        Async.main.removeCallbacks(stable)
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && behindLive < 3) {
            // Trop de retard sur le direct : on revient au bord du direct.
            behindLive++
            player.seekToDefaultPosition()
            player.prepare()
            return
        }
        val refused = httpCode(error)?.let { PlayerFactory.isRefusal(it) } ?: false
        if (refused) maxAttempts = minOf(maxAttempts, 3)
        attempt++
        if (attempt > maxAttempts) {
            onStatus(false, message(error))
            return
        }
        // Serveur qui refuse (souvent : limite d'écrans atteinte) : on laisse le temps
        // à l'ancienne connexion de se fermer avant de redemander.
        val delay = if (refused) REFUSED_DELAYS[(attempt - 1).coerceAtMost(REFUSED_DELAYS.size - 1)]
        else DELAYS[(attempt - 1).coerceAtMost(DELAYS.size - 1)]
        onStatus(true, "Reconnexion… ($attempt/$maxAttempts)")
        schedule(delay)
    }

    /** Le flux s'est arrêté "proprement" alors qu'il ne devait pas (coupure côté serveur). */
    fun onUnexpectedEnd() {
        if (released) return
        inError = true
        Async.main.removeCallbacks(stable)
        attempt++
        if (attempt > maxAttempts) {
            onStatus(false, "Le flux s'est interrompu.\nOK pour réessayer")
            return
        }
        onStatus(true, "Reconnexion… ($attempt/$maxAttempts)")
        schedule(DELAYS[(attempt - 1).coerceAtMost(DELAYS.size - 1)])
    }

    private fun schedule(delay: Long) {
        cancelPending()
        val r = Runnable { pending = null; if (!released) reload(attempt) }
        pending = r
        Async.main.postDelayed(r, delay)
    }

    /** Relance manuelle (OK sur l'écran d'erreur) ou retour du réseau. */
    fun retryNow() {
        if (released) return
        if (attempt > maxAttempts) { attempt = 1; maxAttempts = MAX_ATTEMPTS }
        onStatus(true, "Reconnexion…")
        schedule(800)
    }

    val hasFailed get() = attempt > maxAttempts

    private fun cancelPending() {
        pending?.let { Async.main.removeCallbacks(it) }
        pending = null
    }

    fun release() {
        released = true
        cancelPending()
        Async.main.removeCallbacks(stable)
        player.removeListener(this)
        try { cm.unregisterNetworkCallback(netCallback) } catch (e: Exception) { }
    }

    private fun httpCode(e: PlaybackException): Int? {
        var c: Throwable? = e.cause
        while (c != null) {
            if (c is HttpDataSource.InvalidResponseCodeException) return c.responseCode
            c = c.cause
        }
        return null
    }

    private fun message(e: PlaybackException): String {
        val code = httpCode(e)
        val text = when {
            code == 401 || code == 403 || code == 458 || code == 509 ->
                "Le serveur refuse la lecture (code $code).\nUn autre écran utilise peut-être déjà ton abonnement."
            code == 404 -> "Ce contenu n'est plus disponible sur le serveur."
            code != null -> "Le serveur a renvoyé une erreur ($code)."
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "Connexion impossible. Vérifie Internet sur la TV."
            e.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
                "Format vidéo non pris en charge par cette TV."
            else -> "Lecture impossible (${e.errorCodeName})."
        }
        return "$text\nOK pour réessayer"
    }

    companion object {
        const val MAX_ATTEMPTS = 6
        private const val STABLE_MS = 15_000L
        private val DELAYS = longArrayOf(800, 2_000, 4_000, 6_000, 9_000, 12_000)
        private val REFUSED_DELAYS = longArrayOf(6_000, 10_000, 15_000)
    }
}
