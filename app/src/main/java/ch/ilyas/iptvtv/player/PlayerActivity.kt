package ch.ilyas.iptvtv.player

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Async
import ch.ilyas.iptvtv.core.Channel
import ch.ilyas.iptvtv.core.Fmt
import ch.ilyas.iptvtv.core.Images
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Program
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.ui.ChannelRowAdapter
import ch.ilyas.iptvtv.ui.Dialogs
import ch.ilyas.iptvtv.ui.TvList
import java.util.Locale

/** Lecteur plein écran : direct (avec zapping), films, épisodes et replay. */
class PlayerActivity : Activity() {

    /** Élément à lire pour films / épisodes / replay. */
    data class Item(
        val title: String,
        val subtitle: String,
        val url: String,
        val image: String?,
        val resumeKey: String?,
        /** Durée attendue (replay) : sert à repérer une coupure quand le flux ne donne pas sa durée. */
        val expectedMs: Long = 0
    )

    private lateinit var prefs: Prefs
    private lateinit var playerView: PlayerView
    private lateinit var spinner: ProgressBar
    private lateinit var status: TextView
    private lateinit var infoBar: View
    private lateinit var infoLogo: ImageView
    private lateinit var infoTitle: TextView
    private lateinit var infoBadge: TextView
    private lateinit var infoSub: TextView
    private lateinit var infoProgress: ProgressBar
    private lateinit var infoStart: TextView
    private lateinit var infoEnd: TextView
    private lateinit var infoNext: TextView
    private lateinit var infoClock: TextView
    private lateinit var zapPanel: LinearLayout
    private lateinit var zapList: ListView
    private lateinit var zapTitle: TextView
    private lateinit var numberBox: TextView
    private lateinit var hint: TextView

    private var player: ExoPlayer? = null
    private var reconnector: Reconnector? = null

    private var live = false
    private var channel: Channel? = null
    private var liveExt = "m3u8"

    private var queueIndex = 0
    private var item: Item? = null
    private var startPosition = 0L

    private var pendingSeek = -1L
    private var resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    private var numberBuffer = ""
    private var nowNext: List<Program> = emptyList()
    private var started = false
    private var swallowOkUp = false
    private lateinit var nextPanel: View
    private lateinit var nextTitle: TextView
    private lateinit var nextCountdown: TextView
    private lateinit var infoNextBtn: TextView
    /** Panneau de fin masqué par Retour : on laisse finir le générique (la suite démarre quand même à la fin). */
    private var nextDismissed = false
    /** Bouton "Épisode suivant" de la barre sélectionné (avec Bas). */
    private var nextBtnSelected = false
    /** Moment où l'épisode suivant démarre tout seul (compte à rebours du panneau). */
    private var autoNextAt = 0L
    private var extendTried = false
    private val tuneDebounce = Runnable { applyTune() }

    private val hideInfo = Runnable { infoBar.visibility = View.GONE; selectNextButton(false) }
    private val hideHint = Runnable { hint.visibility = View.GONE }
    private val commitSeek = Runnable { applyPendingSeek() }
    private val commitNumber = Runnable { zapToNumber() }
    private val ticker = object : Runnable {
        override fun run() {
            if (infoBar.visibility == View.VISIBLE) updateProgress()
            if (!live) updateNextPanel()
            Async.main.postDelayed(this, 500)
        }
    }
    private val saver = object : Runnable {
        override fun run() {
            saveResume()
            Async.main.postDelayed(this, 10_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)
        prefs = Prefs.get(this)
        bindViews()

        live = intent.getStringExtra(EXTRA_KIND) == KIND_LIVE
        if (live) {
            channel = Repo.channel(intent.getIntExtra(EXTRA_CHANNEL, -1))
            if (channel == null) { finish(); return }
            liveExt = Repo.preferredLiveExt()
            setupZapList()
        } else {
            queueIndex = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, (queue.size - 1).coerceAtLeast(0))
            item = queue.getOrNull(queueIndex)
            if (item == null) { finish(); return }
        }
    }

