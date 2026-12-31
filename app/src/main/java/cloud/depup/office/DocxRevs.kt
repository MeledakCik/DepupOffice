package cloud.depup.office

/*
 * Lacak perubahan di dokumen Word.
 *
 * Tandanya menempel di HURUF ([CharFmt.ins], [CharFmt.del], [CharFmt.was]), di akhir paragraf ([EPara.markIns],
 * [EPara.markDel]), di format paragraf ([EPara.pfWas]), di baris tabel ([ERow.ins], [ERow.del]), dan di gambar. Teks yang
 * dihapus tetap ada di [EPara.text] sampai penghapusannya diterima; isi tanpa teks itu ada di [EPara.live].
 *
 * Berkas ini tanpa dependensi Android supaya bisa diuji di JVM biasa.
 */

/** Penulis dan waktu satu perubahan. [move]: nama pasangannya bila isinya dipindah, bukan ditambah atau dihapus. */
data class Rev(val author: String, val date: String? = null, val move: String? = null) {
    fun by(o: Rev?) = o != null && o.author.equals(author, true)
}

/** Bentuk huruf sebelum diubah. [raw]: w:rPr aslinya bila perubahannya berasal dari berkas. */
data class FmtRev(val rev: Rev, val old: CharFmt, val raw: String? = null)

/** Format paragraf sebelum diubah. [raw]: w:pPr aslinya bila perubahannya berasal dari berkas. */
data class ParaRev(val rev: Rev, val old: ParaFmt, val raw: String? = null)

/** Tampilan dokumen yang perubahannya dilacak. */
enum class RevView(val label: String, val note: String) {
    ALL("Semua coretan", "Tambahan bergaris bawah, yang dihapus dicoret"),
    FINAL("Hasil akhir", "Seolah-olah semuanya sudah diterima"),
    ORIGINAL("Naskah asli", "Sebelum ada perubahan, hanya untuk dibaca")
}

object RevRules {
    /** Hasil [edit]: [text] ditulis kembali di [at]; kursor pindah ke [caret] (-1 = biarkan). */
    class Fix(val at: Int, val text: String, /** Format seluruh paragraf sesudahnya. */ val all: Array<CharFmt>, val caret: Int, /** Huruf barunya: letak dan banyaknya. */ val from: Int, val count: Int)

    /**
     * Teks [cut] (berformat [cutF]) di [at] baru saja diganti [n] huruf yang kini ada di [text]; [f] = format sesudahnya,
     * dengan tautan dan komentar yang sudah dirapikan [MarkRules.mend]. Yang dihapus ditulis kembali sebagai coretan,
     * kecuali tambahan milik [me] sendiri; yang baru ditandai sebagai tambahan. Papan ketik yang menulis ulang kata yang
     * sama tidak menandai huruf yang tidak berubah. [back]: dihapus mundur, jadi kursornya tetap di kiri coretannya.
     * Tanpa [me] tidak ada yang dilacak; hanya coretan yang sudah ada yang dikembalikan.
     */
    fun edit(text: CharSequence, f: Array<CharFmt>, at: Int, n: Int, cut: String, cutF: Array<CharFmt>, me: Rev?, back: Boolean): Fix {
        var p = 0; while (p < n && p < cut.length && text[at + p] == cut[p]) p++
        var s = 0; while (s < n - p && s < cut.length - p && text[at + n - 1 - s] == cut[cut.length - 1 - s]) s++
        // yang diganti sebagian kata: katanya dicoret utuh ("kata" menjadi "frasa", bukan "kat" menjadi "fras")
        if (me != null && p < n - s && p < cut.length - s) {
            if (inWord(cut[p]) && inWord(text[at + p])) while (p > 0 && inWord(cut[p - 1])) p--
            if (inWord(cut[cut.length - 1 - s]) && inWord(text[at + n - 1 - s])) while (s > 0 && inWord(cut[cut.length - s])) s--
        }
        // emoji (dua huruf) tidak terbelah
        if (p > 0 && (cut.getOrNull(p - 1)?.isHighSurrogate() == true)) p--
        if (s > 0 && (cut.getOrNull(cut.length - s)?.isLowSurrogate() == true)) s--
        val a = at + p; val b = at + n - s
        val out = f.copyOf()
        for (k in 0 until p) out[at + k] = cutF[k]
        for (k in 0 until s) out[at + n - 1 - k] = cutF[cut.length - 1 - k]
        val near = listOf(out.getOrNull(a - 1), out.getOrNull(b)).firstNotNullOfOrNull { x -> x?.ins?.takeIf { x.del == null && it.move == null && me != null && me.by(it) && close(it.date, me.date) } }
        for (k in a until b) out[k] = out[k].copy(ins = near ?: me, del = null, was = null)
        val sb = StringBuilder(); val kf = ArrayList<CharFmt>()
        for (k in p until cut.length - s) {
            val c = cutF[k]
            if (c.del == null && (me == null || c.ins != null && c.ins.move == null && me.by(c.ins))) continue
            sb.append(cut[k]); kf.add(if (c.del != null) c else c.copy(del = me))
        }
        // coretan yang bersambung dengan coretan sendiri yang masih baru menjadi satu perubahan
        val twin = listOf(out.getOrNull(a - 1), out.getOrNull(b)).firstNotNullOfOrNull { x -> x?.del?.takeIf { it.move == null && me != null && me.by(it) && close(it.date, me.date) } }
        if (twin != null) for (k in kf.indices) if (kf[k].del === me) kf[k] = kf[k].copy(del = twin)
        val len = kf.size
        val all = if (len == 0) out else Array(out.size + len) { k -> if (k < a) out[k] else if (k < a + len) kf[k - a] else out[k - len] }
        return Fix(a, sb.toString(), all, if (len == 0 || b > a) -1 else if (back) a else a + len, a + len, b - a)
    }

