package ci.optimum.transcribe.noyau

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Écriture WAV PCM 16 bits. L'en-tête est remis à jour à chaque point sûr : une panne ne perd que la suite. */
class WavWriter(val file: File, val sampleRate: Int, val channels: Int) : AutoCloseable {
    private val out = RandomAccessFile(file, "rw")
    var dataBytes = 0L
        private set

    init {
        require(channels in 1..2 && sampleRate > 0)
        require(out.length() == 0L) { "Le fichier existe déjà : aucun écrasement." }
        out.write(header(0))
    }

    fun write(pcm: ShortArray, count: Int) {
        val b = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) b.putShort(pcm[i])
        out.write(b.array())
        dataBytes += count * 2L
    }

    /** Point sûr : taille correcte dans l'en-tête puis écriture physique. */
    fun checkpoint() {
        val p = out.filePointer
        out.seek(0); out.write(header(dataBytes)); out.seek(p)
        out.fd.sync()
    }

    override fun close() { checkpoint(); out.close() }

    private fun header(data: Long): ByteArray {
        val d = data.coerceAtMost(0xFFFFFFFFL - 36)
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt((d + 36).toInt()).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(channels.toShort()).putInt(sampleRate).putInt(sampleRate * channels * 2)
            .putShort((channels * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(d.toInt()).array()
    }

    companion object {
        /** Répare l'en-tête d'un fragment coupé. Rend le nombre de trames récupérées, 0 si rien d'exploitable. */
        fun repair(file: File): Long = RandomAccessFile(file, "rw").use { f ->
            if (f.length() <= 44) return 0
            val h = ByteArray(44); f.readFully(h)
            val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            if (String(h, 0, 4) != "RIFF" || String(h, 36, 4) != "data") return 0
            val frame = b.getShort(22) * 2
            if (frame !in setOf(2, 4)) return 0
            val data = (f.length() - 44) / frame * frame
            f.setLength(44 + data)
            b.putInt(4, (data + 36).toInt()); b.putInt(40, data.toInt())
            f.seek(0); f.write(h); f.fd.sync()
            data / frame
        }

        fun sha256(file: File): String {
            val d = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(1 shl 16)
            file.inputStream().use { s -> while (true) { val n = s.read(buf); if (n < 0) break; d.update(buf, 0, n) } }
            return d.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
