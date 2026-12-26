package cloud.depup.office

import kotlin.math.max
import kotlin.math.min

/**
 * Formulir di dalam PDF (AcroForm) — murni JVM. Membaca pohon isian beserta sifat warisannya, letak kotaknya di halaman
 * yang TAMPAK (sesudah /Rotate), pilihan, format, dan hitungan otomatis. Dokumen aslinya tidak pernah diubah dari sini:
 * nilai yang sedang diisi ada di [FormState], dan [FormSave] yang menuliskannya.
 *
 * Halaman tanpa isian (formulir dari Word yang cuma dicetak ke PDF) bisa ditambahi isian hasil pengamatan garis dan
 * kotak di halaman itu ([FormGuess]); isian semacam ini tidak punya [Spot.ref] dan disimpan sebagai isi halaman biasa.
 */
class PdfForm private constructor(val f: PdfFile, val pages: List<Sheet>, val root: PRef?, val acro: PDict?) {

    enum class Kind { TEXT, CHECK, RADIO, COMBO, LIST, SIGN, BUTTON }
    /** Cara mengisi yang paling pas: menentukan papan ketik dan pemilih tanggal. */
    enum class Hint { PLAIN, NAME, DATE, TIME, NUMBER, PHONE, EMAIL, LONG }

    /** Satu halaman; [w]×[h] = ukuran tampak (pt). [see] = koordinat PDF → tampak (y ke bawah), [back] kebalikannya. */
    class Sheet(val page: PdfFile.Page) {
        private val bw = page.box[2] - page.box[0]; private val bh = page.box[3] - page.box[1]
        private val side = page.rotate == 90 || page.rotate == 270
        val w = if (side) bh else bw
        val h = if (side) bw else bh
        val see: PdfLayout.M = page.box.let { b -> when (page.rotate) {
            90 -> PdfLayout.M(0f, 1f, 1f, 0f, -b[1], -b[0]); 180 -> PdfLayout.M(-1f, 0f, 0f, 1f, b[2], -b[1])
            270 -> PdfLayout.M(0f, -1f, -1f, 0f, b[3], b[2]); else -> PdfLayout.M(1f, 0f, 0f, -1f, -b[0], b[3]) } }
        val back: PdfLayout.M = page.box.let { b -> when (page.rotate) {
            90 -> PdfLayout.M(0f, 1f, 1f, 0f, b[0], b[1]); 180 -> PdfLayout.M(-1f, 0f, 0f, 1f, b[2], b[1])
            270 -> PdfLayout.M(0f, -1f, -1f, 0f, b[2], b[3]); else -> PdfLayout.M(1f, 0f, 0f, -1f, b[0], b[3]) } }
        fun box(r: FloatArray): FloatArray { val x0 = see.x(r[0], r[1]); val y0 = see.y(r[0], r[1]); val x1 = see.x(r[2], r[3]); val y1 = see.y(r[2], r[3]); return floatArrayOf(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1)) }
    }

    class Opt(val value: String, val label: String)

    /** Huruf isian dari /DA. [size] 0 = menyesuaikan kotak, tetapi tidak melebihi [top] (0 = tanpa batas). */
    class Ink(val face: FormFont, val size: Float, val color: Int, val top: Float = 0f)

    /**
     * Satu kotak isian di halaman (widget). [box] = kiri,atas,kanan,bawah tampak (pt); [rect] = kotak yang sama dalam
     * koordinat PDF; [turn] = putaran tulisan berlawanan jarum jam di halaman yang tampak; [own] = kotak centang/pilihan
     * yang gambarnya dibawa berkasnya sendiri; [stamp] = tanda di gambar itu (letaknya di halaman tampak).
     */
    class Spot(val ref: PRef?, val dict: PDict, val page: Int, val rect: FloatArray, val box: FloatArray, val turn: Int, val on: String = "", var option: String = "",
               val back: Int = 0, val edge: Int = 0, val edgeW: Float = 0f, val edgeStyle: Char = 'S', val mark: Char = '4', val shown: Boolean = true, val print: Boolean = true, val own: Boolean = false, val stamp: FormLook.Stamp? = null) {
        val w get() = box[2] - box[0]; val h get() = box[3] - box[1]
        /** Ukuran dari sudut pandang tulisan (kotak yang diputar 90° bertukar lebar & tinggi). */
        val across get() = if (turn % 180 == 0) w else h
        val down get() = if (turn % 180 == 0) h else w
    }

    class Field(val id: Int, val name: String, val kind: Kind, val flags: Int, val spots: List<Spot>, val holders: List<PRef>, val start: String, val reset: String,
                val ink: Ink, val align: Int = 0, val maxLen: Int = 0, val opts: List<Opt> = emptyList(), val format: FormScript.Format? = null,
                val range: FormScript.Range? = null, val calc: FormScript.Calc? = null, var label: String = "", val action: String = "", val lift: Float = 0f) {
        /** true = isian asli PDF; false = hasil pengamatan garis/kotak di halaman. */
        val real get() = holders.isNotEmpty()
        val readOnly get() = flags and 1 != 0
        val required get() = flags and 2 != 0
        val multi get() = kind == Kind.TEXT && flags and (1 shl 12) != 0
        val secret get() = kind == Kind.TEXT && flags and (1 shl 13) != 0
        val comb get() = kind == Kind.TEXT && maxLen > 0 && flags and (1 shl 24) != 0 && flags and ((1 shl 12) or (1 shl 13) or (1 shl 20)) == 0
        val editable get() = kind == Kind.COMBO && flags and (1 shl 18) != 0
        val many get() = kind == Kind.LIST && flags and (1 shl 21) != 0
        val stay get() = kind == Kind.RADIO && flags and (1 shl 14) != 0
        /** Dihitung sendiri oleh formulirnya: tidak diketik. */
        val auto get() = calc?.known == true
        val fillable get() = !readOnly && !auto && kind != Kind.BUTTON && spots.any { it.shown } && !(kind == Kind.SIGN && start.isNotEmpty())
        var hint = Hint.PLAIN
        /** Nilai yang terpilih (daftar bisa lebih dari satu). */
        fun picks(v: String): List<String> = if (v.isEmpty()) emptyList() else if (many) v.split('\n') else listOf(v)
        fun labelOf(v: String): String = opts.firstOrNull { it.value == v }?.label ?: opts.firstOrNull { it.label == v }?.label ?: v
    }

    /** Daftarnya diganti utuh saat bertambah, jadi aman dibaca thread lain (penyimpan) kapan saja. */
    @Volatile var fields: List<Field> = emptyList(); private set
    /** Isian per halaman, urut pindah; dan kotaknya, yang ditanya kanvas di setiap frame. */
    private val onPage = HashMap<Int, List<Field>>(); private val onSpot = HashMap<Int, List<Pair<Field, Spot>>>()
    /** Nomor urut kotak di /Annots halamannya. */
    private val rank = HashMap<Int, Int>()
    /** Kotak isian yang ada di halaman tetapi tidak terdaftar di AcroForm: didaftarkan saat disimpan. */
    val strays = ArrayList<PRef>()
    /** Naskah penghitung menurut urutan formulir (/CO). */
    var order: List<Field> = emptyList(); private set
    /** 0 = bukan XFA; 1 = XFA dengan isian biasa di dalamnya (bisa diisi); 2 = XFA murni (hanya Acrobat yang bisa). */
    var xfa = 0; private set
    /** Sudah ada tanda tangan digital; [frozen] = penandatangan melarang perubahan apa pun. */
    var signed = false; private set
    var frozen = false; private set
    val needLooks get() = acro != null && f.res(acro["NeedAppearances"]) == true
    /** Bahasa formulir: nama bulan ditulis dalam bahasa yang sama. Dibaca dari teks halaman pertama ([tongue]). */
    var local = true; private set
    fun tongue(words: String) {
        fun n(r: String) = Regex("(?i)(?<![a-z])(?:$r)(?![a-z])").findAll(words).count()
        local = n("the|and|name|date|address|of|for|with|number|signature|please|your|birth|phone") <= n("yang|dan|nama|tanggal|alamat|untuk|dengan|nomor|tempat|lahir|saya|di|tanda|tangan|jenis")
    }

    fun page(i: Int): List<Field> = onPage.getOrPut(i) { sort(i, fields.filter { fl -> fl.spots.any { it.page == i && it.shown } }) }
    /** Semua kotak yang tampak di halaman [i]. */
    fun spots(i: Int): List<Pair<Field, Spot>> = onSpot.getOrPut(i) { page(i).flatMap { fl -> fl.spots.filter { it.page == i && it.shown }.map { fl to it } } }
    val hasReal get() = fields.any { it.real }
    /** Punya isian asli yang bisa diisi: halamannya tidak perlu diamati. */
    val askable: Boolean by lazy { fields.any { it.real && (it.fillable || it.auto) } }

    /** Tambah isian hasil pengamatan; nomor isian yang sudah ada tidak berubah. */
    fun add(list: List<(Int) -> Field>) { val n = fields.size; fields = fields + list.mapIndexed { i, mk -> mk(n + i) }; onPage.clear(); onSpot.clear(); version++ }
    /** Naik setiap daftar isian bertambah. */
    var version = 0; private set

    // ------------------------------------------------------------------ urutan pindah

    private fun sort(page: Int, l: List<Field>): List<Field> {
        if (l.size < 2) return l
        fun spot(x: Field) = x.spots.first { it.page == page && it.shown }
        val tabs = pages[page].page.dict.name("Tabs")
        val asIs = l.sortedBy { x -> x.spots.minOf { s -> if (s.page == page) s.ref?.let { rank[it.num] } ?: Int.MAX_VALUE else Int.MAX_VALUE } }
        // Urutan di berkas = urutan yang dilihat pembuatnya di Acrobat; diabaikan hanya bila meloncat-loncat ke atas
        if (l.all { it.real } && tabs != "R" && tabs != "C") {
            val up = asIs.zipWithNext().count { (a, b) -> spot(b).box[3] < spot(a).box[1] - 2f }
            if (up <= max(1, l.size / 4)) return asIs
        }
        if (tabs == "C") return l.sortedWith(compareBy({ (spot(it).box[0] / 24f).toInt() }, { spot(it).box[1] }))
        return rows(l) { spot(it).box }
    }

    // ------------------------------------------------------------------ membaca

    private inner class Raw(val name: String, val head: PDict, val inh: PDict) { val holders = ArrayList<PRef>(); val widgets = ArrayList<PRef>(); val seen = HashSet<Int>() }

    private fun read() {
        val raws = LinkedHashMap<String, Raw>(); val seen = HashSet<Int>(); val byRef = HashMap<Int, Raw>()
        fun walk(o: Any?, prefix: String, inh: PDict, depth: Int) {
            val r = o as? PRef ?: return
            if (depth > 48 || !seen.add(r.num)) return
            val d = f.rdict(r) ?: return
            val h = PDict(LinkedHashMap(inh.m))
            for (k in INHERIT) d[k]?.let { h[k] = it }
            val own = (f.res(d["T"]) as? PStr)?.let { text(it) }
            val name = if (own == null) prefix else if (prefix.isEmpty()) own else "$prefix.$own"
            val kids = (f.res(d["Kids"]) as? List<*>).orEmpty()
            val sub = kids.any { k -> f.rdict(k)?.let { it["T"] != null } == true }
            if (sub) { for (k in kids) walk(k, name, h, depth + 1); return }
            if (h.name("FT") == null) return
            val raw = raws.getOrPut(name) { Raw(name, d, h) }
            raw.holders.add(r); byRef[r.num] = raw
            if (kids.isEmpty()) raw.widgets.add(r) else for (k in kids) (k as? PRef)?.let { if (seen.add(it.num)) raw.widgets.add(it) }
        }
        (f.res(acro?.get("Fields")) as? List<*>)?.forEach { walk(it, "", PDict(), 0) }

        // letak tiap kotak: halaman yang memuatnya di /Annots (bukan /P, yang sering salah di hasil gabungan)
        val at = HashMap<Int, Int>()
        for ((i, s) in pages.withIndex()) for ((n0, a) in (f.res(s.page.dict["Annots"]) as? List<*>).orEmpty().withIndex()) {
            val r = a as? PRef ?: continue
            rank.putIfAbsent(r.num, n0)
            val d = f.rdict(r) ?: continue
            if (d.name("Subtype") != "Widget") continue
            at.putIfAbsent(r.num, i)
            if (r.num in seen) continue
            var top = r; var g = 0
            while (g++ < 32) top = f.rdict(top)?.get("Parent") as? PRef ?: break
            if (top.num in seen) continue
            val n = raws.size; walk(top, "", PDict(), 0)
            if (raws.size > n) strays.add(top)
        }

        val list = ArrayList<Field>()
        for (raw in raws.values) try { field(raw, at, list.size)?.let { list.add(it) } } catch (_: Exception) {}
        fields = list
        val byHolder = HashMap<Int, Field>(); for (x in fields) for (h in x.holders) byHolder[h.num] = x
        val co = (f.res(acro?.get("CO")) as? List<*>).orEmpty().mapNotNull { (it as? PRef)?.let { r -> byHolder[r.num] } }
        order = (co + fields).filter { it.auto }.distinct()

        for (x in fields) if (x.kind == Kind.SIGN && x.start.isNotEmpty()) signed = true
        val mdp = f.rdict(f.rdict(f.catalog["Perms"])?.get("DocMDP"))
        if (mdp != null) {
            signed = true
            val p = (f.res(mdp["Reference"]) as? List<*>)?.firstNotNullOfOrNull { f.rdict(f.rdict(it)?.get("TransformParams"))?.let { t -> PdfFile.int(f.res(t["P"]), 2) } } ?: 2
            frozen = p == 1
        }
        if (f.res(acro?.get("XFA")) != null) xfa = if (fields.none { it.fillable } || f.res(f.catalog["NeedsRendering"]) == true) 2 else 1
    }

    private fun field(raw: Raw, at: Map<Int, Int>, id: Int): Field? {
        val h = raw.inh; val d = raw.head
        val flags = PdfFile.int(f.res(h["Ff"]))
        val kind = when (h.name("FT")) {
            "Tx" -> Kind.TEXT
            "Btn" -> if (flags and (1 shl 16) != 0) Kind.BUTTON else if (flags and (1 shl 15) != 0) Kind.RADIO else Kind.CHECK
            "Ch" -> if (flags and (1 shl 17) != 0) Kind.COMBO else Kind.LIST
            "Sig" -> Kind.SIGN
            else -> return null
        }
        val button = kind == Kind.CHECK || kind == Kind.RADIO
        val optRaw = (f.res(h["Opt"]) as? List<*>).orEmpty().map { f.res(it) }
        val opts = optRaw.mapNotNull { o -> when (o) { is PStr -> text(o).let { Opt(it, it) }; is List<*> -> { val a = word(o.getOrNull(0)); Opt(a, word(o.getOrNull(1)).ifEmpty { a }) }; else -> null } }
        val spots = raw.widgets.mapIndexedNotNull { i, r -> spot(r, at[r.num] ?: return@mapIndexedNotNull null, button, if (button) opts.getOrNull(i)?.label.orEmpty() else "") }
        var v = value(kind, h["V"])
        if (button && v.isEmpty()) v = spots.firstOrNull { s -> s.dict.name("AS").let { it != null && it != "Off" } }?.on.orEmpty()
        // sebagian pembuat menyimpan label pilihan alih-alih nama keadaannya
        if (button && v.isNotEmpty() && spots.none { it.on == v }) v = spots.firstOrNull { it.option == v }?.on ?: v
        val aa = f.rdict(d["AA"]) ?: raw.widgets.firstNotNullOfOrNull { f.rdict(f.rdict(it)?.get("AA")) }
        fun js(k: String) = script(aa?.get(k))
        val format = FormScript.format(js("F")) ?: FormScript.format(js("K"))
        val da = (f.res(h["DA"]) ?: raw.widgets.firstNotNullOfOrNull { f.res(f.rdict(it)?.get("DA")) } ?: f.res(acro?.get("DA"))) as? PStr
        var fl = flags
        if (raw.widgets.isNotEmpty() && raw.widgets.all { PdfFile.int(f.res(f.rdict(it)?.get("F"))) and 64 != 0 }) fl = fl or 1
        if (kind == Kind.SIGN && f.rdict(h["V"]) != null) v = "digital"
        val x = Field(id, raw.name, kind, fl, spots, raw.holders, v, value(kind, h["DV"]), ink(da), PdfFile.int(f.res(h["Q"]), PdfFile.int(f.res(acro?.get("Q")))).coerceIn(0, 2),
            PdfFile.int(f.res(h["MaxLen"])).coerceIn(0, 100_000), if (button) emptyList() else opts, format, FormScript.range(js("V")), if (kind == Kind.TEXT || kind == Kind.COMBO) FormScript.calc(js("C")) else null,
            clean((f.res(d["TU"]) as? PStr)?.let { text(it) }.orEmpty()), if (kind == Kind.BUTTON) press(raw) else "")
        return x
    }

    private fun spot(r: PRef, page: Int, button: Boolean, option: String): Spot? {
        val d = f.rdict(r) ?: return null
        val q = (f.res(d["Rect"]) as? List<*>)?.map { PdfFile.num(f.res(it)).toFloat() }?.takeIf { it.size >= 4 } ?: return null
        val rect = floatArrayOf(min(q[0], q[2]), min(q[1], q[3]), max(q[0], q[2]), max(q[1], q[3]))
        val sheet = pages[page]
        val mk = f.rdict(d["MK"]); val bs = f.rdict(d["BS"])
        val fl = PdfFile.int(f.res(d["F"]))
        var on = ""; var own = false
        if (button) {
            val ap = f.rdict(d["AP"])
            fun keys(k: String) = (f.res(ap?.get(k)) as? PDict)?.m?.keys?.firstOrNull { it != "Off" }
            on = keys("N") ?: keys("D") ?: d.name("AS")?.takeIf { it != "Off" } ?: "Yes"
            own = keys("N") != null
        }
        val edge = color(mk?.get("BC"))
        val bw = (bs?.get("W") ?: (f.res(d["Border"]) as? List<*>)?.getOrNull(2))?.let { PdfFile.num(f.res(it), 1.0).toFloat() } ?: 1f
        val turn = ((PdfFile.int(f.res(mk?.get("R"))) - sheet.page.rotate) % 360 + 360) % 360
        val ok = rect[2] - rect[0] > 0.5f && rect[3] - rect[1] > 0.5f && fl and (2 or 32) == 0
        val ca = (f.res(mk?.get("CA")) as? PStr)?.let { text(it) }?.firstOrNull()
        return Spot(r, d, page, rect, sheet.box(rect), turn / 90 * 90, on, option, color(mk?.get("BG")), edge, if (edge != 0) bw.coerceIn(0f, 12f) else 0f,
            bs?.name("S")?.firstOrNull() ?: 'S', ca ?: '4', ok, fl and 4 != 0, own, if (own && ok) try { stamp(d, on, ca, sheet) } catch (_: Exception) { null } else null)
    }

    private class Look(val on: ByteArray, val off: ByteArray?, val ca: Char?, val w: Float, val h: Float) {
        override fun hashCode() = on.contentHashCode() * 31 + off.contentHashCode()
        override fun equals(other: Any?) = other is Look && ca == other.ca && w == other.w && h == other.h && on.contentEquals(other.on) && off.contentEquals(other.off)
    }
    private val drawn = HashMap<Look, Array<FormLook.Stamp?>>()

    private fun stamp(d: PDict, on: String, ca: Char?, sheet: Sheet): FormLook.Stamp? {
        val n = f.rdict(f.rdict(d["AP"])?.get("N")) ?: return null; val a = f.res(n[on]) as? PStream ?: return null
        fun nums(o: Any?, c: Int) = (f.res(o) as? List<*>)?.map { PdfFile.num(f.res(it)).toFloat() }?.takeIf { it.size >= c }?.toFloatArray()
        val bb = nums(a.dict["BBox"], 4) ?: return null; val own = nums(a.dict["Matrix"], 6)?.let { PdfLayout.M(it[0], it[1], it[2], it[3], it[4], it[5]) } ?: PdfLayout.M.I
        val m = own.times(fit(nums(d["Rect"], 4) ?: return null, bb, own) ?: return null); val dr = f.rdict(acro?.get("DR"))
        // ratusan kotak centang biasanya memakai gambar yang sama persis: cukup dibaca sekali
        val b0 = f.res(n["Off"]) as? PStream; val key = Look(a.raw, b0?.raw, ca, bb[2] - bb[0], bb[3] - bb[1])
        val s = drawn.getOrPut(key) { arrayOf(FormLook.stamp(PdfLayout.look(f, a, dr), b0?.let { PdfLayout.look(f, it, dr) }, Math.abs(bb[2] - bb[0]), Math.abs(bb[3] - bb[1]), ca)) }[0] ?: return null
        val b = s.box; val x = floatArrayOf(m.x(b[0], b[1]), m.x(b[2], b[1]), m.x(b[2], b[3]), m.x(b[0], b[3])); val y = floatArrayOf(m.y(b[0], b[1]), m.y(b[2], b[1]), m.y(b[2], b[3]), m.y(b[0], b[3]))
        return FormLook.Stamp(s.kind, sheet.box(floatArrayOf(x.min(), y.min(), x.max(), y.max())), s.color)
    }

    private fun value(kind: Kind, o: Any?): String = when (val v = f.res(o)) {
        null -> ""
        is PName -> if (v.n == "Off") "" else v.n
        is PStr -> text(v).replace("\r\n", "\n").replace('\r', '\n').let { if ((kind == Kind.CHECK || kind == Kind.RADIO) && it == "Off") "" else it }
        is PStream -> try { text(PStr(f.decode(v, null))) } catch (_: Exception) { "" }
        is List<*> -> v.mapNotNull { (f.res(it) as? PStr)?.let { s -> text(s) } }.joinToString("\n")
        is Number -> FormScript.plain(v.toDouble())
        else -> ""
    }

    private fun word(o: Any?): String = when (val v = f.res(o)) { is PStr -> text(v); is PName -> v.n; is Number -> FormScript.plain(v.toDouble()); else -> "" }

    private fun script(o: Any?): String? {
        val a = f.rdict(o) ?: return null
        if (a.name("S") != "JavaScript") return null
        return when (val j = f.res(a["JS"])) { is PStr -> text(j); is PStream -> try { text(PStr(f.decode(j, null))) } catch (_: Exception) { null }; else -> null }?.take(20_000)
    }

    /** Tombol yang berguna di ponsel: "reset" atau "url:…"; "kirim" hanya dijelaskan (Depup tidak mengirim isian ke server). */
    private fun press(raw: Raw): String {
        val a = f.rdict(raw.head["A"]) ?: raw.widgets.firstNotNullOfOrNull { f.rdict(f.rdict(it)?.get("A")) } ?: return ""
        return when (a.name("S")) { "ResetForm" -> "reset"; "URI" -> "url:" + word(a["URI"]); "SubmitForm" -> "kirim"; else -> "" }
    }

    private fun color(o: Any?): Int {
        val c = (f.res(o) as? List<*>)?.map { PdfFile.num(f.res(it)).toFloat() } ?: return 0
        return when (c.size) { 1 -> PdfLayout.gray(c[0]); 3 -> PdfLayout.rgb(c[0], c[1], c[2]); 4 -> PdfLayout.cmyk(c[0], c[1], c[2], c[3]); else -> 0 }
    }

    /** Gaya huruf yang sama dipakai ribuan isian: dibaca sekali per bunyi /DA. */
    private val styles = HashMap<String, Ink>()
    private fun ink(da: PStr?): Ink = styles.getOrPut(da?.b?.toString(Charsets.ISO_8859_1).orEmpty()) { style(da) }

    private fun style(da: PStr?): Ink {
        var face = FormFont.SANS; var size = 0f; var color = 0xFF000000.toInt()
        if (da != null) try {
            val lx = PdfLexer(da.b); val a = ArrayList<Any?>()
            fun n(i: Int) = PdfFile.num(a.getOrNull(a.size - i)).toFloat()
            while (true) {
                lx.skipWs(); if (lx.p >= lx.end) break
                val o = lx.obj(false)
                if (o !is PdfLexer.Op) { a.add(o); if (a.size > 32) break; continue }
                when (o.k) {
                    "Tf" -> { size = Math.abs(n(1)); face = face((a.getOrNull(a.size - 2) as? PName)?.n.orEmpty()) }
                    "g" -> color = PdfLayout.gray(n(1)); "rg" -> color = PdfLayout.rgb(n(3), n(2), n(1)); "k" -> color = PdfLayout.cmyk(n(4), n(3), n(2), n(1))
                }
                a.clear()
            }
        } catch (_: Exception) {}
        return Ink(face, if (size > 300f) 0f else size, color)
    }

    private fun face(res: String): FormFont {
        val d = f.rdict(f.rdict(f.rdict(acro?.get("DR"))?.get("Font"))?.get(res))
        return FormFont.of((d?.name("BaseFont") ?: "").ifEmpty { res })
    }

    companion object {
        /** Letak gambar anotasi di halaman (ISO 32000-1 algoritme 8.1): kotak [bb] yang sudah diputar [m] dipaskan ke [rect]. */
        fun fit(rect: FloatArray, bb: FloatArray, m: PdfLayout.M): PdfLayout.M? {
            val xs = floatArrayOf(m.x(bb[0], bb[1]), m.x(bb[2], bb[1]), m.x(bb[2], bb[3]), m.x(bb[0], bb[3])); val ys = floatArrayOf(m.y(bb[0], bb[1]), m.y(bb[2], bb[1]), m.y(bb[2], bb[3]), m.y(bb[0], bb[3]))
            val w = xs.max() - xs.min(); val h = ys.max() - ys.min(); if (w <= 0f || h <= 0f) return null
            val sx = Math.abs(rect[2] - rect[0]) / w; val sy = Math.abs(rect[3] - rect[1]) / h
            return PdfLayout.M(sx, 0f, 0f, sy, min(rect[0], rect[2]) - xs.min() * sx, min(rect[1], rect[3]) - ys.min() * sy)
        }

        private val INHERIT = arrayOf("FT", "Ff", "V", "DV", "DA", "Q", "MaxLen", "Opt")

        fun of(f: PdfFile): PdfForm {
            val root = f.trailer["Root"] as? PRef
            val x = PdfForm(f, f.pages().map { Sheet(it) }, root, f.rdict(f.catalog["AcroForm"]))
            x.read()
            return x
        }

        /** Ada isian yang bisa diisi atau sudah berisi (dipakai pembaca untuk menawarkan pengisian). */
        fun any(f: PdfFile): Boolean = f.rdict(f.catalog["AcroForm"])?.let { (f.res(it["Fields"]) as? List<*>)?.isNotEmpty() == true || it["XFA"] != null } == true

        /** Baris demi baris (kiri ke kanan); kotak yang tengahnya sejajar dianggap sebaris. */
        fun <T> rows(l: List<T>, box: (T) -> FloatArray): List<T> {
            val out = ArrayList<T>(); val rest = l.sortedBy { box(it)[1] }.toMutableList()
            while (rest.isNotEmpty()) {
                val a = box(rest[0]); val row = rest.filter { val b = box(it); val mid = (b[1] + b[3]) / 2; mid <= a[3] && mid >= a[1] || (a[1] + a[3]) / 2 in b[1]..b[3] && b[3] - b[1] < 3 * (a[3] - a[1]) }.ifEmpty { listOf(rest[0]) }
                out.addAll(row.sortedBy { box(it)[0] }); rest.removeAll(row.toSet())
            }
            return out
        }

        private const val DOC = "\u02D8\u02C7\u02C6\u02D9\u02DD\u02DB\u02DA\u02DC"
        private const val DOC80 = "\u2022\u2020\u2021\u2026\u2014\u2013\u0192\u2044\u2039\u203A\u2212\u2030\u201E\u201C\u201D\u2018\u2019\u201A\u2122\uFB01\uFB02\u0141\u0152\u0160\u0178\u017D\u0131\u0142\u0153\u0161\u017E\uFFFD\u20AC"

        /** String teks PDF; berbeda dari [PStr.text] pada kode 0x18–0x1F & 0x80–0xA0 (PDFDocEncoding, bukan Latin-1). */
        fun text(s: PStr): String {
            val b = s.b
            if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
            if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() || b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte()) return s.text()
            val o = StringBuilder(b.size)
            for (x in b) { val c = x.toInt() and 0xFF; o.append(if (c in 0x18..0x1F) DOC[c - 0x18] else if (c in 0x80..0xA0) DOC80[c - 0x80] else c.toChar()) }
            return o.toString()
        }

        /** Keterangan satu baris: spasi berlebih, titik dua, dan titik-titik di ujung dibuang. */
        fun clean(s: String): String = s.replace(Regex("[\\s\\u00A0_]+"), " ").trim().trimEnd(':', '.', '…', '-', '*', ' ').trimStart('*', '-', ' ', '•').let { if (it.length > 80) it.take(79).trimEnd() + "…" else it }

        /** Nama isian yang ditulis manusia ("nama_lengkap", "txtTanggalLahir") → "Nama lengkap"; nama buatan mesin → "". */
        fun nice(name: String): String {
            val last = name.substringAfterLast('.').replace(Regex("\\[\\d+]"), "")
            if (Regex("(?i)^(text|txt|field|fill|undefined|untitled|check ?box|cb|chk|radio|button|group|combo|list|dropdown|f\\d|c\\d|p\\d|topmost|subform|page|isian|kotak|signature|tanggal|date)?[ _-]*\\d*(_\\d+)*([a-z]{0,2}\\d*)?(_af_\\w+)?$").matches(last) && !Regex("(?i)^(signature|tanggal|date)").containsMatchIn(last)) return ""
            val t = last.replace(Regex("^(txt|tf|cb|chk|cmb|rb|fld|inp)(?=[A-Z_])"), "").replace(Regex("(?i)_af_\\w+$"), "").replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ").replace(Regex("[_\\-]+"), " ").replace(Regex("\\s*\\d+$"), "").trim()
            if (t.count { it.isLetter() } < 2) return ""
            return t.lowercase().replaceFirstChar { it.uppercase() }
        }
    }
}

