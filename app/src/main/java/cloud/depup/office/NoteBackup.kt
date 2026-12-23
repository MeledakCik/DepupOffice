package cloud.depup.office

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.appcompat.app.AppCompatActivity
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Penggabungan catatan dari cadangan (murni, bisa diuji). */
object NoteMerge {
    class Result(val list: MutableList<Note>, val added: Int, val updated: Int)

    /** Gabung per id: catatan yang belum ada ditambahkan, yang sama dipakai versi TERBARU. Tidak pernah menghapus. */
    fun merge(now: List<Note>, incoming: List<Note>): Result {
        val out = now.toMutableList()
        var added = 0; var updated = 0
        for (n in incoming) {
            val i = out.indexOfFirst { it.id == n.id }
            when {
                i < 0 -> { out.add(n); added++ }
                n.updated > out[i].updated -> { out[i] = n; updated++ }
            }
        }
        return Result(out, added, updated)
    }
}

/**
 * Cadangan catatan di Documents/DepUp Office/Catatan. Data di dalam aplikasi ikut terhapus saat aplikasi dihapus;
 * berkas ini tidak. Ditulis otomatis sesaat setelah catatan berubah, tanpa internet. Setelah pasang ulang, Android
 * tidak mengizinkan aplikasi membaca berkas dari pemasangan lama, jadi pengguna memilih berkasnya sekali.
 */
object NoteBackup {
    const val DIR = "Catatan"
    private const val PREF = "depup_note_backup"
    private const val MAX_BYTES = 20 * 1024 * 1024
    private const val DELAY_MS = 1500L
    private val main = Handler(Looper.getMainLooper())

    /**
     * Pemilih berkas yang langsung terbuka di folder cadangan (dulu terbuka di "Terbaru", tempat berkasnya tidak
     * terlihat). Jenis berkas tidak disaring: tiap HP memberi tipe berbeda untuk .json, isinya diperiksa di [open].
     */
    class Pick : androidx.activity.result.contract.ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: Context, input: Array<String>) = super.createIntent(context, input)
            .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:" + Files.mediaPath(DIR)))
    }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun on(ctx: Context) = sp(ctx).getBoolean("on", true)
    /** Waktu cadangan terakhir yang berhasil; 0 = belum pernah. */
    fun lastAt(ctx: Context) = sp(ctx).getLong("at", 0L)

    private var pending: Runnable? = null

    /** Catatan berubah: cadangkan sesaat lagi (ketikan beruntun digabung jadi satu penulisan). */
    fun changed(ctx: Context) {
        val c = ctx.applicationContext
        main.post {
            pending?.let(main::removeCallbacks)
            val r = Runnable { pending = null; Perf.writer.execute { write(c) } }
            pending = r
            main.postDelayed(r, DELAY_MS)
        }
    }

    /** Dipanggil saat aplikasi mulai: susulkan cadangan yang belum sempat ditulis (aplikasi ditutup paksa). */
    fun catchUp(ctx: Context, notesModified: Long) {
        if (notesModified > 0L && notesModified > lastAt(ctx)) changed(ctx)
    }

    /**
     * Tulis cadangan baru, terbitkan, BARU hapus yang lama: selalu ada satu berkas utuh. Hanya berkas milik
     * pemasangan ini yang diganti; cadangan dari pemasangan sebelumnya tidak disentuh.
     */
    @Synchronized
    fun write(ctx: Context): Boolean {
        if (!on(ctx)) return false
        val all = Notes.all(ctx)
        val started = System.currentTimeMillis()
        if (all.isEmpty()) { forget(ctx); return true }
        val r = ctx.contentResolver
        val old = sp(ctx).getString("uri", null)
        var dst: Uri? = null
        return try {
            val name = "Catatan Depup " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(Date(started)) + ".json"
            dst = r.insert(MediaStore.Files.getContentUri("external"), ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Files.mediaPath(DIR))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }) ?: throw IOException("Gagal membuat berkas cadangan")
            (r.openOutputStream(dst) ?: throw IOException("Gagal menulis cadangan")).use { it.write(NoteCodec.encode(all).toByteArray(Charsets.UTF_8)) }
            r.update(dst, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            sp(ctx).edit().putString("uri", dst.toString()).putLong("at", started).commit()
            old?.let { try { r.delete(Uri.parse(it), null, null) } catch (_: Exception) {} }
            true
        } catch (_: Exception) {
            dst?.let { try { r.delete(it, null, null) } catch (_: Exception) {} }
            false   // cadangan lama tetap ada; dicoba lagi saat catatan berubah atau aplikasi dibuka
        }
    }

    /** Hapus cadangan milik pemasangan ini (semua catatan dihapus / cadangan dimatikan). */
    private fun forget(ctx: Context) {
        val u = sp(ctx).getString("uri", null) ?: return
        try { ctx.contentResolver.delete(Uri.parse(u), null, null) } catch (_: Exception) {}
        sp(ctx).edit().remove("uri").putLong("at", System.currentTimeMillis()).apply()
    }

    fun setOn(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean("on", v).apply()
        val c = ctx.applicationContext
        Perf.writer.execute { if (v) write(c) else synchronized(this) { forget(c) } }
    }

    /** Isi cadangan terakhir milik pemasangan ini; null = tidak ada / tidak terbaca. */
    fun ownCopy(ctx: Context): MutableList<Note>? = try {
        sp(ctx).getString("uri", null)?.let { NoteCodec.decode(read(ctx, Uri.parse(it))) }
    } catch (_: Exception) { null }

    /** Baca berkas cadangan pilihan pengguna. Melempar pesan yang bisa ditampilkan bila bukan cadangan catatan. */
    fun open(ctx: Context, uri: Uri): List<Note> {
        val s = read(ctx, uri)
        val l = try { if (!org.json.JSONObject(s).has("notes")) null else NoteCodec.decode(s) } catch (_: org.json.JSONException) { null }
        return l ?: throw IOException("Ini bukan berkas cadangan catatan Depup")
    }

    private fun read(ctx: Context, uri: Uri): String {
        val out = java.io.ByteArrayOutputStream()
        (ctx.contentResolver.openInputStream(uri) ?: throw IOException("Berkas tidak bisa dibuka")).use { i ->
            val b = ByteArray(16 * 1024)
            while (true) {
                val n = i.read(b); if (n < 0) break
                out.write(b, 0, n)
                if (out.size() > MAX_BYTES) throw IOException("Berkas terlalu besar untuk cadangan catatan")
            }
        }
        return out.toString("UTF-8")
    }

    fun status(ctx: Context): String = when {
        !on(ctx) -> "Mati. Catatan ikut hilang bila aplikasi dihapus"
        lastAt(ctx) == 0L || sp(ctx).getString("uri", null) == null -> "Menyala. Dibuat setelah ada catatan"
        else -> "Terakhir " + SimpleDateFormat("d MMM yyyy, HH.mm", Locale("id")).format(Date(lastAt(ctx)))
    }
}

