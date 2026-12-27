package ci.optimum.transcribe.essai

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import ci.optimum.transcribe.noyau.Analyseur
import ci.optimum.transcribe.noyau.Mesure
import ci.optimum.transcribe.noyau.Session
import ci.optimum.transcribe.noyau.WavWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Capture en service de premier plan. Démarre uniquement sur action visible, jamais au démarrage du téléphone. */
class ServiceCapture : Service() {
    data class Etat(
        val actif: Boolean = false, val pause: Boolean = false, val tempsMs: Long = 0, val canaux: Int = 0, val taux: Int = 0,
        val route: String = "", val niveau: Mesure? = null, val message: String = "Prêt", val coupe: Boolean = false,
    )

    inner class Lien : Binder() { val service get() = this@ServiceCapture }

    @Volatile var etat = Etat(); private set
    @Volatile private var continuer = false
    @Volatile private var enPause = false
    private var fil: Thread? = null

    override fun onBind(i: Intent?): IBinder = Lien()

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) {
            DEMARRER -> if (fil?.isAlive != true) demarrer(i.getIntExtra(SOURCE, MediaRecorder.AudioSource.CAMCORDER))
            PAUSE -> enPause = !enPause
            ARRETER -> continuer = false
        }
        return START_NOT_STICKY // pas de reprise silencieuse du micro après un arrêt par le système
    }

    override fun onDestroy() { continuer = false; fil?.join(3000); super.onDestroy() }

    private fun notification(texte: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CANAL, "Enregistrement", NotificationManager.IMPORTANCE_LOW))
        fun action(a: String) = PendingIntent.getService(this, a.hashCode(), Intent(this, ServiceCapture::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CANAL).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Enregistrement en cours")
            .setContentText(texte).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, EcranEssai::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, if (enPause) "Reprendre" else "Pause", action(PAUSE)).build())
            .addAction(Notification.Action.Builder(null, "Arrêter", action(ARRETER)).build()).build()
    }

    private fun demarrer(source: Int) {
        try {
            startForeground(1, notification("Préparation"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) { // autorisation retirée ou démarrage hors écran refusé par Android
            etat = Etat(message = "MIC_PERMISSION_DENIED : ${e.javaClass.simpleName}"); stopSelf(); return
        }
        continuer = true; enPause = false
        fil = thread(name = "capture") { capturer(source) }
    }

    /** 48 kHz stéréo demandé ; repli mono déclaré. Aucun canal n'est dupliqué. */
    @SuppressLint("MissingPermission")
    private fun ouvrir(source: Int): AudioRecord? {
        for (masque in intArrayOf(AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO)) {
            val min = AudioRecord.getMinBufferSize(TAUX, masque, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val r = try { AudioRecord(source, TAUX, masque, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 4, TAUX * 4)) } catch (e: RuntimeException) { continue }
            if (r.state == AudioRecord.STATE_INITIALIZED) return r
            r.release()
        }
        return null
    }

    private fun capturer(source: Int) {
        val veille = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "opti:capture")
        var rec: AudioRecord? = null; var s: Session? = null; var rappel: AudioManager.AudioRecordingCallback? = null
        val am = getSystemService(AudioManager::class.java)
        var motif = "utilisateur"
        try {
            veille.acquire(12 * 3600_000L)
            rec = ouvrir(source) ?: throw IllegalStateException("Micro indisponible")
            val r = rec
            val dossier = File(racine(this), "essai-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()))
            val session = Session(dossier, r.sampleRate, r.channelCount); s = session
            r.startRecording()
            check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Micro occupé par une autre application" }
            session.noter("appareil", "${Build.MANUFACTURER} ${Build.MODEL} android=${Build.VERSION.RELEASE} build=${Build.DISPLAY}")
            session.noter("demande", "source=$source stereo 48000")
            session.noter("micros", runCatching { r.activeMicrophones.joinToString { m -> "${m.description}/${m.location}/${m.position?.x},${m.position?.y},${m.position?.z}/canaux=${m.channelMapping.map { it.first }}" } }.getOrDefault("inconnu"))
            var route = r.routedDevice?.let { "${it.productName} type=${it.type}" } ?: "inconnue"; session.noter("route", route)
            val coupure = AtomicBoolean(false)
            rappel = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                    configs.firstOrNull { it.clientAudioSessionId == r.audioSessionId }?.let { coupure.set(it.isClientSilenced) }
                }
            }
            am.registerAudioRecordingCallback(rappel, null)
            val buf = ShortArray(r.sampleRate / 10 * r.channelCount); val fenetre = Analyseur(r.channelCount)
            var etaitPause = false; var etaitCoupe = false; var tours = 0
            while (continuer) {
                if (enPause != etaitPause) {
                    etaitPause = enPause; session.noter(if (enPause) "pause" else "reprise")
                    if (enPause) r.stop() else r.startRecording() // le micro est réellement libéré pendant la pause
                    getSystemService(NotificationManager::class.java).notify(1, notification(if (enPause) "En pause" else "Enregistre"))
                }
                if (enPause) { etat = etat.copy(actif = true, pause = true, message = "En pause"); Thread.sleep(100); continue }
                val n = r.read(buf, 0, buf.size)
                if (n < 0) { motif = "INTERRUPTED code=$n"; break }
                if (n == 0) continue
                if (!session.ajouter(buf, n)) { motif = "NO_SPACE"; break }
                fenetre.ajouter(buf, n)
                val coupe = coupure.get()
                if (coupe != etaitCoupe) { etaitCoupe = coupe; session.noter(if (coupe) "INTERRUPTED" else "son_retabli", "micro coupé par Android") }
                if (++tours % 5 == 0) {
                    val ici = r.routedDevice?.let { "${it.productName} type=${it.type}" } ?: "inconnue"
                    if (ici != route) { route = ici; session.noter("AUDIO_ROUTE_CHANGED", route) }
                    etat = Etat(true, false, session.tempsMs(), r.channelCount, r.sampleRate, route, fenetre.mesure(),
                        if (r.channelCount == 2) "2 canaux capturés" else "Mono : la stéréo a été refusée par le téléphone", coupe)
                    fenetre.remettreAZero()
                }
            }
        } catch (e: Exception) {
            motif = "${e.javaClass.simpleName}: ${e.message}"
        } finally {
            rappel?.let { runCatching { am.unregisterAudioRecordingCallback(it) } }
            runCatching { rec?.stop() }; rec?.release()
            val bilan = runCatching {
                val x = s ?: return@runCatching "Aucun enregistrement : $motif"
                val m = x.analyse.mesure()
                val wav = x.terminer(motif); x.noter("verdict", "${m.verdict} rms=${m.rmsDb} residu=${m.residuDb} satures=${m.satures}")
                for (debit in intArrayOf(128_000, 256_000)) runCatching { EncodeurAac.convertir(wav, File(wav.parentFile, "capture-${debit / 1000}k.m4a"), debit) }
                    .onFailure { x.noter("AAC_ECHEC", "$debit ${it.message}") }
                File(wav.parentFile, "SHA256.txt").writeText(wav.parentFile!!.listFiles()!!.filter { it.name.startsWith("capture") }.sorted().joinToString("\n") { "${WavWriter.sha256(it)}  ${it.name}" })
                "${m.verdict.texte}. Dossier : ${wav.parentFile!!.name} (arrêt : $motif)"
            }.getOrElse { "Fragments conservés, assemblage à reprendre : ${it.message}" }
            etat = Etat(message = bilan)
            if (veille.isHeld) veille.release()
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        }
    }

    companion object {
        const val DEMARRER = "demarrer"; const val PAUSE = "pause"; const val ARRETER = "arreter"; const val SOURCE = "source"
        private const val CANAL = "capture"; private const val TAUX = 48000
        /** Dossier propre à l'application, lisible par adb. Pour l'essai seulement : l'application finale chiffrera. */
        fun racine(c: android.content.Context) = File(c.getExternalFilesDir(null) ?: c.filesDir, "essais").apply { mkdirs() }
    }
}