/**
 * Isian yang sedang dikerjakan: nilai tiap isian, tempelan bebas, dan riwayat urung/ulang. Satu-satunya pemilik keadaan
 * (layar hanya membaca). Semua perubahan lewat [edit] supaya hitungan otomatis dan urung selalu ikut.
 */
class FormState(val form: PdfForm) {
    private val vals = HashMap<Int, String>()
    var marks: List<FormMark> = emptyList(); private set
    /** Gambar tanda tangan, dirujuk oleh nilai isian tanda tangan & [FormMark.Pic]. */
    val inks = HashMap<String, FormInk>()

    private class Step(val before: Map<Int, String?>, val after: Map<Int, String?>, val m0: List<FormMark>, val m1: List<FormMark>)
    private val past = ArrayList<Step>(); private val future = ArrayList<Step>()
    private var savedAt: Step? = null
    var revision = 0; private set
    /** Isian yang berubah sejak terakhir ditanya (kanvas menggambarnya langsung selama animasinya). */
    private val news = HashSet<Int>()
    fun news(): Set<Int> = if (news.isEmpty()) emptySet() else HashSet(news).also { news.clear() }
    /** Isian yang baru saja berubah (untuk animasi). */
    var changed: Set<Int> = emptySet(); private set

    operator fun get(x: PdfForm.Field): String = vals[x.id] ?: x.start
    fun touched(x: PdfForm.Field) = vals[x.id].let { it != null && it != x.start }
    val canUndo get() = past.isNotEmpty(); val canRedo get() = future.isNotEmpty()
    private var revived = false
    val dirty get() = revived || past.lastOrNull() !== savedAt
    fun saved() { savedAt = past.lastOrNull(); revived = false }
    /** Lanjutkan dari draf: menjadi titik awal (tidak bisa diurungkan), tetapi masih dianggap belum disimpan. */
    fun revive(values: Map<PdfForm.Field, String>, m: List<FormMark>, i: Map<String, FormInk>) { for ((x, v) in values) { vals[x.id] = v; news.add(x.id) }; marks = m; inks.putAll(i); revived = values.isNotEmpty() || m.isNotEmpty(); revision++ }

