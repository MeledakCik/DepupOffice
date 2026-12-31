package cloud.depup.office

import android.app.Dialog
import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity

/**
 * Halaman bertumpuk di dalam lembar bawah. Kepala lembarnya (ikon yang berputar menjadi panah kembali, judul, keterangan)
 * mengikuti halaman teratas, dan gestur Kembali menggeser halamannya dulu sebelum menutup lembarnya ([leave]).
 */
internal class SheetPages(private val act: AppCompatActivity, private val leave: () -> Unit) {
    /** Satu halaman; [back] dijalankan saat halaman di atasnya ditutup. */
    class Page(val view: View, val name: String, val note: () -> String, val back: () -> Unit = {})

    val pane = FrameLayout(act)
    private val stack = ArrayList<Page>()
    val depth get() = stack.size
    val top: Page get() = stack.last()
    private lateinit var title: TextView
    private lateinit var note: TextView
    private lateinit var badge: ImageView
    private lateinit var arrow: ImageView
    private var dialog: Dialog? = null

    /** Kepala lembar di [b]. */
    fun head(b: LinearLayout, icon: Int, name: String, dismiss: () -> Unit) {
        act.sheetHeader(b, icon, C.TEAL, C.TEAL_BG, name, " ", dismiss)
        val head = b.getChildAt(b.childCount - 1) as LinearLayout; val box = head.getChildAt(0) as FrameLayout; val words = head.getChildAt(1) as LinearLayout
        title = words.getChildAt(0) as TextView; title.maxLines = 1; title.ellipsize = TextUtils.TruncateAt.END; badge = box.getChildAt(0) as ImageView
        note = (if (words.childCount > 1) words.getChildAt(1) as TextView else act.tv("", 13f, C.MUTED).also { words.add(it, top = 2) }).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        arrow = act.icon(R.drawable.ic_back, C.TEAL, 22).apply { alpha = 0f; box.addView(this, FrameLayout.LayoutParams(act.dp(22), act.dp(22), Gravity.CENTER)) }
        box.setOnClickListener { if (stack.size > 1) pop() }; box.isClickable = false; box.isFocusable = false
    }
    fun attach(d: Dialog) { dialog = d; (d as? ComponentDialog)?.let { it.onBackPressedDispatcher.addCallback(it, back) } }

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackProgressed(e: BackEventCompat) {
            val w = pane.width.toFloat(); val p = stack.last().view; val q = stack[stack.size - 2].view; q.visibility = View.VISIBLE
            p.animate().cancel(); q.animate().cancel(); p.translationX = w * 0.32f * e.progress; q.translationX = -w * UNDER * (1f - 0.4f * e.progress)
        }
        override fun handleOnBackCancelled() { slide(stack.last().view, 0f, Motion.MED); slide(stack[stack.size - 2].view, -pane.width * UNDER, Motion.MED) }
        override fun handleOnBackPressed() = pop()
    }
    private fun slide(v: View, x: Float, ms: Long, then: () -> Unit = {}) { if (!Motion.on()) { v.translationX = x; then(); return }; v.animate().translationX(x).setStartDelay(0).setDuration(ms).setInterpolator(Motion.ENTER).withEndAction(then).start() }

    fun push(p: Page) {
        val old = stack.lastOrNull(); stack.add(p); hideKeys(); pane.addView(p.view, FrameLayout.LayoutParams(-1, -1)); header(p)
        if (old == null) return
        old.view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (Motion.on()) p.view.translationX = pane.width.toFloat()
        slide(p.view, 0f, Motion.SLOW); slide(old.view, -pane.width * UNDER, Motion.SLOW) { if (stack.lastOrNull() !== old) old.view.visibility = View.INVISIBLE }
    }
    fun pop() {
        if (stack.size < 2) { leave(); return }
        val p = stack.removeAt(stack.size - 1); val q = stack.last(); hideKeys()
        q.view.animate().cancel(); q.view.visibility = View.VISIBLE; q.view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO; q.back(); header(q)
        slide(q.view, 0f, Motion.MED + 60L); slide(p.view, pane.width.toFloat(), Motion.MED + 60L) { pane.removeView(p.view) }
    }
    /** Judul berganti bersama halamannya; ikonnya berputar menjadi panah kembali. */
    private fun header(p: Page) {
        val deep = stack.size > 1; val box = badge.parent as View; back.isEnabled = deep
        title.morphText(p.name); note.morphText(p.note())
        fun turn(v: View, on: Boolean, r: Float) { if (!Motion.on() || stack.size == 1 && !on) { v.alpha = if (on) 1f else 0f; v.rotation = 0f; return }; v.animate().alpha(if (on) 1f else 0f).rotation(if (on) 0f else r).setDuration(Motion.MED).setInterpolator(Motion.STANDARD).start() }
        turn(badge, !deep, 90f); if (deep && arrow.alpha == 0f) arrow.rotation = -90f; turn(arrow, deep, -90f)
        box.isClickable = deep; box.isFocusable = deep; box.contentDescription = if (deep) "Kembali" else null; box.importantForAccessibility = if (deep) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun rename(name: String) = title.morphText(name)
    fun say(text: String) = note.morphText(text)

    // ---------- papan ketik ----------

    private fun imm() = act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    fun hideKeys() { val v = dialog?.currentFocus ?: return; imm().hideSoftInputFromWindow(v.windowToken, 0); v.clearFocus() }
    fun keys(e: EditText) { e.requestFocus(); e.post { imm().restartInput(e); imm().showSoftInput(e, 0) } }

    private companion object {
        /** Halaman di bawahnya bergeser sejauh ini saat yang baru menutupinya. */
        const val UNDER = 0.22f
    }
}

