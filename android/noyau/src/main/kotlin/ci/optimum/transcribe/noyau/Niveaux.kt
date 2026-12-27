package ci.optimum.transcribe.noyau

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

enum class Verdict(val texte: String) {
    MONO("Un seul canal"), SILENCE("Aucun son capté"), CANAL_MUET("Un des deux canaux est muet"),
    STEREO_NON_CONFIRMEE("2 canaux capturés, stéréo non confirmée"), DEUX_CANAUX_DISTINCTS("2 canaux réellement différents")
}

data class Mesure(val rmsDb: List<Double>, val creteDb: List<Double>, val satures: List<Long>, val residuDb: Double?, val verdict: Verdict)

/** Cumule les statistiques G/D sans garder l'audio en mémoire. Mêmes seuils que opti_engine/audio.py. */
class Analyseur(private val channels: Int) {
    private val s2 = DoubleArray(2); private val pic = IntArray(2); private val sat = LongArray(2)
    private var lr = 0.0; private var n = 0L

    fun ajouter(pcm: ShortArray, count: Int) {
        var i = 0
        while (i + channels <= count) {
            for (c in 0 until channels) {
                val v = pcm[i + c].toInt(); s2[c] += (v * v.toDouble())
                val a = abs(v); if (a > pic[c]) pic[c] = a; if (a >= 32735) sat[c]++
            }
            if (channels == 2) lr += pcm[i].toDouble() * pcm[i + 1]
            i += channels; n++
        }
    }

    fun mesure(): Mesure {
        val rms = (0 until channels).map { if (n == 0L) 0.0 else sqrt(s2[it] / n) / 32768 }
        val db = rms.map(::db); val crete = (0 until channels).map { db(pic[it] / 32768.0) }
        val sature = (0 until channels).map { sat[it] }
        fun r(v: Verdict, res: Double? = null) = Mesure(db, crete, sature, res, v)
        if (rms.max() < 3.1623e-4) return r(Verdict.SILENCE)
        if (channels == 1) return r(Verdict.MONO)
        if (rms.min() < 3.1623e-4 || abs(db[0] - db[1]) > 40) return r(Verdict.CANAL_MUET)
        // Énergie de G qu'aucun simple réglage de volume de D n'explique.
        val residu = sqrt(max(0.0, 1 - lr * lr / (s2[0] * s2[1])))
        val res = db(residu)
        return r(if (res < -30) Verdict.STEREO_NON_CONFIRMEE else Verdict.DEUX_CANAUX_DISTINCTS, res)
    }

    fun remettreAZero() { s2.fill(0.0); pic.fill(0); sat.fill(0); lr = 0.0; n = 0 }

    companion object { fun db(v: Double) = 20 * log10(max(v, 1e-9)) }
}
