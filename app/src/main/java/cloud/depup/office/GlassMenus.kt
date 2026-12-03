package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.text.method.PasswordTransformationMethod
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewTreeObserver
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView

/**
 * Menu Potong / Salin / Tempel / Pilih semua yang SERAGAM di seluruh aplikasi: kapsul kaca DepUp ([SelectionGlass])
 * menggantikan bilah mengambang bawaan Android di
 * - kolom teks biasa & teks yang bisa diseleksi ([glassMenu]) — juga di dialog dan lembar bawah,
 * - halaman dokumen mode baca ([GlassWebView]).
 * Editor dokumen ([ParaEdit]) dan [GlassEdit] sudah punya menu kaca sendiri.
 */
object GlassMenus {
    const val CUT = 1
    const val COPY = 2
    const val PASTE = 3
    const val ALL = 4
    const val SHARE = 5

    fun label(kind: Int) = when (kind) { CUT -> "Potong"; COPY -> "Salin"; PASTE -> "Tempel"; SHARE -> "Bagikan"; else -> "Pilih semua" }
    fun icon(kind: Int) = when (kind) { CUT -> R.drawable.ic_cut; COPY -> R.drawable.ic_copy; PASTE -> R.drawable.ic_paste; SHARE -> R.drawable.ic_share; else -> R.drawable.ic_full }

    fun canPaste(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).hasPrimaryClip()
    } catch (_: Throwable) { false }

    /**
     * Jenis aksi sebuah butir menu sistem (TextView memakai id android.R; WebView/Chromium memakai id sendiri, jadi
     * dikenali dari nama sumber dayanya, lalu dari judulnya). 0 = aksi lain (Bagikan, Terjemahkan, …) — tidak ditampilkan.
     */
    fun kindOf(ctx: Context, it: MenuItem): Int {
        when (it.itemId) {
            android.R.id.cut -> return CUT
            android.R.id.copy -> return COPY
            android.R.id.paste -> return PASTE
            android.R.id.selectAll -> return ALL
            android.R.id.pasteAsPlainText -> return -PASTE
        }
        val name = try { ctx.resources.getResourceEntryName(it.itemId).lowercase() } catch (_: Throwable) { "" }
        when {
            name.endsWith("paste_as_plain_text") -> return -PASTE
            name.endsWith("_cut") -> return CUT
            name.endsWith("_copy") -> return COPY
            name.endsWith("_paste") -> return PASTE
            name.endsWith("select_all") -> return ALL
            name.endsWith("_share") -> return SHARE
        }
        return when (it.title?.toString()?.trim()?.lowercase()) {
            "cut", "potong" -> CUT
            "copy", "salin" -> COPY
            "paste", "tempel" -> PASTE
            "select all", "pilih semua" -> ALL
            "share", "bagikan" -> SHARE
            else -> 0
        }
    }
}

/**
 * Pasang menu kaca DepUp di kolom/teks ini. Menu bawaan dikosongkan (tidak tampil) sementara mode seleksi Android
 * tetap hidup — pegangan, tahan-geser & kaca pembesar jalan seperti biasa.
 */
fun <T : TextView> T.glassMenu(): T {
    if (this is GlassEdit) return this
    val g = TextGlass(this)
    customSelectionActionModeCallback = g.callback()
    if (this is EditText) customInsertionActionModeCallback = g.callback()
    return this
}

