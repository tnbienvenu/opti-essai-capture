package ci.optimum.transcribe.noyau

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Random
import kotlin.math.abs

/** Essais sans dépendance : exécutables par Gradle (tâche « essais ») ou directement avec java. */
private var nb = 0
private fun essai(nom: String, f: (File) -> Unit) {
    val d = Files.createTempDirectory("opti").toFile()
    try { f(d); nb++; println("PASS  $nom") } catch (e: Throwable) { println("FAIL  $nom : $e"); e.printStackTrace(); kotlin.system.exitProcess(1) } finally { d.deleteRecursively() }
}
private fun eq(a: Any?, b: Any?) = check(a == b) { "$a au lieu de $b" }
private val g = Random(1)
private fun bruit(n: Int, f: (Int, Int) -> Pair<Int, Int>) = ShortArray(2 * n).also { for (i in 0 until n) { val (l, r) = f((g.nextGaussian() * 3000).toInt(), (g.nextGaussian() * 3000).toInt()); it[2 * i] = l.toShort(); it[2 * i + 1] = r.toShort() } }
private fun verdict(x: ShortArray) = Analyseur(2).apply { ajouter(x, x.size) }.mesure().verdict
private fun pcm(f: File) = f.readBytes().copyOfRange(44, f.length().toInt())

fun main() {
    essai("stéréo réelle, faux stéréo, canal muet, silence") {
        eq(verdict(bruit(9000) { a, b -> a to b }), Verdict.DEUX_CANAUX_DISTINCTS)
        eq(verdict(bruit(9000) { a, _ -> a to a }), Verdict.STEREO_NON_CONFIRMEE)
        eq(verdict(bruit(9000) { a, _ -> a to a / 2 }), Verdict.STEREO_NON_CONFIRMEE)
        eq(verdict(bruit(9000) { a, _ -> a to 0 }), Verdict.CANAL_MUET)
        eq(verdict(ShortArray(100)), Verdict.SILENCE)
    }
    essai("fragments, assemblage identique au son reçu, durée par trames") { d ->
        val s = Session(d, 1000, 2, 1000, 100); val x = bruit(5500) { a, b -> a to b }
        for (i in 0 until x.size step 700) { val n = minOf(700, x.size - i); s.ajouter(x.copyOfRange(i, i + n), n) }
        eq(s.tempsMs(), 5500L); val f = s.terminer(); val b = pcm(f)
        eq(b.size, x.size * 2); for (i in x.indices) eq(((b[2 * i].toInt() and 255) or (b[2 * i + 1].toInt() shl 8)).toShort(), x[i])
        check(d.listFiles()!!.count { it.name.startsWith("frag-") } >= 5)
    }
    essai("une pause n'ajoute aucune durée") { d ->
        val s = Session(d, 1000, 1); s.ajouter(ShortArray(500), 500); s.noter("pause"); Thread.sleep(300); s.noter("reprise"); s.ajouter(ShortArray(500), 500)
        eq(s.tempsMs(), 1000L); s.terminer(); val j = File(d, "journal.tsv").readLines().map { it.split("\t") }
        eq(j.map { it[2] }, listOf("debut", "pause", "reprise", "fin")); eq(j[1][0], "500"); eq(j[2][0], "500"); check(j[2][1].toLong() - j[1][1].toLong() >= 300)
    }
    essai("arrêt brutal : fragment réparé, octets orphelins retirés") { d ->
        val s = Session(d, 1000, 2, 1000, 100); s.ajouter(ShortArray(5000), 5000); s.ajouter(ShortArray(1000), 1000)  // jamais fermé
        val part = d.listFiles()!!.single { it.name.endsWith(".part") }; RandomAccessFile(part, "rw").use { it.seek(it.length()); it.write(ByteArray(3)) }
        eq(Session.recuperer(d), 1); eq(pcm(Session.assembler(d)).size, 12000)
    }
    essai("aucun écrasement : deuxième assemblage à côté du premier") { d ->
        val s = Session(d, 1000, 1); s.ajouter(ShortArray(10) { 7 }, 10); val a = s.terminer(); val h = WavWriter.sha256(a); val b = Session.assembler(d)
        check(a != b); eq(WavWriter.sha256(a), h); eq(WavWriter.sha256(b), h)
        check(runCatching { Session(d, 1000, 1) }.isFailure)
    }
    essai("disque presque plein : arrêt propre, son déjà écrit conservé") { d ->
        var libre = 1000L; val s = Session(d, 1000, 1, 100, 10, { libre }, 500)
        check(s.ajouter(ShortArray(100), 100)); libre = 100; check(!s.ajouter(ShortArray(100), 100)); eq(pcm(s.terminer("NO_SPACE")).size, 200)
    }
    essai("2 h à 48 kHz stéréo : durée et taille exactes par le calcul") {
        eq(48000L * 2 * 2 * 7200, 1382400000L); check(1382400000L + 36 < 0xFFFFFFFFL)
    }
    essai("niveaux") { val a = Analyseur(1); a.ajouter(ShortArray(100) { 16384 }, 100); check(abs(a.mesure().rmsDb[0] + 6.02) < 0.01) }
    println("$nb essais réussis")
}
