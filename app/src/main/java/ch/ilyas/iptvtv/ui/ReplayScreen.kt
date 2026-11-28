package ch.ilyas.iptvtv.ui

import android.view.KeyEvent
import android.view.View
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
import java.util.Calendar

/** Replay : chaînes avec rattrapage | jours | émissions passées. */
class ReplayScreen(main: MainActivity, parent: ViewGroup) : Screen(main, R.layout.screen_replay, parent) {

    private val chList: ListView = find(R.id.replay_channels)
    private val dayList: ListView = find(R.id.replay_days)
    private val progList: ListView = find(R.id.replay_programs)
    private val empty: TextView = find(R.id.replay_empty)
    private val detail: TextView = find(R.id.replay_detail)

    private val chAdapter = ChannelRowAdapter(main, compact = true)
    private val dayAdapter = TextListAdapter(main)
    private val progAdapter = TextListAdapter(main)

    private var channel: Channel? = null
    private var days: List<Long> = emptyList()        // début de journée (ms)
    private var dayIndex = 0
    private var programs: List<Program> = emptyList() // émissions du jour affiché
    private var allPrograms: List<Program> = emptyList()
    private val chDebounce = Debouncer(350)

    init {
        listOf(chList, dayList, progList).forEach { TvList.setup(it) }
        chList.adapter = chAdapter
        dayList.adapter = dayAdapter
        progList.adapter = progAdapter

        TvList.onSelected(chList) { pos ->
            val ch = chAdapter.items.getOrNull(pos) ?: return@onSelected
            if (ch.id != channel?.id) chDebounce.submit { selectChannel(ch) }
        }
        chList.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            chAdapter.items.getOrNull(pos)?.let { chDebounce.cancel(); if (it.id != channel?.id) selectChannel(it) }
            dayList.requestFocus()
        }
        TvList.onSelected(dayList) { pos -> if (pos != dayIndex) showDay(pos) }
        dayList.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            showDay(pos); if (programs.isNotEmpty()) progList.requestFocus()
        }
        TvList.onSelected(progList) { pos ->
            val p = programs.getOrNull(pos)
            detail.text = p?.description ?: ""
        }
        progList.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            programs.getOrNull(pos)?.let { play(it) }
        }
        // Gauche / droite entre les trois colonnes, toujours sur l'élément mémorisé.
        val keys = View.OnKeyListener { v, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@OnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> when (v) {
                    progList -> { dayList.requestFocus(); dayList.setSelection(dayIndex.coerceAtLeast(0)); true }
                    dayList -> { chList.requestFocus(); true }
                    else -> false
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> when (v) {
                    chList -> {
                        chDebounce.cancel()
                        chAdapter.items.getOrNull(chList.selectedItemPosition)?.let { if (it.id != channel?.id) selectChannel(it) }
                        if (days.isNotEmpty()) { dayList.requestFocus(); dayList.setSelection(dayIndex.coerceAtLeast(0)) }
                        true
                    }
                    dayList -> { if (programs.isNotEmpty()) { progList.requestFocus(); progList.setSelection(0) }; true }
                    else -> true
                }
                else -> false
            }
        }
        chList.setOnKeyListener(keys)
        dayList.setOnKeyListener(keys)
        progList.setOnKeyListener(keys)
    }

    override fun onShow() {
        if (chAdapter.items.isEmpty()) {
            val list = Repo.channels.filter { it.archive }
            chAdapter.items = list
            empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            empty.text = "Aucune chaîne de ton abonnement ne propose le replay."
            list.firstOrNull()?.let { selectChannel(it) }
        }
    }

    override fun focusDefault() {
        if (chAdapter.count > 0) chList.requestFocus()
    }

    override fun onBack(): Boolean = when {
        progList.hasFocus() -> { dayList.requestFocus(); true }
        dayList.hasFocus() -> { chList.requestFocus(); true }
        else -> false
    }

    private fun selectChannel(ch: Channel) {
        channel = ch
        days = emptyList(); allPrograms = emptyList(); programs = emptyList(); dayIndex = -1
        dayList.isFocusable = false
        progList.isFocusable = false
        TvList.activate(chList, chAdapter.items.indexOf(ch))
        dayAdapter.items = listOf(TextListAdapter.Row("Chargement…", enabled = false))
        progAdapter.items = emptyList()
        programs = emptyList()
        Repo.full(ch.id) { list ->
            if (channel?.id != ch.id) return@full
            val now = System.currentTimeMillis()
            allPrograms = list.filter { it.hasArchive && it.end < now }
            buildDays(ch)
        }
    }

    private fun buildDays(ch: Channel) {
        val starts = allPrograms.map { dayStart(it.start) }.distinct().sortedDescending()
        days = starts.take(ch.archiveDays.coerceAtLeast(1) + 1)
        if (days.isEmpty()) {
            dayAdapter.items = listOf(TextListAdapter.Row("Rien à revoir", enabled = false))
            progAdapter.items = emptyList()
            detail.text = "Aucune émission disponible en replay sur cette chaîne pour le moment."
            return
        }
        dayAdapter.items = days.map { d ->
            TextListAdapter.Row(Fmt.dayLabel(d), "${allPrograms.count { dayStart(it.start) == d }} émissions")
        }
        dayIndex = -1
        dayList.isFocusable = true
        showDay(0)
    }

    private fun showDay(index: Int) {
        val d = days.getOrNull(index) ?: return
        dayIndex = index
        TvList.activate(dayList, index)
        // Les plus récentes en haut.
        programs = allPrograms.filter { dayStart(it.start) == d }.sortedByDescending { it.start }
        progAdapter.items = programs.map { p ->
            TextListAdapter.Row("${Fmt.time(p.start)}   ${p.title}", Fmt.duration(p.end - p.start))
        }
        progList.isFocusable = programs.isNotEmpty()
        progList.setSelection(0)
        detail.text = programs.firstOrNull()?.description ?: ""
    }

    private fun play(p: Program) {
        val ch = channel ?: return
        main.openMedia(
            listOf(
                PlayerActivity.Item(
                    title = p.title,
                    subtitle = "${ch.name}  ·  ${Fmt.dayLabel(p.start)} ${Fmt.range(p.start, p.end)}",
                    url = Repo.api.replayUrl(ch.id, p, Repo.serverTz),
                    image = ch.logo,
                    resumeKey = "replay:${ch.id}:${p.start}",
                    expectedMs = p.end - p.start
                )
            )
        )
    }

    private fun dayStart(t: Long): Long = Calendar.getInstance().apply {
        timeInMillis = t
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
