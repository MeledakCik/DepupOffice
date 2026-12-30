package cloud.depup.office

import android.graphics.Color
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * Menu seleksi teks (Potong / Salin / Tempel / Pilih semua) sebagai kapsul KACA hidup yang membaca isi layar
 * real-time (lihat [GlassScaffold.addFloating]): kaca terang di tema terang (seperti menu iOS 26), kaca gelap berasap
 * di tema gelap — tiap aksi berikon biru DepUp. Dulu kapsul hitam pekat yang mirip bilah "Tempel" bawaan Android.
 * Menggantikan bilah mengambang bawaan Android; pegangan seleksi & kaca pembesar tetap milik sistem.
 *
 * Satu menu untuk seluruh layar: muncul memantul di atas seleksi (atau di bawahnya bila terlalu dekat bilah atas),
 * berpindah mulus saat seleksi berpindah, dan memudar saat seleksi hilang / digeser / layar digulir.
 */
object SelectionGlass {
    private const val INK = 0xFF1C1C1F.toInt()

    class Item(val label: String, val action: () -> Unit, val icon: Int = 0)

    private var cap: GlassSurface? = null
    private var row: LinearLayout? = null
    private var owner: View? = null

    /** Cara menampilkan ulang menu untuk pemilik terakhir (dipakai sesudah gulir berhenti). */
    var reshow: (() -> Unit)? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val reshowRun = Runnable { reshow?.invoke() }

    /** Isi digulir: menu menyingkir dan muncul lagi ~300 ms sesudah gulir berhenti. */
    fun scrolled(v: View) {
        if (cap == null && pop == null && !main.hasCallbacks(reshowRun)) return
        if (cap != null || pop != null) hide()
        main.removeCallbacks(reshowRun)
        main.postDelayed(reshowRun, 300)
    }

    /** Titik layar ini jatuh di kapsul menu? */
    fun hit(x: Float, y: Float): Boolean {
        val r = android.graphics.Rect()
        return cap?.getGlobalVisibleRect(r) == true && r.contains(x.toInt(), y.toInt())
    }

    /** Menu sedang tampil untuk [v]? */
    fun showingFor(v: View) = (cap != null && owner === v) || (pop != null && popOwner === v)

    /**
     * Tampilkan menu untuk [anchor] di dekat [local] (kotak seleksi dalam koordinat [anchor], sebelum transformasi
     * zoom). Item kosong → menu disembunyikan. Di jendela tanpa scaffold kaca (dialog, lembar bawah) menu tampil
     * sebagai kapsul mengambang dengan rupa yang sama.
     */
    fun show(anchor: View, local: RectF, items: List<Item>) {
        if (items.isEmpty()) { hide(); return }
        val sc = GlassContent.find(anchor.rootView)?.parent as? GlassScaffold
        if (sc == null) { showPopup(anchor, local, items); return }
        // kotak seleksi → koordinat scaffold (memperhitungkan zoom/skala & gulir semua induk)
        val r = RectF(local); SelectionKit.localToSc(anchor, sc).mapRect(r)
        showInScaffold(anchor, sc, r, items)
    }

    /** Seperti [show], tetapi [r] sudah dalam koordinat scaffold (seleksi yang melintasi beberapa paragraf). */
    fun showAt(anchor: View, sc: GlassScaffold, r: RectF, items: List<Item>) {
        if (items.isEmpty()) { hide(); return }
        showInScaffold(anchor, sc, RectF(r), items)
    }

    // ---- lebih banyak tindakan daripada lebar layar: kapsul berhalaman, seperti menu iOS ----
    private var page = 0
    private var pageKey = ""
    private var pageDir = 0
    private const val ARROW = 44

    /** Bagi [items] ke halaman-halaman selebar [max] px; panah ‹ › sudah diperhitungkan. */
    private fun pagesOf(ctx: android.content.Context, items: List<Item>, max: Int): List<List<Item>> {
        val p = android.text.TextPaint().apply { textSize = 14f * ctx.resources.displayMetrics.scaledDensity; try { typeface = Fonts.label(ctx) } catch (_: Throwable) {} }
        val w = items.map { maxOf(ctx.dp(48), kotlin.math.ceil(p.measureText(it.label)).toInt() + ctx.dp(if (it.icon != 0) 48 else 28)) + ctx.dp(1) }
        if (w.sum() <= max) return listOf(items)
        val out = ArrayList<List<Item>>()
        var from = 0
        while (from < items.size) {
            val room = max - if (from > 0) ctx.dp(ARROW) else 0
            var to = from; var used = 0
            while (to < items.size && used + w[to] <= room - (if (to < items.size - 1) ctx.dp(ARROW) else 0)) used += w[to++]
            if (to == from) to++
            out.add(items.subList(from, to)); from = to
        }
        return out
    }

