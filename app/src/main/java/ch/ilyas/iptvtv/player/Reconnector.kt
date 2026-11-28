package ch.ilyas.iptvtv.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import ch.ilyas.iptvtv.core.Async

/**
 * Garde la lecture en vie :
 * - réessaie automatiquement après une erreur, avec des délais croissants ;
 * - recolle au direct quand le flux a trop de retard ;
 * - relance tout de suite quand le réseau revient.
 *
 * [reload] reçoit le numéro d'essai (1, 2, 3…) et doit recharger le flux
 * (éventuellement dans un autre format).
 */
class Reconnector(
    context: Context,
    private val player: ExoPlayer,
    private val onStatus: (reconnecting: Boolean, message: String?) -> Unit,
    private val reload: (attempt: Int) -> Unit
) : Player.Listener {

    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var attempt = 0
    private var pending: Runnable? = null
    private var released = false
    private var inError = false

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
        attempt = 0
        inError = false
        onStatus(false, null)
    }

    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_READY) {
            // Lecture repartie : on remet le compteur à zéro.
            if (inError || attempt > 0) onStatus(false, null)
            attempt = 0
            inError = false
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        if (released) return
        inError = true
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            // Trop de retard sur le direct : on revient au bord du direct sans compter d'essai.
            player.seekToDefaultPosition()
            player.prepare()
            return
        }
        attempt++
        if (attempt > MAX_ATTEMPTS) {
            onStatus(false, message(error))
            return
        }
        val delay = DELAYS[(attempt - 1).coerceAtMost(DELAYS.size - 1)]
        onStatus(true, "Reconnexion… ($attempt/$MAX_ATTEMPTS)")
        schedule(delay)
    }

    private fun schedule(delay: Long) {
        cancelPending()
        val r = Runnable { pending = null; if (!released) reload(attempt) }
        pending = r
        Async.main.postDelayed(r, delay)
    }

    /** Relance manuelle (bouton OK sur l'écran d'erreur) ou retour du réseau. */
    fun retryNow() {
        if (released) return
        if (attempt > MAX_ATTEMPTS) attempt = 1
        onStatus(true, "Reconnexion…")
        schedule(300)
    }

    val hasFailed get() = attempt > MAX_ATTEMPTS

    private fun cancelPending() {
        pending?.let { Async.main.removeCallbacks(it) }
        pending = null
    }

    fun release() {
        released = true
        cancelPending()
        player.removeListener(this)
        try { cm.unregisterNetworkCallback(netCallback) } catch (e: Exception) { }
    }

    private fun message(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            "Le serveur refuse la lecture. Vérifie ton abonnement ou le nombre d'écrans connectés."
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Connexion impossible. Vérifie Internet sur la TV."
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
            "Format vidéo non pris en charge par cette TV."
        else -> "Lecture impossible (${e.errorCodeName})."
    } + "\nOK pour réessayer"

    companion object {
        const val MAX_ATTEMPTS = 6
        private val DELAYS = longArrayOf(500, 1_500, 3_000, 5_000, 8_000, 12_000)
    }
}