    private fun inWord(c: Char) = c.isLetterOrDigit() || c.category == CharCategory.NON_SPACING_MARK || c.category == CharCategory.COMBINING_SPACING_MARK

    /** Dua waktu berselisih paling lama sepuluh menit (bentuk ISO, zona yang sama). */
    fun close(a: String?, b: String?): Boolean {
        if (a == b) return true; if (a == null || b == null || a.length < 16 || b.length < 16 || a.substring(0, 10) != b.substring(0, 10)) return false
        fun m(x: String): Int? { val h = x.substring(11, 13).toIntOrNull(); val n = x.substring(14, 16).toIntOrNull(); return if (h == null || n == null) null else h * 60 + n }
        return kotlin.math.abs((m(a) ?: return false) - (m(b) ?: return false)) <= 10
    }

    /**
     * Huruf [from]..<[to] berformat [f] dihapus oleh [me]: tambahan miliknya sendiri hilang (false), sisanya dicoret
     * (true). Hasil: huruf mana yang tetap ada, beserta formatnya.
     */
    fun strike(f: CharFmt, me: Rev): CharFmt? = if (f.del != null) f else if (f.ins != null && f.ins.move == null && me.by(f.ins)) null else f.copy(del = me)

    /** Format huruf diganti dari [old] menjadi [new] oleh [me]; kembali ke bentuk semula = tidak ada perubahan. */
    fun restyle(old: CharFmt, new: CharFmt, me: Rev): CharFmt {
        if (old.sameLook(new) || old.link != new.link || old.note != null || old.ins != null && me.by(old.ins)) return new.copy(was = old.was)
        val w = old.was ?: FmtRev(me, old.look)
        return new.copy(was = if (w.old.sameLook(new)) null else if (w.rev.by(me) || old.was == null) w else FmtRev(me, w.old, w.raw))
    }
}

// =============================================================================================
// Daftar perubahan
// =============================================================================================

/** Satu perubahan yang diputuskan sekaligus. */
class RevItem(val kind: Kind, val rev: Rev, val parts: List<Part>, /** Isinya (yang dihapus, pada penggantian). */ val text: String, /** Teks penggantinya, atau penjelasan formatnya. */ val more: String = "") {
    enum class Kind(val label: String) {
        INS("Ditambahkan"), DEL("Dihapus"), SWAP("Diganti"), MOVE("Dipindah"), LOOK("Format huruf"), PARA("Format paragraf"),
        ROW_INS("Baris tabel ditambahkan"), ROW_DEL("Baris tabel dihapus"), COL_INS("Kolom tabel ditambahkan"), COL_DEL("Kolom tabel dihapus"),
        PIC_INS("Gambar ditambahkan"), PIC_DEL("Gambar dihapus"), BRK_INS("Ganti halaman ditambahkan"), BRK_DEL("Ganti halaman dihapus")
    }
    /**
     * Bagian perubahan: huruf [from]..<[to], akhir paragraf ([mark]), ganti halaman paragraf ([brk]), format paragraf, gambar,
     * satu baris tabel, satu sel tabel, atau satu blok ([block]: gambar dan ganti halaman yang baru disisipkan; [p] = tetangganya).
     */
    class Part(val p: EPara?, val from: Int = 0, val to: Int = 0, val mark: Boolean = false, val pic: ImgRef? = null, val table: ETable? = null, val row: ERow? = null, val cell: ECell? = null, val block: EBlock? = null, val brk: Boolean = false) {
        /** Bagian ini berupa huruf. */
        val letters get() = p != null && !mark && !brk && pic == null && block == null
        fun same(o: Part) = p === o.p && from == o.from && mark == o.mark && brk == o.brk && row === o.row && cell === o.cell && block === o.block && (pic === o.pic || pic != null && pic.runStart == o.pic?.runStart)
    }
    /** Paragraf dan huruf pertamanya: tempat yang dituju saat perubahan ini dibuka. */
    val at: Pair<EPara, Int>? get() = parts.firstNotNullOfOrNull { x -> x.p?.let { it to x.from } ?: (x.cell ?: x.row?.cells?.firstOrNull())?.paras?.firstOrNull()?.let { it to 0 } }
    fun has(p: EPara, k: Int) = parts.any { x -> x.p === p && x.letters && k >= x.from && k < x.to }
    val pictures get() = kind == Kind.PIC_INS || kind == Kind.PIC_DEL
    val breaks get() = kind == Kind.BRK_INS || kind == Kind.BRK_DEL
    val columns get() = kind == Kind.COL_INS || kind == Kind.COL_DEL
    /** Menerima perubahan ini berarti menghapus sesuatu. */
    val cuts get() = kind == Kind.DEL || kind == Kind.ROW_DEL || kind == Kind.COL_DEL || kind == Kind.PIC_DEL || kind == Kind.BRK_DEL
}

