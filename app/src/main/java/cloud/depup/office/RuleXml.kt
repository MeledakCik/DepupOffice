package cloud.depup.office

import java.util.UUID

/**
 * Format bersyarat ⇄ XML Excel. Ada dua tempat: `conditionalFormatting` di badan lembar (Excel 2007) dan perluasannya di
 * `extLst` (Excel 2010: sumbu & warna negatif bilah data, ikon baru, rumus yang merujuk lembar lain). Murni, diuji JVM.
 */
internal object RuleXml {
    const val X14 = "http://schemas.microsoft.com/office/spreadsheetml/2009/9/main"
    const val XM = "http://schemas.microsoft.com/office/excel/2006/main"
    /** Perluasan lembar berisi aturan 2010, dan penghubung aturan biasa ke pasangannya di sana. */
    const val SHEET_EXT = "{78C0D931-6437-407d-A8EE-F0AAD7539E65}"
    const val RULE_EXT = "{B025F937-C7B1-47D3-B67F-A62EFF666E3E}"
    private val KINDS = RuleKind.entries.associateBy { it.xml }
    private val OPS = RuleOp.entries.associateBy { it.xml }
    private val POINTS = RulePoint.Type.entries.associateBy { it.xml }

    fun areas(sqref: String?): List<CellRange> = sqref?.trim()?.split(' ', '\n', '\t')?.mapNotNull { p -> if (p.isEmpty()) null else CellRec.range(p)?.norm()?.let { CellRange(it.top, it.left, it.bottom.coerceAtMost(FormulaRefs.MAX_ROWS - 1), it.right.coerceAtMost(FormulaRefs.MAX_COLS - 1)) } }.orEmpty()

    // ---------- membaca ----------

    /** Mengumpulkan aturan satu lembar; panggil [main] dan [ext] menurut urutannya di berkas, lalu [done]. */
    class Reader(private val styles: StyleBook) {
        private class Got(var rule: SheetRule, val priority: Int)
        private val all = ArrayList<Got>(); private val mates = HashMap<String, Got>(); private var block = 0; private var xBlock = 0

        /** Satu elemen `conditionalFormatting` di badan lembar. */
        fun main(e: XmlEl) {
            val b = block++; val areas = areas(e["sqref"]); var i = -1
            for (r in e.els) if (r.local == "cfRule") {
                i++; if (areas.isEmpty()) continue
                val dxf = r.int("dxfId") ?: -1; val look = styles.look(dxf)
                val x = rule(r, areas, look)?.copy(from = RuleFrom(b, i, -1, -1, dxf, look)) ?: continue
                val g = Got(x, r.int("priority") ?: Int.MAX_VALUE); all.add(g)
                r.child("extLst")?.all("id")?.firstOrNull()?.text?.trim()?.let { mates[it.uppercase()] = g }
            }
        }

        /** Satu elemen `x14:conditionalFormatting` di `extLst`. */
        fun ext(e: XmlEl) {
            val b = xBlock++; val areas = areas(e.child("sqref")?.text); var i = -1
            for (r in e.els) if (r.local == "cfRule") {
                i++
                val g = r["id"]?.let { mates[it.trim().uppercase()] }
                if (g != null) { g.rule = mate(g.rule, r).let { it.copy(from = it.from!!.copy(xBlock = b, xAt = i)) }; continue }
                if (areas.isEmpty()) continue
                val look = r.child("dxf")?.let { styles.lookOf(it) } ?: RuleLook.NONE
                val x = rule(r, areas, look)?.copy(from = RuleFrom(-1, -1, b, i, -1, look)) ?: continue
                all.add(Got(x, r.int("priority") ?: Int.MAX_VALUE))
            }
        }
        /** Bilah data 2007 digabung dengan keterangan lengkapnya di bagian 2010. */
        private fun mate(r: SheetRule, e: XmlEl): SheetRule {
            val d = e.child("dataBar") ?: return r; val was = r.bar ?: return r
            val p = points(d); return r.copy(points = if (p.size >= 2) p.take(2) else r.points, bar = bar(d, was.color), show = d["showValue"].let { it == null || yes(it) } && r.show)
        }