/** Menu kaca untuk sembarang TextView (perpindahan seleksi dipantau tiap bingkai selama mode seleksi hidup). */
private class TextGlass(private val tv: TextView) {
    private var mode: ActionMode? = null
    private var lastA = -1
    private var lastB = -1
    private var selAt = 0L
    private val path = android.graphics.Path()
    private val showRun = Runnable { show() }
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        if (mode != null) {
            val a = tv.selectionStart; val b = tv.selectionEnd
            if (a != lastA || b != lastB) { lastA = a; lastB = b; moved() }
        }
        true
    }
    private val scroll = ViewTreeObserver.OnScrollChangedListener { if (mode != null && SelectionGlass.showingFor(tv)) SelectionGlass.scrolled(tv) }

    fun callback() = object : ActionMode.Callback {
        override fun onCreateActionMode(m: ActionMode, menu: Menu): Boolean {
            menu.clear()
            if (mode == null) {
                tv.viewTreeObserver.addOnPreDrawListener(preDraw)
                tv.viewTreeObserver.addOnScrollChangedListener(scroll)
            }
            mode = m
            lastA = tv.selectionStart; lastB = tv.selectionEnd
            tv.removeCallbacks(showRun); tv.postDelayed(showRun, 40)
            return true
        }
        override fun onPrepareActionMode(m: ActionMode, menu: Menu): Boolean { menu.clear(); return true }
        override fun onActionItemClicked(m: ActionMode, item: MenuItem) = false
        override fun onDestroyActionMode(m: ActionMode) {
            if (mode !== m) return
            mode = null
            tv.viewTreeObserver.removeOnPreDrawListener(preDraw)
            tv.viewTreeObserver.removeOnScrollChangedListener(scroll)
            tv.removeCallbacks(showRun)
            SelectionGlass.hide(tv)
        }
    }

    /** Pegangan digeser: menu menyingkir, lalu kembali ke posisi baru. */
    private fun moved() {
        val now = android.os.SystemClock.uptimeMillis()
        val rapid = now - selAt < 140
        selAt = now
        tv.removeCallbacks(showRun)
        if (rapid) { SelectionGlass.hide(tv); tv.postDelayed(showRun, 280) } else tv.postDelayed(showRun, 30)
    }

    private fun show() {
        val m = mode ?: return
        if (!tv.isAttachedToWindow) return
        val l = tv.layout ?: return
        val n = tv.text?.length ?: 0
        val a = tv.selectionStart.coerceIn(0, n); val b = tv.selectionEnd.coerceIn(0, n)
        val sel = a != b
        val r = RectF()
        if (sel) {
            path.reset(); l.getSelectionPath(minOf(a, b), maxOf(a, b), path); path.computeBounds(r, true)
        } else {
            val line = l.getLineForOffset(a); val x = l.getPrimaryHorizontal(a)
            r.set(x - 1f, l.getLineTop(line).toFloat(), x + 1f, l.getLineBottom(line).toFloat())
        }
        r.offset((tv.totalPaddingLeft - tv.scrollX).toFloat(), (tv.totalPaddingTop - tv.scrollY).toFloat())
        val editable = tv is EditText && tv.isEnabled
        val secret = tv.transformationMethod is PasswordTransformationMethod
        val items = ArrayList<SelectionGlass.Item>()
        fun add(kind: Int, id: Int, keep: Boolean = false) = items.add(SelectionGlass.Item(GlassMenus.label(kind), {
            tv.onTextContextMenuItem(id)
            if (!keep) { m.finish(); SelectionGlass.hide(tv) }
        }, GlassMenus.icon(kind)))
        if (sel && editable && !secret) add(GlassMenus.CUT, android.R.id.cut)
        if (sel && !secret) add(GlassMenus.COPY, android.R.id.copy)
        if (editable && GlassMenus.canPaste(tv.context)) add(GlassMenus.PASTE, android.R.id.paste)
        if (n > 0 && !(minOf(a, b) == 0 && maxOf(a, b) == n)) add(GlassMenus.ALL, android.R.id.selectAll, keep = true)
        SelectionGlass.reshow = { show() }
        SelectionGlass.show(tv, r, items)
    }
}

/**
 * WebView (dokumen mode baca) dengan menu seleksi kaca DepUp. Chromium mengisi menunya sendiri; butir yang dikenali
 * (Potong / Salin / Tempel / Pilih semua) dipindah ke kapsul kaca dan menu bawaan dikosongkan. Bila tidak ada satu pun
 * yang dikenali, menu bawaan dibiarkan apa adanya (tidak pernah kehilangan menu).
 */
@SuppressLint("ViewConstructor")
open class GlassWebView(ctx: Context) : WebView(ctx), GlassInsetAware {
    private var insTop = -1
    private var insBottom = -1

    /** Halaman mengalir di balik bilah kaca: jarak aman diberikan sebagai padding body (piksel CSS). */
    override fun glassInsets(top: Int, bottom: Int) {
        if (top == insTop && bottom == insBottom) return
        insTop = top; insBottom = bottom
        pushInsets()
    }

    /** Terapkan ulang jarak aman (dipanggil juga setiap halaman selesai dimuat). */
    fun pushInsets() {
        if (insTop < 0 || width <= 0) return
        // px layar → px CSS: lebar tampilan / lebar viewport CSS (berlaku juga untuk halaman Word yang diperkecil)
        evaluateJavascript(
            "(function(t,b,w){var d=document.body;if(!d)return;var s=w/(window.innerWidth||w);" +
                "d.style.paddingTop=(t/s)+'px';d.style.paddingBottom=(b/s)+'px';})($insTop,$insBottom,$width)", null
        )
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w != ow) pushInsets()
    }

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
        if (callback == null || type != ActionMode.TYPE_FLOATING) return super.startActionMode(callback, type)
        return super.startActionMode(WebGlass(this, callback), type)
    }
}

