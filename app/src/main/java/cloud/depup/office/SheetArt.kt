package cloud.depup.office

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Isi yang melayang di atas kisi — gambar, grafik, bentuk: diuraikan di latar dari salinan berkas aslinya, digambar oleh
 * [ScenePaint]. Grafik mengikuti sel yang diedit: nilainya dibaca lagi hanya bila isi buku kerja berubah, lalu mengalir
 * dari bentuk lama ke bentuk baru. Semua anggota dipakai di thread UI; hanya [worker] yang menyentuh berkasnya.
 */
internal class SheetArt(private val ctx: Context, private val src: File, private val feed: () -> SheetFeed, private val changed: () -> Unit) {
    class Item(val chart: ChartSpec?, val anchor: XmlEl?, private val rel: Map<String, String>, val title: String, val note: String) {
        var scene: Scene? = null; var w = 0.0; var h = 0.0
        var data: ChartData? = null; var was: ChartData? = null; var flow = 0L
        /** Isi buku kerja saat datanya dibaca; −1 = belum. */
        var stamp = -1
        /** Mulai tumbuh; 0 = belum pernah tampil, −1 = tidak dianimasikan. */
        var born = 0L
        var live = false
        fun part(id: String) = rel[id]
    }
    private class Pic(val bmp: Bitmap, val px: Int, val at: Long)

    private val items = HashMap<String, Item>()
    private val paint by lazy { ScenePaint(ctx) }
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(null, r, "depup-objek", 2L * 1024 * 1024).apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    private var pkg: XlsxPackage? = null
    @Volatile private var closed = false
    private var stamp = 0; private var fed: SheetFeed? = null

    private val pics = object : android.util.LruCache<String, Pic>(Perf.bitmapCacheBytes() / 2) { override fun sizeOf(k: String, v: Pic) = v.bmp.allocationByteCount }
    private val waiting = HashSet<String>(); private val broken = HashSet<String>()
    /** Gambar yang tampak bersamaan melebihi cache: turunkan resolusinya, jangan didekode berulang-ulang. */
    private var coarse = 1
    private val trim = { main.post { pics.evictAll() }; Unit }

    init { Perf.onTrim(trim) }

    fun load(objects: List<SheetObject>) {
        val parts = objects.groupBy { it.part }; if (parts.isEmpty()) { loaded = true; return }
        later {
            val pk = pkg ?: XlsxPackage(src).also { pkg = it }
            val th = XlsxBook.theme(pk); val warm = ScenePaint(ctx)
            for ((part, list) in parts) {
                if (closed) return@later
                val out = HashMap<String, Item>()
                val anchors = pk.doc(part)?.root?.let { SheetObject.anchors(it) }.orEmpty(); val rel = pk.rels(part).filterValues { !it.external }.mapValues { it.value.target }
                for (o in list) out[key(o)] = try {
                    if (o.kind == SheetObject.CHART) {
                        val root = o.media?.let { pk.doc(it)?.root }; val spec = root?.let { ChartSpec.read(it, th) }
                        // dibangun sekali di sini dengan nilai tersimpan: kelas & ukuran hurufnya sudah hangat saat tampil
                        if (spec != null) ChartScene.build(spec, ChartData.of(spec) { null }, 480.0, 288.0, warm)
                        Item(spec, null, rel, spec?.let { ChartData.of(it) { null }.title } ?: o.name, spec?.kindName ?: "Grafik ini tampil utuh di Excel")
                    } else Item(null, anchors.getOrNull(o.index)?.second, rel, o.alt.ifEmpty { o.name }, "")
                } catch (_: Exception) { Item(null, null, rel, o.name, "Tampil utuh di Excel") }
                main.post { if (!closed) { theme = th; items.putAll(out); changed() } }
            }
            main.post { loaded = true }
        }
    }

    private fun later(job: () -> Unit) { try { worker.execute { if (!closed) try { job() } catch (_: Throwable) { main.post { loaded = true } } } } catch (_: java.util.concurrent.RejectedExecutionException) {} }

