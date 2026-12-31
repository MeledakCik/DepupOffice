package cloud.depup.office

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.max
import kotlin.math.min

/** Kartu komentar di dekat selnya: muncul memantul dari sudut sel, hilang saat kisi disentuh. */
internal class SheetNoteCard(private val host: FrameLayout) {
    private var card: View? = null

    /** [cell] = kotak sel dalam koordinat [host]. */
    fun show(n: SheetNote, cell: RectF) {
        hide(); val ctx = host.context
        val box = ctx.vbox().apply { background = ctx.raised(C.SURFACE, 18, 6f); setPadding(ctx.dp(16), ctx.dp(12), ctx.dp(16), ctx.dp(14)); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; isClickable = true }
        for ((i, q) in (listOf(n) + n.replies).withIndex()) {
            if (q.author.isNotEmpty()) box.add(ctx.tv(q.author, 12.5f, if (i == 0) C.TEAL else C.MUTED, true), top = if (i == 0) 0 else 10)
            box.add(ctx.tv(q.text, 14f, C.TEXT).apply { setTextIsSelectable(true) }, top = if (q.author.isNotEmpty()) 2 else if (i == 0) 0 else 8)
        }
        val most = min(ctx.dp(288), host.width - ctx.dp(24)); val roll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; addView(box); setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(8)) }
        roll.measure(View.MeasureSpec.makeMeasureSpec(most, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(ctx.dp(260), View.MeasureSpec.AT_MOST))
        val w = roll.measuredWidth; val h = roll.measuredHeight; val gap = ctx.dp(4)
        // di kanan sel bila muat; kalau tidak, di bawahnya, lalu di atasnya
        val right = cell.right + w <= host.width - gap; val below = cell.bottom + h <= host.height - gap
        val x = if (right) cell.right else (cell.right - w).coerceIn(0f, max(0, host.width - w).toFloat()); val y = if (right) cell.top.coerceIn(0f, max(0, host.height - h).toFloat()) else if (below) cell.bottom else max(0f, cell.top - h)
        host.addView(roll, FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.START)); roll.translationX = x; roll.translationY = y; card = roll
        if (!Motion.on()) return
        roll.pivotX = if (right) 0f else (cell.right - x).coerceIn(0f, w.toFloat()); roll.pivotY = if (right || below) 0f else h.toFloat()
        roll.scaleX = 0.7f; roll.scaleY = 0.7f; roll.alpha = 0f
        roll.animate().scaleX(1f).scaleY(1f).setDuration(Motion.SPRING_MS).setInterpolator(Motion.SPRING).start()
        roll.animate().alpha(1f).setDuration(Motion.FAST).start()
    }

    fun hide() {
        val v = card ?: return; card = null
        if (!Motion.on()) { host.removeView(v); return }
        v.animate().cancel(); v.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(110L).setInterpolator(Motion.EXIT).withEndAction { host.removeView(v) }.start()
    }
}

/** Objek lembar → PNG berlatar putih (dibagikan / ditempel ke Word). Dipanggil di latar. */
internal object SheetArtImage {
    fun render(ctx: Context, sc: Scene, scale: Float, bitmap: (Scene.Picture) -> Bitmap?, clear: Boolean = false): Bitmap {
        val k = min(scale, 4096f / max(sc.w, sc.h).toFloat())
        val b = Bitmap.createBitmap(max(1, (sc.w * k).toInt()), max(1, (sc.h * k).toInt()), Bitmap.Config.ARGB_8888); if (!clear) b.eraseColor(Color.WHITE)
        val c = Canvas(b); c.scale(k, k); ScenePaint(ctx).draw(c, sc, bitmap); return b
    }

    /**
     * Pembaca gambar di dalam paket untuk satu pekerjaan latar (cetak/ekspor). [density] = piksel per satuan lembar:
     * tiap gambar didekode sebesar yang dicetak saja.
     */
    fun loader(pk: XlsxPackage, density: Double): (Scene.Picture) -> Bitmap? {
        val got = HashMap<String, Bitmap?>()
        return { p ->
            val c = p.cut; val w = (p.r - p.l) / (if (c == null) 1.0 else max(0.05, 1 - c[0] - c[2])) * density; val px = if (w <= 256) 256 else if (w <= 512) 512 else if (w <= 1024) 1024 else 2048
            got.getOrPut("$px${p.media}") { try { pk.open(p.media)?.use { it.readBytes() }?.let { OfficeBitmap.decode(it, px) } } catch (_: OutOfMemoryError) { null } catch (_: Exception) { null } }
        }
    }

    /** Alat gambar untuk halaman PDF: ± 200 dpi, turun bila seluruh gambarnya melebihi jatah memori. */
    fun printer(ctx: Context, pk: XlsxPackage, grids: List<SheetLayout.Grid>): (Canvas, Scene, RectF) -> Unit {
        val area = grids.sumOf { g -> g.figures.sumOf { f -> f.scene.ops.sumOf { o -> if (o is Scene.Picture) (o.r - o.l) * (o.b - o.t) else 0.0 } } }
        val dens = min(2.1, kotlin.math.sqrt(Perf.bitmapCacheBytes() * 2.0 / 4 / max(1.0, area))); val load = loader(pk, dens); val paint = ScenePaint(ctx)
        return { c, sc, r -> c.save(); c.translate(r.left, r.top); c.scale(r.width() / sc.w.toFloat(), r.height() / sc.h.toFloat()); paint.draw(c, sc, load); c.restore() }
    }

    /** Berkas gambar untuk Word: foto disalin apa adanya; grafik & bentuk menjadi PNG tajam. */
    fun file(ctx: Context, pk: XlsxPackage, f: SheetLayout.Figure): Pair<String, ByteArray>? = try {
        val one = f.scene.ops.singleOrNull() as? Scene.Picture; val ext = one?.media?.substringAfterLast('.')?.lowercase()
        if (one != null && one.cut == null && one.mask == null && one.alpha >= 1 && ext in setOf("png", "jpg", "jpeg", "gif")) ext!! to pk.open(one.media)!!.use { it.readBytes() }
        else "png" to png(ctx, f.scene, 2.5f, false, loader(pk, 2.5))
    } catch (_: OutOfMemoryError) { null } catch (_: Exception) { null }

    fun png(ctx: Context, sc: Scene, scale: Float, clear: Boolean, bitmap: (Scene.Picture) -> Bitmap? = { null }): ByteArray {
        val b = render(ctx, sc, scale, bitmap, clear); val out = java.io.ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, out); b.recycle(); return out.toByteArray()
    }
}

/** Baris berisi nilai titik yang sedang disentuh di [ChartView]. */
internal fun Context.chartReadout(): Pair<View, (String?) -> Unit> {
    val hint = "Ketuk atau geser jari di grafiknya untuk membaca nilai"
    val t = tv(hint, 13f, C.MUTED).apply { gravity = Gravity.CENTER; minHeight = dp(34); maxLines = 2; background = shape(C.SURFACE2, 100); setPadding(dp(14), dp(7), dp(14), dp(7)); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    val row = LinearLayout(this).apply { gravity = Gravity.CENTER; addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
    var on = false
    return row to { s ->
        val now = s != null; if (now != on) { on = now; t.setTextColor(if (now) C.TEXT else C.MUTED); t.background = shape(if (now) C.TEAL_BG else C.SURFACE2, 100) }
        val x = s ?: hint; if (t.text.toString() != x) t.text = x
    }
}