        fun done(): List<SheetRule> = all.sortedBy { it.priority }.map { it.rule }

        private fun yes(v: String?) = v == "1" || v == "true"
        private fun XmlEl.flag(n: String, def: Boolean) = this[n]?.let { yes(it) } ?: def

        private fun rule(e: XmlEl, areas: List<CellRange>, look: RuleLook): SheetRule? {
            val kind = KINDS[e["type"]] ?: return null
            val f = e.els.filter { it.local == "formula" || it.local == "f" }.map { XlsxText.decode(it.text).trim().removePrefix("=") }.filter { it.isNotEmpty() }
            val args = f.map { FxNames.toShow(it) }
            val r = SheetRule(kind, areas, look, e.flag("stopIfTrue", false))
            fun plain() = args.firstOrNull()?.let { r.copy(kind = RuleKind.FORMULA, args = listOf(it)) }
            return when (kind) {
                RuleKind.CELL -> { val op = OPS[e["operator"]] ?: return null; if (args.size < (if (op.two) 2 else 1)) null else r.copy(op = op, args = args.take(if (op.two) 2 else 1)) }
                RuleKind.FORMULA -> plain()
                RuleKind.TOP -> r.copy(rank = (e.int("rank") ?: 10).coerceAtLeast(1), percent = e.flag("percent", false), low = e.flag("bottom", false))
                RuleKind.AVERAGE -> r.copy(low = !e.flag("aboveAverage", true), equal = e.flag("equalAverage", false), dev = (e.int("stdDev") ?: 0).coerceAtLeast(0))
                RuleKind.TWICE, RuleKind.UNIQUE -> r
                RuleKind.HAS, RuleKind.LACKS, RuleKind.BEGINS, RuleKind.ENDS -> {
                    val t = args.firstOrNull()?.let { word(it, kind, r) }
                    if (t != null) r.copy(text = t) else if (args.isNotEmpty()) plain() else e["text"]?.let { r.copy(text = XlsxText.decode(it)) }
                }
                RuleKind.BLANK, RuleKind.FILLED, RuleKind.ERROR, RuleKind.SOUND ->
                    // rumusnya ditulis sendiri oleh pembuat berkas: rumus itulah yang berlaku
                    if (args.isEmpty() || squeezed(args[0]) == squeezed(formula(r)!!)) r else plain()
                RuleKind.PERIOD -> e["timePeriod"]?.let { r.copy(period = it) } ?: plain()
                RuleKind.SCALE -> { val s = e.child("colorScale") ?: return null; val p = points(s); val c = s.els.filter { it.local == "color" }.map { styles.rgb(it) ?: WHITE }; if (p.size < 2 || p.size != c.size) null else r.copy(points = p, colors = c) }
                RuleKind.BAR -> {
                    val d = e.child("dataBar") ?: return null; val p = points(d); if (p.size < 2) return null
                    val c = d.child("color")?.let { styles.rgb(it) } ?: d.child("fillColor")?.let { styles.rgb(it) } ?: BLUE
                    r.copy(points = p.take(2), show = d.flag("showValue", true), bar = if (e.pfx.startsWith("x14") || d.child("negativeFillColor") != null || d.child("axisColor") != null) bar(d, c)
                        else RuleBar(c, least = part(d, "minLength", 10), most = part(d, "maxLength", 90), axis = RuleBar.Axis.NONE, old = true))
                }
                RuleKind.ICONS -> {
                    val s = e.child("iconSet") ?: return null; val name = s["iconSet"] ?: "3TrafficLights1"; val p = points(s)
                    val own = s.els.filter { it.local == "cfIcon" }.map { i -> i.int("iconId")?.let { k -> RuleGlyphs.of(i["iconSet"].orEmpty())?.glyphs?.getOrNull(k) } ?: -1 }
                    if (p.isEmpty() || own.isEmpty() && RuleGlyphs.of(name) == null) null
                    else r.copy(points = p, icons = name, glyphs = own.ifEmpty { null }, reverse = s.flag("reverse", false), show = s.flag("showValue", true))
                }
            }
        }