    /** Tampilan nilai isian [x] (berformat). */
    fun shown(x: PdfForm.Field): FormScript.Shown {
        val v = this[x]
        return if (x.kind == PdfForm.Kind.COMBO) FormScript.show(x.labelOf(v), x.format, form.local) else FormScript.show(v, x.format, form.local)
    }

    /** Ubah beberapa isian dan/atau tempelan sebagai SATU langkah urung. false = tidak ada yang berubah. */
    fun edit(changes: Map<PdfForm.Field, String> = emptyMap(), marks1: List<FormMark> = marks): Boolean {
        val before = HashMap<Int, String?>()
        fun put(x: PdfForm.Field, v: String) { if (this[x] == v) return; if (x.id !in before) before[x.id] = vals[x.id]; vals[x.id] = v }
        for ((x, v) in changes) put(x, v)
        if (before.isNotEmpty()) calc(::put)
        val real = before.filter { (id, old) -> (old ?: form.fields[id].start) != (vals[id] ?: form.fields[id].start) }
        if (real.isEmpty() && marks1 == marks) return false
        past.add(Step(real, real.keys.associateWith { vals[it] }, marks, marks1)); if (past.size > 400) past.removeAt(0)
        future.clear(); marks = marks1; changed = real.keys; news.addAll(changed); revision++
        return true
    }

