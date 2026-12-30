package cloud.depup.office

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Locale

// =============================================================================================
// Rupa komentar & catatan yang sama di editor Word dan di mode baca
// =============================================================================================

/** Bagian terakhir sebuah baris: jaraknya hanya ke tetangga kirinya, tepi kanannya rata dengan baris lain. */
internal fun LinearLayout.addLast(v: View, gap: Int, w: Int = 0, h: Int = WRAP, weight: Float = 0f) {
    add(v, w = w, h = h, weight = weight, side = gap)
    (v.layoutParams as LinearLayout.LayoutParams).marginEnd = 0
}

/** Waktu komentar. Word menulis waktu setempat walau berakhiran Z. */
internal fun commentWhen(d: String?): String {
    if (d.isNullOrBlank()) return ""
    val ms = try { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).parse(d.take(19))?.time } catch (_: Exception) { null } ?: return ""
    return Files.relTime(ms)
}

internal fun Context.commentAvatar(letters: String, tone: Int, size: Int): TextView = tv(letters, size * 0.4f, Color.WHITE, true).apply {
    gravity = Gravity.CENTER; includeFontPadding = false; setLineSpacing(0f, 1f)
    textSize = size * 0.4f
    background = shape(tone, 100)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** Satu pesan di percakapan: avatar, penulis, waktu; [side] = tombol di kanan namanya, [body] mengisi bagian bawahnya. */
internal fun Context.commentRow(c: DocComment, tone: Int, side: View? = null, body: LinearLayout.() -> Unit): LinearLayout {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6)) }
    row.add(commentAvatar(CommentTones.initials(c.author, c.initials), tone, 34), w = dp(34), h = dp(34))
    val col = vbox()
    val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    top.add(vbox().apply {
        add(tv(c.author.ifBlank { "Tanpa nama" }, 14f, C.TEXT, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        val w = listOf(commentWhen(c.date), if (c.done && c.parent < 0) "Selesai" else "").filter { it.isNotEmpty() }.joinToString(" · ")
        if (w.isNotEmpty()) add(tv(w, 12f, C.MUTED))
    }, w = 0, weight = 1f)
    if (side != null) top.add(side, w = dp(44), h = dp(40))
    col.add(top)
    col.body()
    row.addLast(col, 10, weight = 1f)
    return row
}

/** Isi komentar atau catatan: bisa dipilih (kecuali dokumen terkunci), alamat di dalamnya bisa diketuk. */
internal fun Context.markText(t: String, sp: Float = 15f, selectable: Boolean = true): TextView = tv(t, sp, C.TEXT).apply {
    setTextIsSelectable(selectable); glassMenu()
    android.text.util.Linkify.addLinks(this, android.text.util.Linkify.WEB_URLS or android.text.util.Linkify.EMAIL_ADDRESSES)
    setLinkTextColor(C.ACCENT)
}

/** Kartu percakapan di daftar komentar. */
internal fun Context.commentCard(c: DocComment, tone: Int, quote: String, replies: Int, tap: () -> Unit): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    setPadding(dp(14), dp(12), dp(14), dp(12))
    background = rippleCard(16)
    val av = commentAvatar(CommentTones.initials(c.author, c.initials), tone, 34)
    add(av, w = dp(34), h = dp(34))
    val name = c.author.ifBlank { "Tanpa nama" }
    val col = vbox()
    col.add(tv(listOf(name, commentWhen(c.date)).filter { it.isNotEmpty() }.joinToString(" · "), 12f, C.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
    col.add(tv(c.text, 15f, C.TEXT, true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }, top = 2)
    if (quote.isNotEmpty()) col.add(tv("“$quote”", 13f, C.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, top = 2)
    val tags = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    if (c.done) tags.add(iconPill(R.drawable.ic_check, "Selesai", C.SUCCESS_T, C.SUCCESS_C), w = WRAP)
    if (replies > 0) tags.add(pill("$replies balasan", C.MUTED, C.SURFACE2), w = WRAP, side = if (c.done) 6 else 0)
    if (tags.childCount > 0) col.add(tags, top = 6)
    addLast(col, 12, weight = 1f)
    springPress(0.975f, av)
    contentDescription = "$name: ${c.text}. " + (if (c.done) "Selesai. " else "") + if (replies > 0) "$replies balasan" else ""
    setOnClickListener { haptic(this); tap() }
}

/** Kartu catatan di daftar catatan. [label] kosong = bertanda sendiri: tandanya huruf pertama isinya. */
internal fun Context.noteCard(label: String, text: String, end: Boolean, spoken: String, tap: () -> Unit): LinearLayout = LinearLayout(this).apply {
    val (mark, body) = noteMark(label, text)
    orientation = LinearLayout.HORIZONTAL; setPadding(dp(14), dp(12), dp(14), dp(12)); background = rippleCard(16)
    add(tv(mark, 14f, C.ON_PRIMARY_C, true).apply { gravity = Gravity.CENTER; background = shape(C.PRIMARY_C, 100); minWidth = dp(30); setPadding(dp(6), dp(4), dp(6), dp(4)) }, w = WRAP)
    addLast(vbox().apply {
        add(tv(body, 15f, C.TEXT).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
        if (end) add(tv("Akhir dokumen", 12f, C.MUTED), top = 2)
    }, 12, weight = 1f)
    springPress(0.975f)
    contentDescription = "$spoken. $body"
    setOnClickListener { haptic(this); tap() }
}

/** Tanda & isi catatan untuk ditampilkan terpisah. */
internal fun noteMark(label: String, text: String): Pair<String, String> {
    val t = text.trim()
    if (label.isNotEmpty()) return label to t
    val own = t.take(1)
    return if (own.isNotEmpty() && !own[0].isLetterOrDigit()) own to t.drop(1).trim() else "*" to t
}

/** Kepala lembar percakapan: judul "Komentar 2 dari 7", teks yang dikomentari, panah antar-komentar, dan tutup. */
internal class TalkHead(ctx: Context, many: Boolean, close: () -> Unit, step: (Int) -> Unit) {
    private val title = ctx.headingTv("Komentar", 19f)
    private val quote = ctx.tv("", 13f, C.MUTED).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
    private val prev = ctx.iconBtn(R.drawable.ic_up, "Komentar sebelumnya", C.TEXT, 20) { step(-1) }
    private val next = ctx.iconBtn(R.drawable.ic_down, "Komentar berikutnya", C.TEXT, 20) { step(1) }
    val view = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        add(ctx.vbox().apply { add(title); add(quote, top = 2) }, w = 0, weight = 1f)
        if (many) { add(prev, w = ctx.dp(44), h = ctx.dp(44)); add(next, w = ctx.dp(44), h = ctx.dp(44)) }
        addLast(ctx.iconBtn(R.drawable.ic_close, "Tutup", C.TEXT, 22) { close() }.apply { background = ctx.rippleBg(100, C.SURFACE2) }, 4, ctx.dp(44), ctx.dp(44))
    }

    /** Percakapan ke-[k] dari [n]; [about] = kutipannya, atau keterangan tempatnya. */
    fun show(k: Int, n: Int, about: String) {
        title.text = if (n > 1) "Komentar ${k + 1} dari $n" else "Komentar"
        quote.text = about
        prev.alpha = if (k > 0) 1f else 0.35f; next.alpha = if (k < n - 1) 1f else 0.35f
    }
}

// =============================================================================================
// Mode baca
// =============================================================================================

/**
 * Komentar & catatan di mode baca. Ketukan di halaman (gelembung, teks yang dikomentari, nomor catatan) datang lewat
 * [open]; lembarnya menyorot teksnya di halaman lewat skrip `__mark` milik [DocxHtml]. Hanya untuk dibaca: [reply]
 * membuka percakapannya di editor (null = dokumen tidak boleh diedit).
 */
internal class DocReadMarks(private val a: AppCompatActivity, private val web: WebView, private val m: ReadMarks, private val selectable: Boolean, private val reply: ((Int) -> Unit)?) {
    val talks = m.comments.filter { it.parent < 0 }
    val noteCount get() = m.notes.size
    val headCount get() = m.heads.size

    fun open(path: String) {
        if (path.startsWith("c/")) path.drop(2).toIntOrNull()?.let(::thread)
        else if (path.startsWith("n/")) note(path.drop(2))
    }

    /** Sorot (dan gulirkan ke) teks komentar / nomor catatan; [id] null = lepas sorotannya. */
    private fun mark(kind: String, id: String?, at: Float = 0f) {
        val js = if (id == null) "window.__mark&&__mark()" else "window.__mark&&__mark('$kind','$id',${if (at > 0f) 1 else 0},$at)"
        try { web.evaluateJavascript(js, null) } catch (_: Throwable) {}
    }
    private fun tone(c: DocComment) = m.tones[c.author] ?: CommentTones.ALL[0]

    fun thread(id: Int) {
        var k = talks.indexOfFirst { it.id == id }
        if (k < 0) return
        val d = a.sheet(dim = 0.18f) { body, dismiss ->
            val pad = a.vbox().apply { setPadding(a.dp(20), a.dp(4), a.dp(20), a.dp(16)) }
            val list = a.vbox()
            lateinit var head: TalkHead
            fun fill() {
                val c = talks[k]
                head.show(k, talks.size, m.quotes[c.id].orEmpty().let { if (it.isEmpty()) "Menempel di paragraf ini" else "“$it”" })
                list.removeAllViews()
                for ((i, x) in (listOf(c) + m.comments.filter { it.parent == c.id }).withIndex()) list.add(a.commentRow(x, tone(x)) { add(a.markText(x.text, selectable = selectable), top = 2) }, top = if (i == 0) 0 else 4)
                mark("c", c.id.toString(), 0.16f)
            }
            head = TalkHead(a, talks.size > 1, dismiss) { s -> if (k + s in talks.indices) { k += s; pad.swapContent(0, s * 6) { fill() } } }
            pad.add(head.view); pad.add(list, top = 10)
            fill()
            reply?.let { go -> pad.add(a.btn("Balas di editor", false, C.ACCENT, R.drawable.ic_edit) { dismiss(); go(talks[k].id) }, top = 12) }
            body.add(pad)
        }
        d.setOnDismissListener { mark("c", null) }
    }

    fun note(key: String) {
        val n = m.notes[key] ?: return
        val d = a.sheet(dim = 0.18f) { body, dismiss ->
            val (tag, text) = noteMark(n.label, n.text)
            a.sheetHeader(body, R.drawable.ic_footnote, C.ACCENT, C.BLUE_BG, (if (n.end) "Catatan akhir " else "Catatan kaki ") + tag, if (n.end) "Ditulis di akhir dokumen" else "Ditulis di kaki halaman", dismiss)
            val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
            pad.add(a.markText(text.ifEmpty { "Catatan ini kosong." }, 16f, selectable))
            pad.add(a.btn("Ke nomor", false, C.ACCENT, R.drawable.ic_search) { dismiss(); web.postDelayed({ mark("n", key, 0.3f); web.postDelayed({ mark("n", null) }, 1600) }, 180) }, top = 14)
            body.add(pad)
        }
        mark("n", key)
        d.setOnDismissListener { mark("n", null) }
    }

    /** Semua komentar: ketuk untuk menuju teksnya. */
    fun list() = a.sheet { body, dismiss ->
        val open = talks.count { !it.done }
        a.sheetHeader(body, R.drawable.ic_chat, C.ACCENT, C.BLUE_BG, "Komentar", "$open terbuka, ${talks.size - open} selesai", dismiss)
        val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
        val list = a.vbox()
        var which = if (open > 0) 1 else 0
        fun fill() { list.removeAllViews(); a.fillSlow(list, talks.filter { which == 0 || (which == 1) == !it.done }) { c -> a.commentCard(c, tone(c), m.quotes[c.id].orEmpty(), m.comments.count { it.parent == c.id }) { dismiss(); web.postDelayed({ thread(c.id) }, 220) } } }
        if (open in 1 until talks.size) pad.add(a.segmented(listOf("Semua", "Terbuka", "Selesai"), which) { i -> val s = if (i > which) 1 else -1; which = i; list.swapContent(s * Motion.SHIFT_DP, 0) { fill() } }) else which = 0
        fill()
        pad.add(list, top = 12)
        body.add(pad)
    }

    /** Daftar judul: halaman tiap judul dan judul yang sedang dibaca ditanyakan ke halamannya, lalu ketuk untuk ke sana. */
    fun outline() = try {
        web.evaluateJavascript("window.__heads?__heads():null") { r -> if (!a.isFinishing && !a.isDestroyed) headings(try { org.json.JSONObject(r) } catch (_: Exception) { null }) }
    } catch (_: Throwable) {}

    private fun headings(at: org.json.JSONObject?) = a.sheet { body, dismiss ->
        a.sheetHeader(body, R.drawable.ic_outline, C.ACCENT, C.BLUE_BG, "Daftar Judul", "${m.heads.size} judul, ketuk untuk membukanya", dismiss)
        val pad = a.vbox().apply { setPadding(a.dp(16), 0, a.dp(16), a.dp(20)) }
        val list = a.vbox(); val pages = at?.optJSONArray("p"); val now = at?.optInt("now", -1) ?: -1
        a.fillSlow(list, m.heads.indices.toList(), 4) { k ->
            val h = m.heads[k]
            a.headingRow(h.level, (h.num + " " + h.title).trim(), pages?.optString(k).orEmpty().takeIf { it != "null" }.orEmpty(), k == now, "sedang dibaca", null) {
                dismiss(); web.postDelayed({ try { web.evaluateJavascript("window.__head&&__head($k)", null) } catch (_: Throwable) {} }, 200)
            }
        }
        pad.add(list)
        body.add(pad)
    }

    /** Semua catatan kaki & akhir. */
    fun notes() = a.sheet { body, dismiss ->
        a.sheetHeader(body, R.drawable.ic_footnote, C.ACCENT, C.BLUE_BG, "Catatan kaki dan akhir", "${m.notes.size} catatan", dismiss)
        val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
        val list = a.vbox()
        a.fillSlow(list, m.notes.entries.toList()) { (key, n) -> a.noteCard(n.label, n.text, n.end, if (n.end) "Catatan akhir ${n.label}" else "Catatan kaki ${n.label}") { dismiss(); web.postDelayed({ mark("n", key, 0.3f); note(key) }, 220) } }
        pad.add(list)
        body.add(pad)
    }
}

/** Isi [list] bertahap: selusin kartu langsung, sisanya menyusul per bingkai, supaya lembarnya terbuka seketika. */
internal fun <T> Context.fillSlow(list: LinearLayout, items: List<T>, gap: Int = 8, card: (T) -> View) {
    fun put(from: Int, n: Int) { for (k in from until minOf(from + n, items.size)) list.add(card(items[k]), top = if (k == 0) 0 else gap) }
    fun more(i: Int, first: View?) { if (i < items.size && list.isAttachedToWindow && list.getChildAt(0) === first) { put(i, 8); list.post { more(i + 8, first) } } }
    put(0, 12)
    if (items.size > 12) { val first = list.getChildAt(0); list.post { more(12, first) } }
}