        private fun points(e: XmlEl): List<RulePoint> = e.els.filter { it.local == "cfvo" }.map { v ->
            // sebagian aplikasi menulis angka di batas yang tidak memerlukannya (val="0" pada "min")
            val t = POINTS[v["type"]] ?: RulePoint.Type.NUM; RulePoint(t, if (!RulePoint(t).asks) "" else (v["val"] ?: v.child("f")?.text).orEmpty().trim().removePrefix("=").let { FxNames.toShow(it) }, v.flag("gte", true))
        }
        private fun part(e: XmlEl, n: String, def: Int) = (e.int(n) ?: def).coerceIn(0, 100) / 100f
        private fun bar(d: XmlEl, color: Int): RuleBar {
            val c = d.child("fillColor")?.let { styles.rgb(it) } ?: color; val edged = d.flag("border", false)
            return RuleBar(c, d.flag("gradient", true), if (edged) d.child("borderColor")?.let { styles.rgb(it) } ?: c else 0,
                if (d.flag("negativeBarColorSameAsPositive", false)) 0 else d.child("negativeFillColor")?.let { styles.rgb(it) } ?: RuleBar.RED,
                if (!edged || d.flag("negativeBarBorderColorSameAsPositive", true)) 0 else d.child("negativeBorderColor")?.let { styles.rgb(it) } ?: RuleBar.RED,
                when (d["axisPosition"]) { "middle" -> RuleBar.Axis.MIDDLE; "none" -> RuleBar.Axis.NONE; else -> RuleBar.Axis.AUTO }, d.child("axisColor")?.let { styles.rgb(it) } ?: RuleBar.BLACK,
                part(d, "minLength", 10), part(d, "maxLength", 90), d["direction"] == "rightToLeft")
        }

        private fun squeezed(f: String) = f.filter { it != ' ' && it != '$' }.uppercase()
        /** Yang dicari dari rumus baku Excel ("NOT(ISERROR(SEARCH("abc",A1)))"): teksnya, atau "=" + rujukannya. null = bukan bentuk baku. */
        private fun word(f: String, kind: RuleKind, r: SheetRule): String? {
            val m = (when (kind) { RuleKind.HAS -> HAS; RuleKind.LACKS -> LACKS; RuleKind.BEGINS -> BEGINS; else -> ENDS }).matchEntire(f.trim()) ?: return null
            val searched = kind == RuleKind.HAS || kind == RuleKind.LACKS
            val cell = m.groupValues[if (searched) 2 else 1]; val x = m.groupValues[if (searched) 1 else 2].trim()
            if (squeezed(cell) != CellRange.a1(r.top, r.left)) return null
            if (x.length >= 2 && x[0] == '"' && x.last() == '"') { val t = x.substring(1, x.length - 1); if (!t.replace("\"\"", "").contains('"')) return t.replace("\"\"", "\"") }
            return if (x.isEmpty()) null else "=$x"
        }
    }
    private val CELL = "(\\$?[A-Za-z]{1,3}\\$?[0-9]{1,7})"
    private val OPT = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    private val HAS = Regex("NOT\\(\\s*ISERROR\\(\\s*SEARCH\\((.*),\\s*$CELL\\s*\\)\\s*\\)\\s*\\)", OPT)
    private val LACKS = Regex("ISERROR\\(\\s*SEARCH\\((.*),\\s*$CELL\\s*\\)\\s*\\)", OPT)
    private val BEGINS = Regex("LEFT\\(\\s*$CELL\\s*,\\s*(?:LEN\\(.*\\)|[0-9]+)\\s*\\)\\s*=(.*)", OPT)
    private val ENDS = Regex("RIGHT\\(\\s*$CELL\\s*,\\s*(?:LEN\\(.*\\)|[0-9]+)\\s*\\)\\s*=(.*)", OPT)
    private const val WHITE = 0xFFFFFFFF.toInt(); private const val BLUE = 0xFF638EC6.toInt()