    /** Hitungan otomatis, menurut urutan formulir. Dua putaran cukup untuk hitungan yang saling memakai di luar urutan. */
    private fun calc(put: (PdfForm.Field, String) -> Unit) {
        if (form.order.isEmpty()) return
        val get = { n: String -> named[n].orEmpty().map { this[it] } }
        repeat(2) { for (x in form.order) x.calc?.run(get)?.let { put(x, it) } }
    }

    /** Nama → isian bernama itu dan anak-anaknya ("total" juga berarti total.0, total.1). */
    private val named: Map<String, List<PdfForm.Field>> by lazy {
        val m = HashMap<String, ArrayList<PdfForm.Field>>()
        for (x in form.fields) if (x.real) { var n = x.name; while (true) { m.getOrPut(n) { ArrayList() }.add(x); n = n.substringBeforeLast('.', ""); if (n.isEmpty()) break } }
        m
    }

    private fun go(from: ArrayList<Step>, to: ArrayList<Step>, back: Boolean): Boolean {
        val s = from.removeLastOrNull() ?: return false
        for ((id, v) in if (back) s.before else s.after) if (v == null) vals.remove(id) else vals[id] = v
        marks = if (back) s.m0 else s.m1
        changed = s.before.keys; news.addAll(changed); to.add(s); revision++
        return true
    }
    fun undo() = go(past, future, true)
    fun redo() = go(future, past, false)

