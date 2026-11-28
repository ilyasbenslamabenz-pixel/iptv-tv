package ch.ilyas.iptvtv.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.TextView
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.Async
import ch.ilyas.iptvtv.core.Channel
import ch.ilyas.iptvtv.core.Debouncer
import ch.ilyas.iptvtv.core.Fmt
import ch.ilyas.iptvtv.core.Images
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Repo
import ch.ilyas.iptvtv.player.PlayerActivity

/** Écran principal : barre d'onglets en haut + contenu de l'onglet choisi. */
class MainActivity : Activity() {

    enum class Tab { HOME, LIVE, GUIDE, REPLAY, MOVIES, SERIES, SEARCH }

    lateinit var preview: Preview
        private set

    private lateinit var content: FrameLayout
    private lateinit var nav: View
    private lateinit var clock: TextView
    private lateinit var tabViews: Map<Tab, TextView>
    private val screens = HashMap<Tab, Screen>()
    private var current: Tab? = null
    private val switcher = Debouncer(260)
    private var resumed = false

    private val clockTick = object : Runnable {
        override fun run() {
            clock.text = Fmt.time(System.currentTimeMillis())
            Async.main.postDelayed(this, 20_000)
        }
    }

    private val focusWatcher = ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
        val newTab = tabOf(new) ?: return@OnGlobalFocusChangeListener
        if (tabOf(old) != null || old?.id == R.id.nav_settings) {
            // Déplacement entre onglets : on change d'écran quand la sélection s'arrête.
            switcher.submit { select(newTab) }
        } else if (newTab != current) {
            // On remonte du contenu vers la barre : on se place sur l'onglet actif.
            Async.main.post { tabViews[current]?.requestFocus() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Repo.isReady) {
            // L'app a été relancée par le système : on repasse par le chargement.
            startActivity(Intent(this, SplashActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)
        preview = Preview(this)
        content = findViewById(R.id.main_content)
        nav = findViewById(R.id.main_nav)
        clock = findViewById(R.id.nav_clock)
        tabViews = mapOf(
            Tab.HOME to findViewById(R.id.nav_home),
            Tab.LIVE to findViewById(R.id.nav_live),
            Tab.GUIDE to findViewById(R.id.nav_guide),
            Tab.REPLAY to findViewById(R.id.nav_replay),
            Tab.MOVIES to findViewById(R.id.nav_movies),
            Tab.SERIES to findViewById(R.id.nav_series),
            Tab.SEARCH to findViewById(R.id.nav_search)
        )
        tabViews.forEach { (tab, v) ->
            v.setOnClickListener { switcher.cancel(); select(tab); screens[tab]?.focusDefault() }
            v.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    switcher.cancel()
                    if (current != tab) select(tab)
                    screens[tab]?.focusDefault()
                    true
                } else false
            }
        }
        findViewById<View>(R.id.nav_settings).setOnClickListener { Settings.open(this) }
        content.viewTreeObserver.addOnGlobalFocusChangeListener(focusWatcher)

        select(Tab.HOME)
        content.post { screens[Tab.HOME]?.focusDefault() }
        // Prépare la recherche films/séries en arrière-plan (prête quand on ouvre l'onglet).
        Async.main.postDelayed({ if (!isFinishing) Repo.preloadSearch() }, 4_000)
        // Vérifie discrètement s'il existe une nouvelle version.
        Async.main.postDelayed({
            if (isFinishing) return@postDelayed
            ch.ilyas.iptvtv.core.Updater.check { info, _ ->
                if (info != null && !isFinishing) {
                    findViewById<TextView>(R.id.nav_settings).text = "Réglages  •"
                    android.widget.Toast.makeText(this, "Nouvelle version ${info.name} : Réglages → Mettre à jour", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }, 8_000)
    }

    private fun tabOf(v: View?): Tab? = if (v == null) null else tabViews.entries.firstOrNull { it.value === v }?.key

    fun select(tab: Tab) {
        if (tab == current) return
        current?.let { screens[it]?.hide() }
        val screen = screens.getOrPut(tab) { create(tab, content) }
        content.removeAllViews()
        content.addView(screen.root)
        current = tab
        tabViews.forEach { (t, v) -> v.isActivated = t == tab }
        // L'accueil passe sous la barre (plein écran), les autres onglets en dessous.
        nav.setBackgroundResource(if (tab == Tab.HOME) R.drawable.scrim_top else R.color.bg)
        screen.show()
    }

    private fun create(tab: Tab, parent: ViewGroup): Screen = when (tab) {
        Tab.HOME -> HomeScreen(this, parent)
        Tab.LIVE -> LiveScreen(this, parent)
        Tab.GUIDE -> GuideScreen(this, parent)
        Tab.REPLAY -> ReplayScreen(this, parent)
        Tab.MOVIES -> VodScreen(this, parent, VodScreen.Kind.MOVIES)
        Tab.SERIES -> VodScreen(this, parent, VodScreen.Kind.SERIES)
        Tab.SEARCH -> SearchScreen(this, parent)
    }

    // ---------- Recherche vocale ----------

    fun startVoiceSearch() {
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Quel film, série ou chaîne ?")
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_VOICE)
        } catch (e: Exception) {
            Dialogs.message(this, "Dictée", "La dictée vocale n'est pas disponible sur cette TV. Utilise le clavier.")
        }
    }

    @Deprecated("API Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_VOICE || resultCode != RESULT_OK) return
        val text = data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        switcher.cancel()
        select(Tab.SEARCH)
        (screens[Tab.SEARCH] as? SearchScreen)?.setQuery(text)
    }

    companion object {
        private const val REQ_VOICE = 41
    }

    fun focusNav() {
        tabViews[current]?.requestFocus()
    }

    // ---------- Ouverture du lecteur (toujours couper l'aperçu avant : une seule connexion) ----------

    fun openLive(channel: Channel, list: List<Channel>, categoryId: String) {
        preview.stop()
        PlayerActivity.startLive(this, channel, list, categoryId)
    }

    fun openMedia(items: List<PlayerActivity.Item>, index: Int = 0) {
        preview.stop()
        PlayerActivity.startMedia(this, items, index)
    }

    fun openDetail(kind: VodScreen.Kind, id: Int, title: String, image: String?, ext: String = "") {
        preview.stop()
        startActivity(
            Intent(this, DetailActivity::class.java)
                .putExtra(DetailActivity.EXTRA_KIND, kind.name)
                .putExtra(DetailActivity.EXTRA_ID, id)
                .putExtra(DetailActivity.EXTRA_TITLE, title)
                .putExtra(DetailActivity.EXTRA_IMAGE, image)
                .putExtra(DetailActivity.EXTRA_EXT, ext)
        )
    }

    /** Après un changement d'identifiants : on recharge tout. */
    fun restartApp() {
        preview.stop()
        Repo.reset(this)
        Images.clearMemory()
        startActivity(Intent(this, SplashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    override fun onStart() {
        super.onStart()
        Async.main.post(clockTick)
    }

    override fun onResume() {
        super.onResume()
        if (resumed) current?.let { screens[it]?.onResume() }
        ch.ilyas.iptvtv.core.Updater.resumePendingInstall(this)
        resumed = true
    }

    override fun onStop() {
        super.onStop()
        Async.main.removeCallbacks(clockTick)
        preview.stop()
    }

    override fun onDestroy() {
        if (::content.isInitialized) content.viewTreeObserver.removeOnGlobalFocusChangeListener(focusWatcher)
        switcher.cancel()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Touche "Recherche" de la télécommande : ouvre directement la dictée.
        if (keyCode == KeyEvent.KEYCODE_SEARCH) {
            if (event.repeatCount > 0) return true
            switcher.cancel(); select(Tab.SEARCH); startVoiceSearch(); return true
        }
        val screen = current?.let { screens[it] }
        if (screen != null && !navHasFocus() && screen.onKeyDown(keyCode, event)) return true
        return super.onKeyDown(keyCode, event)
    }

    private fun navHasFocus(): Boolean {
        val f = currentFocus ?: return false
        return tabOf(f) != null || f.id == R.id.nav_settings
    }

    override fun onBackPressed() {
        if (navHasFocus()) {
            if (current != Tab.HOME) {
                switcher.cancel()
                select(Tab.HOME)
                tabViews[Tab.HOME]?.requestFocus()
                return
            }
            @Suppress("DEPRECATION")
            super.onBackPressed()
            return
        }
        val screen = current?.let { screens[it] }
        if (screen?.onBack() == true) return
        focusNav()
    }

    /** Petit raccourci pour les écrans. */
    val prefs: Prefs get() = Prefs.get(this)
}
