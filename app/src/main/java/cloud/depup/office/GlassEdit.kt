package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Path
import android.graphics.RectF
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText

/**
 * Kolom teks dengan menu seleksi KACA DepUp ([SelectionGlass]: Potong / Salin / Tempel / Pilih semua) menggantikan
 * bilah mengambang bawaan Android — sama dengan editor dokumen. Pegangan seleksi & kaca pembesar tetap milik sistem.
 * Butuh layar yang memakai [Glass.scaffold]; tanpa itu menu tidak tampil (sistem juga tidak).
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
open class GlassEdit(ctx: Context) : EditText(ctx) {
    /** Dipanggil tiap kursor / pilihan berpindah. */
    var onSel: (() -> Unit)? = null
    private var sysMode: ActionMode? = null
    private var selAt = 0L
    private val selPath = Path()
    private val glassShow = Runnable { showGlass() }

    init {
        customSelectionActionModeCallback = glassCallback()
        customInsertionActionModeCallback = glassCallback()
    }

    // menu bawaan dikosongkan (tidak tampil) — mode seleksi tetap hidup: pegangan, tahan-geser & pembesar jalan
    private fun glassCallback() = object : ActionMode.Callback {
        override fun onCreateActionMode(m: ActionMode, menu: Menu): Boolean {
            menu.clear(); sysMode = m
            removeCallbacks(glassShow); postDelayed(glassShow, 40)
            return true
        }
        override fun onPrepareActionMode(m: ActionMode, menu: Menu): Boolean { menu.clear(); return true }
        override fun onActionItemClicked(m: ActionMode, item: MenuItem) = false
        override fun onDestroyActionMode(m: ActionMode) {
            if (sysMode === m) sysMode = null
            removeCallbacks(glassShow); SelectionGlass.hide(this@GlassEdit)
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onSel?.invoke()
        if (sysMode == null) return
        // menu menyingkir selama pegangan digeser, lalu kembali ke posisi baru
        val now = android.os.SystemClock.uptimeMillis()
        val rapid = now - selAt < 140
        selAt = now
        removeCallbacks(glassShow)
        if (rapid) { SelectionGlass.hide(this); postDelayed(glassShow, 280) } else postDelayed(glassShow, 30)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(glassShow)
        SelectionGlass.hide(this)
        super.onDetachedFromWindow()
    }

    private fun canPaste(): Boolean = try {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).hasPrimaryClip()
    } catch (_: Throwable) { false }

    private fun showGlass() {
        if (sysMode == null || !isFocused || !isAttachedToWindow) return
        val l = layout ?: return
        val n = text?.length ?: 0
        val a = selectionStart.coerceIn(0, n); val b = selectionEnd.coerceIn(0, n)
        val sel = a != b
        val r = RectF()
        if (sel) {
            selPath.reset(); l.getSelectionPath(minOf(a, b), maxOf(a, b), selPath); selPath.computeBounds(r, true)
        } else {
            val line = l.getLineForOffset(a); val x = l.getPrimaryHorizontal(a)
            r.set(x - 1f, l.getLineTop(line).toFloat(), x + 1f, l.getLineBottom(line).toFloat())
        }
        r.offset((totalPaddingLeft - scrollX).toFloat(), (totalPaddingTop - scrollY).toFloat())
        val items = ArrayList<SelectionGlass.Item>()
        fun act(id: Int, keep: Boolean = false): () -> Unit = {
            onTextContextMenuItem(id)
            if (!keep) { sysMode?.finish(); SelectionGlass.hide(this) }
        }
        if (sel) {
            items.add(SelectionGlass.Item("Potong", act(android.R.id.cut), R.drawable.ic_cut))
            items.add(SelectionGlass.Item("Salin", act(android.R.id.copy), R.drawable.ic_copy))
        }
        if (canPaste()) items.add(SelectionGlass.Item("Tempel", act(android.R.id.paste), R.drawable.ic_paste))
        if (!(a == 0 && b == n) && n > 0) items.add(SelectionGlass.Item("Pilih semua", act(android.R.id.selectAll, keep = true), R.drawable.ic_full))
        SelectionGlass.reshow = { showGlass() }
        SelectionGlass.show(this, r, items)
    }
}
