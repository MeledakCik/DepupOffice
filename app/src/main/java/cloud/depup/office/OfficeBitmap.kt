package cloud.depup.office

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.max

/**
 * Gambar di dalam dokumen Office → bitmap untuk editor. Yang tidak dikenal BitmapFactory diubah dulu seperti di pembaca:
 * TIFF → PNG, EMF/WMF yang isinya foto/pindaian (gambar tempelan dari Windows) → bitmap di dalamnya.
 */
internal object OfficeBitmap {
    fun decode(b: ByteArray, targetW: Int): Bitmap? {
        sampled(b, targetW)?.let { return it }
        val p = try { OfficeImage.prepare(b, (targetW * 2).coerceIn(256, 2048)) } catch (_: Throwable) { null } ?: return null
        if (p.mime != "image/svg+xml") return sampled(p.bytes, targetW)
        // metafile: pakai bitmap tertanam terbesar bila memang itu isi utamanya (vektor murni tidak bisa digambar ImageView)
        val svg = String(p.bytes, Charsets.UTF_8)
        var best: String? = null; var i = 0
        while (true) {
            val a = svg.indexOf(";base64,", i); if (a < 0) break
            val e = svg.indexOf('"', a); if (e < 0) break
            if (best == null || e - a - 8 > best.length) best = svg.substring(a + 8, e)
            i = e
        }
        if (best == null || best.length < svg.length / 2) return null
        return try { sampled(android.util.Base64.decode(best, android.util.Base64.DEFAULT), targetW) } catch (_: Throwable) { null }
    }

    private fun sampled(b: ByteArray, targetW: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        val tw = targetW.coerceAtLeast(64)
        var s = 1
        while (o.outWidth / (s * 2) >= tw) s *= 2
        val bmp = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })
        // langkah 2ⁿ bisa menyisakan bitmap hampir 2× lebar tampil (4× memori): perkecil tepat ke lebar tampilnya
        if (bmp != null && bmp.width > tw * 5 / 4) {
            val th = max(1, (bmp.height.toLong() * tw / bmp.width).toInt())
            val sc = Bitmap.createScaledBitmap(bmp, tw, th, true)
            if (sc !== bmp) bmp.recycle()
            sc
        } else bmp
    } catch (_: Throwable) { null }
}
