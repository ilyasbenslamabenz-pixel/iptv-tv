package ch.ilyas.iptvtv.ui

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import ch.ilyas.iptvtv.R
import ch.ilyas.iptvtv.core.dp

/** Boîtes de dialogue au style de l'app (fond noir, angles droits). */
object Dialogs {

    fun list(activity: Activity, title: String, labels: List<String>, onPick: (Int) -> Unit) {
        if (activity.isFinishing) return
        val dialog = AlertDialog.Builder(activity, R.style.NoaDialog)
            .setTitle(title)
            .setItems(labels.toTypedArray()) { d, which -> d.dismiss(); onPick(which) }
            .create()
        dialog.show()
    }

    fun message(activity: Activity, title: String, text: String) {
        if (activity.isFinishing) return
        AlertDialog.Builder(activity, R.style.NoaDialog)
            .setTitle(title)
            .setMessage(text)
            .setPositiveButton("OK", null)
            .show()
    }

    fun confirm(activity: Activity, title: String, text: String, ok: String, onOk: () -> Unit) {
        if (activity.isFinishing) return
        AlertDialog.Builder(activity, R.style.NoaDialog)
            .setTitle(title)
            .setMessage(text)
            .setPositiveButton(ok) { _, _ -> onOk() }
            .setNegativeButton("Annuler", null)
            .show()
    }

    /** Saisie de l'adresse du serveur, de l'identifiant et du mot de passe. */
    fun credentials(
        activity: Activity, url: String, user: String, pass: String,
        onSave: (String, String, String) -> Unit
    ) {
        if (activity.isFinishing) return
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = activity.dp(24)
            setPadding(pad, activity.dp(8), pad, 0)
        }
        fun field(label: String, value: String, type: Int): EditText {
            val tv = LayoutInflater.from(activity).inflate(R.layout.dialog_label, box, false) as TextView
            tv.text = label
            box.addView(tv)
            val e = EditText(activity).apply {
                setText(value)
                inputType = type
                setSingleLine(true)
                setTextColor(0xFFF2F2F2.toInt())
                setBackgroundResource(R.drawable.field_bg)
                val p = activity.dp(12)
                setPadding(p, p, p, p)
            }
            box.addView(e)
            return e
        }
        val eUrl = field("Adresse du serveur", url, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val eUser = field("Identifiant", user, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val ePass = field("Mot de passe", pass, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        AlertDialog.Builder(activity, R.style.NoaDialog)
            .setTitle("Identifiants IPTV")
            .setView(box)
            .setPositiveButton("Enregistrer") { _, _ ->
                onSave(eUrl.text.toString(), eUser.text.toString(), ePass.text.toString())
            }
            .setNegativeButton("Annuler", null)
            .show()
        eUrl.visibility = View.VISIBLE
    }
}