object Revs {
    private class Seg(val del: Boolean, val rev: Rev) { val parts = ArrayList<RevItem.Part>(); val text = StringBuilder(); var one = true }

    /** Semua perubahan di [blocks], urut dokumen. [styles]: untuk menyebut format yang berubah. */
    fun of(blocks: List<EBlock>, doc: DocxDocument? = null): List<RevItem> {
        val out = ArrayList<RevItem>()
        val run = ArrayList<EPara>()
        fun flush() { if (run.isNotEmpty()) { paras(run, doc, out); run.clear() } }
        fun near(b: EBlock) = blocks.indexOf(b).let { i -> blocks.subList(i, blocks.size).firstNotNullOfOrNull { it as? EPara } ?: blocks.subList(0, i).lastOrNull { it is EPara } as? EPara }
        for (b in blocks) when (b) {
            is EPara -> run.add(b)
            is EBreak -> { flush(); (b.del ?: b.ins)?.let { r -> out.add(RevItem(if (b.del != null) RevItem.Kind.BRK_DEL else RevItem.Kind.BRK_INS, r, listOf(RevItem.Part(near(b), block = b)), "")) } }
            is EImage -> { flush(); (b.del ?: b.ins)?.let { r -> out.add(RevItem(if (b.del != null) RevItem.Kind.PIC_DEL else RevItem.Kind.PIC_INS, r, listOf(RevItem.Part(near(b), block = b)), b.alt)) } }
            is ETable -> {
                flush(); columns(b, out)
                for (r in b.rows) {
                    val d = r.del; val i = r.ins
                    if (d != null) out.add(RevItem(RevItem.Kind.ROW_DEL, d, listOf(RevItem.Part(null, table = b, row = r)), rowText(r)))
                    else if (i != null) out.add(RevItem(RevItem.Kind.ROW_INS, i, listOf(RevItem.Part(null, table = b, row = r)), rowText(r)))
                    if (d == null) for (c in r.cells) if (c.del == null || !b.simple) { val sub = ArrayList<RevItem>(); paras(c.paras, doc, sub); val own = i ?: c.ins.takeIf { b.simple }; out.addAll(if (own == null) sub else sub.filter { it.kind != RevItem.Kind.INS || !it.rev.by(own) }) }
                }
            }
            is EToc -> {}
        }
        flush()
        return pair(out)
    }
    /** Kolom [t] yang ditambahkan atau dihapus. Tabel dengan sel gabungan tidak punya kolom yang utuh: tandanya dibiarkan di berkas. */
    private fun columns(t: ETable, out: MutableList<RevItem>) {
        if (!t.simple) return
        for (k in t.grid.indices) {
            val l = t.rows.map { it to (it.cells.getOrNull(k) ?: return) }
            val d = l.firstNotNullOfOrNull { it.second.del }; val r = d ?: l.firstNotNullOfOrNull { it.second.ins } ?: continue
            // baris yang disisipkan sesudahnya boleh tidak bertanda; baris lain semuanya harus bertanda
            if (l.any { (row, c) -> row.ins == null && (if (d != null) c.del else c.ins) == null }) continue
            out.add(RevItem(if (d != null) RevItem.Kind.COL_DEL else RevItem.Kind.COL_INS, r, l.map { RevItem.Part(null, table = t, cell = it.second) }, l.joinToString(" · ") { (_, c) -> c.paras.joinToString(" ") { it.live }.trim() }.trim(' ', '·')))
        }
    }
    private fun rowText(r: ERow) = r.cells.joinToString(" · ") { c -> c.paras.joinToString(" ") { it.live }.trim() }.trim(' ', '·')

