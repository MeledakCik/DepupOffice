package cloud.depup.office

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Tulis isian ke PDF. Semuanya lewat [PdfAppend]: isi asli berkas tidak ditulis ulang.
 *  - terbuka: nilai masuk ke isian aslinya beserta gambarnya, jadi masih bisa diubah di Depup, Acrobat, atau peramban;
 *  - terkunci: gambar isian menjadi isi halaman biasa dan formulirnya dihapus, jadi terbaca sama di aplikasi apa pun.
 * Tempelan bebas, tanda tangan, dan isian hasil pengamatan garis selalu menjadi isi halaman (teksnya tetap teks).
 */
object FormSave {

    fun write(st: FormState, out: OutputStream, locked: Boolean, pen: FormPen? = null) = PdfAppend.write(st.form.f, out) { Job(it, st.form, st, pen).fill(locked) }

    /**
     * Halaman untuk layar pengisian: isian yang digambar sendiri oleh [FormView] dihapus, sisanya (tombol, isian
     * hanya-baca, catatan) menjadi isi halaman karena PdfRenderer Android di bawah 15 tidak menggambarnya. Kotak centang
     * dan pilihan ditinggal dalam keadaan kosongnya, jadi bentuknya persis seperti di berkas; layar cuma menambah tandanya.
     */
    fun canvas(form: PdfForm, out: OutputStream, pen: FormPen? = null) = copy(form, out) { Job(it, form, null, pen).also { j -> j.looks { x -> !drawn(x) } }.flat { x -> !drawn(x) } }

    /** Salinan untuk dilihat/dicetak: semua isian apa adanya menjadi isi halaman. */
    fun flat(form: PdfForm, out: OutputStream, pen: FormPen? = null) = copy(form, out) { Job(it, form, null, pen).also { j -> j.looks() }.flat { true } }

    /** Salinan tampil boleh tanpa kunci (hanya di memori), jadi berkas terenkripsi ditulis ulang dalam keadaan terbuka. */
    private fun copy(form: PdfForm, out: OutputStream, edit: (PdfSave.Ctx) -> Unit) = if (form.f.encrypted) PdfSave.write(form.f, out, null, edit) else PdfAppend.write(form.f, out, edit)

    /** Isian yang digambar layar pengisian, bukan bagian gambar halamannya. */
    fun drawn(x: PdfForm.Field) = x.real && x.kind != PdfForm.Kind.BUTTON && (x.fillable || x.auto)

    /** Periksa hasil simpan dengan membacanya lagi dari awal. null = benar; selain itu penjelasan. */
    fun check(st: FormState, data: ByteArray, locked: Boolean, password: String = ""): String? = try {
        val g = PdfForm.of(PdfFile.open(data, password))
        if (g.pages.size != st.form.pages.size) "jumlah halaman berubah"
        else if (locked) (if (g.fields.any { it.fillable }) "isian belum terkunci" else null)
        else {
            val by = g.fields.associateBy { it.name + it.kind }
            st.edits().keys.firstOrNull { x -> x.real && x.kind != PdfForm.Kind.SIGN && by[x.name + x.kind]?.start != st[x] }?.let { "isian \"${it.label.ifEmpty { it.name }}\" tidak tersimpan" }
        }
    } catch (e: Exception) { e.message ?: "berkas hasil tidak terbaca" }

    // ------------------------------------------------------------------ satu pekerjaan simpan

    private class Paint { val ops = StringBuilder(); val xo = PDict(); val fonts = PDict(); var n = 0 }

    private class Job(val ctx: PdfSave.Ctx, val form: PdfForm, val st: FormState?, val pen: FormPen?) {
        val f = form.f
        val paints = HashMap<Int, Paint>()
        val fonts = HashMap<FormFont, PRef>()
        /** Kotak yang tanda tangannya sudah digambar di halaman: kotaknya disembunyikan. */
        val hide = HashSet<Int>()

        private fun paint(i: Int) = paints.getOrPut(i) { Paint() }