    private fun bindViews() {
        playerView = findViewById(R.id.player_view)
        spinner = findViewById(R.id.spinner)
        status = findViewById(R.id.status_text)
        infoBar = findViewById(R.id.info_bar)
        infoLogo = findViewById(R.id.info_logo)
        infoTitle = findViewById(R.id.info_title)
        infoBadge = findViewById(R.id.info_badge)
        infoSub = findViewById(R.id.info_sub)
        infoProgress = findViewById(R.id.info_progress)
        infoStart = findViewById(R.id.info_start)
        infoEnd = findViewById(R.id.info_end)
        infoNext = findViewById(R.id.info_next)
        infoClock = findViewById(R.id.info_clock)
        zapPanel = findViewById(R.id.zap_panel)
        zapList = findViewById(R.id.zap_list)
        zapTitle = findViewById(R.id.zap_title)
        numberBox = findViewById(R.id.number_box)
        hint = findViewById(R.id.hint_text)
        nextPanel = findViewById(R.id.next_panel)
        nextTitle = findViewById(R.id.next_title)
        nextCountdown = findViewById(R.id.next_countdown)
        infoNextBtn = findViewById(R.id.info_next_btn)
        playerView.useController = false
        playerView.setKeepContentOnPlayerReset(true)
        playerView.isFocusable = false
    }

    override fun onStart() {
        super.onStart()
        if (channel == null && item == null) return
        started = true
        createPlayer()
        if (live) tune(channel!!, fromZap = false) else playItem(resume = true)
        Async.main.post(ticker)
        if (!live) Async.main.postDelayed(saver, 10_000)
    }

    override fun onPause() {
        super.onPause()
        // En quittant, on coupe tout de suite : l'écran précédent peut relancer un aperçu,
        // et beaucoup d'abonnements n'autorisent qu'une connexion à la fois.
        if (isFinishing) stopPlayback()
    }

    override fun onStop() {
        super.onStop()
        stopPlayback()
    }

    override fun onDestroy() {
        listOf(hideInfo, hideHint, commitSeek, commitNumber, tuneDebounce, ticker, saver).forEach { Async.main.removeCallbacks(it) }
        super.onDestroy()
    }

    private fun stopPlayback() {
        if (!started) return
        started = false
        if (!live) {
            saveResume()
            startPosition = player?.currentPosition ?: startPosition
        }
        Async.main.removeCallbacks(ticker)
        Async.main.removeCallbacks(saver)
        releasePlayer()
    }