    /** Kembalikan ke nilai bawaan formulir; tanda tangan & tempelan ikut dibersihkan. */
    fun reset() = edit(form.fields.filter { (it.fillable || it.auto) && it.kind != PdfForm.Kind.SIGN }.associateWith { it.reset } + form.fields.filter { it.fillable && it.kind == PdfForm.Kind.SIGN }.associateWith { "" }, emptyList())

    /** Yang bisa diisi, menurut halaman lalu urutan pindah. */
    fun todo(): List<PdfForm.Field> { if (listed != form.version) { listed = form.version; list = form.pages.indices.flatMap { form.page(it) }.distinct().filter { it.fillable } }; return list }
    private var list: List<PdfForm.Field> = emptyList(); private var listed = -1
    fun empty(x: PdfForm.Field) = this[x].isBlank()
    /**
     * Isian wajib yang masih kosong. Kotak centang hanya dihitung bila pembuatnya memang memilah: banyak alat menandai
     * SEMUA kotak centang wajib tanpa maksud apa-apa, dan itu akan memaksa pengguna mencentang semuanya.
     */
    fun missing(): List<PdfForm.Field> {
        val ticks = form.fields.filter { it.kind == PdfForm.Kind.CHECK }; val real = ticks.any { !it.required }
        return todo().filter { it.required && empty(it) && (it.kind != PdfForm.Kind.CHECK || real) }
    }

