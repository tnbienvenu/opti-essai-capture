package ci.optimum.transcribe.essai

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.RandomAccessFile

/** WAV vers M4A (AAC LC). Le WAV reste intact ; le M4A n'apparaît sous son nom qu'une fois complet. */
object EncodeurAac {
    fun convertir(wav: File, sortie: File, debit: Int) {
        require(!sortie.exists())
        val tmp = File(sortie.path + ".part")
        RandomAccessFile(wav, "r").use { f ->
            fun le(o: Long, n: Int): Int { f.seek(o); var v = 0; for (i in 0 until n) v = v or (f.read() shl (8 * i)); return v }
            val canaux = le(22, 2); val taux = le(24, 4); f.seek(44)
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, taux, canaux).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, debit); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            val mux = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var piste = -1; var trames = 0L; var finEntree = false; val info = MediaCodec.BufferInfo(); var complet = false
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); codec.start()
                while (true) {
                    if (!finEntree) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val b = codec.getInputBuffer(i)!!; val octets = ByteArray(minOf(b.remaining(), 8192) / (2 * canaux) * 2 * canaux)
                            val n = f.read(octets).coerceAtLeast(0) / (2 * canaux) * 2 * canaux
                            b.put(octets, 0, n); finEntree = n == 0
                            codec.queueInputBuffer(i, 0, n, trames * 1_000_000 / taux, if (finEntree) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                            trames += n / (2 * canaux)
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { piste = mux.addTrack(codec.outputFormat); mux.start() }
                    if (o < 0) continue
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) mux.writeSampleData(piste, codec.getOutputBuffer(o)!!, info)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
                mux.stop(); complet = true
            } finally {
                runCatching { codec.stop() }; codec.release(); runCatching { mux.release() }
                if (!complet) tmp.delete()
            }
        }
        check(tmp.renameTo(sortie))
    }
}
