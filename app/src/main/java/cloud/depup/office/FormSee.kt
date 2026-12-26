package cloud.depup.office

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream

/**
 * Supaya isian formulir terlihat di seluruh aplikasi. PdfRenderer bawaan Android 14 ke bawah tidak menggambar isian sama
 * sekali: formulir yang sudah terisi tampak kosong, dan ikut kosong saat dicetak, digabung, atau dijadikan gambar.
 * Berkas seperti itu dibuka lewat salinan sementara yang isiannya sudah menjadi isi halaman ([FormSave.flat]); salinannya
 * langsung dilepas dari penyimpanan begitu terbuka. PDF tanpa formulir tidak terpengaruh.
 */
object FormSee {
    /** [todo] = banyaknya tempat mengisi. [sheet] = salinan yang isiannya terlihat (null = pakai berkas aslinya). */
    class Info(val todo: Int, val empty: Boolean, val sheet: ParcelFileDescriptor?)

    /** Android 15+ menggambar isian sendiri. */
    private val blind get() = Build.VERSION.SDK_INT < 35

    /** Pemeriksaan murah tanpa mengurai: nama ini pasti ada, kecuali daftar objeknya dimampatkan (PDF 1.5+). */
    internal fun maybe(b: ByteArray): Boolean = has(b, "/AcroForm") || has(b, "/ObjStm")
    private fun has(b: ByteArray, s: String): Boolean {
        val p = s.toByteArray(Charsets.ISO_8859_1); val end = b.size - p.size; var i = 0
        while (i <= end) { if (b[i] == p[0]) { var j = 1; while (j < p.size && b[i + j] == p[j]) j++; if (j == p.size) return true }; i++ }
        return false
    }

    /** Berkas sementara yang sudah terbuka tetapi tidak lagi punya nama di penyimpanan. */
    private fun sheet(ctx: Context, form: PdfForm): ParcelFileDescriptor {
        val tmp = File(File(ctx.cacheDir, "form").apply { mkdirs() }, "lihat-${System.nanoTime()}.pdf")
        try { FileOutputStream(tmp).buffered(1 shl 16).use { FormSave.flat(form, it, FormView.PEN ?: AndroidPen(ctx.applicationContext).also { p -> FormView.PEN = p }) }; return ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY) } finally { tmp.delete() }
    }

    /** Untuk alat yang menggambar halaman: salinan yang isiannya terlihat, atau null bila tidak perlu. Thread latar. */
    fun draw(ctx: Context, uri: Uri): ParcelFileDescriptor? {
        if (!blind) return null
        return try {
            val b = Files.readOrNull(ctx, uri) ?: return null
            if (!maybe(b)) return null
            val f = PdfFile.open(b); if (f.encrypted || !PdfForm.any(f)) return null
            val form = PdfForm.of(f); if (form.hasReal) sheet(ctx, form) else null
        } catch (_: Throwable) { null }
    }

    /**
     * Apakah PDF ini formulir? [flat] = kenali juga formulir tanpa isian asli dari halaman pertamanya. null = bukan
     * formulir (atau terlalu besar / terkunci untuk diperiksa diam-diam). Thread latar.
     */
    fun look(ctx: Context, uri: Uri, flat: Boolean): Info? = try {
        val b = Files.readOrNull(ctx, uri, if (Perf.low) 12L shl 20 else 32L shl 20)
        if (b == null || !flat && !maybe(b)) null else {
            val f = PdfFile.open(b)
            if (f.encrypted) null else if (PdfForm.any(f)) {
                val form = PdfForm.of(f); val l = FormState(form).let { st -> st.todo().let { t -> t.size to t.all { st.empty(it) } } }
                if (!form.hasReal) null else Info(if (form.xfa == 2) 0 else l.first, l.second, if (blind) sheet(ctx, form) else null)
            } else if (flat && b.size < 6 shl 20) {
                val l = FormGuess.find(FormGuess.text(f, f.pages()[0]), 0).mapIndexed { i, mk -> mk(i) }
                if (FormGuess.formal(l)) Info(l.size, true, null) else null
            } else null
        }
    } catch (_: Throwable) { null }

    /** Tulis [f] tanpa kunci untuk ditampilkan dari memori, dengan isian yang ikut terlihat. */
    fun open(f: PdfFile, out: java.io.OutputStream) {
        val form = try { if (blind && PdfForm.any(f)) PdfForm.of(f).takeIf { it.hasReal } else null } catch (_: Exception) { null }
        if (form != null) FormSave.flat(form, out, FormView.PEN) else PdfSave.write(f, out)
    }

    /** Isian ikut menjadi teks halaman (untuk PDF ke Word dan pencarian). Bukan formulir: [f] sendiri. */
    fun text(f: PdfFile): PdfFile = try {
        if (!PdfForm.any(f)) f else { val form = PdfForm.of(f); if (!form.hasReal) f else { val o = java.io.ByteArrayOutputStream(); FormSave.flat(form, o, FormView.PEN); PdfFile.open(o.toByteArray()) } }
    } catch (_: Exception) { f }
}