        fun fill(locked: Boolean) {
            val st = st!!
            val acro = acroOwn(create = form.fields.any { it.real })
            for (x in form.fields) if (x.real && (st.touched(x))) if (x.kind == PdfForm.Kind.SIGN) sign(x) else put(x, st[x])
            looks()
            acro?.let {
                it["NeedAppearances"] = null; it["XFA"] = null
                if (form.strays.isNotEmpty()) it["Fields"] = (ctx.res(it["Fields"]) as? List<*>).orEmpty() + form.strays
            }
            for (x in form.fields) if (!x.real) guess(x, st[x])
            for (m in st.marks) mark(m)
            if (locked) flat { true } else flush()
            stamp()
        }

        /** Kamus AcroForm yang boleh diubah; bila tertanam di Catalog, Catalog-nya yang disalin. */
        private fun acroOwn(create: Boolean): PDict? {
            val root = form.root ?: return null
            if (form.acro == null && !create) return null
            val r = f.catalog["AcroForm"]
            if (r is PRef && form.acro != null) return ctx.own(r)
            val a = PDict(LinkedHashMap(form.acro?.m ?: emptyMap()))
            ctx.own(root)["AcroForm"] = a
            return a
        }

        /** Hak pakai Reader (UR3) batal begitu berkas diubah dan memunculkan peringatan di Acrobat: dicabut sekalian. */
        private fun stamp() {
            val root = form.root ?: return
            val perms = f.rdict(f.catalog["Perms"])
            if (perms != null && (perms["UR3"] != null || perms["UR"] != null)) {
                val p = PDict(LinkedHashMap(perms.m)); p["UR3"] = null; p["UR"] = null
                ctx.own(root)["Perms"] = p.takeIf { it.m.isNotEmpty() }
            }
            if (f.catalog["NeedsRendering"] != null) ctx.own(root)["NeedsRendering"] = null
            (f.trailer["Info"] as? PRef)?.let { if (ctx.objs.isNotEmpty() && f.rdict(it) != null) ctx.own(it)["ModDate"] = PStr.of(now()) }
        }

        private fun now(): String {
            val c = java.util.Calendar.getInstance()
            fun p(n: Int) = n.toString().padStart(2, '0')
            val z = c.timeZone.getOffset(c.timeInMillis) / 60000; val a = Math.abs(z)
            return "D:" + c.get(java.util.Calendar.YEAR) + p(c.get(java.util.Calendar.MONTH) + 1) + p(c.get(java.util.Calendar.DAY_OF_MONTH)) + p(c.get(java.util.Calendar.HOUR_OF_DAY)) + p(c.get(java.util.Calendar.MINUTE)) + p(c.get(java.util.Calendar.SECOND)) + (if (z < 0) "-" else "+") + p(a / 60) + "'" + p(a % 60) + "'"
        }

        // ---------------- nilai & gambarnya

        private fun put(x: PdfForm.Field, v: String) {
            val button = x.kind == PdfForm.Kind.CHECK || x.kind == PdfForm.Kind.RADIO
            for (h in x.holders) {
                val d = ctx.own(h)
                d["RV"] = null; d["I"] = null
                d["V"] = when {
                    button -> PName(v.ifEmpty { "Off" })
                    x.many -> x.picks(v).map { PStr.of(it) }.let { if (it.size == 1) it[0] else it }
                    else -> PStr.of(v.replace('\n', '\r'))
                }
                if (x.kind == PdfForm.Kind.LIST || x.kind == PdfForm.Kind.COMBO) x.picks(v).map { p -> x.opts.indexOfFirst { it.value == p } }.filter { it >= 0 }.sorted().takeIf { it.isNotEmpty() }?.let { l -> d["I"] = l.map { it.toLong() } }
            }
            for (s in x.spots) {
                val d = ctx.own(s.ref ?: continue)
                if (button) { if (!states(s)) box(x, s, d); d["AS"] = PName(if (v.isNotEmpty() && v == s.on) s.on else "Off") }
                else d["AP"] = PDict().also { it["N"] = ctx.add(look(x, s, v)) }
            }
        }

        private fun states(s: PdfForm.Spot) = (f.res(f.rdict(s.dict["AP"])?.get("N")) as? PDict)?.let { it[s.on] != null } == true

        /** Kotak centang/pilihan yang tidak membawa gambar: dibuatkan keadaan terpilih & kosongnya. */
        private fun box(x: PdfForm.Field, s: PdfForm.Spot, d: PDict) {
            val n = PDict(); n[s.on] = ctx.add(button(x, s, true)); n["Off"] = ctx.add(button(x, s, false))
            d["AP"] = PDict().also { it["N"] = n }
        }