    // ---------- menulis ----------

    /** Rumus baku Excel untuk aturan [r] (tanpa "="); null = jenis ini tidak memakai rumus. */
    fun formula(r: SheetRule, a: String = CellRange.a1(r.top, r.left)): String? {
        val t = if (r.text.startsWith("=") && r.text.length > 1) r.text.substring(1) else "\"" + r.text.replace("\"", "\"\"") + "\""
        return when (r.kind) {
            RuleKind.HAS -> "NOT(ISERROR(SEARCH($t,$a)))"
            RuleKind.LACKS -> "ISERROR(SEARCH($t,$a))"
            RuleKind.BEGINS -> "LEFT($a,LEN($t))=$t"
            RuleKind.ENDS -> "RIGHT($a,LEN($t))=$t"
            RuleKind.BLANK -> "LEN(TRIM($a))=0"
            RuleKind.FILLED -> "LEN(TRIM($a))>0"
            RuleKind.ERROR -> "ISERROR($a)"
            RuleKind.SOUND -> "NOT(ISERROR($a))"
            RuleKind.PERIOD -> when (r.period) {
                "today" -> "FLOOR($a,1)=TODAY()"
                "yesterday" -> "FLOOR($a,1)=TODAY()-1"
                "tomorrow" -> "FLOOR($a,1)=TODAY()+1"
                "last7Days" -> "AND(TODAY()-FLOOR($a,1)<=6,FLOOR($a,1)<=TODAY())"
                "thisWeek" -> "AND(TODAY()-ROUNDDOWN($a,0)<=WEEKDAY(TODAY())-1,ROUNDDOWN($a,0)-TODAY()<=7-WEEKDAY(TODAY()))"
                "lastWeek" -> "AND(TODAY()-ROUNDDOWN($a,0)>=(WEEKDAY(TODAY())),TODAY()-ROUNDDOWN($a,0)<(WEEKDAY(TODAY())+7))"
                "nextWeek" -> "AND(ROUNDDOWN($a,0)-TODAY()>(7-WEEKDAY(TODAY())),ROUNDDOWN($a,0)-TODAY()<(15-WEEKDAY(TODAY())))"
                "thisMonth" -> "AND(MONTH($a)=MONTH(TODAY()),YEAR($a)=YEAR(TODAY()))"
                "lastMonth" -> "AND(MONTH($a)=MONTH(EDATE(TODAY(),0-1)),YEAR($a)=YEAR(EDATE(TODAY(),0-1)))"
                "nextMonth" -> "AND(MONTH($a)=MONTH(EDATE(TODAY(),0+1)),YEAR($a)=YEAR(EDATE(TODAY(),0+1)))"
                else -> null
            }
            else -> null
        }
    }

    private fun argb(c: Int) = String.format(java.util.Locale.ROOT, "FF%06X", c and 0xFFFFFF)
    private fun el(n: String, vararg a: Pair<String, String?>) = XmlEl(n).also { for ((k, v) in a) if (v != null) it[k] = v }
    private fun text(n: String, t: String) = XmlEl(n).also { it.text = t }
    private fun file(f: String) = FxNames.toFile(f, true)

    /** Rujukan ke lembar lain hanya sah di bagian perluasannya. */
    private fun away(r: SheetRule) = (r.args + r.text.takeIf { it.startsWith("=") }.orEmpty() + r.points.map { it.value }).any { f -> var q = false; f.any { ch -> if (ch == '"') q = !q; ch == '!' && !q } }
    private fun later(r: SheetRule) = r.kind == RuleKind.ICONS && (r.glyphs != null || RuleGlyphs.of(r.icons)?.later == true) || r.kind != RuleKind.BAR && away(r)

    /** Aturan siap tulis: [main] untuk badan lembar, [ext] untuk perluasannya (salah satunya boleh tidak ada). */
    class Out(val main: XmlEl?, val ext: XmlEl?)