    /** Paragraf-paragraf sewadah [l]. */
    private fun paras(l: List<EPara>, doc: DocxDocument?, out: MutableList<RevItem>) {
        var cur: Seg? = null
        fun shut() { cur?.let { out.add(item(it)) }; cur = null }
        fun seg(del: Boolean, rev: Rev): Seg { cur?.let { if (it.del == del && it.rev.by(rev) && it.rev.move == rev.move) return it }; shut(); return Seg(del, rev).also { cur = it } }
        // ganti halaman yang mengisi paragraf sendiri menjadi satu perubahan dengan akhir paragrafnya
        fun brk(p: EPara): Boolean {
            val d = p.brkDel; val r = d ?: p.brkIns ?: return false; if (!p.pageBreak && !p.breakAfter) return false
            val mk = if (p.text.isNotEmpty() || p.images.isNotEmpty() || p.hasObject) null else if (d != null) p.markDel else if (p.markDel == null) p.markIns else null
            val whole = r.by(mk); shut()
            out.add(RevItem(if (d != null) RevItem.Kind.BRK_DEL else RevItem.Kind.BRK_INS, r, if (whole) listOf(RevItem.Part(p, brk = true), RevItem.Part(p, mark = true)) else listOf(RevItem.Part(p, brk = true)), "")); return whole
        }
        for (p in l) {
            if (!p.breakAfter && brk(p)) continue
            p.pfWas?.let { w -> shut(); out.add(RevItem(RevItem.Kind.PARA, w.rev, listOf(RevItem.Part(p)), p.live.take(80), doc?.let { RevWords.para(it, w.old, p.pf) } ?: "")) }
            for (im in p.images) { val d = im.del; val i = im.ins; if (d != null || i != null) { shut(); out.add(RevItem(if (d != null) RevItem.Kind.PIC_DEL else RevItem.Kind.PIC_INS, (d ?: i)!!, listOf(RevItem.Part(p, pic = im)), im.alt)) } }
            val f = p.fmts; val n = minOf(f.size, p.text.length); var k = 0
            while (k < n) {
                val g = f[k]; val d = g.del; val i = g.ins
                if (d == null && i == null) {
                    shut(); val w = g.was; var j = k + 1
                    if (w == null) { while (j < n && f[j].del == null && f[j].ins == null && f[j].was == null) j++ }
                    else {
                        while (j < n && f[j].del == null && f[j].ins == null && f[j].was?.rev?.by(w.rev) == true && f[j].was!!.old.sameLook(w.old) && f[j].sameLook(g)) j++
                        out.add(RevItem(RevItem.Kind.LOOK, w.rev, listOf(RevItem.Part(p, k, j)), p.text.substring(k, j), RevWords.look(w.old, g, doc?.runBase(p.pf))))
                    }
                    k = j; continue
                }
                val rev = (d ?: i)!!; val s = seg(d != null, rev); var j = k + 1
                while (j < n && (if (d != null) f[j].del.let { it != null && it.by(rev) && it.move == rev.move } else f[j].del == null && f[j].ins.let { it != null && it.by(rev) && it.move == rev.move })) j++
                if (s.parts.isNotEmpty() && s.parts.last().p !== p) s.one = false
                s.parts.add(RevItem.Part(p, k, j)); if (s.text.length < 400) s.text.append(p.text, k, j)
                k = j
            }
            if (p.breakAfter) brk(p)
            val md = p.markDel; val mi = p.markIns
            if (md != null) { val s = seg(true, md); s.parts.add(RevItem.Part(p, n, n, mark = true)); s.one = false; if (s.text.length < 400) s.text.append('\n') }
            else if (mi != null) { val s = seg(false, mi); s.parts.add(RevItem.Part(p, n, n, mark = true)); s.one = false; if (s.text.length < 400) s.text.append('\n') }
            else shut()
        }
        shut()
    }
    private fun item(s: Seg) = RevItem(if (s.rev.move != null) RevItem.Kind.MOVE else if (s.del) RevItem.Kind.DEL else RevItem.Kind.INS, s.rev, s.parts, s.text.toString().trimEnd('\n').ifEmpty { "¶" }, if (s.rev.move != null) (if (s.del) "from" else "to") else "")

    /** Yang dihapus lalu langsung diganti orang yang sama menjadi satu penggantian; teks yang dipindah menjadi satu dengan tujuannya. */
    private fun pair(l: List<RevItem>): List<RevItem> {
        val out = ArrayList<RevItem>(l.size); var k = 0
        val moves = l.filter { it.kind == RevItem.Kind.MOVE && !it.rev.move.isNullOrEmpty() }.groupBy { it.rev.move }
        val done = HashSet<String?>()
        while (k < l.size) {
            val a = l[k]; val b = l.getOrNull(k + 1)
            if (a.kind == RevItem.Kind.MOVE) {
                val g = moves[a.rev.move]
                if (g != null && g.any { it.more == "from" } && g.any { it.more == "to" }) { if (done.add(a.rev.move)) out.add(RevItem(a.kind, a.rev, g.flatMap { it.parts }, (g.firstOrNull { it.more == "to" } ?: a).text)) }
                else out.add(RevItem(if (a.more == "from") RevItem.Kind.DEL else RevItem.Kind.INS, a.rev, a.parts, a.text))
            } else if (b != null && a.rev.by(b.rev) && a.parts.size == 1 && b.parts.size == 1 && setOf(a.kind, b.kind) == setOf(RevItem.Kind.INS, RevItem.Kind.DEL)) {
                val x = a.parts[0]; val y = b.parts[0]
                if (x.p === y.p && x.to == y.from && !x.mark && !y.mark) { val d = if (a.kind == RevItem.Kind.DEL) a else b; val i = if (d === a) b else a; out.add(RevItem(RevItem.Kind.SWAP, b.rev, listOf(x, y), d.text, i.text)); k += 2; continue } else out.add(a)
            } else out.add(a)
            k++
        }
        return out
    }