        /**
         * Isian yang tidak disentuh tetapi gambarnya tidak bisa dipercaya digambar ulang di sini: berkasnya meminta pembaca
         * menggambar sendiri (NeedAppearances), atau ada isinya padahal gambarnya kosong. Tanpa ini nilai yang terlihat di
         * layar pengisian bisa hilang di hasil simpan.
         */
        fun looks(which: (PdfForm.Field) -> Boolean = { true }) {
            for (x in form.fields) if (x.real && st?.touched(x) != true && which(x)) for (s in x.spots) {
                val r = s.ref ?: continue; if (!s.shown) continue
                val button = x.kind == PdfForm.Kind.CHECK || x.kind == PdfForm.Kind.RADIO
                if (button) { if (form.needLooks && !states(s)) { val d = ctx.own(r); box(x, s, d); d["AS"] = PName(if (x.start == s.on) s.on else "Off") } }
                else if (x.kind != PdfForm.Kind.SIGN && x.kind != PdfForm.Kind.BUTTON && (form.needLooks || lost(x, s))) ctx.own(r)["AP"] = PDict().also { it["N"] = ctx.add(look(x, s, x.start)) }
            }
        }

        /** Ada isinya, tetapi gambarnya tidak ada atau tidak memuat satu huruf pun yang terlihat. */
        private fun lost(x: PdfForm.Field, s: PdfForm.Spot): Boolean {
            if (x.start.isBlank()) return false
            val n = f.res(f.rdict(s.dict["AP"])?.get("N")) as? PStream ?: return true
            return try { PdfLayout.look(f, n, f.rdict(form.acro?.get("DR"))).let { l -> l.glyphs.none { !it.invisible } && l.images.isEmpty() && l.shapes.none { it.subs.size > 1 && it.fill != PdfLayout.NONE } } } catch (_: Exception) { false }
        }

        private fun font(face: FormFont): PRef = fonts.getOrPut(face) { ctx.add(PDict().also { it["Type"] = PName("Font"); it["Subtype"] = PName("Type1"); it["BaseFont"] = PName(face.base); if (face.family < 3) it["Encoding"] = PName("WinAnsiEncoding") }) }
        private fun fontName(face: FormFont) = "Dp" + face.family + (if (face.bold) "b" else "") + (if (face.italic) "i" else "")

        private fun form(w: Float, h: Float, ops: CharSequence, s: PdfForm.Spot?, used: Set<FormFont>): PStream {
            val d = PDict(); d["Type"] = PName("XObject"); d["Subtype"] = PName("Form"); d["BBox"] = listOf(0L, 0L, w, h)
            val r = PDict()
            if (used.isNotEmpty()) r["Font"] = PDict().also { m -> for (u in used) m[fontName(u)] = font(u) }
            d["Resources"] = r
            if (s != null) {
                val rw = s.rect[2] - s.rect[0]; val rh = s.rect[3] - s.rect[1]
                when (((PdfFile.int(f.res(f.rdict(s.dict["MK"])?.get("R"))) % 360) + 360) % 360) {
                    90 -> d["Matrix"] = listOf(0L, 1L, -1L, 0L, rw, 0L); 180 -> d["Matrix"] = listOf(-1L, 0L, 0L, -1L, rw, rh); 270 -> d["Matrix"] = listOf(0L, -1L, 1L, 0L, 0L, rh)
                }
            }
            return PdfAppend.stream(ops.toString().toByteArray(Charsets.ISO_8859_1), d)
        }

        private fun rgb(c: Int, op: String) = n((c shr 16 and 255) / 255f) + " " + n((c shr 8 and 255) / 255f) + " " + n((c and 255) / 255f) + " " + op + "\n"

