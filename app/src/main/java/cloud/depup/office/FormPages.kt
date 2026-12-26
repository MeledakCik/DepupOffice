package cloud.depup.office

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Gambar halaman untuk [FormView]. Tiap halaman punya satu gambar dasar selebar layar; saat diperbesar, hanya bagian
 * yang TERLIHAT digambar ulang pada ketajaman sebenarnya ([patch]). Jadi 600% pun tetap tajam, sedangkan memorinya tidak
 * pernah lebih dari kira-kira tiga layar penuh, aman untuk HP kelas bawah. Semua kerja PdfRenderer di satu thread.
 */
class FormPages(private val fd: ParcelFileDescriptor, private val onReady: (page: Int) -> Unit) {
    private val renderer = PdfRenderer(fd)
    val count = renderer.pageCount
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "form-pages").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private val cache = object : LruCache<Int, Bitmap>(max(8 shl 20, Perf.bitmapCacheBytes() / 2)) { override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount }
    private val asked = HashSet<Int>()
    /** Halaman yang gagal digambar (rusak atau memori habis): dicoba lagi paling banyak dua kali, bukan di setiap bingkai. */
    private val failed = HashMap<Int, Int>()
    private val trim: () -> Unit = { main.post { cache.evictAll(); patches.clear() } }

    /** Potongan tajam sebuah halaman: [area] dalam pt halaman, digambar pada skala [k] px/pt. */
    class Patch(val page: Int, val area: RectF, val k: Float, val bmp: Bitmap, val born: Long)
    private val patches = HashMap<Int, Patch>()
    @Volatile private var patchGen = 0

    init { Perf.onTrim(trim) }

    /** Gambar dasar halaman [i] selebar [w] px; null = sedang disiapkan ([onReady] menyusul). */
    fun base(i: Int, w: Int): Bitmap? {
        roomy(i, w)
        cache.get(i)?.let { b -> if (b.width >= goal(i, w) * 0.8f || i in asked) return b }
        ask(i, w)
        return cache.get(i)
    }

    /**
     * Cache harus muat sedikitnya tiga halaman pada lebar ini. Bila tidak, dua halaman yang sama-sama terlihat saling
     * mengusir dan digambar ulang tanpa henti (HP RAM kecil berlayar tajam).
     */
    private fun roomy(i: Int, w: Int) {
        val s = sizes.getOrNull(i) ?: return; if (s.first <= 0f) return
        val g = goal(i, w); val need = (g * g * s.second / s.first * 4 * 3.1f).toInt()
        if (need > cache.maxSize()) cache.resize(need)
    }

    /** Lebar yang benar-benar bisa dicapai: sisi terpanjang gambar dibatasi [Perf.pageMaxPx], jadi halaman tinggi lebih sempit. */
    private fun goal(i: Int, w: Int): Float { val s = sizes.getOrNull(i); return min(w.toFloat(), Perf.pageMaxPx() / max(1f, if (s == null || s.first <= 0f) 1f else s.second / s.first)) }

    /** Gambar dasarnya sudah setajam layar pada lebar [w]? Bila tidak, bagian yang terlihat perlu digambar tajam. */
    fun full(i: Int, w: Int) = goal(i, w) >= w * 0.97f

    /** Siapkan halaman tetangga selagi senggang. */
    fun warm(i: Int, w: Int) { if (i in 0 until count && cache.get(i) == null && Power.optionalAllowed) ask(i, w) }

    private fun ask(i: Int, w: Int) {
        if (closed || (failed[i] ?: 0) > 2 || !asked.add(i)) return
        exec.execute {
            val b = try { Pdf.render(renderer, i, 1f, min(w, Perf.pageMaxPx()), Perf.pageMaxPx()).bmp.let(::still) } catch (_: Throwable) { null }
            main.post { asked.remove(i); if (!closed) if (b != null) { cache.put(i, b); failed.remove(i); onReady(i) } else failed[i] = (failed[i] ?: 0) + 1 }
        }
    }

    fun patch(i: Int): Patch? = patches[i]

    /** Minta bagian tajam: halaman → (bagian terlihat dalam pt, skala). Permintaan lama yang belum dikerjakan batal. */
    fun sharpen(want: Map<Int, RectF>, k: Float) {
        val gen = ++patchGen
        for (i in patches.keys.toList()) if (i !in want) patches.remove(i)
        for ((i, r) in want) {
            val p = patches[i]
            if (p != null && p.k in k * 0.98f..k * 1.02f && p.area.contains(r)) continue
            exec.execute {
                if (closed || gen != patchGen) return@execute
                val b = try { part(i, r, k) } catch (_: Throwable) { null } ?: return@execute
                main.post { if (!closed && gen == patchGen) { patches[i] = Patch(i, b.first, k, b.second, android.os.SystemClock.uptimeMillis()); onReady(i) } }
            }
        }
    }
    fun drop() { patchGen++; patches.clear() }

    private fun part(i: Int, r: RectF, k: Float): Pair<RectF, Bitmap> {
        val pg = renderer.openPage(i)
        try {
            val l = floor(r.left * k); val t = floor(r.top * k); val w = max(1, ceil(r.right * k - l).toInt()); val h = max(1, ceil(r.bottom * k - t).toInt())
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            b.eraseColor(android.graphics.Color.WHITE)
            // PdfRenderer memakai ukuran halaman yang dibulatkan ke bawah; skalanya disesuaikan agar pas dengan isian
            val m = Matrix(); val pw = sizes[i]
            m.setScale(k * pw.first / pg.width, k * pw.second / pg.height); m.postTranslate(-l, -t)
            pg.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return RectF(l / k, t / k, (l + w) / k, (t + h) / k) to still(b)
        } finally { pg.close() }
    }

    /** Ukuran halaman sebenarnya (pt), dari [PdfForm.Sheet]. */
    var sizes: List<Pair<Float, Float>> = emptyList()

    /** Android 12+: tekstur diunggah di thread ini, bukan saat halaman muncul (tanpa sendatan), dan salinan CPU-nya dilepas. */
    private fun still(b: Bitmap): Bitmap {
        if (Build.VERSION.SDK_INT >= 31) try { b.copy(Bitmap.Config.HARDWARE, false)?.let { h -> b.recycle(); return h } } catch (_: Throwable) {}
        b.prepareToDraw()
        return b
    }

    fun close() {
        if (closed) return
        closed = true; patchGen++
        Perf.removeTrim(trim)
        cache.evictAll(); patches.clear()
        exec.execute { try { renderer.close() } catch (_: Throwable) {}; try { fd.close() } catch (_: Throwable) {} }
        exec.shutdown()
    }
}
