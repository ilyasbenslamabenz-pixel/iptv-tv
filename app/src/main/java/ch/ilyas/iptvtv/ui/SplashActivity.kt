package ch.ilyas.iptvtv.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import ch.ilyas.iptvtv.BuildConfig
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Async
import ch.ilyas.iptvtv.core.Fmt
import ch.ilyas.iptvtv.core.Net
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Repo

/** Écran d'accueil "Bonjour Noa Wasem" pendant le chargement des chaînes. */
class SplashActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var actions: View
    private var alive = true
    private var shownAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)
        status = findViewById(R.id.splash_status)
        actions = findViewById(R.id.splash_actions)
        findViewById<TextView>(R.id.splash_date).text = Fmt.today() + "  ·  " + Fmt.time(System.currentTimeMillis())
        findViewById<TextView>(R.id.splash_hello).text = Fmt.greeting()
        findViewById<TextView>(R.id.splash_name).text = BuildConfig.OWNER_NAME

        findViewById<View>(R.id.splash_retry).setOnClickListener { load() }
        findViewById<View>(R.id.splash_creds).setOnClickListener { editCredentials() }

        animateIn()
        shownAt = SystemClock.uptimeMillis()
        load()
    }

    private fun animateIn() {
        val ids = intArrayOf(R.id.splash_logo, R.id.splash_date, R.id.splash_hello, R.id.splash_name, R.id.splash_line)
        ids.forEachIndexed { i, id ->
            val v = findViewById<View>(id)
            v.alpha = 0f
            v.translationY = resources.displayMetrics.density * 24
            v.animate().alpha(1f).translationY(0f).setStartDelay(120L + i * 110L).setDuration(650)
                .setInterpolator(DecelerateInterpolator(2f)).start()
        }
    }

    private fun load() {
        actions.visibility = View.GONE
        status.text = "Chargement de tes chaînes…"
        val p = Prefs.get(this)
        if (p.serverUrl.isBlank() || p.username.isBlank()) {
            status.text = "Aucun identifiant IPTV enregistré."
            actions.visibility = View.VISIBLE
            findViewById<View>(R.id.splash_creds).requestFocus()
            return
        }
        Async.run({ alive }, { if (!Repo.isReady) Repo.loadLive() }) { result ->
            result.onSuccess {
                // Laisse le message d'accueil affiché au moins 2,2 s.
                val wait = (2_200 - (SystemClock.uptimeMillis() - shownAt)).coerceAtLeast(0)
                Async.main.postDelayed({ if (alive) openMain() }, wait)
            }.onFailure { e ->
                status.text = when {
                    e is Net.HttpException && (e.code == 401 || e.code == 403) -> "Identifiants refusés par le serveur."
                    e is java.net.UnknownHostException -> "Pas de connexion Internet, ou serveur introuvable."
                    e is java.net.SocketTimeoutException -> "Le serveur ne répond pas."
                    else -> e.message ?: "Erreur de connexion."
                }
                actions.visibility = View.VISIBLE
                findViewById<View>(R.id.splash_retry).requestFocus()
            }
        }
    }

    private fun editCredentials() {
        val p = Prefs.get(this)
        Dialogs.credentials(this, p.serverUrl, p.username, p.password) { url, user, pass ->
            p.serverUrl = url; p.username = user; p.password = pass
            Repo.reset(this)
            load()
        }
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java))
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onDestroy() {
        alive = false
        super.onDestroy()
    }
}