        /** Latar dan tepi kotak sesuai /MK dan /BS. */
        private fun frame(b: StringBuilder, s: PdfForm.Spot, w: Float, h: Float, round: Boolean, cells: Int) {
            if (s.back != 0) { b.append(rgb(s.back, "rg")); if (round) ring(b, w / 2, h / 2, min(w, h) / 2, "f") else b.append("0 0 ${n(w)} ${n(h)} re f\n") }
            val e = s.edgeW; if (s.edge == 0 || e <= 0f) return
            if (round) { b.append(rgb(s.edge, "RG")).append("${n(e)} w\n"); ring(b, w / 2, h / 2, min(w, h) / 2 - e / 2, "S"); return }
            if (s.edgeStyle == 'B' || s.edgeStyle == 'I') {
                val hi = if (s.edgeStyle == 'B') 0xFFFFFFFF.toInt() else 0xFF808080.toInt(); val lo = if (s.edgeStyle == 'B') 0xFF808080.toInt() else 0xFFC0C0C0.toInt()
                val a = e; val c = 2 * e
                b.append(rgb(hi, "rg")).append("${n(a)} ${n(a)} m ${n(a)} ${n(h - a)} l ${n(w - a)} ${n(h - a)} l ${n(w - c)} ${n(h - c)} l ${n(c)} ${n(h - c)} l ${n(c)} ${n(c)} l f\n")
                b.append(rgb(lo, "rg")).append("${n(w - a)} ${n(h - a)} m ${n(w - a)} ${n(a)} l ${n(a)} ${n(a)} l ${n(c)} ${n(c)} l ${n(w - c)} ${n(c)} l ${n(w - c)} ${n(h - c)} l f\n")
            }
            b.append(rgb(s.edge, "RG")).append("${n(e)} w\n")
            if (s.edgeStyle == 'D') b.append("[3 3] 0 d\n")
            if (s.edgeStyle == 'U') b.append("0 ${n(e / 2)} m ${n(w)} ${n(e / 2)} l S\n") else b.append("${n(e / 2)} ${n(e / 2)} ${n(w - e)} ${n(h - e)} re S\n")
            if (cells > 1) { for (i in 1 until cells) b.append("${n(w * i / cells)} 0 m ${n(w * i / cells)} ${n(h)} l "); b.append("S\n") }
        }

        private fun ring(b: StringBuilder, x: Float, y: Float, r: Float, op: String) {
            val k = r * 0.5523f
            b.append("${n(x + r)} ${n(y)} m ${n(x + r)} ${n(y + k)} ${n(x + k)} ${n(y + r)} ${n(x)} ${n(y + r)} c ${n(x - k)} ${n(y + r)} ${n(x - r)} ${n(y + k)} ${n(x - r)} ${n(y)} c ${n(x - r)} ${n(y - k)} ${n(x - k)} ${n(y - r)} ${n(x)} ${n(y - r)} c ${n(x + k)} ${n(y - r)} ${n(x + r)} ${n(y - k)} ${n(x + r)} ${n(y)} c $op\n")
        }

        private fun look(x: PdfForm.Field, s: PdfForm.Spot, v: String): PStream {
            val w = s.across; val h = s.down
            val b = StringBuilder("q\n"); frame(b, s, w, h, false, if (x.comb) x.maxLen else 0); b.append("Q\n")
            val used = HashSet<FormFont>()
            if (v.isNotEmpty() || x.kind == PdfForm.Kind.LIST) {
                val e = s.edgeW
                b.append("/Tx BMC\nq\n${n(e)} ${n(e)} ${n(max(0f, w - 2 * e))} ${n(max(0f, h - 2 * e))} re W n\n")
                if (x.kind == PdfForm.Kind.LIST) list(b, x, s, v, used)
                else {
                    val t = st?.takeIf { it[x] == v }?.shown(x) ?: FormScript.show(if (x.kind == PdfForm.Kind.COMBO) x.labelOf(v) else v, x.format, form.local)
                    val p = FormLook.plan(x, s, if (x.secret) "•".repeat(t.text.length) else t.text, pen)
                    for (l in p.lines) text(b, l.text, x.ink.face, p.size, l.x, h - l.base, if (t.red) 0xFFD00000.toInt() else x.ink.color, used)
                }
                b.append("Q\nEMC\n")
            }
            return form(w, h, b, s, used)
        }

        private fun list(b: StringBuilder, x: PdfForm.Field, s: PdfForm.Spot, v: String, used: MutableSet<FormFont>) {
            val r = FormRows.of(x, s, v)
            for (i in r.first until min(x.opts.size, r.first + r.shown + 1)) {
                val top = s.down - r.pad - (i - r.first) * r.row
                if (x.opts[i].value in r.picks) b.append(rgb(0xFF99C1DA.toInt(), "rg")).append("${n(r.pad / 2)} ${n(top - r.row)} ${n(s.across - r.pad)} ${n(r.row)} re f\n")
                text(b, x.opts[i].label, x.ink.face, r.size, r.pad, top - r.row * 0.76f, x.ink.color, used)
            }
        }

