package cloud.depup.office

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Buka .xlsx/.xlsm dari [Uri] untuk editor Sheet. Penguraiannya di [XlsxBook] (murni, diuji JVM): SEMUA lembar, isi,
 * rumus, format, ukuran, sel gabungan, tabel, gambar, dan komentar. Tanpa batas baris/kolom — hanya memori HP
 * (OutOfMemoryError diteruskan ke pemanggil).
 */
object XlsxBookReader {
    /**
     * [keep] = tempat menyimpan salinan berkas aslinya (bahan untuk menyimpan kembali tanpa menghilangkan isi); dibuang
     * bila berkasnya tidak terbaca. [limit] = jumlah lembar yang dimuat (sampul berkas cukup satu).
     */
    fun read(ctx: Context, uri: Uri, keep: File? = null, limit: Int = Int.MAX_VALUE): XlsxBook.Book? {
        val local = if (keep == null && uri.scheme == "file") uri.path?.let { File(it) } else null
        val f = local ?: keep ?: File(ctx.cacheDir, "book-" + System.nanoTime() + ".xlsx")
        var ok = false
        try {
            if (local == null) ctx.contentResolver.openInputStream(uri)?.use { ins -> f.outputStream().use { ins.copyTo(it, 64 * 1024) } } ?: return null
            return XlsxBook.read(f, limit).also { ok = it != null }
        } catch (_: Exception) {
            return null
        } finally { if (local == null && (keep == null || !ok)) f.delete() }
    }
}
