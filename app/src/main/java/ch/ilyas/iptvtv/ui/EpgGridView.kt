package ch.ilyas.iptvtv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Channel
import ch.ilyas.iptvtv.core.Fmt
import ch.ilyas.iptvtv.core.Program
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.core.dpf
import ch.ilyas.iptvtv.core.getColorCompat

/**
 * Grille du guide TV dessinée à la main (rapide, même avec des milliers de chaînes) :
 * chaînes en lignes, temps en colonnes, ligne orange = maintenant.
 * Navigation : gauche/droite = émission précédente/suivante, haut/bas = chaîne.
 */
class EpgGridView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var channels: List<Channel> = emptyList()
        set(v) {
            field = v
            focusRow = focusRow.coerceIn(0, (v.size - 1).coerceAtLeast(0))
            firstRow = 0
            ensureRowVisible()
            invalidate()
            notifyFocus()
        }

    /** Émission (ou créneau vide) sélectionnée a changé. */
    var onFocusChanged: ((Channel, Program?) -> Unit)? = null
    var onClick: ((Channel, Program?) -> Unit)? = null
    var onLongClick: ((Channel) -> Unit)? = null

    private val rowH = context.dpf(54f)
    private val headerH = context.dpf(34f)
    private val chColW = context.dpf(190f)
    private val gap = context.dpf(2f)
    private val pad = context.dpf(12f)
    private val visibleMinutes = 150

    private val halfHour = 30 * 60_000L
    private var windowStart = floorHalfHour(System.currentTimeMillis()) - halfHour
    private var focusRow = 0
    private var firstRow = 0
    private var focusTime = System.currentTimeMillis()
    private val requestedAt = HashMap<Int, Long>()

    private val cText = context.getColorCompat(R.color.text)
    private val cMuted = context.getColorCompat(R.color.text_muted)
    private val cLive = context.getColorCompat(R.color.live)

    private val bgPaint = Paint().apply { isAntiAlias = false }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.dpf(15f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val smallPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.dpf(12f); typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val chPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.dpf(15f); typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val numPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.dpf(12f); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }
    private val linePaint = Paint().apply { strokeWidth = context.dpf(2f) }
    private val textBounds = Rect()

    private val ticker = object : Runnable {
        override fun run() { invalidate(); postDelayed(this, 60_000) }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); postDelayed(ticker, 60_000) }
    override fun onDetachedFromWindow() { removeCallbacks(ticker); super.onDetachedFromWindow() }

    /** Revient à l'heure actuelle. */
    fun jumpToNow() {
        focusTime = System.currentTimeMillis()
        windowStart = floorHalfHour(focusTime) - halfHour
        invalidate()
        notifyFocus()
    }

    fun focusedChannel(): Channel? = channels.getOrNull(focusRow)

    fun selectChannel(id: Int) {
        val i = channels.indexOfFirst { it.id == id }
        if (i >= 0) { focusRow = i; ensureRowVisible(); invalidate(); notifyFocus() }
    }

    // ---------------- Données ----------------

    /** Programmes connus (même un peu anciens) ; déclenche un chargement si besoin, au plus toutes les 5 min. */
    private fun programs(ch: Channel): List<Program>? {
        if (Repo.cachedFull(ch.id) == null) {
            val now = System.currentTimeMillis()
            if (now - (requestedAt[ch.id] ?: 0L) > 5 * 60_000L) {
                requestedAt[ch.id] = now
                Repo.full(ch.id) {
                    // Hors du dessin en cours (la réponse peut arriver tout de suite depuis le cache).
                    post {
                        invalidate()
                        if (focusedChannel()?.id == ch.id) notifyFocus()
                    }
                }
            }
        }
        return Repo.peekFull(ch.id)
    }

    private fun programAt(ch: Channel, time: Long): Program? =
        programs(ch)?.firstOrNull { time >= it.start && time < it.end }

    private fun notifyFocus() {
        val ch = focusedChannel() ?: return
        onFocusChanged?.invoke(ch, programAt(ch, focusTime))
    }

    // ---------------- Géométrie ----------------

    private val pxPerMs: Float get() = (width - chColW) / (visibleMinutes * 60_000f)
    private fun xOf(t: Long): Float = chColW + (t - windowStart) * pxPerMs
    private val windowEnd: Long get() = windowStart + visibleMinutes * 60_000L
    private val visibleRows: Int get() = ((height - headerH) / rowH).toInt().coerceAtLeast(1)

    private fun ensureRowVisible() {
        if (focusRow < firstRow) firstRow = focusRow
        if (focusRow >= firstRow + visibleRows) firstRow = focusRow - visibleRows + 1
        firstRow = firstRow.coerceIn(0, (channels.size - visibleRows).coerceAtLeast(0))
    }

    private fun ensureTimeVisible(p: Program?) {
        val start = p?.start ?: focusTime
        val end = p?.end ?: (focusTime + halfHour)
        if (start < windowStart) windowStart = floorHalfHour(start)
        else if (start >= windowEnd - halfHour || (end > windowEnd && start > windowStart + halfHour)) {
            windowStart = floorHalfHour(start) - halfHour
        }
    }

    private fun floorHalfHour(t: Long): Long {
        // Aligne sur l'heure locale (xx:00 / xx:30).
        val offset = java.util.TimeZone.getDefault().getOffset(t)
        return (t + offset) / halfHour * halfHour - offset
    }

    // ---------------- Dessin ----------------

    override fun onDraw(canvas: Canvas) {
        val now = System.currentTimeMillis()
        val w = width.toFloat()
        bgPaint.color = 0xFF000000.toInt()
        canvas.drawRect(0f, 0f, w, height.toFloat(), bgPaint)

        if (channels.isEmpty()) {
            smallPaint.color = cMuted
            canvas.drawText("Aucune chaîne dans cette catégorie", pad, headerH + rowH, smallPaint)
            return
        }

        // En-tête des heures
        smallPaint.color = cMuted
        var t = windowStart
        while (t < windowEnd) {
            val x = xOf(t)
            canvas.drawText(Fmt.time(t), x + context.dpf(4f), headerH - context.dpf(12f), smallPaint)
            bgPaint.color = 0xFF262626.toInt()
            canvas.drawRect(x, headerH - context.dpf(8f), x + gap / 2, headerH, bgPaint)
            t += halfHour
        }

        val rows = visibleRows
        for (r in 0 until rows + 1) {
            val index = firstRow + r
            val ch = channels.getOrNull(index) ?: break
            val top = headerH + r * rowH
            if (top > height) break
            drawRow(canvas, ch, index == focusRow, top, now)
        }

        // Ligne "maintenant"
        if (now in windowStart until windowEnd) {
            val x = xOf(now)
            linePaint.color = cLive
            canvas.drawLine(x, headerH - context.dpf(6f), x, height.toFloat(), linePaint)
        }
    }

    private fun drawRow(canvas: Canvas, ch: Channel, isFocusRow: Boolean, top: Float, now: Long) {
        val bottom = top + rowH - gap
        val cy = top + rowH / 2

        // Colonne des chaînes
        bgPaint.color = if (isFocusRow) 0xFF1F1F1F.toInt() else 0xFF0E0E0E.toInt()
        canvas.drawRect(0f, top, chColW - gap, bottom, bgPaint)
        numPaint.color = cMuted
        canvas.drawText(ch.num.toString(), pad, cy + context.dpf(4f), numPaint)
        chPaint.color = cText
        val nameX = pad + context.dpf(40f)
        val name = TextUtils.ellipsize(ch.name, chPaint, chColW - nameX - pad, TextUtils.TruncateAt.END)
        canvas.drawText(name, 0, name.length, nameX, cy + context.dpf(5f), chPaint)

        val list = programs(ch)
        canvas.save()
        canvas.clipRect(chColW, top, width.toFloat(), bottom)
        if (list == null || list.isEmpty()) {
            // Pas (encore) de données : créneaux vides de 30 min.
            var t = windowStart
            while (t < windowEnd) {
                val focused = isFocusRow && focusTime >= t && focusTime < t + halfHour
                drawCell(canvas, xOf(t), xOf(t + halfHour), top, bottom,
                    if (list == null) "…" else "Pas de programme", null, focused, past = t + halfHour < now, isNow = false)
                t += halfHour
            }
        } else {
            val focusedProgram = if (isFocusRow) list.firstOrNull { focusTime >= it.start && focusTime < it.end } else null
            for (p in list) {
                if (p.end <= windowStart || p.start >= windowEnd) continue
                val label = if (p.hasArchive && p.end < now) "↺  ${p.title}" else p.title
                drawCell(canvas, xOf(p.start), xOf(p.end), top, bottom, label,
                    Fmt.range(p.start, p.end), p === focusedProgram, past = p.end < now, isNow = p.isNow(now))
            }
            // Créneau vide sélectionné (trou dans le guide)
            if (isFocusRow && focusedProgram == null) {
                val s = floorHalfHour(focusTime)
                drawCell(canvas, xOf(s), xOf(s + halfHour), top, bottom, "Pas de programme", null, true, s < now, false)
            }
        }
        canvas.restore()
    }

    private fun drawCell(
        canvas: Canvas, x1: Float, x2: Float, top: Float, bottom: Float,
        title: String, time: String?, focused: Boolean, past: Boolean, isNow: Boolean
    ) {
        val left = maxOf(x1, chColW)
        val right = x2 - gap
        if (right <= left) return
        val selected = focused && isFocused
        bgPaint.color = when {
            selected -> cText
            focused -> 0xFF3A3A3A.toInt()
            isNow -> 0xFF202020.toInt()
            past -> 0xFF101010.toInt()
            else -> 0xFF171717.toInt()
        }
        canvas.drawRect(left, top, right, bottom, bgPaint)
        val avail = right - left - pad * 2
        if (avail < context.dpf(18f)) return
        titlePaint.color = when {
            selected -> 0xFF000000.toInt()
            past -> cMuted
            else -> cText
        }
        val hasTime = time != null && rowH > context.dpf(46f)
        val ty = if (hasTime) top + context.dpf(23f) else (top + bottom) / 2 + context.dpf(5f)
        val t = TextUtils.ellipsize(title, titlePaint, avail, TextUtils.TruncateAt.END)
        canvas.drawText(t, 0, t.length, left + pad, ty, titlePaint)
        if (hasTime && time != null) {
            smallPaint.color = if (selected) 0xFF444444.toInt() else cMuted
            smallPaint.getTextBounds(time, 0, time.length, textBounds)
            if (textBounds.width() < avail) canvas.drawText(time, left + pad, top + context.dpf(41f), smallPaint)
        }
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    // ---------------- Télécommande ----------------

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val ch = focusedChannel() ?: return super.onKeyDown(keyCode, event)
        val now = System.currentTimeMillis()
        val minTime = now - 7 * 24 * 3600_000L
        val maxTime = now + 3 * 24 * 3600_000L
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val cur = programAt(ch, focusTime)
                val target = (cur?.end ?: (floorHalfHour(focusTime) + halfHour)) + 1
                if (target > maxTime) return true
                val p = programAt(ch, target)
                focusTime = p?.let { it.start + (it.end - it.start) / 2 } ?: target
                ensureTimeVisible(p)
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                val cur = programAt(ch, focusTime)
                val target = (cur?.start ?: floorHalfHour(focusTime)) - 1
                if (target < minTime) return false
                val p = programAt(ch, target)
                focusTime = p?.let { it.start + (it.end - it.start) / 2 } ?: target
                ensureTimeVisible(p)
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (focusRow == 0) return false // vers la barre d'onglets
                focusRow--
                ensureRowVisible()
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (focusRow >= channels.size - 1) return true
                focusRow++
                ensureRowVisible()
            }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                focusRow = (focusRow + visibleRows).coerceAtMost(channels.size - 1); ensureRowVisible()
            }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                focusRow = (focusRow - visibleRows).coerceAtLeast(0); ensureRowVisible()
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                event.startTracking()
                return true
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        invalidate()
        notifyFocus()
        return true
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (isOk(keyCode)) { focusedChannel()?.let { onLongClick?.invoke(it) }; return true }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isOk(keyCode)) {
            if (!event.isCanceled && !event.isLongPress) {
                val ch = focusedChannel()
                if (ch != null) onClick?.invoke(ch, programAt(ch, focusTime))
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun isOk(k: Int) = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER
}