        /** Satu baris teks. Huruf yang tidak dimiliki huruf baku digambar sebagai garis luarnya, supaya terbaca di mana pun. */
        private fun text(b: StringBuilder, t: String, face: FormFont, size: Float, x: Float, y: Float, color: Int, used: MutableSet<FormFont>) {
            if (t.isBlank()) return
            b.append(rgb(color, "rg"))
            if (!face.plain(t) && pen != null) {
                for (p in pen.outline(t, face)) { if (p.size < 6) continue; var i = 0; while (i + 1 < p.size) { b.append(n(x + p[i] * size)).append(' ').append(n(y + p[i + 1] * size)).append(if (i == 0) " m " else " l "); i += 2 }; b.append("h ") }
                b.append("f\n"); return
            }
            used.add(face)
            b.append("BT\n/").append(fontName(face)).append(' ').append(n(size)).append(" Tf\n").append(n(x)).append(' ').append(n(y)).append(" Td\n<")
            for (c in t) { val k = FormFont.code(c).let { if (it < 0) 63 else it }; b.append("0123456789ABCDEF"[k shr 4]).append("0123456789ABCDEF"[k and 15]) }
            b.append("> Tj\nET\n")
        }

        private fun button(x: PdfForm.Field, s: PdfForm.Spot, on: Boolean): PStream {
            val w = s.across; val h = s.down; val b = StringBuilder("q\n")
            frame(b, s, w, h, x.kind == PdfForm.Kind.RADIO && s.mark == 'l', 0); b.append("Q\n")
            if (on) { b.append("q\n"); val k = min(w, h) - 2 * s.edgeW; art(b, s.mark, (w - k) / 2, (h - k) / 2, k, k, x.ink.color); b.append("Q\n") }
            return form(w, h, b, s, emptySet())
        }

        /** Tanda [k] di kotak x,y,w,h (y ke atas). */
        private fun art(b: StringBuilder, k: Char, x: Float, y: Float, w: Float, h: Float, color: Int) {
            val a = FormLook.art(k)
            if (k == 'l') { b.append(rgb(color, "rg")); ring(b, x + w / 2, y + h / 2, min(w, h) * 0.27f, "f"); return }
            if (k == '-') { b.append(rgb(color, "RG")).append("${n(max(0.8f, min(1.6f, h * 0.5f)))} w ${n(x)} ${n(y + h / 2)} m ${n(x + w)} ${n(y + h / 2)} l S\n"); return }
            if (k == 'o') {
                // lonjong mengikuti kotaknya, tebal garisnya tetap
                val rx = w / 2; val ry = h / 2; val cx = x + rx; val cy = y + ry; val c = 0.5523f
                b.append(rgb(color, "RG")).append("1.2 w ${n(cx + rx)} ${n(cy)} m ${n(cx + rx)} ${n(cy + ry * c)} ${n(cx + rx * c)} ${n(cy + ry)} ${n(cx)} ${n(cy + ry)} c ${n(cx - rx * c)} ${n(cy + ry)} ${n(cx - rx)} ${n(cy + ry * c)} ${n(cx - rx)} ${n(cy)} c ${n(cx - rx)} ${n(cy - ry * c)} ${n(cx - rx * c)} ${n(cy - ry)} ${n(cx)} ${n(cy - ry)} c ${n(cx + rx * c)} ${n(cy - ry)} ${n(cx + rx)} ${n(cy - ry * c)} ${n(cx + rx)} ${n(cy)} c S\n"); return
            }
            b.append(rgb(color, if (a.width > 0f) "RG" else "rg")); if (a.width > 0f) b.append("${n(a.width * min(w, h))} w 1 J 1 j\n")
            for (l in a.lines) { var i = 0; while (i + 1 < l.size) { b.append("${n(x + l[i] * w)} ${n(y + (1 - l[i + 1]) * h)} ${if (i == 0) "m" else "l"} "); i += 2 }; b.append(if (a.width > 0f) "S\n" else "h f\n") }
        }

        // ---------------- isi halaman (koordinat tampak → PDF)