    /**
     * Isi [blocks] tanpa tambahan milik [me]. Ubahan terlacak apa pun tidak mengubahnya, jadi kalau berbeda ada isi yang
     * hilang atau bertambah tanpa jejak. Gambar hanya dihitung: letaknya terhadap huruf memang ikut bergeser saat paragrafnya dibelah.
     */
    fun core(blocks: List<EBlock>, me: Rev): String = buildString {
        fun mine(r: Rev?) = r != null && r.move == null && me.by(r)
        var pics = 0
        fun para(p: EPara) {
            if (p.pageBreak && !mine(p.brkIns)) append('\u000C')
            for (k in p.text.indices) if (!mine(p.fmts.getOrNull(k)?.ins)) append(p.text[k])
            pics += p.images.count { !mine(it.ins) }
            if (p.breakAfter && !mine(p.brkIns)) append('\u000C')
            if (!mine(p.markIns)) append('\n')
        }
        for (b in blocks) when (b) {
            is EPara -> para(b)
            is ETable -> for (r in b.rows) if (!mine(r.ins)) { for (c in r.cells) if (!mine(c.ins)) { c.paras.forEach(::para); append('\u0007') }; append('\u000E') }
            is EImage -> if (!mine(b.ins)) pics++
            is EBreak -> if (!mine(b.ins)) append('\u000C')
            is EToc -> append('\u0002')
        }
        append(pics)
    }

    /** Yang berubah di model sesudah [settle]: paragraf yang isinya diganti, paragraf yang hilang, dan tabel yang susunannya berubah. */
    class Done(val touched: Set<EPara>, val gone: Set<EPara>, val tables: Set<ETable> = emptySet()) {
        operator fun plus(o: Done) = Done((touched + o.touched) - (gone + o.gone), gone + o.gone, tables + o.tables)
    }