/** Deretan yang digulir mendatar sampai ke tepi lembar. */
internal fun Context.rolling(l: List<View>, gap: Int = 8): HorizontalScrollView = HorizontalScrollView(this).apply {
    isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; clipToPadding = false
    addView(hbox().apply { setPadding(dp(16), 0, dp(16 - gap).coerceAtLeast(0), 0); clipChildren = false; for (v in l) addView(v, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(gap) }) })
}

/** Gulir [r] sampai [v] berada di tengahnya. */
internal fun center(r: HorizontalScrollView, v: View, smooth: Boolean) { val x = (v.left - (r.width - v.width) / 2).coerceAtLeast(0); if (smooth && Motion.on()) r.smoothScrollTo(x, 0) else r.scrollTo(x, 0) }

/** Pilihan berupa kapsul; yang terpilih berwarna. [flow] = membungkus ke baris berikutnya, selain itu sebaris yang digulir. */
internal class ChipRow(private val ctx: Context, private val labels: List<String>, private var on: Int, flow: Boolean = false, private val before: () -> Unit = {}, private val tint: Int = C.TEAL, private val onTint: Int = C.ON_TEAL, private val pick: (Int) -> Unit) {
    private val chips = labels.mapIndexed { i, w ->
        ctx.tv(w, 13.5f, C.TEXT, true).apply { gravity = Gravity.CENTER; minHeight = ctx.dp(40); setPadding(ctx.dp(14), 0, ctx.dp(14), 0); isClickable = true; isFocusable = true; maxLines = 1; setOnClickListener { haptic(this); before(); set(i); pick(i) }; springPress(0.94f) }
    }
    val view: View = if (flow) FlowRow(ctx, ctx.dp(8), ctx.dp(8)).also { f -> chips.forEach { f.addView(it) } } else ctx.rolling(chips).also { r -> r.onceLaid { chips.getOrNull(on)?.let { center(r, it, false) } } }
    init { paint() }
    fun set(i: Int) { on = i; paint(); (view as? HorizontalScrollView)?.let { r -> chips.getOrNull(on)?.let { center(r, it, true) } } }
    /** Keping ke-[i] ada atau tidak; muncul dan hilangnya pelan. */
    fun show(i: Int, yes: Boolean) {
        val t = chips.getOrNull(i) ?: return; if (t.isEnabled == yes) return
        t.isEnabled = yes; t.animate().cancel(); val live = Motion.on() && t.isAttachedToWindow
        if (yes) { t.visibility = View.VISIBLE; if (live) { t.alpha = 0f; t.scaleX = 0.9f; t.scaleY = 0.9f; t.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.FAST).start() } else { t.alpha = 1f; t.scaleX = 1f; t.scaleY = 1f } }
        else if (live) t.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(Motion.FAST).withEndAction { if (!t.isEnabled) t.visibility = View.GONE }.start() else t.visibility = View.GONE
    }
    private fun paint() { chips.forEachIndexed { i, t -> val x = i == on; t.fillTo(if (x) tint else C.SURFACE, 100); t.setTextColor(if (x) onTint else C.TEXT); t.isSelected = x; t.contentDescription = labels[i] + if (x) ", dipilih" else "" } }
}

/** Saran yang langsung mengisi kotak di atasnya. */
internal fun Context.hintRow(l: List<Pair<String, () -> Unit>>): View = rolling(l.map { (w, go) ->
    tv(w, 13f, C.TEAL, true).apply { gravity = Gravity.CENTER; minHeight = dp(36); maxWidth = dp(180); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(13), 0, dp(13), 0); background = rippleBg(100, C.TEAL_SOFT); isClickable = true; isFocusable = true; contentDescription = "Isi dengan $w"; setOnClickListener { haptic(this); go() }; springPress(0.94f) }
}, 6)
