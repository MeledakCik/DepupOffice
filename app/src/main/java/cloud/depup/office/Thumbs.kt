package cloud.depup.office

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Sampul "Baru dibuka" berisi ISI dokumen (bukan sekadar ikon): halaman pertama PDF, foto, cuplikan teks DOCX
 * seperti kertas, atau tabel XLSX. Kuncinya = alamat + waktu ubah + ukuran berkas, jadi begitu berkas berubah
 * sampulnya ikut diperbarui ("realtime"). Dibuat di thread latar (satu antrean), disimpan di memori & cache disk.
 * [prewarm] dipanggil saat aplikasi dibuka supaya semua sampul sudah siap sebelum Beranda tampil.
 */
object Thumbs {
    /** Lebar sampul (px) — kartu 156 dp. Rasio sampul kartu ±1,61 : 1. */
    private const val W = 400
    private const val RATIO = 1.61f
    private const val DISK_MAX = 60

    // Modul 07: batas BYTE menyesuaikan perangkat; dilepas saat sistem kekurangan memori (sampul bisa dibangun ulang
    // dari cache disk — tidak ada data pengguna yang hilang)
    private val mem = object : LruCache<String, Bitmap>(if (Perf.low) 4 * 1024 * 1024 else 10 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }.also { c -> Perf.onTrim { c.evictAll() } }
    /** uri → kunci versi terakhir yang diketahui (agar sampul tampil seketika tanpa menunggu kueri berkas). */
    private val lastKey = ConcurrentHashMap<String, String>()
    private val none = ConcurrentHashMap.newKeySet<String>()
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "depup-sampul").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val main = Handler(Looper.getMainLooper())

    /** Siapkan sampul untuk entri Baru dibuka ([uri, nama, mime, …]) di latar — dipanggil saat aplikasi dibuka. */
    fun prewarm(ctx: Context, entries: List<List<String>>) {
        if (!Power.optionalAllowed) return   // memori sempit / hemat daya / panas: prefetch ditunda, sampul dirender saat terlihat saja
        val app = ctx.applicationContext
        entries.forEach { e -> if (e.size >= 3) queue(app, e[0], e[2], e[1]) }
    }

    /** uri yang sedang antre / dikerjakan: tidak ada tugas ganda untuk berkas yang sama (lobi dibangun ulang dll.). */
    private val inflight = ConcurrentHashMap.newKeySet<String>()

    /** Antrekan satu render untuk [uri] (dilewati bila sudah antre); hasilnya dikirim ke semua sampul hidup uri itu. */
    private fun queue(app: Context, uri: String, mime: String, name: String) {
        if (!inflight.add(uri)) return
        exec.execute {
            val bmp = try { Perf.traced("depup:thumb") { get(app, uri, mime, name) } } catch (_: Throwable) { null } finally { inflight.remove(uri) }   // gagal = sampul polos saja
            if (bmp != null) main.post { deliver(uri, bmp) }
        }
    }

    private fun deliver(uri: String, bmp: Bitmap) {
        val l = synchronized(live) { live.removeAll { it.iv.get() == null }; live.filter { it.uri == uri } }
        for (e in l) {
            val iv = e.iv.get() ?: continue
            if (iv.tag != uri) continue
            val cur = (iv.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            if (cur === bmp) continue
            iv.setImageBitmap(bmp)
            if (cur == null && Motion.on() && iv.isAttachedToWindow) { iv.alpha = 0f; iv.animate().alpha(1f).setDuration(Motion.FAST).start() }
        }
    }

    /**
     * Pasang sampul isi dokumen di atas [cover] (wadah sampul dari [cover]); bila belum ada/tidak bisa dibuat, sampul
     * ikon tetap tampil. Bila versi berkas berubah, sampul diganti dengan pudaran singkat.
     */
    fun attach(cover: FrameLayout, uri: String, mime: String, name: String, radiusPx: Float) {
        val iv = ImageView(cover.context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setContinuousRect(0, 0, v.width, v.height, radiusPx, clip = true) }
            }
            clipToOutline = true
            tag = uri
        }
        // di atas ikon, di bawah label jenis berkas
        cover.addView(iv, minOf(1, cover.childCount), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        lastKey[uri]?.let { mem.get(it) }?.let { iv.setImageBitmap(it) }
        synchronized(live) { live.removeAll { it.iv.get() == null }; live.add(Live(java.lang.ref.WeakReference(iv), uri, mime, name)) }
        queue(cover.context.applicationContext, uri, mime, name)
    }

    private class Live(val iv: java.lang.ref.WeakReference<ImageView>, val uri: String, val mime: String, val name: String)
    private val live = java.util.Collections.synchronizedList(ArrayList<Live>())

    /** Periksa ulang sampul yang sedang tampil (berkas bisa diubah aplikasi lain): yang berubah diganti. */
    fun refresh() {
        val l = synchronized(live) { live.removeAll { it.iv.get()?.isAttachedToWindow != true }; live.toList() }
        for (e in l) {
            val iv = e.iv.get() ?: continue
            queue(iv.context.applicationContext, e.uri, e.mime, e.name)
        }
    }

    // ------------------------------------------------------------------ latar

    private fun get(ctx: Context, uri: String, mime: String, name: String): Bitmap? {
        val k = key(ctx, uri)
        lastKey[uri] = k
        mem.get(k)?.let { return it }
        if (k in none) return null
        val f = diskFile(ctx, k)
        val bmp = (if (f.isFile) BitmapFactory.decodeFile(f.path) else null)
            ?: render(ctx, Uri.parse(uri), mime.lowercase(), name.lowercase())?.also { save(ctx, f, it) }
        if (bmp == null) { none.add(k); return null }
        mem.put(k, bmp)
        return bmp
    }

    /** Versi berkas: berubah setiap isi berkas berubah. */
    private fun key(ctx: Context, uri: String): String {
        var mod = 0L
        var size = -1L
        try {
            val u = Uri.parse(uri)
            if (u.scheme == "file") {
                val f = File(u.path ?: "")
                mod = f.lastModified(); size = f.length()
            } else ctx.contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
                    c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED).takeIf { it >= 0 && !c.isNull(it) }?.let { mod = c.getLong(it) }
                }
            }
        } catch (_: Throwable) {}
        return "$uri|$mod|$size"
    }

    private fun diskFile(ctx: Context, key: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(ctx.cacheDir, "sampul").apply { mkdirs() }, "$h.jpg")
    }

    private fun save(ctx: Context, f: File, b: Bitmap) {
        try {
            f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 86, it) }
            val all = f.parentFile?.listFiles() ?: return
            if (all.size > DISK_MAX) all.sortedBy { it.lastModified() }.take(all.size - DISK_MAX).forEach { it.delete() }
        } catch (_: Throwable) {}
    }

    private fun render(ctx: Context, uri: Uri, mime: String, name: String): Bitmap? = try {
        when {
            mime == PDF || name.endsWith(".pdf") -> pdf(ctx, uri)
            mime.startsWith("image/") -> image(ctx, uri)
            name.endsWith(".docx") || mime.contains("wordprocessingml") -> docx(ctx, uri)
            name.endsWith(".xlsx") || name.endsWith(".xlsm") || mime.contains("spreadsheetml") -> xlsx(ctx, uri)
            else -> null
        }
    } catch (_: Throwable) { null }

    private val coverH get() = (W / RATIO).toInt()

    /** Bagian atas halaman pertama (tanpa sebagian margin) supaya isinya cukup besar untuk dikenali. */
    private fun pdf(ctx: Context, uri: Uri): Bitmap? {
        val page = Pdf.thumbnail(ctx, uri, 0, (W / 0.88f).toInt()) ?: return null
        val x = ((page.width - W) / 2).coerceAtLeast(0)
        val y = (page.height * 0.04f).toInt()
        val h = minOf(coverH, page.height - y)
        val out = Bitmap.createBitmap(page, x, y, minOf(W, page.width - x), h)
        if (out !== page) page.recycle()
        return out
    }

    private fun image(ctx: Context, uri: Uri): Bitmap? {
        val cr = ctx.contentResolver
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) return null
        var s = 1
        while (o.outWidth / (s * 2) >= W && o.outHeight / (s * 2) >= coverH) s *= 2
        val b = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) } ?: return null
        val deg = try {
            cr.openInputStream(uri)?.use { androidx.exifinterface.media.ExifInterface(it).rotationDegrees } ?: 0
        } catch (_: Throwable) { 0 }
        if (deg == 0) return b
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg.toFloat()) }, true).also { if (it !== b) b.recycle() }
    }

    /** Kertas putih berisi paragraf pertama dokumen (judul tebal lebih besar). */
    private fun docx(ctx: Context, uri: Uri): Bitmap? {
        val paras = OfficeReader.readDocx(ctx, uri).filter { it.text.isNotBlank() }.take(12)
        if (paras.isEmpty()) return null
        val h = coverH
        val b = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        val pad = 26f
        var y = 22f
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF222222.toInt() }
        for ((i, p) in paras.withIndex()) {
            if (y > h) break
            val title = i == 0 && p.text.length < 80
            tp.textSize = if (title) 22f else 15f
            tp.typeface = if (title || p.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val align = when (p.align) { 1 -> Layout.Alignment.ALIGN_CENTER; 2 -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
            val sl = StaticLayout.Builder.obtain(p.text.take(400), 0, minOf(p.text.length, 400), tp, (W - 2 * pad).toInt())
                .setAlignment(align).setLineSpacing(0f, 1.15f).setMaxLines(6).build()
            c.save(); c.translate(pad, y); sl.draw(c); c.restore()
            y += sl.height + if (title) 12f else 8f
        }
        return b
    }

    /** Potongan lembar pertama: kisi dengan baris pertama sebagai kepala tabel. */
    private fun xlsx(ctx: Context, uri: Uri): Bitmap? {
        val book = XlsxBookReader.read(ctx, uri, limit = 1) ?: return null
        val sh = book.sheets.firstOrNull() ?: return null
        val en = BookEngine({ book.sheets }, names = { book.names }, date1904 = { book.date1904 })
        val rows = sh.rows.take(10)
        if (rows.none { r -> r.any { it.valStr.isNotBlank() } }) return null
        val h = coverH
        val b = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        val cols = 4
        val cw = W / cols.toFloat()
        val rh = 26f
        val line = Paint().apply { color = 0xFFE2E2DE.toInt(); strokeWidth = 1f }
        val head = Paint().apply { color = 0xFFEAF3EC.toInt() }
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f; color = 0xFF222222.toInt() }
        c.drawRect(0f, 0f, W.toFloat(), rh, head)
        for ((ri, r) in rows.withIndex()) {
            val y = ri * rh
            if (y > h) break
            tp.typeface = if (ri == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            for (ci in 0 until cols) {
                if (r.getOrNull(ci)?.valStr.isNullOrEmpty()) continue
                val t = en.text(sh, ri, ci)      // hasil rumus & angka berformat, bukan "=B2*C2"
                if (t.isEmpty()) continue
                val s = TextUtilsCompat.ellipsize(t, tp, cw - 12f)
                c.drawText(s, ci * cw + 6f, y + rh - 8f, tp)
            }
            c.drawLine(0f, y + rh, W.toFloat(), y + rh, line)
        }
        for (ci in 1 until cols) c.drawLine(ci * cw, 0f, ci * cw, h.toFloat(), line)
        return b
    }

    private object TextUtilsCompat {
        fun ellipsize(t: String, p: TextPaint, w: Float): String =
            android.text.TextUtils.ellipsize(t, p, w, android.text.TextUtils.TruncateAt.END).toString()
    }
}