    /**
     * Terima ([accept]) atau tolak semua [items]. [body] = isi dokumen (atau kopnya). Paragraf yang batasnya hilang digabung ke
     * paragraf sebelumnya, sama seperti menghapusnya dengan tangan.
     */
    fun settle(body: MutableList<EBlock>, items: List<RevItem>, accept: Boolean): Done {
        val touched = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<EPara, Boolean>()); val gone = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<EPara, Boolean>()); val tables = HashSet<ETable>()
        val spans = java.util.IdentityHashMap<EPara, ArrayList<Pair<RevItem, RevItem.Part>>>(); val joins = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<EPara, Boolean>())
        for (x in items) if (x.columns) {
            val t = x.parts[0].table!!; tables.add(t); val cut = x.kind == RevItem.Kind.COL_DEL
            if (cut != accept) for (q in x.parts) { val c = q.cell!!; if (cut) c.del = null else { val i = c.ins ?: x.rev; c.ins = null; c.paras.forEach { e -> clear(e, i); touched.add(e) } } }
            else {
                val k = t.rows.firstNotNullOfOrNull { r -> r.cells.indexOfFirst { it === x.parts[0].cell }.takeIf { it >= 0 } } ?: continue
                for (q in x.parts) { q.cell!!; t.rows.forEach { r -> r.cells.removeAll { it === q.cell } }; gone.addAll(q.cell.paras) }
                // lebarnya diberikan ke tetangganya: kolom yang tadinya menyisih kembali seperti semula
                if (k < t.grid.size) { val w = t.grid.removeAt(k); if (t.grid.isNotEmpty()) { val nb = if (cut) minOf(k, t.grid.lastIndex) else maxOf(0, k - 1); t.grid[nb] += w } }
                if (t.rows.all { it.cells.isEmpty() }) body.remove(t)
            }
        } else for (q in x.parts) {
            val r = q.row; val p = q.p; val b = q.block
            if (b != null) {
                val i = body.indexOfFirst { it === b }; if (i < 0) continue
                if (x.cuts == accept) body.removeAt(i) else body[i] = if (b is EImage) b.tracked(if (x.cuts) b.ins else null) else EBreak(if (x.cuts) (b as EBreak).ins else null)
            } else if (r != null) {
                val drop = (x.kind == RevItem.Kind.ROW_DEL) == accept
                if (drop) { q.table!!.rows.remove(r); r.cells.forEach { c -> gone.addAll(c.paras) }; if (q.table.rows.isEmpty()) body.remove(q.table) }
                else { if (x.kind == RevItem.Kind.ROW_INS) { val i = r.ins; r.ins = null; if (i != null) r.cells.forEach { c -> c.paras.forEach { e -> clear(e, i); touched.add(e) } } } else r.del = null }
                tables.add(q.table!!)
            } else if (p != null) spans.getOrPut(p) { ArrayList() }.add(x to q)
        }
        for ((p, l) in spans) {
            touched.add(p); val n = p.text.length; val keep = BooleanArray(n) { true }; val f = Array(n) { p.fmts.getOrElse(it) { CharFmt.EMPTY } }
            for ((x, q) in l) when {
                x.kind == RevItem.Kind.PARA -> { p.pfWas?.let { w -> if (!accept) p.pf = w.old.copy(numId = w.old.numId, style = w.old.style) }; p.pfWas = null }
                q.pic != null -> {
                    val i = p.images.indexOfFirst { it === q.pic || it.runStart == q.pic.runStart }; if (i < 0) continue
                    p.images = ArrayList(p.images).also { m -> if ((x.kind == RevItem.Kind.PIC_DEL) == accept) m.removeAt(i) else m[i] = m[i].tracked(if (x.kind == RevItem.Kind.PIC_INS) null else m[i].ins, null) }
                }
                q.brk -> { if (x.cuts == accept) { p.pageBreak = false; p.breakAfter = false; p.brkIns = null; p.brkDel = null } else if (x.cuts) p.brkDel = null else p.brkIns = null }
                q.mark -> { val del = p.markDel != null; if (del == accept) joins.add(p) else if (del) p.markDel = null else p.markIns = null }
                x.kind == RevItem.Kind.LOOK -> for (k in q.from until minOf(q.to, n)) { val w = f[k].was ?: continue; f[k] = (if (accept) f[k] else w.old.marked(f[k])).copy(was = null) }
                else -> for (k in q.from until minOf(q.to, n)) { val d = f[k].del != null; if (d == accept) keep[k] = false else f[k] = if (d) f[k].copy(del = null) else f[k].copy(ins = null) }
            }
            if (keep.all { it }) p.fmts = f else { val sb = StringBuilder(); val o = ArrayList<CharFmt>(); for (k in 0 until n) if (keep[k]) { sb.append(p.text[k]); o.add(f[k]) }; p.text = sb.toString(); p.fmts = o.toTypedArray() }
        }
        if (joins.isNotEmpty()) {
            join(body, joins, touched, gone)
            for (b in body) if (b is ETable) for (r in b.rows) for (c in r.cells) { @Suppress("UNCHECKED_CAST") join(c.paras as MutableList<EBlock>, joins, touched, gone) }
        }
        touched.removeAll(gone)
        return Done(touched, gone, tables)
    }
    /** Tambahan [i] di [p] tidak lagi dilacak. */
    private fun clear(p: EPara, i: Rev) { if (i.by(p.markIns)) p.markIns = null; if (p.fmts.any { i.by(it.ins) }) p.fmts = Array(p.fmts.size) { k -> p.fmts[k].let { if (i.by(it.ins)) it.copy(ins = null) else it } } }

    /** Batas akhir tiap paragraf di [marks] dihapus: isinya menyatu dengan paragraf sesudahnya. */
    fun join(l: MutableList<EBlock>, marks: Set<EPara>, touched: MutableSet<EPara>, gone: MutableSet<EPara>) {
        var k = l.size - 1
        while (k >= 0) {
            val p = l[k] as? EPara; if (p == null || p !in marks || p in gone) { k--; continue }
            val next = l.getOrNull(k + 1) as? EPara; val bare = p.text.isEmpty() && p.images.isEmpty() && !p.hasObject
            when {
                p.locked -> { p.markIns = null; p.markDel = null }
                // paragraf yang habis: yang tinggal adalah paragraf sesudahnya, lengkap dengan formatnya
                bare && next != null -> { next.points = (p.points + next.points).distinct(); next.marks = (p.marks + next.marks).distinct(); if (p.pageBreak) { next.pageBreak = true; next.brkIns = p.brkIns; next.brkDel = p.brkDel }; l.removeAt(k); gone.add(p); touched.add(next) }
                bare && l.size > 1 && l.count { it is EPara } > 1 -> { l.removeAt(k); gone.add(p) }
                next == null || next.images.isNotEmpty() || next.hasObject || next.locked -> { p.markIns = null; p.markDel = null }
                else -> {
                    p.text += next.text; p.fmts = p.fmts + next.fmts; p.points = (p.points + next.points).distinct(); p.marks = (p.marks + next.marks).distinct()
                    p.markIns = next.markIns; p.markDel = next.markDel; if (next.breakAfter) { p.breakAfter = true; p.brkIns = next.brkIns; p.brkDel = next.brkDel }; l.removeAt(k + 1); gone.add(next); touched.add(p)
                }
            }
            k--
        }
    }
}