    /** Untuk draf: hanya yang berbeda dari berkasnya. */
    fun edits(): Map<PdfForm.Field, String> = form.fields.filter { touched(it) }.associateWith { this[it] }
}

/** Tempelan bebas di halaman (koordinat tampak, pt). Tak berubah: mengubah = mengganti dengan salinan. */
sealed class FormMark(val page: Int, val id: Int) {
    /** Teks; [x],[y] = kiri & garis dasar baris pertama. */
    class Text(page: Int, id: Int, val x: Float, val y: Float, val text: String, val size: Float, val color: Int, val face: FormFont = FormFont.SANS) : FormMark(page, id)
    /** Tanda: '4' centang, '8' silang, 'l' titik, '-' garis coret, 'o' lingkaran. */
    class Tick(page: Int, id: Int, val kind: Char, val box: FloatArray, val color: Int) : FormMark(page, id)
    class Pic(page: Int, id: Int, val ink: String, val box: FloatArray) : FormMark(page, id)
}

/** Gambar tanda tangan: goresan (tajam di ukuran berapa pun) atau foto yang latarnya sudah dibuang. */
class FormInk(val w: Float, val h: Float, val strokes: List<Stroke> = emptyList(), val rgb: ByteArray? = null, val alpha: ByteArray? = null, val pw: Int = 0, val ph: Int = 0) {
    /** [pts] = x,y berselang; [width] = tebal, dalam satuan [w]×[h]. */
    class Stroke(val pts: FloatArray, val width: Float, val color: Int)
}