        /** Mulai menggambar di kotak tampak [x],[y],[w]×[h]: titik asal di kiri-bawahnya, y ke atas, tegak bagi pembaca. */
        private fun at(page: Int, x: Float, y: Float, w: Float, h: Float, turn: Int = 0, draw: (StringBuilder) -> Unit) {
            val p = paint(page); val m = form.pages[page].back
            // satuan → kotak → halaman tampak (y ke bawah) → PDF
            val inner = when (turn) { 90 -> PdfLayout.M(0f, -1f, -1f, 0f, x + w, y + h); 180 -> PdfLayout.M(-1f, 0f, 0f, 1f, x + w, y); 270 -> PdfLayout.M(0f, 1f, 1f, 0f, x, y); else -> PdfLayout.M(1f, 0f, 0f, -1f, x, y + h) }.times(m)
            p.ops.append("q ${n(inner.a)} ${n(inner.b)} ${n(inner.c)} ${n(inner.d)} ${n(inner.e)} ${n(inner.f)} cm\n"); draw(p.ops); p.ops.append("Q\n")
        }

        private fun use(page: Int, set: Set<FormFont>) { val p = paint(page); for (u in set) p.fonts[fontName(u)] = font(u) }

        private fun guess(x: PdfForm.Field, v: String) {
            if (v.isEmpty()) return
            for (s in x.spots) when (x.kind) {
                PdfForm.Kind.SIGN -> st?.inks?.get(v)?.let { pic(s.page, s.box, it) }
                PdfForm.Kind.CHECK -> { val k = min(s.w, s.h) * 1.06f; at(s.page, (s.box[0] + s.box[2] - k) / 2, (s.box[1] + s.box[3] - k) / 2, k, k) { art(it, v[0], 0f, 0f, k, k, x.ink.color) } }
                else -> { val used = HashSet<FormFont>(); val t = st!!.shown(x).text; val p = FormLook.plan(x, s, t, pen)
                    at(s.page, s.box[0], s.box[1], s.w, s.h, s.turn) { b -> for (l in p.lines) text(b, l.text, x.ink.face, p.size, l.x, s.down - l.base, x.ink.color, used) }; use(s.page, used) }
            }
        }

        private fun mark(m: FormMark) {
            when (m) {
                is FormMark.Text -> { val used = HashSet<FormFont>(); at(m.page, m.x, m.y, 0f, 0f) { b -> m.text.split('\n').forEachIndexed { i, l -> text(b, l, m.face, m.size, 0f, -i * m.size * FormLook.LEAD, m.color, used) } }; use(m.page, used) }
                is FormMark.Tick -> at(m.page, m.box[0], m.box[1], m.box[2] - m.box[0], m.box[3] - m.box[1]) { art(it, m.kind, 0f, 0f, m.box[2] - m.box[0], m.box[3] - m.box[1], m.color) }
                is FormMark.Pic -> st?.inks?.get(m.ink)?.let { pic(m.page, m.box, it) }
            }
        }

        /** Tanda tangan di kotak isiannya. Kotak itu lalu disembunyikan supaya tidak ditindih label "tanda tangani di sini". */
        private fun sign(x: PdfForm.Field) {
            val ink = st!!.inks[st[x]] ?: return
            for (s in x.spots) { pic(s.page, s.box, ink, s.turn); s.ref?.let { r -> hide.add(r.num); val d = ctx.own(r); d["F"] = (PdfFile.int(f.res(d["F"])) or 2).toLong() } }
        }

        private fun pic(page: Int, box: FloatArray, ink: FormInk, turn: Int = 0) {
            val side = turn % 180 != 0
            val bw = box[2] - box[0]; val bh = box[3] - box[1]; val k = min((if (side) bh else bw) / ink.w, (if (side) bw else bh) / ink.h)
            val w = ink.w * k; val h = ink.h * k; val pw = if (side) h else w; val ph = if (side) w else h
            at(page, box[0] + (bw - pw) / 2, box[1] + (bh - ph) / 2, pw, ph, turn) { b ->
                if (ink.rgb != null && ink.alpha != null) {
                    val mask = PdfAppend.stream(ink.alpha, img(ink, "DeviceGray"))
                    val im = PdfAppend.stream(ink.rgb, img(ink, "DeviceRGB").also { it["SMask"] = ctx.add(mask) })
                    val p = paint(page); val name = "DpG${p.n++}"; p.xo[name] = ctx.add(im)
                    b.append("${n(w)} 0 0 ${n(h)} 0 0 cm /$name Do\n")
                }
                for (s in ink.strokes) curve(b, s, k, h)
            }
        }