// =============================================================================================
// Kata-kata untuk perubahan format
// =============================================================================================

object RevWords {
    /** "Tebal, ukuran 11 → 14". [base]: gaya paragrafnya, untuk nilai yang tidak ditulis langsung. */
    fun look(old: CharFmt, new: CharFmt, base: CharFmt?): String {
        val a = base?.over(old) ?: old; val b = base?.over(new) ?: new; val l = ArrayList<String>()
        fun on(x: Boolean?, y: Boolean?, w: String) { if ((x == true) != (y == true)) l.add(if (y == true) w else "tidak $w") }
        on(a.b, b.b, "tebal"); on(a.i, b.i, "miring"); on(a.u, b.u, "bergaris bawah"); on(a.s, b.s, "dicoret")
        if ((a.va ?: 0) != (b.va ?: 0)) l.add(when (b.va) { 1 -> "superskrip"; 2 -> "subskrip"; else -> "sejajar baris" })
        if (a.font != b.font && b.font != null) l.add("huruf ${b.font}")
        if (a.sz != b.sz && b.sz != null) l.add("ukuran ${a.sz?.let { size(it) + " → " } ?: ""}${size(b.sz)}")
        if ((a.color ?: CharFmt.AUTO) != (b.color ?: CharFmt.AUTO)) l.add("warna huruf")
        if ((a.bg ?: CharFmt.NONE) != (b.bg ?: CharFmt.NONE)) l.add(if ((b.bg ?: CharFmt.NONE) == CharFmt.NONE) "tanpa stabilo" else "stabilo")
        return l.joinToString(", ").ifEmpty { "bentuk huruf" }
    }
    private fun size(h: Int) = if (h % 2 == 0) "${h / 2}" else "${h / 2},5"

    fun para(doc: DocxDocument, old: ParaFmt, new: ParaFmt): String {
        val a = doc.effPara(old); val b = doc.effPara(new); val l = ArrayList<String>()
        if (old.style != new.style) l.add("gaya ${doc.styles.name(new.style)}")
        if ((a.align ?: 0) != (b.align ?: 0)) l.add(when (b.align ?: 0) { 1 -> "rata tengah"; 2 -> "rata kanan"; 3 -> "rata kiri-kanan"; else -> "rata kiri" })
        if ((a.numId ?: 0) != (b.numId ?: 0) || (a.ilvl ?: 0) != (b.ilvl ?: 0)) l.add(if ((b.numId ?: 0) <= 0) "bukan daftar" else if (doc.isBulletList(b.numId)) "daftar berpoin" else "daftar bernomor")
        if (old.style == new.style) {
            if (a.line != b.line || a.lineRule != b.lineRule) l.add("jarak baris"); if (a.before != b.before || a.after != b.after) l.add("jarak paragraf")
            if (a.left != b.left || a.right != b.right || a.firstLine != b.firstLine) l.add("inden"); if (a.newPage != b.newPage) l.add("ganti halaman"); if (a.edges != b.edges) l.add("garis tepi")
        }
        return l.joinToString(", ").ifEmpty { "format paragraf" }
    }
}

// =============================================================================================
// XML
// =============================================================================================

internal object RevXml {
    /** Atribut w:author dan w:date elemen [raw]; [move] = nama pemindahannya. */
    fun of(raw: String, w: String, move: String? = null) = Rev(XmlLite.attr(raw, Fmt.q(w, "author"))?.let { XmlLite.decode(it) }.orEmpty(), XmlLite.attr(raw, Fmt.q(w, "date")), move)

    /**
     * Teks di dalam w:del harus berupa w:delText, dan teks di luarnya w:t; begitu juga instruksi field. Huruf yang berganti
     * status saat disunting ditulis dengan nama yang salah, jadi dirapikan sekali di akhir.
     */
    fun mend(x: CharSequence, w: String): String {
        val q = if (w.isEmpty()) "" else "$w:"; val sb = StringBuilder(x.length + 64); val s = x.toString(); var depth = 0; var from = 0; var i = s.indexOf('<')
        fun at(k: Int, n: String): Boolean { if (!s.startsWith(n, k)) return false; val c = s.getOrElse(k + n.length) { '>' }; return c == '>' || c == '/' || c.isWhitespace() }
        while (i >= 0) {
            val end = s[i + 1] == '/'; val k = if (end) i + 2 else i + 1
            if (s.startsWith(q, k)) {
                val m = k + q.length
                if (at(m, "del")) { val z = s.indexOf('>', m); if (end) depth-- else if (z > 0 && s[z - 1] != '/') depth++ }
                else {
                    val a = if (depth > 0) (if (at(m, "t")) "t" else if (at(m, "instrText")) "instrText" else null) else if (at(m, "delText")) "delText" else if (at(m, "delInstrText")) "delInstrText" else null
                    if (a != null) { sb.append(s, from, m).append(when (a) { "t" -> "delText"; "instrText" -> "delInstrText"; "delText" -> "t"; else -> "instrText" }); from = m + a.length }
                }
            }
            i = s.indexOf('<', i + 1)
        }
        return if (from == 0) s else sb.append(s, from, s.length).toString()
    }