    /** [p] = awalan nama elemen lembarnya; [dxf] = indeks gaya di berkas (-1 = tanpa gaya), [inline] = gayanya sebagai elemen. */
    fun write(r: SheetRule, priority: Int, p: String, dxf: Int, inline: () -> XmlEl?): Out {
        val x = later(r); val q = if (x) "x14:" else p; val f = if (x) "xm:f" else p + "formula"
        val e = el(q + "cfRule", "type" to r.kind.xml, "dxfId" to if (x || dxf < 0 || r.kind.graded) null else dxf.toString(), "priority" to priority.toString(), "stopIfTrue" to if (r.stop) "1" else null)
        when (r.kind) {
            RuleKind.CELL -> { e["operator"] = r.op.xml; for (a in r.args) e.kids.add(text(f, file(a))) }
            RuleKind.FORMULA -> e.kids.add(text(f, file(r.args.first())))
            RuleKind.TOP -> { if (r.percent) e["percent"] = "1"; if (r.low) e["bottom"] = "1"; e["rank"] = r.rank.toString() }
            RuleKind.AVERAGE -> { if (r.low) e["aboveAverage"] = "0"; if (r.equal) e["equalAverage"] = "1"; if (r.dev > 0) e["stdDev"] = r.dev.toString() }
            RuleKind.HAS, RuleKind.LACKS, RuleKind.BEGINS, RuleKind.ENDS -> {
                e["operator"] = when (r.kind) { RuleKind.HAS -> "containsText"; RuleKind.LACKS -> "notContains"; else -> r.kind.xml }
                if (!r.text.startsWith("=")) e["text"] = XlsxText.encode(r.text)
                e.kids.add(text(f, file(formula(r)!!)))
            }
            RuleKind.BLANK, RuleKind.FILLED, RuleKind.ERROR, RuleKind.SOUND -> e.kids.add(text(f, formula(r)!!))
            RuleKind.PERIOD -> { e["timePeriod"] = r.period; formula(r)?.let { e.kids.add(text(f, it)) } }
            RuleKind.SCALE -> e.kids.add(el(q + "colorScale").also { s -> for (v in r.points) s.kids.add(point(v, q)); for (c in r.colors) s.kids.add(el(q + "color", "rgb" to argb(c))) })
            RuleKind.ICONS -> e.kids.add(el(q + "iconSet", "iconSet" to r.icons, "showValue" to if (r.show) null else "0", "reverse" to if (r.reverse && r.glyphs == null) "1" else null, "custom" to if (r.glyphs != null) "1" else null).also { s ->
                for (v in r.points) s.kids.add(point(v, q))
                r.glyphs?.forEach { g -> val set = RuleGlyphs.sets.firstOrNull { g in it.glyphs }; s.kids.add(el("x14:cfIcon", "iconSet" to (set?.name ?: "NoIcons"), "iconId" to (set?.glyphs?.indexOf(g) ?: 0).toString())) }
            })
            RuleKind.TWICE, RuleKind.UNIQUE -> {}
            RuleKind.BAR -> return bar(e, r, p)
        }
        if (!x) return Out(e, null)
        e["id"] = guid(); inline()?.let { e.kids.add(it) }
        return Out(null, e)
    }

    private fun guid() = "{" + UUID.randomUUID().toString().uppercase() + "}"

    private fun point(v: RulePoint, q: String): XmlEl {
        val e = el(q + "cfvo", "type" to v.type.xml)
        if (v.asks) v.value.ifEmpty { "0" }.let { t -> val n = if (t.toDoubleOrNull() != null) t else file(t); if (q == "x14:") e.kids.add(text("xm:f", n)) else e["val"] = n }
        if (!v.gte) e["gte"] = "0"
        return e
    }

