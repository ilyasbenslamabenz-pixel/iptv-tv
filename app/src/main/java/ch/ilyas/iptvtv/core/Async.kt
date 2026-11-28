package ch.ilyas.iptvtv.core

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/** Petits utilitaires de tâches en arrière-plan, sans dépendance externe. */
object Async {
    val main = Handler(Looper.getMainLooper())

    private fun factory(prefix: String) = object : ThreadFactory {
        private val n = AtomicInteger()
        override fun newThread(r: Runnable) = Thread(r, "$prefix-${n.incrementAndGet()}").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    /** Requêtes réseau API (listes, EPG). Limité pour ne pas saturer le serveur. */
    val io: ExecutorService = Executors.newFixedThreadPool(4, factory("io"))

    /** Images (logos, affiches). */
    val images: ExecutorService = Executors.newFixedThreadPool(4, factory("img"))

    fun ui(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    /**
     * Lance [work] en arrière-plan puis [done] sur le thread principal.
     * Si [alive] renvoie false au moment du retour (écran fermé), le résultat est ignoré.
     */
    fun <T> run(
        alive: () -> Boolean = { true },
        work: () -> T,
        done: (Result<T>) -> Unit
    ) {
        io.execute {
            val r = try { Result.success(work()) } catch (t: Throwable) { Result.failure(t) }
            main.post { if (alive()) done(r) }
        }
    }
}

/** Exécute une action une fois que l'utilisateur a arrêté de bouger (anti-rebond). */
class Debouncer(private val delayMs: Long) {
    private var pending: Runnable? = null
    fun submit(action: () -> Unit) {
        pending?.let { Async.main.removeCallbacks(it) }
        val r = Runnable { pending = null; action() }
        pending = r
        Async.main.postDelayed(r, delayMs)
    }
    fun cancel() {
        pending?.let { Async.main.removeCallbacks(it) }
        pending = null
    }
}