    private fun createPlayer() {
        val p = PlayerFactory.create(this, if (live) PlayerFactory.Mode.LIVE else PlayerFactory.Mode.VOD)
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                spinner.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (state == Player.STATE_READY) status.visibility = View.GONE
                if (state == Player.STATE_ENDED) {
                    if (live) reconnector?.onUnexpectedEnd() // le serveur a coupé le direct
                    else if (endedTooEarly()) reconnector?.onUnexpectedEnd()
                    else onEnded()
                }
            }
        })
        playerView.player = p
        playerView.resizeMode = resizeMode
        player = p
        reconnector = Reconnector(this, p, ::onReconnectStatus) { attempt -> reload(attempt) }
    }

    private fun releasePlayer() {
        reconnector?.release()
        reconnector = null
        playerView.player = null
        player?.release()
        player = null
    }

    private fun onReconnectStatus(reconnecting: Boolean, message: String?) {
        if (message == null) {
            status.visibility = View.GONE
            return
        }
        status.text = message
        status.visibility = View.VISIBLE
        spinner.visibility = if (reconnecting) View.VISIBLE else View.GONE
    }

    /** Rechargement après erreur. En direct, on alterne HLS / TS une fois sur deux. */
    private fun reload(attempt: Int) {
        val p = player ?: return
        if (live) {
            val ch = channel ?: return
            if (attempt % 2 == 0 && prefs.liveFormat == "auto") liveExt = if (liveExt == "m3u8") "ts" else "m3u8"
            p.setMediaItem(PlayerFactory.item(Repo.api.liveUrl(ch.id, liveExt), live = true))
            p.prepare()
            p.play()
        } else {
            val it = item ?: return
            val pos = p.currentPosition.takeIf { pos -> pos > 0 } ?: startPosition
            p.setMediaItem(PlayerFactory.item(it.url, live = false), pos)
            p.prepare()
            p.play()
        }
    }

    // ---------------- Direct ----------------

    /**
     * Change de chaîne. En zappant vite (haut/bas maintenu), l'affichage suit tout de suite
     * mais le flux n'est ouvert qu'une fois la chaîne choisie : évite une rafale de connexions.
     */
    private fun tune(ch: Channel, fromZap: Boolean) {
        channel = ch
        prefs.lastChannelId = ch.id
        prefs.pushRecentChannel(ch.id)
        Async.main.removeCallbacks(tuneDebounce)
        if (fromZap) Async.main.postDelayed(tuneDebounce, 450) else applyTune()
        nowNext = Repo.cachedNowNext(ch.id) ?: emptyList()
        showLiveInfo()
        Repo.nowNext(ch.id) { list ->
            if (channel?.id == ch.id) { nowNext = list; if (infoBar.visibility == View.VISIBLE) showLiveInfo(keep = true) }
        }
        if (fromZap) zapList.setSelection(zapItems().indexOfFirst { it.id == ch.id }.coerceAtLeast(0))
    }

    private fun applyTune() {
        val ch = channel ?: return
        val p = player ?: return
        reconnector?.resetAttempts()
        p.setMediaItem(PlayerFactory.item(Repo.api.liveUrl(ch.id, liveExt), live = true))
        p.prepare()
        p.play()
    }

    private fun zapItems(): List<Channel> = (zapList.adapter as? ChannelRowAdapter)?.items ?: Repo.zapList

    private fun zap(delta: Int) {
        val list = zapItems().ifEmpty { Repo.channels }
        if (list.isEmpty()) return
        val idx = list.indexOfFirst { it.id == channel?.id }
        val next = list[((if (idx < 0) 0 else idx) + delta + list.size) % list.size]
        tune(next, fromZap = true)
    }

    private fun zapToNumber() {
        val n = numberBuffer.toIntOrNull()
        numberBuffer = ""
        numberBox.visibility = View.GONE
        if (n == null) return
        val target = Repo.channels.firstOrNull { it.num == n }
        if (target != null) tune(target, fromZap = true) else showHint("Aucune chaîne n° $n")
    }

    private fun showLiveInfo(keep: Boolean = false) {
        val ch = channel ?: return
        infoTitle.text = String.format(Locale.FRANCE, "%d  %s", ch.num, ch.name)
        infoBadge.visibility = View.VISIBLE
        infoBadge.text = "DIRECT"
        Images.load(infoLogo, ch.logo, dp(160))
        infoLogo.visibility = View.VISIBLE
        val now = nowNext.firstOrNull { it.isNow() }
        val next = nowNext.firstOrNull { now != null && it.start >= now.end }
        if (now != null) {
            infoSub.text = now.title
            infoStart.text = Fmt.time(now.start)
            infoEnd.text = Fmt.time(now.end)
            infoProgress.visibility = View.VISIBLE
        } else {
            infoSub.text = "Pas d'information de programme"
            infoStart.text = ""; infoEnd.text = ""
            infoProgress.visibility = View.INVISIBLE
        }
        infoNext.text = next?.let { "Ensuite  ${Fmt.time(it.start)}  ${it.title}" } ?: ""
        infoNext.visibility = if (next != null) View.VISIBLE else View.GONE
        showInfoBar(if (keep) 0 else 5_000)
    }

    private fun setupZapList() {
        TvList.setup(zapList)
        val adapter = ChannelRowAdapter(this, compact = true)
        adapter.items = Repo.zapList.ifEmpty { Repo.channels }
        zapList.adapter = adapter
        zapList.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            adapter.items.getOrNull(pos)?.let { tune(it, fromZap = false) }
            closeZapPanel()
        }
        zapTitle.text = Repo.categoryName(intent.getStringExtra(EXTRA_CATEGORY) ?: Repo.CAT_ALL)
    }

    private fun openZapPanel() {
        zapPanel.visibility = View.VISIBLE
        val idx = zapItems().indexOfFirst { it.id == channel?.id }
        zapList.setSelection(idx.coerceAtLeast(0))
        zapList.requestFocus()
        infoBar.visibility = View.GONE
    }

    private fun closeZapPanel() {
        zapPanel.visibility = View.GONE
        playerView.requestFocus()
    }

    // ---------------- Films / épisodes / replay ----------------

    private fun playItem(resume: Boolean) {
        val it = item ?: return
        val p = player ?: return
        reconnector?.resetAttempts()
        if (resume && startPosition == 0L && it.resumeKey != null) {
            startPosition = prefs.resumePosition(it.resumeKey)
            if (startPosition > 0) showHint("Reprise à ${Fmt.duration(startPosition)}")
        }
        p.setMediaItem(PlayerFactory.item(it.url, live = false), startPosition)
        p.prepare()
        p.play()
        infoTitle.text = it.title
        infoSub.text = it.subtitle
        infoBadge.visibility = View.GONE
        if (it.image != null) { infoLogo.visibility = View.VISIBLE; Images.load(infoLogo, it.image, dp(160)) }
        else infoLogo.visibility = View.GONE
        val next = queue.getOrNull(queueIndex + 1)
        infoNext.text = next?.let { n -> "À suivre  ${n.title}" } ?: ""
        infoNext.visibility = if (next != null) View.VISIBLE else View.GONE
        infoProgress.visibility = View.VISIBLE
        nextDismissed = false; autoNextAt = 0L; nextPanel.visibility = View.GONE
        selectNextButton(false)
        updateNextButton()
        maybeExtendQueue()
        showInfoBar(5_000)
    }

    // ---------------- Épisode suivant ----------------

    private fun nextItem(): Item? = queue.getOrNull(queueIndex + 1)

    private fun updateNextButton() {
        val next = nextItem()
        infoNextBtn.visibility = if (next != null && !live) View.VISIBLE else View.GONE
        infoNext.text = next?.let { n -> "À suivre  ${n.title}  ·  ${n.subtitle}" } ?: ""
        infoNext.visibility = if (next != null) View.VISIBLE else View.GONE
    }

    private fun selectNextButton(selected: Boolean) {
        nextBtnSelected = selected && nextItem() != null
        infoNextBtn.isSelected = nextBtnSelected
    }

    /**
     * Sur les 40 dernières secondes (générique), affiche "Épisode suivant" avec un compte à rebours
     * de 10 s, puis lance la suite tout seul : pas besoin d'appuyer sur OK.
     */
    private fun updateNextPanel() {
        val p = player ?: return
        val next = nextItem()
        val dur = p.duration
        if (next == null || nextDismissed || dur == C.TIME_UNSET || dur < 5 * 60_000L || !p.isPlaying && autoNextAt == 0L) {
            if (next == null || nextDismissed) { nextPanel.visibility = View.GONE; autoNextAt = 0L }
            return
        }
        if (!p.isPlaying && autoNextAt != 0L) autoNextAt += 500 // en pause : le compte à rebours s'arrête
        val remaining = dur - p.currentPosition
        if (remaining > 40_000) {
            if (nextPanel.visibility == View.VISIBLE) { nextPanel.visibility = View.GONE; autoNextAt = 0L }
            return
        }
        val now = System.currentTimeMillis()
        if (autoNextAt == 0L) autoNextAt = now + minOf(10_000L, remaining)
        nextTitle.text = "${next.title}\n${next.subtitle}"
        val left = ((autoNextAt - now + 999) / 1000).coerceAtLeast(0)
        nextCountdown.text = "Lecture dans $left s"
        nextPanel.visibility = View.VISIBLE
        if (now >= autoNextAt && p.isPlaying) playNext(auto = true)
    }

    /** Passe à l'épisode suivant (bouton, panneau, touche "suivant" ou fin d'épisode). */
    private fun playNext(auto: Boolean = false) {
        val next = nextItem() ?: return
        val it = item
        // L'épisode quitté compte comme vu s'il était presque fini.
        val p = player
        if (it?.resumeKey != null && p != null) {
            val dur = p.duration
            val nearEnd = dur != C.TIME_UNSET && dur > 0 && dur - p.currentPosition < 3 * 60_000L
            if (nearEnd) prefs.saveResume(Prefs.Resume(it.resumeKey, it.title, it.image, it.url, Long.MAX_VALUE / 2, 1, System.currentTimeMillis()))
            else saveResume()
        }
        queueIndex++
        item = next
        startPosition = 0
        showHint(if (auto) "Épisode suivant" else "Épisode suivant : ${next.subtitle.ifBlank { next.title }}")
        playItem(resume = true)
    }

    /**
     * Épisode lancé seul (depuis l'accueil, "En cours" ou la recherche) : on retrouve la série
     * et on ajoute les épisodes suivants à la file.
     */
    private fun maybeExtendQueue() {
        if (extendTried) return
        val it = item ?: return
        val key = it.resumeKey ?: return
        if (!key.startsWith("episode:") || nextItem() != null) return
        extendTried = true
        val epId = key.removePrefix("episode:")
        val ref = prefs.seriesOfEpisode(epId) ?: return
        Async.run({ !isFinishing }, { Repo.api.seriesInfo(ref.id) }) { r ->
            r.onSuccess { info ->
                val all = info.seasons.values.flatten()
                val idx = all.indexOfFirst { e -> e.id == epId }
                if (idx < 0) return@onSuccess
                val more = EpisodeQueue.items(ref.name, ref.image, all.drop(idx + 1).take(50))
                if (more.isNotEmpty() && queueIndex == queue.size - 1) {
                    queue = queue + more
                    updateNextButton()
                }
            }
        }
    }

    /** Fin "propre" du flux mais bien avant la fin réelle : c'est une coupure, on reprend. */
    private fun endedTooEarly(): Boolean {
        val p = player ?: return false
        // Flux sans retour en arrière possible : relancer repartirait de zéro, on considère la fin.
        if (!p.isCurrentMediaItemSeekable) return false
        val pos = p.currentPosition
        val dur = p.duration
        if (dur != C.TIME_UNSET && dur > 0) return pos < dur - 30_000
        val expected = item?.expectedMs ?: 0
        return expected > 0 && pos < expected - 90_000
    }

    private fun onEnded() {
        val it = item
        if (it?.resumeKey != null) {
            prefs.saveResume(Prefs.Resume(it.resumeKey, it.title, it.image, it.url, Long.MAX_VALUE / 2, 1, System.currentTimeMillis()))
        }
        if (nextItem() == null) { finish(); return }
        playNext(auto = true)
    }

    private fun saveResume() {
        val it = item ?: return
        val key = it.resumeKey ?: return
        val p = player ?: return
        val dur = p.duration
        if (dur == C.TIME_UNSET || dur <= 0) return
        prefs.saveResume(Prefs.Resume(key, it.title, it.image, it.url, p.currentPosition, dur, System.currentTimeMillis()))
    }

    private fun seekBy(deltaMs: Long) {
        val p = player ?: return
        if (!p.isCurrentMediaItemSeekable) return
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val base = if (pendingSeek >= 0) pendingSeek else p.currentPosition
        pendingSeek = (base + deltaMs).coerceIn(0, (dur - 2_000).coerceAtLeast(0))
        showInfoBar(4_000)
        updateProgress()
        Async.main.removeCallbacks(commitSeek)
        Async.main.postDelayed(commitSeek, 650)
    }

    private fun applyPendingSeek() {
        if (pendingSeek >= 0) player?.seekTo(pendingSeek)
        pendingSeek = -1
    }

    // ---------------- Barre d'infos ----------------

    private fun showInfoBar(autoHideMs: Long) {
        infoBar.visibility = View.VISIBLE
        updateProgress()
        Async.main.removeCallbacks(hideInfo)
        if (autoHideMs > 0) Async.main.postDelayed(hideInfo, autoHideMs)
    }

    private fun updateProgress() {
        infoClock.text = Fmt.time(System.currentTimeMillis())
        if (live) {
            val now = nowNext.firstOrNull { it.isNow() } ?: return
            infoProgress.max = 1000
            infoProgress.progress = (now.progress() * 1000).toInt()
            return
        }
        val p = player ?: return
        val dur = p.duration
        if (dur == C.TIME_UNSET || dur <= 0) {
            infoStart.text = ""; infoEnd.text = ""
            return
        }
        val pos = if (pendingSeek >= 0) pendingSeek else p.currentPosition
        infoProgress.max = 1000
        infoProgress.progress = (pos * 1000 / dur).toInt()
        infoProgress.secondaryProgress = (p.bufferedPosition * 1000 / dur).toInt()
        infoStart.text = Fmt.duration(pos)
        infoEnd.text = "-" + Fmt.duration(dur - pos)
    }

    private fun showHint(text: String) {
        hint.text = text
        hint.visibility = View.VISIBLE
        Async.main.removeCallbacks(hideHint)
        Async.main.postDelayed(hideHint, 2_500)
    }

    // ---------------- Options (appui long sur OK) ----------------

    private fun showOptions() {
        val p = player ?: return
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        labels += "Langue audio"; actions += { chooseTrack(C.TRACK_TYPE_AUDIO) }
        labels += "Sous-titres"; actions += { chooseTrack(C.TRACK_TYPE_TEXT) }
        labels += "Format d'image : " + resizeLabel(); actions += { cycleResize() }
        labels += "Resynchroniser le son"; actions += { resync() }
        if (live) {
            val ch = channel
            if (ch != null) {
                labels += if (prefs.isFavorite(ch.id)) "Retirer des favoris" else "Ajouter aux favoris"
                actions += {
                    val fav = prefs.toggleFavorite(ch.id)
                    showHint(if (fav) "Ajoutée aux favoris" else "Retirée des favoris")
                }
            }
            labels += "Liste des chaînes"; actions += { openZapPanel() }
        } else {
            if (nextItem() != null) { labels += "Épisode suivant"; actions += { playNext() } }
            labels += "Revenir au début"; actions += { player?.seekTo(0) }
        }
        Dialogs.list(this, "Options", labels) { i -> actions[i]() }
    }

    private fun chooseTrack(type: Int) {
        val p = player ?: return
        data class Choice(val label: String, val group: Tracks.Group?, val index: Int)
        val choices = ArrayList<Choice>()
        if (type == C.TRACK_TYPE_TEXT) choices += Choice("Aucun", null, -1)
        p.currentTracks.groups.filter { it.type == type }.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val lang = f.language?.let { code ->
                    Locale(code).getDisplayLanguage(Locale.FRANCE).replaceFirstChar { it.uppercase() }
                }
                val parts = listOfNotNull(f.label, lang).distinct().ifEmpty { listOf("Piste ${choices.size + 1}") }
                val extra = if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 2) " · ${f.channelCount}ch" else ""
                val mark = if (g.isTrackSelected(i)) "✓  " else "     "
                choices += Choice(mark + parts.joinToString(" · ") + extra, g, i)
            }
        }
        if (choices.isEmpty() || (type == C.TRACK_TYPE_TEXT && choices.size == 1)) {
            showHint(if (type == C.TRACK_TYPE_AUDIO) "Une seule langue disponible" else "Pas de sous-titres")
            return
        }
        Dialogs.list(this, if (type == C.TRACK_TYPE_AUDIO) "Langue audio" else "Sous-titres", choices.map { it.label }) { i ->
            val c = choices[i]
            val current = player ?: return@list
            val b = current.trackSelectionParameters.buildUpon()
            if (c.group == null) {
                b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                b.setTrackTypeDisabled(type, false)
                b.setOverrideForType(TrackSelectionOverride(c.group.mediaTrackGroup, c.index))
            }
            current.trackSelectionParameters = b.build()
        }
    }

    /**
     * Recale son et image : relit à la même position (films) ou au bord du direct,
     * ce qui remet les deux flux sur la même horloge si le serveur a envoyé un flux décalé.
     */
    private fun resync() {
        val p = player ?: return
        if (live || !p.isCurrentMediaItemSeekable) {
            if (p.isCurrentMediaItemLive && p.isCurrentMediaItemSeekable) p.seekToDefaultPosition()
            else reload(1) // reconnexion au même format
        } else {
            // Media3 ignore un saut vers la position actuelle : on recule d'une demi-seconde.
            p.seekTo((p.currentPosition - 500).coerceAtLeast(0))
        }
        showHint("Son et image resynchronisés")
    }

    private fun resizeLabel() = when (resizeMode) {
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom"
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Étiré"
        else -> "Original"
    }

    private fun cycleResize() {
        resizeMode = when (resizeMode) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        playerView.resizeMode = resizeMode
        showHint("Format d'image : " + resizeLabel())
    }

    // ---------------- Télécommande ----------------

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (zapPanel.visibility == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { closeZapPanel(); return true }
            return super.onKeyDown(keyCode, event)
        }
        // Écran d'erreur : OK relance.
        if (reconnector?.hasFailed == true && isOk(keyCode)) {
            if (event.repeatCount == 0) reconnector?.retryNow()
            swallowOkUp = true
            return true
        }

        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 && live) {
            numberBuffer = (numberBuffer + (keyCode - KeyEvent.KEYCODE_0)).take(4)
            numberBox.text = numberBuffer
            numberBox.visibility = View.VISIBLE
            Async.main.removeCallbacks(commitNumber)
            Async.main.postDelayed(commitNumber, 1_400)
            return true
        }

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                event.startTracking()
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> { showOptions(); return true }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> if (live) { zap(+1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> if (live) { zap(-1); return true }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (live) { zap(-1) } else { selectNextButton(false); showInfoBar(4_000) }
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (live) { zap(+1) } else {
                    // Bas : sélectionne le bouton "Épisode suivant" de la barre (s'il y a une suite).
                    if (infoBar.visibility == View.VISIBLE && nextItem() != null) { selectNextButton(true); showInfoBar(6_000) }
                    else showInfoBar(4_000)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                selectNextButton(false)
                if (live) { if (event.repeatCount == 0) openZapPanel() } else seekBy(-seekStep(event))
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                selectNextButton(false)
                if (live) showLiveInfo() else seekBy(seekStep(event))
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                togglePause(); return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (live) zap(+1) else if (nextItem() != null) playNext() else seekBy(5 * 60_000)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { if (live) zap(-1) else seekBy(-5 * 60_000); return true }
            KeyEvent.KEYCODE_BACK -> {
                if (nextPanel.visibility == View.VISIBLE) {
                    // Retour : on reste sur le générique, sans enchaîner tout de suite.
                    nextDismissed = true; autoNextAt = 0L; nextPanel.visibility = View.GONE; return true
                }
                if (infoBar.visibility == View.VISIBLE && !live) { infoBar.visibility = View.GONE; selectNextButton(false); return true }
                if (numberBox.visibility == View.VISIBLE) {
                    numberBuffer = ""; numberBox.visibility = View.GONE
                    Async.main.removeCallbacks(commitNumber); return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (isOk(keyCode)) { showOptions(); return true }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (zapPanel.visibility == View.VISIBLE) return super.onKeyUp(keyCode, event)
        if (isOk(keyCode)) {
            if (swallowOkUp) { swallowOkUp = false; return true }
            if (event.isCanceled || event.isLongPress) return true
            if (live) {
                if (infoBar.visibility == View.VISIBLE) infoBar.visibility = View.GONE else showLiveInfo()
            } else if (nextPanel.visibility == View.VISIBLE || (nextBtnSelected && infoBar.visibility == View.VISIBLE)) {
                playNext()
            } else {
                togglePause()
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onBackPressed() {
        if (zapPanel.visibility == View.VISIBLE) { closeZapPanel(); return }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun isOk(keyCode: Int) = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

    private fun seekStep(e: KeyEvent): Long = when {
        e.repeatCount > 20 -> 120_000L
        e.repeatCount > 8 -> 60_000L
        e.repeatCount > 2 -> 30_000L
        else -> 10_000L
    }

    private fun togglePause() {
        val p = player ?: return
        if (live) { showLiveInfo(); return }
        if (p.isPlaying) { p.pause(); showInfoBar(0); showHint("Pause") } else { p.play(); showInfoBar(3_000) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_KIND = "kind"
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_INDEX = "index"
        const val KIND_LIVE = "live"
        const val KIND_MEDIA = "media"

        /** File de lecture pour films / épisodes / replay. */
        @Volatile var queue: List<Item> = emptyList()

        fun startLive(context: Context, channel: Channel, zapList: List<Channel>, categoryId: String) {
            Repo.zapList = zapList
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra(EXTRA_KIND, KIND_LIVE)
                    .putExtra(EXTRA_CHANNEL, channel.id)
                    .putExtra(EXTRA_CATEGORY, categoryId)
            )
        }

        fun startMedia(context: Context, items: List<Item>, index: Int = 0) {
            queue = items
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra(EXTRA_KIND, KIND_MEDIA)
                    .putExtra(EXTRA_INDEX, index)
            )
        }
    }
}
