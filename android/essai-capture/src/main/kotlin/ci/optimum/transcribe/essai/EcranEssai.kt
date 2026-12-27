package ci.optimum.transcribe.essai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import ci.optimum.transcribe.noyau.Session
import kotlin.concurrent.thread

/** Écran technique du lot 0. L'interface définitive (Compose, 15 écrans) appartient au lot 1. */
class EcranEssai : Activity() {
    private var service: ServiceCapture? = null
    private val h = Handler(Looper.getMainLooper())
    private lateinit var texte: TextView
    private lateinit var go: Button
    private lateinit var pause: Button
    private lateinit var choix: RadioGroup
    private lateinit var envoyer: Button
    @Volatile private var copie = false
    private var info = ""
    private val sources = listOf("Caméra (stéréo probable)" to MediaRecorder.AudioSource.CAMCORDER, "Micro standard" to MediaRecorder.AudioSource.MIC,
        "Sans traitement" to MediaRecorder.AudioSource.UNPROCESSED)
    private val lien = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) { service = (b as ServiceCapture.Lien).service }
        override fun onServiceDisconnected(n: ComponentName?) { service = null }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val d = resources.displayMetrics.density; val m = (20 * d).toInt()
        fun <T : View> T.dans(p: LinearLayout): T { p.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = m / 2 }); return this }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(m, m, m, m); fitsSystemWindows = true }
        texte = TextView(this).apply { textSize = 18f }.dans(col)
        choix = RadioGroup(this).dans(col)
        sources.forEachIndexed { i, s -> choix.addView(RadioButton(this).apply { id = i + 1; text = s.first; minHeight = (48 * d).toInt() }) }
        choix.check(1)
        go = Button(this).apply { minHeight = (56 * d).toInt(); setOnClickListener { basculer() } }.dans(col)
        pause = Button(this).apply { minHeight = (56 * d).toInt(); setOnClickListener { ordre(ServiceCapture.PAUSE) } }.dans(col)
        envoyer = Button(this).apply { minHeight = (56 * d).toInt(); text = "Envoyer le dernier essai"; setOnClickListener { partager() } }.dans(col)
        setContentView(ScrollView(this).apply { addView(col) })
        bindService(Intent(this, ServiceCapture::class.java), lien, BIND_AUTO_CREATE)
    }

    override fun onDestroy() { h.removeCallbacksAndMessages(null); unbindService(lien); super.onDestroy() }
    override fun onResume() { super.onResume(); rafraichir() }
    override fun onPause() { h.removeCallbacksAndMessages(null); super.onPause() }

    private fun ordre(a: String) { startService(Intent(this, ServiceCapture::class.java).setAction(a)) }

    private fun basculer() {
        if (service?.etat?.actif == true) return ordre(ServiceCapture.ARRETER)
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms += "android.permission.POST_NOTIFICATIONS"
        if (checkSelfPermission(perms[0]) != PackageManager.PERMISSION_GRANTED) return requestPermissions(perms.toTypedArray(), 1)
        AlertDialog.Builder(this).setTitle("Avant d'enregistrer").setMessage("Les personnes présentes sont informées et d'accord.")
            .setNegativeButton("Annuler", null).setPositiveButton("Oui, enregistrer") { _, _ ->
                startForegroundService(Intent(this, ServiceCapture::class.java).setAction(ServiceCapture.DEMARRER)
                    .putExtra(ServiceCapture.SOURCE, sources[choix.checkedRadioButtonId - 1].second))
            }.show()
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED) basculer() else texte.text = "Micro refusé. Autorisez-le dans les réglages Android de l'application."
    }

    private fun partager() {
        val essai = Envoi.dernier(this) ?: run { info = "Aucun essai à envoyer."; return }
        copie = true; info = "Préparation du fichier…"
        thread(name = "envoi") {
            val res = runCatching { Envoi.copier(applicationContext, essai) }
            runOnUiThread {
                copie = false
                res.onSuccess { uri ->
                    info = "Copié dans Téléchargements, dossier OPTI Essai."
                    if (!isFinishing) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip")
                        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Envoyer l'essai"))
                }.onFailure { info = "Envoi impossible : ${it.message}" }
            }
        }
    }

    private fun rafraichir() {
        val e = service?.etat ?: ServiceCapture.Etat()
        val t = e.tempsMs / 1000
        texte.text = buildString {
            append("%02d:%02d:%02d\n".format(t / 3600, t / 60 % 60, t % 60)); append(e.message)
            if (e.coupe) append("\nMICRO COUPÉ PAR ANDROID (appel ou autre application)")
            e.niveau?.let { n ->
                append("\n${e.canaux} canal(aux), ${e.taux} Hz, ${e.route}\n")
                append(n.rmsDb.zip(listOf("G", "D")).joinToString("   ") { (v, c) -> "$c %.0f dB".format(v) }); append("\n${n.verdict.texte}")
            }
            if (!e.actif) recuperables().let { if (it > 0) append("\n$it enregistrement(s) interrompu(s) récupéré(s).") }
            if (info.isNotEmpty() && !e.actif) append("\n$info")
        }
        go.text = if (e.actif) "Arrêter" else "Enregistrer"; pause.text = if (e.pause) "Reprendre" else "Pause"; pause.isEnabled = e.actif; envoyer.isEnabled = !e.actif && !copie; choix.visibility = if (e.actif) View.GONE else View.VISIBLE
        h.postDelayed(::rafraichir, 500)
    }

    private var recup = -1
    /** Au premier affichage hors capture : répare les fragments laissés par un arrêt brutal. */
    private fun recuperables(): Int {
        if (recup < 0 && service != null) recup = ServiceCapture.racine(this).listFiles().orEmpty().count { dir ->
            val n = Session.recuperer(dir)
            val orphelin = dir.listFiles().orEmpty().let { l -> l.any { it.name.startsWith("frag-") } && l.none { it.name.startsWith("capture") } }
            if (orphelin) runCatching { Session.assembler(dir) }
            n > 0 || orphelin
        }
        return maxOf(0, recup)
    }
}