    /** Halaman yang tampil dari [items], ditambah panah untuk berpindah; [again] menampilkan ulang di tempat yang sama. */
    private fun paged(ctx: android.content.Context, items: List<Item>, max: Int, again: () -> Unit): List<Item> {
        val key = items.joinToString("|") { it.label }
        if (key != pageKey) { pageKey = key; page = 0; pageDir = 0 }
        val all = pagesOf(ctx, items, max)
        if (all.size == 1) return all[0]
        page = page.coerceIn(all.indices)
        val out = ArrayList<Item>(all[page])
        fun go(d: Int) = { page += d; pageDir = d; again() }
        if (page > 0) out.add(0, Item("", go(-1), R.drawable.ic_back))
        if (page < all.lastIndex) out.add(Item("", go(1), R.drawable.ic_chev))
        return out
    }

    /** Ganti isi baris; pindah halaman = isinya bergeser searah panahnya. */
    private fun refill(lr: LinearLayout, items: List<Item>, dark: Boolean) {
        val d = pageDir; pageDir = 0
        if (d == 0) fillRow(lr, items, dark) else lr.swapContent(d * 10, 0) { fillRow(lr, items, dark) }
    }

    /** Isi kapsul: sel ikon biru + label, dipisah garis tipis. */
    private fun fillRow(lr: LinearLayout, items: List<Item>, dark: Boolean) {
        val ctx = lr.context
        val fg = if (dark) Color.WHITE else C.TEXT
        val iconFg = if (dark) 0xFFA9BEFF.toInt() else C.ACCENT
        lr.removeAllViews()
        items.forEachIndexed { i, it ->
            if (i > 0) lr.addView(View(ctx).apply { setBackgroundColor(if (dark) 0x33FFFFFF else 0x1F000000) },
                LinearLayout.LayoutParams(ctx.dp(1), ctx.dp(18)))
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                if (it.label.isEmpty()) setPadding(ctx.dp(13), 0, ctx.dp(13), 0) else setPadding(ctx.dp(if (it.icon != 0) 11 else 14), 0, ctx.dp(14), 0)
                minimumWidth = ctx.dp(if (it.label.isEmpty()) ARROW else 48)
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(if (dark) 0x33FFFFFF else 0x1F1652F6), null,
                    android.graphics.drawable.ColorDrawable(Color.WHITE))
                isClickable = true
                contentDescription = it.label.ifEmpty { if (it.icon == R.drawable.ic_back) "Tindakan sebelumnya" else "Tindakan lainnya" }
                setOnClickListener { _ -> haptic(this); it.action() }
            }
            if (it.icon != 0) cell.addView(ctx.icon(it.icon, iconFg, 17).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                LinearLayout.LayoutParams(ctx.dp(17), ctx.dp(17)).apply { marginEnd = if (it.label.isEmpty()) 0 else ctx.dp(6) })
            if (it.label.isNotEmpty()) cell.addView(TextView(ctx).apply {
                text = it.label
                textSize = 14f
                setTextColor(fg)
                try { typeface = Fonts.label(ctx) } catch (_: Throwable) {}
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            lr.addView(cell, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        }
    }

    private fun showInScaffold(anchor: View, sc: GlassScaffold, r: RectF, items: List<Item>) {
        if (!sc.isAttachedToWindow || sc.width == 0) return
        hidePopup()
        val ctx = anchor.context

        val c = cap
        val existing = c != null && c.parent === sc
        val dark = C.dark
        val surface = if (existing) c!! else GlassSurface(ctx).apply {
            tintColor = { if (C.dark) INK else Color.WHITE }
            // cukup pekat supaya tulisan menu tetap terbaca di atas teks dokumen yang rapat
            tintAlpha = if (dark) 232 else 240
            liquidTint = 0.80f
            darkGlass = dark
            corner = ctx.dp(100).toFloat()
            elevation = ctx.dp(10).toFloat()
            outlineSpotShadowColor = 0x59000000
            outlineAmbientShadowColor = 0x33000000
            isClickable = true
        }
        val lr = row ?: LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(6), 0, ctx.dp(6), 0)
        }
        if (!existing) surface.addView(lr, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, ctx.dp(44)))
        refill(lr, paged(ctx, items, sc.width - ctx.dp(32)) { showInScaffold(anchor, sc, r, items) }, dark)
        row = lr

        // ukur dulu supaya bisa diletakkan tepat di atas / bawah seleksi
        lr.measure(View.MeasureSpec.makeMeasureSpec(sc.width, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(ctx.dp(44), View.MeasureSpec.EXACTLY))
        val w = lr.measuredWidth; val h = ctx.dp(44)
        val gap = ctx.dp(12)
        val topLimit = (if (sc.topBar.visibility == View.VISIBLE) sc.topBar.bottom + sc.topBar.translationY.toInt() else 0) + ctx.dp(6)
        val botLimit = (if (sc.bottomBar.visibility == View.VISIBLE) sc.bottomBar.top + sc.bottomBar.translationY.toInt() else sc.height) - ctx.dp(6)
        var y = r.top - gap - h
        if (y < topLimit) y = r.bottom + gap + ctx.dp(14)          // di bawah seleksi (melewati pegangan)
        y = y.coerceIn(topLimit.toFloat(), max(topLimit, botLimit - h).toFloat())
        val margin = ctx.dp(10)
        val x = (r.centerX() - w / 2f).coerceIn(margin.toFloat(), max(margin, sc.width - w - margin).toFloat())

        val lp = FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.START).apply { leftMargin = 0; topMargin = 0 }
        if (!existing) {
            ViewSprings.peek(surface)?.finish()
            surface.translationX = x; surface.translationY = y
            sc.addFloating(surface, lp)
            cap = surface; owner = anchor; lastHost = java.lang.ref.WeakReference(anchor)
            if (Motion.on()) {
                // kaca mewujud ala Liquid Glass (pembiasan & blur tumbuh dari nol) sambil membesar dengan pegas
                surface.materializeNow(0f); lr.alpha = 0f
                surface.pivotX = w / 2f; surface.pivotY = if (y > r.top) 0f else h.toFloat()
                sc.holdWhole(Motion.SPRING_MS + 200L)
                val sp = ViewSprings.of(surface)
                sp.to(sp.sc, 1f, Springs.K_BOING, 0.6f, from = 0.88f)
                surface.materializeTo(1f, Motion.MED + 120L, Motion.STANDARD, lr)
            }
        } else {
            surface.layoutParams = lp
            owner = anchor; lastHost = java.lang.ref.WeakReference(anchor)
            surface.animate().cancel()
            surface.alpha = 1f
            surface.materializeNow(1f); lr.alpha = 1f
            // sudah tampil: meluncur ke posisi baru (kata → kalimat, pindah paragraf). Pegas di-RETARGET: bila menu
            // masih bergerak / mengecil, kecepatannya terbawa — tidak melompat atau mulai ulang.
            val sp = ViewSprings.of(surface)
            if (Motion.on()) sc.holdWhole(Motion.SPRING_SOFT_MS + 200L)
            sp.to(sp.sc, 1f, Springs.K_BOING, 0.6f)
            sp.to(sp.tx, x, Springs.K_SHIFT, Springs.Z_SHIFT)
            sp.to(sp.ty, y, Springs.K_SHIFT, Springs.Z_SHIFT)
        }
    }

    /** Sembunyikan (memudar & mengecil sedikit). [only] = hanya bila menu milik tampilan ini. */
    fun hide(only: View? = null) {
        if (pop != null && (only == null || popOwner === only)) {
            if (only != null) { main.removeCallbacks(reshowRun); reshow = null }
            hidePopup()
        }
        val c = cap ?: return
        if (only != null && owner !== only) return
        page = 0
        if (only != null) { main.removeCallbacks(reshowRun); reshow = null }
        cap = null; row = null; owner = null
        val sc = c.parent as? GlassScaffold
        val gone = { if (c.parent != null) (c.parent as? GlassScaffold)?.removeFloating(c) ?: (c.parent as? android.view.ViewGroup)?.removeView(c) }
        if (!Motion.on() || sc == null) { gone(); return }
        sc.holdWhole(Motion.FAST + 200L)
        c.animate().cancel()
        // kaca melebur (kebalikan mewujud) sambil mengecil sedikit — pegas, jadi menyambung dari gerak yang sedang jalan
        val sp = ViewSprings.of(c)
        sp.to(sp.sc, 0.94f, 700f, 1f)
        c.materializeTo(0f, Motion.FAST + 60L, Motion.EXIT, c.getChildAt(0)) { gone() }
        c.postDelayed({ gone() }, Motion.FAST + 200L)
    }

    // ---------------------------------------------------------------------------------------------
    // Jendela tanpa scaffold kaca (dialog, lembar bawah): kapsul mengambang di PopupWindow, rupa sama
    // ---------------------------------------------------------------------------------------------
    private var pop: android.widget.PopupWindow? = null
    private var popRow: LinearLayout? = null
    private var popOwner: View? = null

    /** View yang terakhir memasang menu (lemah) — penanda Activity pemilik [reshow]. */
    private var lastHost: java.lang.ref.WeakReference<View>? = null

    /**
     * Activity [a] dihancurkan: lepas kapsul, popup & [reshow] miliknya. [reshow] menangkap layar pemasangnya —
     * dulu tetap tertahan di objek statis ini setelah layar ditutup (ES-07).
     */
    fun release(a: android.app.Activity) {
        val host = lastHost?.get()
        val mine = SelectionKit.ownedBy(owner, a) || SelectionKit.ownedBy(popOwner, a) || host == null || SelectionKit.ownedBy(host, a)
        if (!mine) return
        main.removeCallbacks(reshowRun); reshow = null; lastHost = null
        hidePopup()
        val c = cap ?: return
        cap = null; row = null; owner = null
        c.animate().cancel()
        (c.parent as? android.view.ViewGroup)?.removeView(c)
    }

    private fun hidePopup() {
        val p = pop ?: return
        pop = null; popRow = null; popOwner = null
        try { p.dismiss() } catch (_: Throwable) {}
    }

    private fun showPopup(anchor: View, local: RectF, items: List<Item>) {
        if (!anchor.isAttachedToWindow || anchor.windowToken == null) return
        if (cap != null) hide()                      // kapsul kaca milik layar lain
        val ctx = anchor.context
        val dark = C.dark
        val root = anchor.rootView
        if (root.width == 0) return
        // koordinat jendela (sama dengan yang dipakai PopupWindow untuk jendela anak)
        val m = android.graphics.Matrix(); anchor.transformMatrixToGlobal(m)
        val r = RectF(local); m.mapRect(r)

        val p0 = pop?.takeIf { it.isShowing && popOwner?.windowToken === anchor.windowToken }
        if (p0 == null) hidePopup()
        val lr = (if (p0 != null) popRow else null) ?: LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(6), 0, ctx.dp(6), 0)
        }
        refill(lr, paged(ctx, items, root.width - ctx.dp(32)) { showPopup(anchor, local, items) }, dark)
        val h = ctx.dp(44)
        lr.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        val w = lr.measuredWidth
        val gap = ctx.dp(12)
        val edge = ctx.dp(6)
        var y = r.top - gap - h
        if (y < edge) y = r.bottom + gap + ctx.dp(14)
        y = y.coerceIn(edge.toFloat(), max(edge, root.height - h - edge).toFloat())
        val margin = ctx.dp(10)
        val x = (r.centerX() - w / 2f).coerceIn(margin.toFloat(), max(margin, root.width - w - margin).toFloat())

        popOwner = anchor; lastHost = java.lang.ref.WeakReference(anchor)
        if (p0 != null) { p0.update(x.toInt(), y.toInt(), w, h); return }
        val bg = G2Drawable().apply {
            cornerRadius = ctx.dp(100).toFloat()
            setColor(if (dark) 0xF51C1C1F.toInt() else 0xFCFFFFFF.toInt())
            setStroke(ctx.dp(1).coerceAtLeast(1) / 2 + 1, if (dark) 0x26FFFFFF else 0x12000000)
        }
        val pw = android.widget.PopupWindow(lr, w, h, false).apply {
            setBackgroundDrawable(bg)
            elevation = ctx.dp(10).toFloat()
            isTouchable = true
            isOutsideTouchable = false
            inputMethodMode = android.widget.PopupWindow.INPUT_METHOD_NOT_NEEDED
            animationStyle = 0
        }
        try { pw.showAtLocation(root, Gravity.TOP or Gravity.START, x.toInt(), y.toInt()) } catch (_: Throwable) { popOwner = null; return }
        pop = pw; popRow = lr
        if (Motion.on()) {
            lr.alpha = 0f; lr.scaleX = 0.9f; lr.scaleY = 0.9f
            lr.pivotX = w / 2f; lr.pivotY = if (y > r.top) 0f else h.toFloat()
            lr.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.SPRING_MS).setInterpolator(Motion.SPRING).start()
        }
    }
}
