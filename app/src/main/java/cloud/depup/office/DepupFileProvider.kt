package cloud.depup.office

import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * FileProvider dengan daftar izin (Modul 15 Security & Privacy — least privilege, deny by default).
 *
 * Format URI TIDAK berubah (file_paths.xml tetap), jadi tautan lama di "Baru dibuka" tetap jalan. Tetapi berkas yang
 * boleh DIBUKA lewat URI apa pun dibatasi ke folder hasil kerja: folder dokumen DepUp (internal & publik) dan cache
 * kerja. Data pribadi aplikasi — draf pemulihan, brankas, catatan, tanda tangan tersimpan, preferensi — selalu
 * ditolak, sekalipun suatu saat ada URI yang keliru dibuat/diberikan untuknya.
 */
class DepupFileProvider : FileProvider() {
    private fun check(uri: Uri) {
        val ctx = context ?: throw FileNotFoundException()
        val f = Files.localFileOf(ctx, uri) ?: throw FileNotFoundException()
        if (!SharePolicy.allowed(f, ctx.filesDir, ctx.cacheDir)) throw FileNotFoundException("Berkas ini tidak dapat dibagikan.")
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? { check(uri); return super.openFile(uri, mode) }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        check(uri); return super.query(uri, projection, selection, selectionArgs, sortOrder)
    }
}

/** Kebijakan murni (diuji tanpa perangkat). */
object SharePolicy {
    /** Folder di dalam filesDir yang berisi HASIL KERJA pengguna (boleh dibagikan). Selain ini ditolak. */
    private val FILES_OK = listOf(Files.ROOT, "DepupOffice")
    /** Isi cache yang TIDAK boleh keluar walau di cache (salinan terdekripsi dokumen terkunci, indeks pencarian). */
    private val CACHE_DENY = listOf("unlocked", "cari-isi", "sampul")

    fun allowed(f: File, filesDir: File, cacheDir: File): Boolean {
        val p = try { f.canonicalFile } catch (_: Throwable) { return false }
        val files = filesDir.canonicalFile; val cache = cacheDir.canonicalFile
        fun under(dir: File) = p.path == dir.path || p.path.startsWith(dir.path + File.separator)
        return when {
            under(files) -> FILES_OK.any { under(File(files, it)) } && p.path != files.path
            under(cache) -> CACHE_DENY.none { under(File(cache, it)) } && p.path != cache.path
            else -> true   // penyimpanan publik pilihan pengguna (Documents/DepUp Office, dsb.)
        }
    }
}