    fun close() {
        if (closed) return
        closed = true; Perf.removeTrim(trim); main.removeCallbacksAndMessages(null)
        try { worker.execute { try { pkg?.close() } catch (_: Exception) {} } } catch (_: Exception) {}
        worker.shutdown(); items.clear(); pics.evictAll()
    }

    /** Isi sel berubah: grafik membaca ulang nilainya saat digambar berikutnya. */
    fun stale() { stamp++; fed = null }

    fun item(o: SheetObject): Item? = items[key(o)]
    fun data(o: SheetObject): ChartData? { val it = items[key(o)] ?: return null; it.chart?.let { s -> read(it, s, 0L) }; return it.data }

    private fun read(it: Item, s: ChartSpec, now: Long) {
        if (it.stamp == stamp && it.data != null) return
        it.stamp = stamp
        val f = fed ?: feed().also { x -> fed = x }
        val d = try { ChartData.of(s, f.feed(s.visOnly)) } catch (_: Exception) { ChartData.of(s) { null } }
        val old = it.data
        if (old != null && d.same(old)) return
        if (old != null && now > 0 && Motion.on() && d.near(old)) { it.was = it.was?.let { w -> old.mix(w, ease(progress(it.flow, now, FLOW))) } ?: old; it.flow = now } else it.was = null
        it.data = d; it.scene = null
    }

    private fun progress(from: Long, now: Long, ms: Long) = ((now - from).toDouble() / ms).coerceIn(0.0, 1.0)
    private fun ease(t: Double) = 1 - (1 - t) * (1 - t) * (1 - t)

    /**
     * Gambar objek pada [box] (piksel layar); [unit] = piksel layar per satuan lembar. [calm] = lembar sedang diam, boleh
     * tumbuh. true = masih bergerak, minta frame berikutnya.
     */
    fun draw(c: Canvas, o: SheetObject, box: RectF, unit: Float, calm: Boolean, now: Long): Boolean {
        val it = items[key(o)]
        val w = max(0.01, (box.width() / unit).toDouble()); val h = max(0.01, (box.height() / unit).toDouble())
        var moving = false
        val sc: Scene? = if (it == null) card(w, h, "", "") else if (it.chart != null) {
            read(it, it.chart, now)
            if (it.born == 0L) it.born = if (calm && Motion.on() && Power.decorAllowed) now else -1L
            val g = if (it.born < 0) 1.0 else progress(it.born, now, GROW); val t = if (it.was == null) 1.0 else progress(it.flow, now, FLOW)
            moving = g < 1 || t < 1
            if (moving || it.live || it.scene == null || abs(it.w - w) > 0.5 || abs(it.h - h) > 0.5) { it.scene = ChartScene.build(it.chart, it.data!!, w, h, paint, g, it.was, ease(t)); it.w = w; it.h = h; it.live = moving }
            if (t >= 1) it.was = null
            it.scene
        } else {
            if (it.scene == null || abs(it.w - w) > 0.5 || abs(it.h - h) > 0.5) { it.scene = it.anchor?.let { a -> SheetShape.scene(a, w, h, th(), paint) { id -> it.part(id) } } ?: card(w, h, it.title, it.note); it.w = w; it.h = h }
            it.scene
        }
        if (sc == null) return moving
        fading = false; fades = true
        c.save(); c.translate(box.left, box.top); c.scale(unit, unit)
        paint.draw(c, sc) { p -> bitmap(p, unit) }
        c.restore(); fades = false
        return moving || fading
    }

    private var theme: IntArray? = null
    private fun th(): IntArray = theme ?: items.values.firstNotNullOfOrNull { it.chart?.th } ?: StyleBook.theme(null)

