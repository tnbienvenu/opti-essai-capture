package ci.optimum.transcribe.noyau

import java.io.File

/**
 * Enregistrement découpé en fragments WAV autonomes. Le temps audio vient du nombre de trames écrites :
 * une pause ou l'horloge du téléphone ne peut pas créer de fausse durée.
 */
class Session(
    private val dir: File, val sampleRate: Int, val channels: Int,
    private val framesParFragment: Long = sampleRate * 60L, private val framesParPointSur: Long = sampleRate * 2L,
    private val espaceLibre: () -> Long = { dir.usableSpace }, private val reserve: Long = 200L shl 20,
) {
    private var w: WavWriter? = null
    private var index = 0
    private var depuisPoint = 0L
    var frames = 0L; private set
    val analyse = Analyseur(channels)

    init {
        require(dir.isDirectory || dir.mkdirs())
        require(dir.listFiles().orEmpty().none { it.name.startsWith("frag-") }) { "Dossier déjà utilisé." }
        noter("debut", "taux=$sampleRate canaux=$channels")
    }

    fun tempsMs() = frames * 1000 / sampleRate

    /** false : espace insuffisant, l'appelant doit arrêter. Ce qui est déjà écrit est sûr. */
    fun ajouter(pcm: ShortArray, count: Int): Boolean {
        if (w == null || w!!.dataBytes / (2L * channels) >= framesParFragment) {
            fermer()
            if (espaceLibre() < reserve) { noter("arret", "NO_SPACE"); return false }
            w = WavWriter(File(dir, "frag-%05d.part".format(index)), sampleRate, channels)
        }
        w!!.write(pcm, count); analyse.ajouter(pcm, count)
        val f = count / channels; frames += f; depuisPoint += f
        if (depuisPoint >= framesParPointSur) { w!!.checkpoint(); depuisPoint = 0 }
        return true
    }

    fun noter(type: String, detail: String = "") {
        File(dir, "journal.tsv").appendText("${tempsMs()}\t${System.currentTimeMillis()}\t$type\t${detail.replace(Regex("[\t\n\r]"), " ")}\n")
    }

    private fun fermer() {
        val x = w ?: return
        x.close(); w = null; depuisPoint = 0
        check(x.file.renameTo(File(dir, "frag-%05d.wav".format(index)))); index++
    }

    /** Assemble un fichier final neuf ; les fragments ne sont pas supprimés ici. */
    fun terminer(motif: String = "utilisateur"): File { fermer(); noter("fin", motif); return assembler(dir) }

    companion object {
        /** À appeler au lancement : répare les fragments laissés par une coupure. Rend le nombre récupéré. */
        fun recuperer(dir: File): Int {
            var n = 0
            dir.listFiles().orEmpty().filter { it.name.endsWith(".part") && it.name.startsWith("frag-") }.sorted().forEach {
                if (WavWriter.repair(it) > 0) { check(it.renameTo(File(dir, it.name.replace(".part", ".wav")))); n++ }
            }
            return n
        }

        fun assembler(dir: File): File {
            val frags = dir.listFiles().orEmpty().filter { it.name.matches(Regex("frag-\\d{5}\\.wav")) }.sorted()
            check(frags.isNotEmpty()) { "Aucun fragment exploitable." }
            val h = frags[0].inputStream().use { it.readNBytesCompat(44) }
            fun le(o: Int, n: Int) = (0 until n).sumOf { (h[o + it].toLong() and 255) shl (8 * it) }.toInt()
            val out = File(dir, "assemblage.part"); out.delete()
            WavWriter(out, le(24, 4), le(22, 2)).use { w ->
                val b = ByteArray(1 shl 16)
                for (f in frags) f.inputStream().use { s ->
                    s.readNBytesCompat(44)
                    while (true) {
                        var n = 0
                        while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }
                        if (n < 2) break
                        w.write(ShortArray(n / 2) { ((b[2 * it].toInt() and 255) or (b[2 * it + 1].toInt() shl 8)).toShort() }, n / 2)
                    }
                }
            }
            var fin = File(dir, "capture.wav"); var k = 2
            while (fin.exists()) fin = File(dir, "capture-${k++}.wav")
            check(out.renameTo(fin)); return fin
        }

        private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
            val b = ByteArray(n); var i = 0
            while (i < n) { val r = read(b, i, n - i); check(r >= 0) { "Fragment tronqué." }; i += r }
            return b
        }
    }
}