    /** pPr [raw] dengan tanda [mark] di akhir paragrafnya (w:ins/w:del; "" = tanpa tanda) dan [chg] = w:pPrChange-nya ("" = dibuang). null = tidak disentuh. */
    fun para(raw: String, mark: String?, chg: String?, w: String): String {
        val e = XmlLite.parseElem(raw) ?: XmlLite.Elem("<${Fmt.q(w, "pPr")}>", "</${Fmt.q(w, "pPr")}>", ArrayList(), Fmt.q(w, "pPr"))
        val rn = Fmt.q(w, "rPr")
        if (mark != null) {
            val i = e.children.indexOfFirst { it.first == rn }; val r = e.children.getOrNull(i)?.second?.let { XmlLite.parseElem(it) }
            val rest = r?.children.orEmpty().filter { XmlLite.prefix(it.first) != w || XmlLite.local(it.first) !in TAGS }.joinToString("") { it.second }
            val x = mark + rest; if (i >= 0) e.children.removeAt(i)
            if (x.isNotEmpty()) { val at = e.children.indexOfFirst { it.first == Fmt.q(w, "sectPr") || it.first == Fmt.q(w, "pPrChange") }.let { if (it < 0) e.children.size else it }; e.children.add(at, rn to (r?.open ?: "<$rn>") + x + "</$rn>") }
        }
        if (chg != null) { e.children.removeAll { it.first == Fmt.q(w, "pPrChange") }; if (chg.isNotEmpty()) e.children.add(Fmt.q(w, "pPrChange") to chg) }
        return if (e.children.isEmpty()) "" else e.open + e.children.joinToString("") { it.second } + e.close
    }
    private val TAGS = setOf("ins", "del", "moveFrom", "moveTo")

    /** trPr [raw] dengan tanda baris [mark]. */
    fun row(raw: String, mark: String, w: String): String {
        val e = XmlLite.parseElem(raw) ?: XmlLite.Elem("<${Fmt.q(w, "trPr")}>", "</${Fmt.q(w, "trPr")}>", ArrayList(), Fmt.q(w, "trPr"))
        e.children.removeAll { XmlLite.prefix(it.first) == w && (XmlLite.local(it.first) == "ins" || XmlLite.local(it.first) == "del") }
        val at = e.children.indexOfFirst { it.first == Fmt.q(w, "trPrChange") }.let { if (it < 0) e.children.size else it }; if (mark.isNotEmpty()) e.children.add(at, Fmt.q(w, "ins") to mark)
        return if (e.children.isEmpty()) "" else e.open + e.children.joinToString("") { it.second } + e.close
    }

    /** tcPr [raw] dengan tanda sel [mark]. */
    fun cell(raw: String, mark: String, w: String): String {
        val n = Fmt.q(w, "tcPr"); val e = XmlLite.parseElem(raw) ?: XmlLite.Elem("<$n>", "</$n>", ArrayList(), n)
        e.children.removeAll { XmlLite.prefix(it.first) == w && (XmlLite.local(it.first) == "cellIns" || XmlLite.local(it.first) == "cellDel") }
        val at = e.children.indexOfFirst { it.first == Fmt.q(w, "tcPrChange") }.let { if (it < 0) e.children.size else it }; if (mark.isNotEmpty()) e.children.add(at, Fmt.q(w, "cellIns") to mark)
        return if (e.children.isEmpty()) "" else e.open + e.children.joinToString("") { it.second } + e.close
    }

    /** rPr [raw] tanpa w:rPrChange, lalu diberi [chg] di ujungnya. */
    fun run(raw: String, chg: String, w: String): String {
        val rn = Fmt.q(w, "rPr"); if (raw.isEmpty() || raw.endsWith("/>")) return if (chg.isEmpty()) raw else "<$rn>$chg</$rn>"
        val e = XmlLite.parseElem(raw) ?: return raw; e.children.removeAll { it.first == Fmt.q(w, "rPrChange") }
        return e.open + e.children.joinToString("") { it.second } + chg + e.close
    }

    /** pPr [raw] tanpa bagian yang tidak boleh ada di dalam w:pPrChange. */
    fun plain(raw: String, w: String): String {
        val n = Fmt.q(w, "pPr"); val e = XmlLite.parseElem(raw) ?: return "<$n/>"
        val l = e.children.filter { XmlLite.local(it.first) !in setOf("rPr", "sectPr", "pPrChange") }
        return if (l.isEmpty()) "<$n/>" else "<$n>" + l.joinToString("") { it.second } + "</$n>"
    }
}