    /** Kartu pengganti: isi yang belum dimuat atau yang hanya bisa ditampilkan Excel. */
    private fun card(w: Double, h: Double, title: String, note: String): Scene {
        val sc = Scene(w, h); sc.area(Outline().round(0.0, 0.0, w, h, min(12.0, min(w, h) / 6)), Ink(0xFFF1F3F5.toInt()))
        if (w < 60 || h < 28) return sc
        fun put(s: String, size: Double, y: Double, argb: Int, bold: Boolean) { var t = s; while (t.length > 1 && paint.width(t, size, bold, false, "Calibri") > w - 20) t = t.dropLast(2) + "…"; if (s.isNotEmpty()) sc.ops.add(Scene.Text(t, w / 2, y, size, argb, bold, false, "Calibri", 1)) }
        put(title, 14.0, h / 2 - if (note.isEmpty()) -5.0 else 3.0, 0xFF3C4043.toInt(), true); put(note, 12.0, h / 2 + 15, 0xFF6B7280.toInt(), false)
        return sc
    }

    // ---------- gambar dari paket ----------

    private fun bitmap(p: Scene.Picture, unit: Float): Bitmap? {
        val cut = p.cut; val full = (p.r - p.l) / (if (cut == null) 1.0 else max(0.05, 1 - cut[0] - cut[2])) * unit / coarse
        val need = if (full <= 256) 256 else if (full <= 512) 512 else if (full <= 1024) 1024 else 2048
        val k = pics.get(p.media); wanted[p.media] = android.os.SystemClock.uptimeMillis()
        if ((k == null || k.px < need) && p.media !in waiting && p.media !in broken) {
            waiting.add(p.media)
            val m = p.media
            later {
                // digulir cepat melewati puluhan foto: yang sudah lewat dari layar tidak didekode, yang tampak didahulukan
                if (android.os.SystemClock.uptimeMillis() - (wanted[m] ?: 0L) > 500) { main.post { waiting.remove(m); if (!closed) changed() }; return@later }
                val b = try { pkg?.open(m)?.use { it.readBytes() }?.let { OfficeBitmap.decode(it, need) } } catch (_: OutOfMemoryError) { null } catch (_: Exception) { null }
                main.post {
                    waiting.remove(m); if (closed) return@post
                    if (b == null) broken.add(m) else {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (lost[m]?.let { now - it < 3000 } == true) coarse = min(8, coarse * 2)
                        // resolusi yang dinaikkan saat diperbesar langsung menggantikan yang lama, tanpa berkedip
                        val first = pics.get(m) == null
                        lost[m] = now; pics.put(m, Pic(b, need, if (first) now else 0L))
                    }
                    changed()
                }
            }
        }
        if (k != null && fades && Motion.on()) { val t = (android.os.SystemClock.uptimeMillis() - k.at) / 200f; if (t < 1f) { paint.veil = t.coerceAtLeast(0f); fading = true } }
        return k?.bmp
    }
    /** Ada gambar yang sedang memudar masuk di frame ini. */
    private var fading = false
    private var fades = false
    /** Kapan tiap gambar terakhir digambar di layar. */
    private val wanted = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Kapan tiap gambar terakhir didekode. */
    private val lost = HashMap<String, Long>()

    // ---------- untuk layar besar, dibagikan, dan dicetak ----------

    /** Semua isinya sudah diuraikan (boleh diekspor). */
    var loaded = false; private set

    /** Gambar [sc] pada [r] (dipakai Mode Dokumen); bitmapnya menyusul bila belum ada. */
    fun paint(c: Canvas, sc: Scene, r: RectF, unit: Float) { c.save(); c.translate(r.left, r.top); c.scale(r.width() / sc.w.toFloat(), r.height() / sc.h.toFloat()); paint.draw(c, sc) { p -> bitmap(p, unit) }; c.restore() }

    /** Gambar vektor baru milik pemanggil (aman dipakai thread lain); null = belum dimuat / tidak bisa digambar. */
    fun scene(o: SheetObject, w: Double, h: Double): Scene? {
        val it = items[key(o)] ?: return null
        it.chart?.let { s -> read(it, s, 0L); return ChartScene.build(s, it.data!!, w, h, paint) }
        return it.anchor?.let { a -> SheetShape.scene(a, w, h, th(), paint) { id -> it.part(id) } }
    }

    companion object {
        fun key(o: SheetObject) = o.key
        const val GROW = 820L
        const val FLOW = 420L
    }
}
