package ch.ilyas.iptvtv.core

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import ch.ilyas.iptvtv.BuildConfig
import ch.ilyas.iptvtv.R
import org.json.JSONObject
import java.io.File

/**
 * Mise à jour de l'app depuis la page GitHub du projet (version publiée sans aucun identifiant).
 * Vérifie la version, télécharge le nouvel APK puis lance l'installation Android.
 */
object Updater {
    private const val BASE = "https://github.com/ilyasbenslamabenz-pixel/iptv-tv/releases/latest/download/"

    data class Info(val code: Int, val name: String, val notes: String)

    @Volatile var available: Info? = null
        private set
    private var pendingInstall: File? = null

    val currentName: String get() = BuildConfig.VERSION_NAME

    /** Vérifie s'il existe une version plus récente. [done] sur le thread principal (null = pas de mise à jour). */
    fun check(done: (Info?, String?) -> Unit) {
        Async.run({ true }, {
            val o = JSONObject(Net.getString(BASE + "version.json", attempts = 2, timeoutMs = 10_000))
            Info(o.optInt("versionCode"), o.optString("versionName"), o.optString("notes"))
        }) { r ->
            r.onSuccess { info ->
                available = info.takeIf { it.code > BuildConfig.VERSION_CODE }
                done(available, null)
            }.onFailure { e ->
                done(null, if (e is Net.HttpException && e.code == 404) "Aucune mise à jour publiée pour le moment."
                else "Impossible de vérifier les mises à jour (connexion ?).")
            }
        }
    }

    /** Parcours complet : vérifier, proposer, télécharger, installer. */
    fun run(activity: Activity) {
        val wait = AlertDialog.Builder(activity, R.style.NoaDialog).setMessage("Recherche d'une mise à jour…").setCancelable(true).show()
        check { info, error ->
            if (!wait.isShowing || activity.isFinishing) return@check
            wait.dismiss()
            when {
                error != null -> message(activity, "Mise à jour", error)
                info == null -> message(activity, "Mise à jour", "Noa TV est à jour (version $currentName).")
                else -> AlertDialog.Builder(activity, R.style.NoaDialog)
                    .setTitle("Nouvelle version ${info.name}")
                    .setMessage((if (info.notes.isNotBlank()) info.notes + "\n\n" else "") + "Tu as la version $currentName. Installer la mise à jour ?")
                    .setPositiveButton("Mettre à jour") { _, _ -> download(activity, info) }
                    .setNegativeButton("Plus tard", null)
                    .show()
            }
        }
    }

    private fun updatesDir(activity: Activity): File {
        // Android 5–6 : l'installateur lit un fichier public ; à partir de 7, on passe par UpdateProvider.
        val base = if (Build.VERSION.SDK_INT < 24) activity.externalCacheDir ?: activity.cacheDir else activity.cacheDir
        return File(base, "updates").apply { mkdirs() }
    }

    private fun download(activity: Activity, info: Info) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val p = activity.dp(24); setPadding(p, p, p, p)
        }
        val label = TextView(activity).apply { text = "Téléchargement…"; setTextColor(0xFFF2F2F2.toInt()); textSize = 16f }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        box.addView(label); box.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, activity.dp(24)).apply { topMargin = activity.dp(16) })
        box.gravity = Gravity.CENTER_VERTICAL
        val dialog = AlertDialog.Builder(activity, R.style.NoaDialog).setTitle("Noa TV ${info.name}").setView(box).setCancelable(false).show()

        val target = File(updatesDir(activity), "NoaTV.apk")
        Async.io.execute {
            val result = try {
                val tmp = File(target.path + ".part")
                Net.openStream(BASE + "NoaTV.apk", 20_000).use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        var lastShown = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n); total += n
                            if (total - lastShown > 256 * 1024) {
                                lastShown = total
                                val mb = String.format(java.util.Locale.FRANCE, "%.1f", total / 1_048_576.0)
                                Async.main.post { label.text = "Téléchargement… $mb Mo" }
                            }
                        }
                    }
                }
                if (Build.VERSION.SDK_INT < 24) tmp.setReadable(true, false)
                if (!tmp.renameTo(target)) throw IllegalStateException("Fichier inaccessible")
                if (Build.VERSION.SDK_INT < 24) target.setReadable(true, false)
                verify(activity, target)
                null
            } catch (e: Exception) {
                e.message ?: "Téléchargement impossible."
            }
            Async.main.post {
                if (activity.isFinishing) return@post
                dialog.dismiss()
                if (result != null) message(activity, "Mise à jour", result) else install(activity, target)
            }
        }
    }

    /** Vérifie que le fichier est bien Noa TV, plus récent que la version installée. */
    private fun verify(activity: Activity, file: File) {
        val info: PackageInfo = activity.packageManager.getPackageArchiveInfo(file.path, 0)
            ?: throw IllegalStateException("Le fichier téléchargé est abîmé. Réessaie.")
        if (info.packageName != activity.packageName) throw IllegalStateException("Le fichier téléchargé n'est pas Noa TV.")
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
        if (code <= BuildConfig.VERSION_CODE) throw IllegalStateException("Tu as déjà la dernière version.")
    }

    private fun install(activity: Activity, file: File) {
        // Android 8+ : il faut autoriser Noa TV à installer des applications (une seule fois).
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            pendingInstall = file
            AlertDialog.Builder(activity, R.style.NoaDialog)
                .setTitle("Autorisation nécessaire")
                .setMessage("Pour installer la mise à jour, autorise Noa TV à installer des applications (une seule fois), puis reviens avec Retour.")
                .setPositiveButton("Ouvrir le réglage") { _, _ ->
                    try {
                        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                    } catch (e: Exception) {
                        message(activity, "Autorisation", "Ouvre les Paramètres de la TV → Applications → Accès spéciaux → Installer des applications inconnues → Noa TV → Autoriser.")
                    }
                }
                .setNegativeButton("Annuler") { _, _ -> pendingInstall = null }
                .show()
            return
        }
        pendingInstall = null
        val uri = if (Build.VERSION.SDK_INT >= 24) Uri.parse("content://${UpdateProvider.AUTHORITY}/NoaTV.apk") else Uri.fromFile(file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            message(activity, "Mise à jour", "L'installateur Android n'a pas pu s'ouvrir sur cette TV.")
        }
    }

    /** Au retour du réglage d'autorisation : reprendre l'installation. */
    fun resumePendingInstall(activity: Activity) {
        val f = pendingInstall ?: return
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) return
        install(activity, f)
    }

    private fun message(activity: Activity, title: String, text: String) {
        if (activity.isFinishing) return
        AlertDialog.Builder(activity, R.style.NoaDialog).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }
}
