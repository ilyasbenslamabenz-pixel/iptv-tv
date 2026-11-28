package ch.ilyas.iptvtv.core

import android.content.Context
import android.view.View
import android.view.animation.DecelerateInterpolator
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density
fun View.dp(v: Int): Int = context.dp(v)

@Suppress("DEPRECATION")
fun Context.getColorCompat(id: Int): Int =
    if (android.os.Build.VERSION.SDK_INT >= 23) getColor(id) else resources.getColor(id)

private val focusInterpolator = DecelerateInterpolator()

/** Léger agrandissement à la sélection (télécommande). */
fun View.scaleOnFocus(scale: Float = 1.06f) {
    val previous = onFocusChangeListener
    setOnFocusChangeListener { v, has ->
        val s = if (has) scale else 1f
        v.animate().scaleX(s).scaleY(s).setDuration(140).setInterpolator(focusInterpolator).start()
        if (has) v.elevation = v.dp(6).toFloat() else v.elevation = 0f
        previous?.onFocusChange(v, has)
    }
}

object Fmt {
    private val fr = Locale.FRANCE
    private val hm = SimpleDateFormat("HH:mm", fr)
    private val dayLong = SimpleDateFormat("EEEE d MMMM", fr)
    private val dayShort = SimpleDateFormat("EEE d", fr)

    fun time(ms: Long): String = synchronized(hm) { hm.format(Date(ms)) }

    fun range(start: Long, end: Long) = "${time(start)} – ${time(end)}"

    fun today(): String = synchronized(dayLong) { dayLong.format(Date()) }.replaceFirstChar { it.uppercase() }

    /** "Aujourd'hui", "Hier" ou "lun. 24". */
    fun dayLabel(ms: Long): String {
        val d = Calendar.getInstance().apply { timeInMillis = ms }
        val now = Calendar.getInstance()
        val diff = daysBetween(d, now)
        return when (diff) {
            0 -> "Aujourd'hui"
            1 -> "Hier"
            -1 -> "Demain"
            else -> synchronized(dayShort) { dayShort.format(Date(ms)) }.replaceFirstChar { it.uppercase() }
        }
    }

    private fun daysBetween(a: Calendar, b: Calendar): Int {
        fun midnight(c: Calendar) = (c.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return Math.round((midnight(b) - midnight(a)) / 86_400_000.0).toInt()
    }

    /** Durée "1:02:03" ou "12:34". */
    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(fr, "%d:%02d:%02d", h, m, s) else String.format(fr, "%d:%02d", m, s)
    }

    /** "Bonjour" ou "Bonsoir" n'est pas demandé : on garde toujours "Bonjour". */
    fun greeting(): String = "Bonjour"
}