    private fun bar(e: XmlEl, r: SheetRule, p: String): Out {
        val b = r.bar!!
        // Excel 2007 tidak mengenal batas otomatis: terendah & tertinggi menjadi gantinya
        fun old(v: RulePoint) = if (v.type == RulePoint.Type.AUTO_MIN) RulePoint(RulePoint.Type.MIN) else if (v.type == RulePoint.Type.AUTO_MAX) RulePoint(RulePoint.Type.MAX) else v
        fun pct(f: Float) = Math.round(f * 100).toString()
        e.kids.add(el(p + "dataBar", "minLength" to if (b.old && b.least != 0.1f) pct(b.least) else null, "maxLength" to if (b.old && b.most != 0.9f) pct(b.most) else null, "showValue" to if (r.show) null else "0").also { d ->
            for (v in r.points) d.kids.add(point(old(v), p)); d.kids.add(el(p + "color", "rgb" to argb(b.color)))
        })
        if (b.old) return Out(e, null)
        val id = guid()
        e.kids.add(el(p + "extLst").also { l -> l.kids.add(el(p + "ext", "xmlns:x14" to X14, "uri" to RULE_EXT).also { it.kids.add(text("x14:id", id)) }) })
        val x = el("x14:cfRule", "type" to r.kind.xml, "id" to id)
        x.kids.add(el("x14:dataBar", "minLength" to pct(b.least), "maxLength" to pct(b.most), "showValue" to if (r.show) null else "0", "border" to if (b.border != 0) "1" else null, "gradient" to if (b.gradient) null else "0",
            "direction" to if (b.back) "rightToLeft" else null, "negativeBarColorSameAsPositive" to if (b.negative == 0) "1" else null, "negativeBarBorderColorSameAsPositive" to if (b.border != 0 && b.negativeBorder != 0) "0" else null,
            "axisPosition" to if (b.axis == RuleBar.Axis.AUTO) null else b.axis.xml).also { d ->
            for (v in r.points) d.kids.add(point(v, "x14:"))
            if (b.border != 0) d.kids.add(el("x14:borderColor", "rgb" to argb(b.border)))
            if (b.negative != 0) d.kids.add(el("x14:negativeFillColor", "rgb" to argb(b.negative)))
            if (b.border != 0 && b.negativeBorder != 0) d.kids.add(el("x14:negativeBorderColor", "rgb" to argb(b.negativeBorder)))
            if (b.axis != RuleBar.Axis.NONE) d.kids.add(el("x14:axisColor", "rgb" to argb(b.axisColor)))
        })
        return Out(e, x)
    }
}

/**
 * Menulis aturan sebuah lembar ke berkas asalnya. Aturan yang tidak disentuh tetap elemen aslinya (hanya nomor keutamaannya
 * yang ikut urutan baru); yang baru, dipindah, atau diubah ditulis dari modelnya. Bila tidak ada yang diubah pengguna
 * ([idle]), bagian ini tidak ikut campur sama sekali.
 */
internal class RulePatch(private val s: SheetData, private val sh: Remap.Shift, private val styles: StylePatch) {
    private val base = s.rulesFrom
    /**
     * Aturan sekarang. Yang hanya ikut bergeser disalin dari aslinya menurut peta barisnya; bila hasilnya lain dengan yang di
     * editor (kolom baru di tepi rentangnya, lalu kolom lamanya dihapus), aturannya ditulis dari keadaan di editor.
     */
    private val now = if (sh.rows.identity && sh.cols.identity) s.rules else {
        val copy = SheetRules.mapped(base, sh.rows, sh.cols, s.name).associateBy { it.from }
        s.rules.map { r -> val m = copy[r.from]; if (r.state != SheetRule.SAME || r.from == null || m != null && m.areas.toSet() == r.areas.toSet() && m.sameAs(r)) r else r.copy(state = SheetRule.PLACED) }
    }
    /** Tidak ada yang diubah selain letak baris & kolom, yang sudah diurus [SheetTail]. */
    val idle: Boolean = now.all { it.state == SheetRule.SAME && it.from != null } && now.map { it.from } == base.filter { b -> b.areas.any { sh.range(it) != null } }.map { it.from }
    private class New(val rule: SheetRule, val priority: Int)
    private val fresh = if (idle) emptyList() else now.mapIndexed { i, r -> New(r, i + 1) }.filter { it.rule.from == null || it.rule.state != SheetRule.SAME }
    private var made: List<Pair<New, RuleXml.Out>>? = null
    private fun made(p: String) = made ?: fresh.map { n ->
        val r = n.rule; val had = r.from?.takeIf { it.look == r.look && it.dxf >= 0 }?.dxf
        n to RuleXml.write(r, n.priority, p, if (r.kind.graded) -1 else had ?: if (r.look.none) -1 else styles.dxf(r.look)) { if (r.look.none) null else styles.dxfEl(r.look, "x14:dxf") }
    }.also { made = it }