        private fun img(i: FormInk, cs: String) = PDict().also { it["Type"] = PName("XObject"); it["Subtype"] = PName("Image"); it["Width"] = i.pw.toLong(); it["Height"] = i.ph.toLong(); it["ColorSpace"] = PName(cs); it["BitsPerComponent"] = 8L }

        /** Goresan pena: kurva halus lewat titik tengah tiap ruas, sama dengan yang digambar di layar. */
        private fun curve(b: StringBuilder, s: FormInk.Stroke, k: Float, h: Float) {
            val p = s.pts; if (p.size < 2) return
            fun x(i: Int) = p[2 * i] * k
            fun y(i: Int) = h - p[2 * i + 1] * k
            b.append(rgb(s.color, "RG")).append("${n(s.width * k)} w 1 J 1 j ${n(x(0))} ${n(y(0))} m ")
            val c = p.size / 2
            if (c == 1) b.append("${n(x(0))} ${n(y(0))} l")
            var px = x(0); var py = y(0)
            for (i in 1 until c) {
                val last = i == c - 1; val ex = if (last) x(i) else (x(i) + x(i + 1)) / 2; val ey = if (last) y(i) else (y(i) + y(i + 1)) / 2
                // kuadratik (px,py)-(xi,yi)-(ex,ey) → kubik
                b.append("${n(px + 2 * (x(i) - px) / 3)} ${n(py + 2 * (y(i) - py) / 3)} ${n(ex + 2 * (x(i) - ex) / 3)} ${n(ey + 2 * (y(i) - ey) / 3)} ${n(ex)} ${n(ey)} c ")
                px = ex; py = ey
            }
            b.append("S\n")
        }

        // ---------------- meratakan isian ke halaman

        /** Isian yang dipilih [take] (dan catatan lain yang bergambar) menjadi isi halaman; AcroForm-nya dihapus. */
        fun flat(take: (PdfForm.Field) -> Boolean) {
            val own = HashMap<Int, PdfForm.Field>(); for (x in form.fields) for (s in x.spots) s.ref?.let { own[it.num] = x }
            for ((i, sh) in form.pages.withIndex()) {
                val r = sh.page.ref ?: continue
                val an = (ctx.res(sh.page.dict["Annots"]) as? List<*>) ?: continue
                val keep = ArrayList<Any?>()
                for (a in an) {
                    val d = ctx.res(a).let { PdfFile.dict(it) } ?: continue
                    val sub = d.name("Subtype")
                    if (sub == "Widget") {
                        val x = own[(a as? PRef)?.num ?: -1]
                        if (x != null && !take(x)) { if (x.kind == PdfForm.Kind.CHECK || x.kind == PdfForm.Kind.RADIO) draw(i, d, "Off"); continue }
                        // tombol yang tidak ikut dicetak (Cetak, Kirim, Atur ulang) tidak ada gunanya di hasil akhir
                        if (st != null && x?.kind == PdfForm.Kind.BUTTON && PdfFile.int(f.res(d["F"])) and 4 == 0) continue
                        if ((a as? PRef)?.num !in hide) draw(i, d)
                    } else if (st != null || sub == "Link" || sub == "Popup") keep.add(a) else draw(i, d)
                }
                if (keep.size != an.size) ctx.own(r)["Annots"] = keep.ifEmpty { null }
            }
            form.root?.let { if (form.acro != null) ctx.own(it)["AcroForm"] = null }
            flush()
        }

