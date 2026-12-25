package cloud.depup.office

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout

/** Isi yang membungkus ke baris berikutnya bila tidak muat (kapsul-kapsul kecil). */
internal class FlowRow(ctx: Context, private val gapX: Int, private val gapY: Int) : ViewGroup(ctx) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val max = (MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        val y = flow(max) { v -> v.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), y + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        flow(r - l - paddingLeft - paddingRight, place = { v, x, y -> v.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + v.measuredWidth, paddingTop + y + v.measuredHeight) })
    }

    private inline fun flow(max: Int, place: (View, Int, Int) -> Unit = { _, _, _ -> }, prepare: (View) -> Unit = {}): Int {
        var x = 0; var y = 0; var line = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i); if (v.visibility == GONE) continue
            prepare(v)
            if (x > 0 && x + v.measuredWidth > max) { x = 0; y += line + gapY; line = 0 }
            place(v, x, y)
            x += v.measuredWidth + gapX; line = maxOf(line, v.measuredHeight)
        }
        return y + line
    }
}

/**
 * Kartu "isi asli yang dijaga": apa saja dari berkas Excel asalnya yang tidak tampil di editor tetapi ikut tersimpan.
 * Sebelum disimpan = daftar; sesudahnya = daftar yang sudah DIPERIKSA (dibaca balik dari berkas hasil, [XlsxVerify]) —
 * ikon tiap kapsul berganti centang satu per satu.
 */
internal object SheetKept {
    private fun icon(k: XlsxInventory.Kind): Int = when (k) {
        XlsxInventory.Kind.CHART, XlsxInventory.Kind.SPARK, XlsxInventory.Kind.CHART_SHEET -> R.drawable.ic_chart
        XlsxInventory.Kind.IMAGE -> R.drawable.ic_image
        XlsxInventory.Kind.SHAPE -> R.drawable.ic_shapes
        XlsxInventory.Kind.NOTE -> R.drawable.ic_chat
        XlsxInventory.Kind.TABLE, XlsxInventory.Kind.PIVOT -> R.drawable.ic_grid
        XlsxInventory.Kind.RULE -> R.drawable.ic_palette
        XlsxInventory.Kind.CHECK -> R.drawable.ic_checklist
        XlsxInventory.Kind.SLICER, XlsxInventory.Kind.FILTER -> R.drawable.ic_tune
        XlsxInventory.Kind.LINK -> R.drawable.ic_link
        XlsxInventory.Kind.FORMULA -> R.drawable.ic_fx
        XlsxInventory.Kind.HIDDEN -> R.drawable.ic_eye_off
        XlsxInventory.Kind.FREEZE -> R.drawable.ic_pin
        XlsxInventory.Kind.PAGE -> R.drawable.ic_print
        XlsxInventory.Kind.PROTECT -> R.drawable.ic_lock
        XlsxInventory.Kind.MACRO -> R.drawable.ic_code
    }

    /** null = tidak ada yang perlu disebut. [done] = hasilnya sudah diperiksa. */
    fun view(ctx: Context, items: List<Pair<XlsxInventory.Kind, Int>>, done: Boolean): View? {
        if (items.isEmpty()) return null
        val title = if (done) "Isi aslinya ikut tersimpan" else "Isi asli yang dijaga"
        val sub = if (done) "Berkas hasilnya sudah dibaca ulang dan cocok." else "Tidak semuanya tampil di editor ini, tetapi tetap ada di berkas hasil."
        val box = ctx.vbox().apply {
            background = ctx.shape(C.SURFACE, 16)
            setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(14))
            // pembaca layar: satu kalimat, bukan belasan kapsul
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            isScreenReaderFocusable = true
            contentDescription = "$title: " + items.joinToString(", ") { (k, n) -> XlsxInventory.label(k, n) } + ". $sub"
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val seal = ctx.icon(if (done) R.drawable.ic_verified else R.drawable.ic_shield, C.TEAL, 20)
        head.add(seal, w = ctx.dp(20), h = ctx.dp(20))
        head.add(ctx.vbox().apply { add(ctx.tv(title, 14f, C.TEXT, true)); add(ctx.tv(sub, 12f, C.MUTED), top = 1) }, w = 0, weight = 1f, side = 10)
        box.add(head)
        val flow = FlowRow(ctx, ctx.dp(6), ctx.dp(6))
        val marks = ArrayList<ImageView>()
        for ((k, n) in items) {
            val mark = ctx.icon(icon(k), C.TEAL, 14)
            marks.add(mark)
            flow.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = ctx.shape(C.SURFACE2, 100)
                setPadding(ctx.dp(10), ctx.dp(6), ctx.dp(12), ctx.dp(6))
                add(mark, w = ctx.dp(14), h = ctx.dp(14))
                add(ctx.tv(XlsxInventory.label(k, n), 12.5f, C.TEXT, true).apply { maxLines = 1 }, w = ViewGroup.LayoutParams.WRAP_CONTENT, side = 6)
            })
        }
        box.add(flow, top = 12)
        for (i in 0 until box.childCount) box.getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (!Motion.on() || !Power.decorAllowed) { if (done) marks.forEach { it.setImageResource(R.drawable.ic_check_ok) }; return box }
        // masuk sebagai gelombang menyusul lembarnya; sesudah diperiksa, centang mengalir dari kapsul pertama ke terakhir
        box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                flow.cascadeIn(dyDp = 10, fade = true, delay = 160L)
                if (!done) return
                marks.forEachIndexed { i, m -> m.postDelayed({ tick(m) }, 460L + 48L * minOf(i, 14)) }
                seal.postDelayed({ if (seal.isAttachedToWindow) { seal.boing(0.5f); haptic(seal) } }, 520L + 48L * minOf(marks.size, 14))
            }
            override fun onViewDetachedFromWindow(v: View) {}
        })
        return box
    }

    /** Ikon mengecil lalu muncul lagi sebagai centang (pegas); aman bila lembarnya sudah ditutup. */
    private fun tick(m: ImageView) {
        if (!m.isAttachedToWindow) { m.setImageResource(R.drawable.ic_check_ok); return }
        m.animate().scaleX(0.2f).scaleY(0.2f).setDuration(90L).setInterpolator(Motion.EXIT).withEndAction {
            m.setImageResource(R.drawable.ic_check_ok)
            if (Motion.on() && Power.decorAllowed) m.boing(0.35f) else { m.scaleX = 1f; m.scaleY = 1f }
        }.start()
    }
}