private class WebGlass(private val view: View, private val inner: ActionMode.Callback) : ActionMode.Callback2() {
    /** Butir menu Chromium yang dikenali: jenis → butir aslinya (dipakai untuk menjalankan aksinya). */
    private var items = LinkedHashMap<Int, MenuItem>()
    private var mode: ActionMode? = null
    private var taken = false
    private val rect = Rect()
    private val last = Rect()
    private var selAt = 0L
    private val showRun = Runnable { show() }
    private val scroll = ViewTreeObserver.OnScrollChangedListener { if (taken && SelectionGlass.showingFor(view)) SelectionGlass.scrolled(view) }

    /** Ambil butir yang dikenali dari [menu], lalu kosongkan menu bawaan. false = tidak ada yang dikenali. */
    private fun capture(menu: Menu): Boolean {
        if (menu.size() == 0) return taken
        val found = LinkedHashMap<Int, MenuItem>()
        var plain: MenuItem? = null
        for (i in 0 until menu.size()) {
            val it = menu.getItem(i)
            if (!it.isVisible || !it.isEnabled) continue
            when (val k = GlassMenus.kindOf(view.context, it)) {
                -GlassMenus.PASTE -> plain = it
                0 -> {}
                else -> if (!found.containsKey(k)) found[k] = it
            }
        }
        if (!found.containsKey(GlassMenus.PASTE)) plain?.let { found[GlassMenus.PASTE] = it }
        if (found.isEmpty()) return false
        items = found
        menu.clear()
        return true
    }

    override fun onCreateActionMode(m: ActionMode, menu: Menu): Boolean {
        if (!inner.onCreateActionMode(m, menu)) return false
        mode = m
        taken = capture(menu)
        if (taken) {
            view.viewTreeObserver.addOnScrollChangedListener(scroll)
            view.removeCallbacks(showRun); view.postDelayed(showRun, 40)
        }
        return true
    }

    override fun onPrepareActionMode(m: ActionMode, menu: Menu): Boolean {
        val r = inner.onPrepareActionMode(m, menu)
        // Chromium baru mengisi menunya di sini (bukan di onCreate): ambil alih begitu butirnya dikenali
        if (!taken) {
            if (!capture(menu)) return r
            taken = true
            view.viewTreeObserver.addOnScrollChangedListener(scroll)
        } else capture(menu)
        view.removeCallbacks(showRun); view.postDelayed(showRun, 30)
        return true
    }

    override fun onActionItemClicked(m: ActionMode, item: MenuItem) = inner.onActionItemClicked(m, item)

    override fun onDestroyActionMode(m: ActionMode) {
        inner.onDestroyActionMode(m)
        if (mode === m) mode = null
        if (taken) {
            view.viewTreeObserver.removeOnScrollChangedListener(scroll)
            view.removeCallbacks(showRun)
            SelectionGlass.hide(view)
        }
        taken = false
    }

    override fun onGetContentRect(m: ActionMode, v: View, outRect: Rect) {
        if (inner is ActionMode.Callback2) inner.onGetContentRect(m, v, outRect) else super.onGetContentRect(m, v, outRect)
        if (!taken || outRect == last) return
        last.set(outRect)
        // seleksi berpindah (pegangan digeser): menu menyingkir, lalu kembali di posisi baru
        val now = android.os.SystemClock.uptimeMillis()
        val rapid = now - selAt < 140
        selAt = now
        view.removeCallbacks(showRun)
        if (rapid) { SelectionGlass.hide(view); view.postDelayed(showRun, 280) } else view.postDelayed(showRun, 30)
    }

    private fun show() {
        val m = mode ?: return
        if (!taken || !view.isAttachedToWindow) return
        if (inner is ActionMode.Callback2) inner.onGetContentRect(m, view, rect) else rect.set(0, 0, view.width, view.height)
        val list = ArrayList<SelectionGlass.Item>()
        for (k in intArrayOf(GlassMenus.CUT, GlassMenus.COPY, GlassMenus.PASTE, GlassMenus.SHARE, GlassMenus.ALL)) {
            val it = items[k] ?: continue
            list.add(SelectionGlass.Item(GlassMenus.label(k), {
                if (k != GlassMenus.ALL) SelectionGlass.hide(view)
                inner.onActionItemClicked(m, it)
            }, GlassMenus.icon(k)))
        }
        SelectionGlass.reshow = { show() }
        SelectionGlass.show(view, RectF(rect), list)
    }
}
