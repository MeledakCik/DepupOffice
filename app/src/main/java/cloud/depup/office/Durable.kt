package cloud.depup.office

import java.io.File
import java.io.FileOutputStream

/**
 * Penulisan berkas yang tahan gagal (Modul 11 Data Storage Architecture).
 *
 * Pola: tulis ke berkas sementara `*.part` di folder yang SAMA → validasi isi → fsync data ke disk → ganti nama
 * menimpa tujuan (atomik di sistem berkas lokal) → fsync folder (best-effort). Berkas lama tidak pernah dihapus
 * sebelum yang baru tervalidasi & tertulis; bila apa pun gagal, berkas lama tetap utuh dan `.part` dibuang.
 * Catatan: atomik ≠ kebal mati listrik — fsync memperkecil celah itu (tanpa fsync, setelah mati listrik rename bisa
 * tersimpan sementara isinya belum, meninggalkan berkas kosong).
 */
object Durable {
    const val PART = ".part"

    /** Paksa isi [f] benar-benar sampai ke media penyimpanan (bukan hanya cache halaman OS). */
    fun sync(f: File) {
        try { FileOutputStream(f, true).use { it.fd.sync() } } catch (_: Throwable) {}
    }

    /** fsync folder agar entri rename ikut tercatat permanen (Linux/Android; dilewati bila tak didukung). */
    private fun syncDir(dir: File?) {
        dir ?: return
        try {
            val fd = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
            try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
        } catch (_: Throwable) {}
    }

    /**
     * Komit [tmp] menjadi [out]. [valid] memeriksa isi [tmp] (mis. zip bisa dibuka) SEBELUM menyentuh [out].
     * Melempar [java.io.IOException] bila tidak valid / gagal — [out] lama tetap ada.
     */
    fun commit(tmp: File, out: File, valid: (File) -> Boolean = { it.length() > 0L }) {
        try {
            if (!tmp.isFile || !valid(tmp)) throw java.io.IOException("Hasil penyimpanan tidak valid — berkas lama dipertahankan.")
            sync(tmp)
            if (!tmp.renameTo(out)) {
                // beda volume / rename ditolak: salin ke .part kedua di folder tujuan, sync, lalu rename (tetap atomik di tujuan)
                val near = File(out.parentFile, out.name + PART + "2")
                try {
                    tmp.copyTo(near, overwrite = true); sync(near)
                    if (!near.renameTo(out)) { near.copyTo(out, overwrite = true); sync(out) }
                } finally { near.delete() }
                tmp.delete()
            }
            syncDir(out.parentFile)
        } catch (t: Throwable) {
            tmp.delete(); throw t
        }
    }

    /** .docx/.xlsx/.pptx: paket zip bisa dibuka & punya bagian wajib [requiredEntry]. */
    fun validZip(requiredEntry: String): (File) -> Boolean = { f ->
        try { java.util.zip.ZipFile(f).use { it.getEntry(requiredEntry) != null } } catch (_: Throwable) { false }
    }

    /** PDF: diawali "%PDF" dan diakhiri penanda %%EOF di ekornya. */
    val validPdf: (File) -> Boolean = { f ->
        try {
            if (f.length() < 16) false else java.io.RandomAccessFile(f, "r").use { r ->
                val head = ByteArray(4); r.readFully(head)
                val tailLen = minOf(1024L, r.length()).toInt()
                val tail = ByteArray(tailLen); r.seek(r.length() - tailLen); r.readFully(tail)
                String(head, Charsets.ISO_8859_1) == "%PDF" && String(tail, Charsets.ISO_8859_1).contains("%%EOF")
            }
        } catch (_: Throwable) { false }
    }

    /**
     * Sisa `.part` dari sesi yang mati di tengah penulisan (lebih tua dari [olderThan]) dibuang. Berkas permanen &
     * draf pemulihan tidak tersentuh — hanya berkas sementara milik penulisan yang tidak pernah selesai.
     */
    fun cleanupParts(dir: File?, olderThan: Long) {
        dir?.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(PART) || f.name.endsWith(PART + "2")) && f.lastModified() < olderThan) f.delete()
        }
    }
}
