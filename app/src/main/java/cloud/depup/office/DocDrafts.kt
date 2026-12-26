package cloud.depup.office

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Draf editor Word (.docx utuh). */
object DocDrafts : DraftStore("drafts", "docx")

/** Draf editor Excel (JSON: semua sheet, isi mentah termasuk rumus, tebal & warna sel). */
object SheetDrafts : SourceDrafts("sheet-drafts")

/** Draf pengisian formulir PDF (JSON: isian yang berubah, tempelan, tanda tangan). */
object FormDrafts : SourceDrafts("form-drafts")

/** Draf JSON yang didampingi salinan berkas aslinya. */
open class SourceDrafts(dirName: String) : DraftStore(dirName, "json") {
    /**
     * Salinan berkas asli yang sedang disunting [id]: bahan untuk menyimpan kembali tanpa menghilangkan grafik, gambar,
     * dan isi lain ([XlsxPatch], [FormSave]). Umurnya mengikuti editor; tetap ada setelah ekspor (editor masih terbuka).
     */
    fun source(ctx: Context, id: String): File = File(dir(ctx), "$id.src")

    override fun clear(ctx: Context, id: String) {
        super.clear(ctx, id)
        if (safeId(id) && !isLive(id)) source(ctx, id).delete()
    }

    override fun latestOrphan(ctx: Context): Draft? {
        // salinan dari editor yang mati tanpa sempat menulis draf (tidak ada perubahan) tidak dibutuhkan lagi
        dir(ctx).listFiles { f -> f.name.endsWith(".src") }.orEmpty().forEach { f -> val id = f.name.removeSuffix(".src"); if (!isLive(id) && get(ctx, id) == null) f.delete() }
        return super.latestOrphan(ctx)
    }
}

/**
 * Draf pemulihan editor (Word, Excel, formulir PDF). Bila ada perubahan yang belum disimpan, editor menulis salinan lengkap dokumen
 * (.docx utuh) ke penyimpanan PRIVAT aplikasi setiap kali aplikasi masuk latar — saat itulah Android biasa mematikan
 * aplikasi untuk menghemat memori. Kembali ke aplikasi: editor langsung pulih dari draf; aplikasi sempat ditutup dari
 * daftar terbaru: layar utama menawarkan memulihkannya.
 *
 * Draf dihapus begitu dokumen disimpan atau pengguna memilih "Jangan Simpan". Dokumen terkunci (password) tidak
 * pernah dibuatkan draf. Draf berumur lebih dari [maxAgeMs] dibuang otomatis.
 */
open class DraftStore(private val dirName: String, private val ext: String) {
    class Draft(val id: String, val file: File, val name: String, val savedPath: String?, val time: Long)

    private val maxAgeMs = 14L * 24 * 60 * 60 * 1000

    /** Draf milik editor yang sedang hidup di proses ini — tidak ditawarkan ulang oleh layar utama. */
    private val live = java.util.Collections.synchronizedSet(HashSet<String>())

    protected fun dir(ctx: Context) = File(ctx.filesDir, dirName).apply { mkdirs() }
    private fun docx(ctx: Context, id: String) = File(dir(ctx), "$id.$ext")
    private fun meta(ctx: Context, id: String) = File(dir(ctx), "$id.meta")
    protected fun safeId(id: String) = id.all { it.isLetterOrDigit() || it == '-' }

    protected fun isLive(id: String) = id in live
    fun markLive(id: String, on: Boolean) { if (on) live.add(id) else live.remove(id) }

    /**
     * Tulis draf [id]. [save] menulis isi draf ke berkas yang diberikan (sebaiknya lewat .part + rename, agar draf lama
     * tetap utuh bila penulisan gagal). Metadata ditulis SETELAH isi lengkap.
     */
    fun write(ctx: Context, id: String, name: String, savedPath: String?, save: (File) -> Unit): Boolean {
        if (!safeId(id)) return false
        return try {
            save(docx(ctx, id))
            val m = JSONObject().put("name", name).put("saved", savedPath ?: "").put("time", System.currentTimeMillis())
            val tmp = File(dir(ctx), "$id.meta.part")
            tmp.writeText(m.toString())
            Durable.commit(tmp, meta(ctx, id))   // fsync + ganti atomik
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun get(ctx: Context, id: String): Draft? {
        if (!safeId(id)) return null
        val f = docx(ctx, id)
        val m = meta(ctx, id)
        if (!f.isFile || f.length() == 0L || !m.isFile) return null
        return try {
            val j = JSONObject(m.readText())
            Draft(id, f, j.optString("name").ifBlank { "Dokumen" }, j.optString("saved").ifBlank { null }, j.optLong("time"))
        } catch (_: Exception) {
            null
        }
    }

    open fun clear(ctx: Context, id: String) {
        if (!safeId(id)) return
        docx(ctx, id).delete(); meta(ctx, id).delete()
        File(dir(ctx), "$id.$ext.part").delete(); File(dir(ctx), "$id.meta.part").delete()
    }

    /** Draf terbaru yang tidak sedang dipakai editor yang hidup; draf kedaluwarsa/rusak dibersihkan. */
    open fun latestOrphan(ctx: Context): Draft? {
        val now = System.currentTimeMillis()
        val all = dir(ctx).listFiles { f -> f.name.endsWith(".meta") }.orEmpty().mapNotNull { get(ctx, it.name.removeSuffix(".meta")) }
        all.filter { now - it.time > maxAgeMs }.forEach { clear(ctx, it.id) }
        // .docx tanpa metadata (penulisan terputus) dibuang
        dir(ctx).listFiles { f -> f.name.endsWith(".$ext") }.orEmpty()
            .filter { !meta(ctx, it.name.removeSuffix(".$ext")).exists() && now - it.lastModified() > 60_000L }
            .forEach { it.delete() }
        return all.filter { now - it.time <= maxAgeMs && it.id !in live }.maxByOrNull { it.time }
    }
}