        /** Gambar /AP sebuah anotasi di tempatnya (ISO 32000-1 algoritme 8.1). */
        private fun draw(page: Int, d: PDict, state: String? = null) {
            if (PdfFile.int(f.res(d["F"])) and (2 or 32) != 0) return
            val n0 = f.rdict(d["AP"])?.get("N") ?: PdfFile.dict(ctx.res(d["AP"]))?.get("N") ?: return
            var r = n0 as? PRef
            var o = ctx.res(n0)
            if (o is PDict) { val s = o[state ?: d.name("AS") ?: return] ?: return; r = s as? PRef; o = ctx.res(s) }
            val ap = o as? PStream ?: return
            fun nums(k: String, src: PDict) = (ctx.res(src[k]) as? List<*>)?.map { PdfFile.num(ctx.res(it)).toFloat() }
            val q = nums("Rect", d)?.takeIf { it.size >= 4 } ?: return
            val bb = nums("BBox", ap.dict)?.takeIf { it.size >= 4 } ?: return
            val m = nums("Matrix", ap.dict)?.takeIf { it.size >= 6 }?.let { PdfLayout.M(it[0], it[1], it[2], it[3], it[4], it[5]) } ?: PdfLayout.M.I
            val at = PdfForm.fit(q.toFloatArray(), bb.toFloatArray(), m) ?: return
            // sebagian berkas lupa menandai gambarnya sebagai form, atau menitipkan hurufnya di /DR formulir (yang dihapus)
            val dr = if (ap.dict["Resources"] == null) form.acro?.get("DR") else null
            val ref = if (r != null && dr == null && ap.dict.name("Subtype") == "Form") r else ctx.add(PStream(PDict(LinkedHashMap(ap.dict.m)).also { it["Type"] = PName("XObject"); it["Subtype"] = PName("Form"); if (dr != null) it["Resources"] = dr }, ap.raw))
            val p = paint(page); val name = "DpA${p.n++}"; p.xo[name] = ref
            p.ops.append("q ${n(at.a)} 0 0 ${n(at.d)} ${n(at.e)} ${n(at.f)} cm /$name Do Q\n")
        }

        private var open: PRef? = null

        /** Tempel hasil gambar tiap halaman sebagai SATU form XObject di belakang isi aslinya. */
        private fun flush() {
            for ((i, p) in paints) {
                if (p.ops.isEmpty()) continue
                val sh = form.pages[i]; val r = sh.page.ref ?: continue
                val pd = ctx.own(r)
                val d = PDict(); d["Type"] = PName("XObject"); d["Subtype"] = PName("Form"); d["BBox"] = sh.page.box.toList()
                d["Resources"] = PDict().also { q -> if (p.xo.m.isNotEmpty()) q["XObject"] = p.xo; if (p.fonts.m.isNotEmpty()) q["Font"] = p.fonts }
                val fo = ctx.add(PdfAppend.stream(p.ops.toString().toByteArray(Charsets.ISO_8859_1), d))
                val res = PDict(LinkedHashMap((PdfFile.dict(ctx.res(pd["Resources"])) ?: sh.page.res).m))
                val xo = PDict(LinkedHashMap(PdfFile.dict(ctx.res(res["XObject"]))?.m ?: emptyMap()))
                var k = 0; while (xo["DpIsi$k"] != null) k++
                xo["DpIsi$k"] = fo; res["XObject"] = xo; pd["Resources"] = res
                val old = pd["Contents"].let { c -> when (val o = ctx.res(c)) { is List<*> -> o; null -> emptyList(); else -> listOf(c) } }
                val q = open ?: ctx.add(PStream(PDict(), "q\n".toByteArray())).also { open = it }
                pd["Contents"] = listOf(q) + old + ctx.add(PStream(PDict(), "\nQ\nq /DpIsi$k Do Q\n".toByteArray()))
            }
            paints.clear()
        }
    }

    /** Angka pendek untuk isi halaman. */
    internal fun n(v: Float): String {
        val r = Math.round(v * 1000.0) / 1000.0
        if (r == Math.rint(r)) return r.toLong().toString()
        val s = java.math.BigDecimal.valueOf(r).toPlainString()
        return s
    }
}

/** Baris daftar pilihan yang tampak; dipakai layar dan penulis PDF. */
class FormRows(val size: Float, val row: Float, val first: Int, val shown: Int, val pad: Float, val picks: Set<String>) {
    companion object {
        fun of(x: PdfForm.Field, s: PdfForm.Spot, v: String): FormRows {
            val size = if (x.ink.size > 0f) x.ink.size else 12f.coerceAtMost(s.down * 0.7f)
            val row = size * 1.2f; val pad = FormLook.pad(s); val shown = max(1, ((s.down - 2 * pad) / row).toInt())
            val picks = x.picks(v).toSet()
            val top = x.opts.indexOfFirst { it.value in picks }
            return FormRows(size, row, if (top < shown) 0 else (top - shown / 2).coerceIn(0, max(0, x.opts.size - shown)), shown, pad, picks)
        }
    }
}
