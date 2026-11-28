package ch.ilyas.iptvtv.ui

import ch.ilyas.iptvtv.BuildConfig
import ch.ilyas.iptvtv.core.Async
import ch.ilyas.iptvtv.core.Images
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Repo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Menu Réglages. */
object Settings {

    fun open(main: MainActivity) {
        val p = Prefs.get(main)
        val formatLabel = when (p.liveFormat) { "m3u8" -> "HLS"; "ts" -> "TS"; else -> "Automatique" }
        val labels = listOf(
            if (ch.ilyas.iptvtv.core.Updater.available != null) "★  Mettre à jour Noa TV (nouvelle version ${ch.ilyas.iptvtv.core.Updater.available?.name})"
            else "Mettre à jour Noa TV (version ${BuildConfig.VERSION_NAME})",
            "Mon abonnement",
            "Format du direct : $formatLabel",
            "Aperçu vidéo en fond : " + if (p.previewEnabled) "activé" else "désactivé",
            "Synchro matérielle son/image : " + if (p.hardwareSync) "activée" else "désactivée",
            "Actualiser les chaînes",
            "Vider le cache des images",
            "Identifiants IPTV",
            "À propos"
        )
        Dialogs.list(main, "Réglages", labels) { i ->
            when (i - 1) {
                -1 -> ch.ilyas.iptvtv.core.Updater.run(main)
                0 -> account(main)
                1 -> Dialogs.list(main, "Format du direct", listOf("Automatique (conseillé)", "HLS (m3u8)", "TS")) { f ->
                    p.liveFormat = when (f) { 1 -> "m3u8"; 2 -> "ts"; else -> "auto" }
                }
                2 -> {
                    p.previewEnabled = !p.previewEnabled
                    if (!p.previewEnabled) main.preview.stop()
                }
                3 -> {
                    p.hardwareSync = !p.hardwareSync
                    Dialogs.message(
                        main, "Synchro son/image",
                        if (p.hardwareSync) "Activée. Si l'image reste noire ou saccade sur ta TV, désactive-la."
                        else "Désactivée (mode standard, compatible avec toutes les TV)."
                    )
                }
                4 -> Dialogs.confirm(main, "Actualiser", "Recharger la liste des chaînes depuis le serveur ?", "Actualiser") {
                    main.restartApp()
                }
                5 -> {
                    Images.clearMemory()
                    Async.images.execute { java.io.File(main.cacheDir, "img").listFiles()?.forEach { it.delete() } }
                    Dialogs.message(main, "Cache", "Le cache des images a été vidé.")
                }
                6 -> Dialogs.credentials(main, p.serverUrl, p.username, p.password) { url, user, pass ->
                    p.serverUrl = url; p.username = user; p.password = pass
                    main.restartApp()
                }
                7 -> Dialogs.message(
                    main, "À propos",
                    "Noa TV ${BuildConfig.VERSION_NAME}\nLecteur IPTV privé pour ${BuildConfig.OWNER_NAME}.\n" +
                        "Appui long sur OK : options (langue, sous-titres, favoris)."
                )
            }
        }
    }

    private fun account(main: MainActivity) {
        val a = Repo.account
        if (a == null) {
            Dialogs.message(main, "Mon abonnement", "Informations indisponibles (hors ligne).")
            return
        }
        val exp = a.expires?.let { SimpleDateFormat("d MMMM yyyy", Locale.FRANCE).format(Date(it)) } ?: "illimitée"
        Dialogs.message(
            main, "Mon abonnement",
            "Statut : ${a.status.ifBlank { "actif" }}\nExpiration : $exp\n" +
                "Écrans simultanés : ${a.maxConnections}\nChaînes : ${Repo.channels.size}"
        )
    }
}