/** Lembar cadangan catatan: status, pulihkan, nyalakan/matikan. */
fun AppCompatActivity.noteBackupSheet(onRestore: () -> Unit, onChanged: () -> Unit) = sheet { body, dismiss ->
    sheetHeader(body, R.drawable.ic_download, C.AMBER, C.AMBER_BG, "Cadangan catatan", NoteBackup.status(this), dismiss)
    val pad = vbox().apply { setPadding(dp(20), dp(8), dp(20), dp(20)) }
    pad.add(tv("Memperbarui aplikasi tidak menghapus catatan. Kalau aplikasi dihapus, salinannya tetap ada di Documents/DepUp Office/${NoteBackup.DIR}. " +
        "Setelah memasang lagi, pilih Pulihkan lalu ketuk berkas terbaru. Berkas ini tidak dikunci, jadi siapa pun yang membuka penyimpanan HP bisa membacanya.", 13f, C.MUTED))
    pad.add(actionRow(R.drawable.ic_undo, "Pulihkan catatan", "Digabung dengan catatan yang ada, tidak ada yang ditimpa versi lama",
        C.PRIMARY, C.PRIMARY_C) { dismiss(); onRestore() }, top = 14)
    val on = NoteBackup.on(this)
    pad.add(actionRow(if (on) R.drawable.ic_close else R.drawable.ic_check, if (on) "Matikan cadangan otomatis" else "Nyalakan cadangan otomatis",
        if (on) "Salinan milik pemasangan ini ikut dihapus" else "Salinan dibuat tiap kali catatan berubah", C.AMBER, C.AMBER_BG) {
        dismiss(); NoteBackup.setOn(this, !on)
        toast(if (on) "Cadangan otomatis dimatikan" else "Cadangan otomatis dinyalakan"); onChanged()
    }, top = 8)
    body.add(pad)
}