    /** Aturan asli yang tetap: null = dibuang; selain itu keutamaannya. [known] false = jenis yang tidak dikenal, dibiarkan. */
    private fun keep(e: XmlEl, at: (RuleFrom, Int) -> Boolean) {
        var i = -1; var odd = 0
        e.kids.removeAll { k ->
            if (k !is XmlEl || k.local != "cfRule") return@removeAll false
            i++; val j = i
            if (base.none { at(it.from!!, j) }) { if (k["priority"] != null) k["priority"] = (now.size + ++odd).toString(); return@removeAll false }
            val n = now.indexOfFirst { r -> r.state == SheetRule.SAME && r.from?.let { at(it, j) } == true }
            if (n < 0) return@removeAll true
            if (k["priority"] != null && k["priority"] != (n + 1).toString()) k["priority"] = (n + 1).toString()
            false
        }
    }

    /** `conditionalFormatting` ke-[block] (sudah digeser); false = bagiannya habis. */
    fun main(e: XmlEl, block: Int): Boolean { keep(e) { f, j -> f.block == block && f.at == j }; return e.els.any { it.local == "cfRule" } }

    /** Bagian baru di badan lembar. */
    fun body(p: String): String {
        val sb = StringBuilder(); val l = made(p).filter { it.second.main != null }; var i = 0
        while (i < l.size) {
            val ref = l[i].first.rule.ref(); sb.append("<${p}conditionalFormatting sqref=\"$ref\">")
            while (i < l.size && l[i].first.rule.ref() == ref) l[i++].second.main!!.write(sb)
            sb.append("</${p}conditionalFormatting>")
        }
        return sb.toString()
    }

    /** Nomor bagian di perluasan asalnya: dicatat sebelum yang rentangnya habis dibuang [SheetTail]. */
    private val marks = java.util.IdentityHashMap<XmlEl, Int>()
    private fun box(e: XmlEl?) = e?.els?.firstOrNull { it["uri"].equals(RuleXml.SHEET_EXT, true) }
    fun mark(e: XmlEl) { box(e)?.child("conditionalFormattings")?.els?.filter { it.local == "conditionalFormatting" }?.forEachIndexed { i, x -> marks[x] = i } }

    /** Perluasan lembar [e] (`extLst`, null = belum ada) disesuaikan; null = tidak perlu ada. */
    fun tail(e: XmlEl?, p: String): XmlEl? {
        val add = made(p).filter { it.second.ext != null }; val ext = box(e); val box = ext?.child("conditionalFormattings")
        box?.kids?.removeAll { k -> k is XmlEl && k.local == "conditionalFormatting" && run { val n = marks[k] ?: -1; keep(k) { f, j -> f.xBlock == n && f.xAt == j }; k.els.none { it.local == "cfRule" } } }
        if (add.isEmpty()) { if (box != null && box.els.isEmpty()) e?.kids?.remove(ext); return e?.takeIf { it.els.isNotEmpty() } }
        val out = e ?: XmlEl(p + "extLst")
        val into = box ?: XmlEl("x14:conditionalFormattings").also { n -> out.kids.add(0, XmlEl(p + "ext").also { it["xmlns:x14"] = RuleXml.X14; it["uri"] = RuleXml.SHEET_EXT; it.kids.add(n) }) }
        for ((n, o) in add) into.kids.add(XmlEl("x14:conditionalFormatting").also { c -> c["xmlns:x14"] = RuleXml.X14; c["xmlns:xm"] = RuleXml.XM; c.kids.add(o.ext!!); c.kids.add(XmlEl("xm:sqref").also { it.text = n.rule.ref() }) })
        return out
    }
}
