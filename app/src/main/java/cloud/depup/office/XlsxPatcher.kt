package cloud.depup.office

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Menyusun paket .xlsx baru dari berkas asal [pk] dan keadaan editor [sheets]. Lihat [XlsxPatch]. */
internal class XlsxPatcher(
    private val pk: XlsxPackage, private val sheets: List<SheetData>, private val calc: BookEngine,
    private val currency: String, private val macroOut: Boolean
) {
    private val value: (SheetData, Int, Int) -> Any? = calc::value
    /** Nomor metadata "larik dinamis" untuk atribut cm; 0 = tidak ada rumus larik baru. */
    private var dynamic = 0
    private val notes = LinkedHashSet<String>()
    /** Bagian ringan yang isinya berubah atau baru. */
    private val fresh = LinkedHashMap<String, ByteArray>()
    /** Relasi yang berubah, menurut bagian pemiliknya. */
    private val relDocs = HashMap<String, XmlEl.Companion.Doc>()
    private val types: XmlEl.Companion.Doc = pk.doc("[Content_Types].xml") ?: throw java.io.IOException("Content types tidak ada")
    private val typeOf = HashMap<String, String>().also { m -> for (o in types.root.els) if (o.local == "Override") m[o["PartName"].orEmpty().trimStart('/').lowercase()] = o["ContentType"].orEmpty() }
    private val styles = StylePatch(XlsxBook.styles(pk, true), currency)
    private val strings = StringPatch(pk)

    /** Satu lembar di hasil; [sheet] null = tidak dimuat editor, [meta] null = lembar baru. */
    private class Slot(val meta: XlsxSheetMeta?, val sheet: SheetData?, val path: String)
    private val slots = ArrayList<Slot>()
    private val alive: Map<XlsxSheetMeta, Slot>
    private val shifts = HashMap<String, Remap.Shift>()
    private val tableShifts = HashMap<String, Remap.TableShift>()
    /** Teks kepala tabel yang dipaksakan, per lembar: baris → kolom → teks. */
    private val forced = HashMap<SheetData, HashMap<Int, HashMap<Int, String>>>()
    private val goneTables = HashMap<String, HashSet<String>>()
    private val deadTables = HashSet<Int>()
    private val cutPivots = HashSet<String>()
    private class Table(val path: String, val slot: Slot, val was: CellRange, val doc: XmlEl.Companion.Doc, val dirty: Boolean)
    private val tables = ArrayList<Table>()
    private val remap: Remap

    init {
        // lembar yang tidak dimuat (grafik, sangat tersembunyi) tetap di belakang lembar yang mendahuluinya
        val kept = sheets.mapNotNullTo(HashSet()) { it.origin?.index }
        val after = HashMap<Int, ArrayList<XlsxSheetMeta>>(); var last = -1
        for (m in pk.sheets) if (m.loaded) { if (m.index in kept) last = m.index } else if (m.kind != XlsxSheetMeta.MISSING) after.getOrPut(last) { ArrayList() }.add(m)
        fun rest(i: Int) { after[i]?.forEach { slots.add(Slot(it, null, it.path)) } }
        rest(-1)
        val seen = HashSet<Int>(); var n = 1
        for (s in sheets) {
            val o = s.origin?.index?.takeIf { it in pk.sheets.indices && pk.sheets[it].loaded && seen.add(it) }
            if (o != null) { slots.add(Slot(pk.sheets[o], s, pk.sheets[o].path)); rest(o) }
            else { while (pk.has("xl/worksheets/sheet$n.xml")) n++; slots.add(Slot(null, s, "xl/worksheets/sheet${n++}.xml")) }
        }
        val names = slots.map { nameOf(it).lowercase() }
        if (names.toSet().size != names.size) throw XlsxKeepException("Ada dua lembar bernama sama.")
        if (slots.none { visible(it) }) throw XlsxKeepException("Minimal satu lembar harus tampil.")
        alive = slots.filter { it.meta != null }.associateBy { it.meta!! }
        for (m in pk.sheets) if (m.loaded) {
            val s = alive[m]?.sheet
            // sheet yang diganti sheet baru bernama sama (templat): rujukan ke namanya tetap berlaku
            shifts[m.name.lowercase()] = if (s == null) Remap.Shift(LineMap.IDENTITY, LineMap.IDENTITY, m.name, slots.firstOrNull { it.meta == null && it.sheet!!.name.equals(m.name, true) }?.sheet?.name) else Remap.Shift(s.rowMap, s.colMap, m.name, s.name)
        }
        for (s in slots) if (s.meta != null && s.sheet != null) planTables(s)
        remap = Remap(shifts, tableShifts)
    }

    private fun nameOf(s: Slot) = s.sheet?.name ?: s.meta!!.name
    private fun visible(s: Slot) = if (s.sheet != null) !s.sheet.hidden else s.meta!!.state == "visible"
    private fun shiftOf(s: Slot) = s.meta?.let { shifts[it.name.lowercase()] } ?: Remap.Shift(LineMap.IDENTITY, LineMap.IDENTITY, nameOf(s), nameOf(s))
    private fun relsDoc(part: String) = relDocs.getOrPut(part) { pk.doc(pk.relPath(part)) ?: XmlEl.doc("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"/>") }
    private fun unlink(part: String, id: String) { relsDoc(part).root.kids.removeAll { it is XmlEl && it["Id"] == id } }

    /** Relasi yang berlaku sesudah perubahan. */
    private fun links(part: String): List<String> {
        val d = relDocs[part] ?: return pk.rels(part).values.filter { !it.external }.map { it.target }
        return d.root.els.filter { !it["TargetMode"].equals("External", true) }.mapNotNull { r -> r["Target"]?.let { t -> XlsxPackage.resolve(part, t).let { pk.real(it) ?: it } } }
    }
    private fun reach(of: (String) -> List<String>): Set<String> {
        val out = HashSet<String>(); val q = ArrayDeque(of(""))
        while (q.isNotEmpty()) { val p = q.removeFirst(); if (out.add(p)) q.addAll(of(p)) }
        return out
    }

    // ---------- tabel ----------

    private fun planTables(slot: Slot) {
        val s = slot.sheet!!; val m = slot.meta!!; val sh = shiftOf(slot)
        for (rel in pk.rels(m.path).values) if (rel.isA("table") && !rel.external) {
            val d = pk.doc(rel.target) ?: continue
            val t = d.root; val name = t["displayName"] ?: t["name"] ?: continue
            val ref = t["ref"]?.let { CellRec.range(it) } ?: continue
            val box = t.child("tableColumns") ?: continue
            val list = box.els.filter { it.local == "tableColumn" }
            val head = (t.int("headerRowCount") ?: 1) > 0; val total = (t.int("totalsRowCount") ?: 0) > 0
            var at = sh.range(ref)
            val headAt = if (head) sh.rows.toNew(ref.top) else -1
            val totalNow = total && sh.rows.toNew(ref.bottom) >= 0
            if (at != null && at.rows < (if (headAt >= 0) 1 else 0) + (if (totalNow) 1 else 0) + 1) {
                // semua baris data dihapus: Excel menyisakan satu baris kosong
                val n = at.bottom + 1; val a = at
                val free = !totalNow && (a.left..a.right).all { s.cell(n, it)?.valStr.isNullOrEmpty() } && s.liveTables().none { it.t.name != name && it.at.intersects(CellRange(n, a.left, n, a.right)) }
                at = if (free) CellRange(a.top, a.left, n, a.right) else null
            }
            // Excel tidak mengizinkan sel gabungan di dalam tabel (yang sudah ada di berkas asalnya dibiarkan)
            val merged = at != null && s.merges.any { it.intersects(at!!) && it.top < (s.origin?.rows ?: 0) } && !mergedBefore(m, ref)
            if (merged) at = null
            if (at == null) {
                t.int("id")?.let { deadTables.add(it) }
                tableShifts[name.lowercase()] = Remap.TableShift(emptyMap(), true)
                goneTables.getOrPut(m.path) { HashSet() }.add(rel.id); unlink(m.path, rel.id)
                if (sh.range(ref) != null) notes.add("Tabel “$name” menjadi sel biasa karena " + (if (merged) "sebagian selnya digabung." else "semua baris datanya dihapus."))
                continue
            }
            // nama kolom = teks sel kepalanya; yang tidak berubah didahulukan supaya nama kembar menimpa yang baru
            class Col(val el: XmlEl?, val old: String?, val shown: String?)
            val cols = (at.left..at.right).map { c ->
                val o = sh.cols.toOld(c); val el = if (o in ref.left..ref.right) list.getOrNull(o - ref.left) else null
                Col(el, el?.get("name")?.let { XlsxText.decode(it) }, if (headAt >= 0) headText(s, headAt, c) else null)
            }
            val used = HashSet<String>(); val names = arrayOfNulls<String>(cols.size)
            for ((i, c) in cols.withIndex()) if (c.old != null && (c.shown == null || c.shown == c.old) && used.add(c.old.lowercase())) names[i] = c.old
            for ((i, c) in cols.withIndex()) if (names[i] == null) {
                val base = (c.shown?.takeIf { it.isNotBlank() } ?: "Kolom${i + 1}").take(255); var n = base; var k = 2
                while (!used.add(n.lowercase())) n = base.take(250) + k++
                names[i] = n
            }
            val renamed = HashMap<String, String?>()
            for (e in list) e["name"]?.let { XlsxText.decode(it) }?.let { o -> val i = cols.indexOfFirst { it.el === e }; if (i < 0) renamed[o.lowercase()] = null else if (names[i] != o) renamed[o.lowercase()] = names[i] }
            if (headAt >= 0) for ((i, c) in (at.left..at.right).withIndex()) {
                val n = names[i]!!; val cell = s.cell(headAt, c)
                if (cell?.valStr != n || CellOut.of(cell, currency) !is String) forced.getOrPut(s) { HashMap() }.getOrPut(headAt) { HashMap() }[c] = n
            }
            val fresh = cols.any { it.el == null }
            if (renamed.isNotEmpty()) tableShifts[name.lowercase()] = Remap.TableShift(renamed, false)
            if (renamed.values.any { it == null }) slicers(t.int("id") ?: -1, list, cols.mapNotNull { it.el })
            if (at != ref || fresh || renamed.isNotEmpty() || (head && headAt < 0) || (total && !totalNow)) {
                val tail = SheetTail(sh, Remap(emptyMap(), emptyMap()), emptySet())
                t["ref"] = at.ref()
                if (head && headAt < 0) { t["headerRowCount"] = "0"; t.kids.removeAll { it is XmlEl && it.local == "autoFilter" } }
                if (total && !totalNow) t["totalsRowCount"] = null
                t.child("autoFilter")?.let { f ->
                    CellRec.range(f["ref"].orEmpty())?.let { tail.columns(f, it, at) }
                    f["ref"] = CellRange(at.top, at.left, if (totalNow) at.bottom - 1 else at.bottom, at.right).ref()
                    f.child("sortState")?.let { if (!tail.sort(it)) f.kids.remove(it) }
                }
                t.child("sortState")?.let { if (!tail.sort(it)) t.kids.remove(it) }
                if (fresh || cols.size != list.size) {
                    // tabel hasil kueri: susunan kolomnya tidak lagi cocok dengan kuerinya
                    t["tableType"] = null; for (e in list) e["queryTableFieldId"] = null
                    for (q in pk.rels(rel.target).values) if (q.isA("queryTable")) unlink(rel.target, q.id)
                }
                var id = (list.maxOfOrNull { it.int("id") ?: 0 } ?: 0) + 1
                box.kids.clear()
                for ((i, c) in cols.withIndex()) box.kids.add((c.el ?: XmlEl(box.pfx + "tableColumn").also { it["id"] = (id++).toString() }).also { it["name"] = XlsxText.encode(names[i]!!).replace("\n", "_x000a_") })
                box["count"] = cols.size.toString()
            }
            // tombol & aturan saringnya, bila diubah di editor
            var dirty = false
            if (headAt >= 0) {
                val f = s.filters.firstOrNull { it.table == name }; val want = CellRange(at.top, at.left, if (totalNow) at.bottom - 1 else at.bottom, at.right)
                val was = t.child("autoFilter")?.let { FilterXml.read(it, styles::paint, name) }
                if (was != f?.copy(at = want)) {
                    dirty = true; t.kids.removeAll { it is XmlEl && it.local == "autoFilter" }
                    if (f != null) t.kids.add(0, FilterXml.write(f, want, t.pfx, styles::dxf) { k, _ -> SheetFilters.bounds(s, calc, f, k) })
                }
            }
            tables.add(Table(rel.target, slot, ref, d, dirty))
        }
    }

    /** Berkas asalnya sendiri sudah punya sel gabungan di rentang tabel [t]. */
    private fun mergedBefore(m: XlsxSheetMeta, t: CellRange): Boolean = pk.open(m.path)!!.use { ins ->
        val x = RawXml(RawXml.reader(ins)); var hit = false
        while (!hit) { if (x.next() == RawXml.END) break; if (x.isOpen && x.isName("mergeCell")) hit = x.attr("ref")?.let { CellRec.range(it) }?.intersects(t) == true }
        hit
    }

    private fun headText(s: SheetData, r: Int, c: Int): String = when (val v = CellOut.of(s.cell(r, c), currency)) {
        null -> ""
        is CellOut.Fx -> when (val x = value(s, r, c)) { null -> ""; is Double -> SheetNumber.file(x); is Boolean -> if (x) "TRUE" else "FALSE"; else -> x.toString() }
        else -> s.cell(r, c)!!.valStr
    }

    /** Kolom yang dipakai pemotong (slicer) dihapus: pemotongnya akan rusak. */
    private fun slicers(table: Int, all: List<XmlEl>, left: List<XmlEl>) {
        val gone = all.filter { it !in left }.mapNotNull { it["id"] }.toSet()
        for (c in caches("slicerCache")) { val t = c.root.all("tableSlicerCache").firstOrNull() ?: continue; if (t.int("tableId") == table && t["column"] in gone) throw XlsxKeepException("Kolom yang dihapus dipakai oleh pemotong (slicer) di berkas ini.") }
    }

    private class Cache(val rel: XlsxPackage.Rel, val root: XmlEl)
    private fun caches(type: String): List<Cache> = pk.rels(pk.main).values.filter { it.type.endsWith("/$type") && !it.external }.mapNotNull { r -> pk.doc(r.target)?.let { Cache(r, it.root) } }

    /**
     * Pemotong, garis waktu, dan cache pivot disimpan di tingkat buku kerja: bila tabel/pivot sumbernya ikut terhapus
     * bersama sheet-nya, sisanya harus ikut dilepas (Excel menawarkan perbaikan untuk cache yang sumbernya hilang).
     */
    private fun orphanCaches(root: XmlEl) {
        val dropped = pk.sheets.filter { it !in alive && it.kind != XlsxSheetMeta.MISSING }
        for (m in dropped) for (r in pk.rels(m.path).values) if (r.isA("table") && !r.external) pk.doc(r.target)?.root?.int("id")?.let { deadTables.add(it) }
        val ids = root.child("sheets")!!.els.filter { it.local == "sheet" }
        val deadTabs = dropped.mapNotNullTo(HashSet()) { ids.getOrNull(it.index)?.get("sheetId") }
        if (deadTables.isEmpty() && deadTabs.isEmpty() && cutPivots.isEmpty()) return
        fun drop(rel: String) {
            unlink(pk.main, rel)
            fun go(e: XmlEl): Boolean { e.kids.removeAll { it is XmlEl && (it["r:id"] == rel && it.local in setOf("slicerCache", "timelineCacheRef", "pivotCache") || (it.els.isNotEmpty() && go(it))) }; return e.els.isEmpty() && e.local in setOf("ext", "slicerCaches", "timelineCacheRefs", "pivotCaches", "extLst") }
            root.kids.removeAll { it is XmlEl && it.local in setOf("extLst", "pivotCaches") && go(it) }
        }
        for ((type, part, attr) in listOf(Triple("slicerCache", "slicer", "cache"), Triple("timelineCache", "timeline", "cache"))) for (c in caches(type)) {
            val dead = c.root.all("tableSlicerCache").any { it.int("tableId") in deadTables } || c.root.all("pivotTable").let { p -> p.isNotEmpty() && p.all { it["tabId"] in deadTabs } }
            if (!dead) continue
            val name = c.root["name"].orEmpty()
            val used = slots.any { s -> s.meta != null && pk.rels(s.path).values.any { r -> r.type.endsWith("/$part") && pk.doc(r.target)?.root?.els?.any { it[attr] == name } == true } }
            if (used) throw XlsxKeepException("Tabel yang dihapus dipakai oleh pemotong (slicer) di sheet lain.")
            drop(c.rel.id); root.child("definedNames")?.kids?.removeAll { it is XmlEl && it["name"] == name }
        }
        fun pivots(of: List<XlsxSheetMeta>, live: Boolean) = of.flatMap { m -> pk.rels(m.path).values.filter { it.isA("pivotTable") && !(live && it.target in cutPivots) }.flatMap { p -> pk.rels(p.target).values.filter { it.isA("pivotCacheDefinition") }.map { it.target } } }.toSet()
        val lost = pivots(pk.sheets, false) - pivots(pk.sheets.filter { it in alive }, true)
        for (r in pk.rels(pk.main).values) if (r.isA("pivotCacheDefinition") && r.target in lost) drop(r.id)
    }

    private fun finishTables() {
        for (t in tables) {
            var ch = t.doc.root["ref"] != t.was.ref() || forced[t.slot.sheet!!] != null || tableShifts.isNotEmpty() || t.dirty
            for (c in t.doc.root.child("tableColumns")!!.els) for (f in c.els) if (f.local == "calculatedColumnFormula" || f.local == "totalsRowFormula") {
                val n = remap.formula(f.text, shiftOf(t.slot), t.doc.root["displayName"]); if (n != f.text) { f.text = n; ch = true }
            }
            if (ch) fresh[t.path] = t.doc.bytes()
        }
    }

    // ---------- gambar, grafik, komentar, pivot ----------

    /** Grafik yang dibuat atau diubah di editor. */
    private val parts by lazy { ChartParts(pk, fresh, { relsDoc(it).root }, types.root, sheets, calc, currency) }
    /** Bagian grafik asli yang isinya sudah diganti: rujukannya sudah memakai letak sekarang. */
    private val redrawn = HashSet<String>()
    /** Lembar yang baru punya bagian gambar → id relasinya. */
    private val drawn = HashMap<Slot, String>()

    private inline fun edit(part: String, f: (XmlEl) -> Boolean) {
        val d = (if (part in fresh) XmlEl.doc(String(fresh[part]!!, Charsets.UTF_8)) else pk.doc(part)) ?: return
        if (f(d.root)) fresh[part] = d.bytes()
    }

    private fun drawing(part: String, slot: Slot) {
        val s = slot.sheet; val sh = shiftOf(slot)
        val known = s?.objects.orEmpty().filter { it.part == part }.associateBy { it.index }
        edit(part) { root ->
            var ch = false
            if (s != null) {
                val was = SheetObject.read(part, root) { null }
                val tail = SheetTail(sh, remap, emptySet())
                for ((i, x) in SheetObject.anchors(root).withIndex()) {
                    val (box, a) = x; val o = known[i]
                    if (o == null) {     // tidak dikenal editor: ikut barisnya saja
                        val f = a.child("from"); val t = a.child("to")
                        if (sh.moved && f != null) { val z = t ?: XmlEl("to").also { it.kids.addAll(XmlEl.parse(f.toString()).kids) }; tail.move(f, z, "row", sh.rows); tail.move(f, z, "col", sh.cols); ch = true }
                        continue
                    }
                    if (o.gone) { box.kids.remove(a); ch = true; continue }
                    if (anchor(a, o, was[i], s)) ch = true
                    val own = o.own; if (own != null && o.media != null) { redrawn.add(o.media); parts.edited(o.media, own) }
                }
                if (ch) prune(part, root)
            }
            if (!remap.identity) for (x in listOf(root) + everything(root)) for (n in listOf("textlink", "cellRange")) x[n]?.takeIf { it.isNotEmpty() }?.let { v -> val f = remap.formula(v, sh); if (f != v) { x[n] = f; ch = true } }
            ch
        }
    }
    private fun everything(e: XmlEl): List<XmlEl> { val out = ArrayList<XmlEl>(); fun go(x: XmlEl) { for (k in x.els) { out.add(k); go(k) } }; go(e); return out }

    /** Relasi objek yang sudah dihapus dilepas supaya gambarnya tidak ikut tersimpan diam-diam. */
    private fun prune(part: String, root: XmlEl) {
        val used = HashSet<String>(); for (x in everything(root)) for ((n, v) in x.attrs) if (n.startsWith("r:") || n.endsWith(":embed") || n.endsWith(":id") || n.endsWith(":link")) used.add(v)
        for (r in pk.rels(part).values) if (r.id !in used && relUsedBefore(part, r.id)) unlink(part, r.id)
    }
    private fun relUsedBefore(part: String, id: String) = pk.text(part)?.contains("\"$id\"") == true

    private fun anchor(a: XmlEl, o: SheetObject, was: SheetObject, s: SheetData): Boolean {
        fun put(n: String, c: Int, dx: Long, r: Int, dy: Long): Boolean {
            val e = a.child(n) ?: return false; var ch = false
            for ((k, v) in listOf("col" to c.toString(), "colOff" to dx.toString(), "row" to r.toString(), "rowOff" to dy.toString())) { val x = e.child(k) ?: continue; if (x.text.trim() != v) { x.text = v; ch = true } }
            return ch
        }
        fun attr(n: String, vararg v: Pair<String, Long>): Boolean { val e = a.child(n) ?: return false; var ch = false; for ((k, x) in v) if (e[k] != x.toString()) { e[k] = x.toString(); ch = true }; return ch }
        if (a.local == "absoluteAnchor") { val x = attr("pos", "x" to o.x, "y" to o.y); return attr("ext", "cx" to o.w, "cy" to o.h) || x }
        var ch = put("from", o.c0, o.dx0, o.r0, o.dy0)
        if (a.local == "oneCellAnchor") return attr("ext", "cx" to o.w, "cy" to o.h) || ch
        if (o.mode == SheetObject.TWO_CELL) return put("to", o.c1, o.dx1, o.r1, o.dy1) || ch
        // jangkar dua sel yang ukurannya tetap: sudut kanan-bawah dihitung dari ukuran sel sekarang
        val b = o.box(s); val now = o.placed(s, b[0], b[1], b[2], b[3]); val old = was.copy(mode = SheetObject.TWO_CELL).box(s)
        if (ch || kotlin.math.abs(old[2] - b[2]) > 1 || kotlin.math.abs(old[3] - b[3]) > 1) {
            if (o.mode == SheetObject.ABSOLUTE && put("from", now.c0, now.dx0, now.r0, now.dy0)) ch = true
            if (put("to", now.c1, now.dx1, now.r1, now.dy1)) ch = true
        }
        return ch
    }

    /** Grafik: rujukan datanya mengikuti sel, dan nilai tersimpannya disegarkan (penampil lain memakainya apa adanya). */
    private fun chart(part: String) = edit(part) { root ->
        var ch = false
        val hidden = root.all("plotVisOnly").firstOrNull()?.let { it["val"] != "0" && it["val"] != "false" } != false
        for (x in everything(root)) if (x.local == "f" || (x.local == "sqref" && x.name != "sqref")) {
            val v = x.text; if (v.isBlank()) continue
            val f = remap.formula(v, null); if (f != v) { x.text = f; ch = true }
        }
        for (x in everything(root)) if (x.local == "numRef" || x.local == "strRef") if (cache(x, hidden)) ch = true
        ch
    }

    private val byName: Map<String, SheetData> by lazy { slots.mapNotNull { it.sheet }.associateBy { it.name.lowercase() } }

    private fun cache(x: XmlEl, visOnly: Boolean): Boolean {
        val f = x.child("f")?.text?.trim() ?: return false
        var sheet: SheetData? = null; var at: CellRange? = null; var n = 0
        val back = FormulaRefs.rewrite(f, object : FormulaRefs.Visitor {
            override fun ref(p: FormulaRefs.Prefix?, a: FormulaRefs.Ref, b: FormulaRefs.Ref?): String {
                n++
                if (p != null && !p.external && p.last == null && a.row >= 0 && a.col >= 0) { sheet = byName[p.sheet.lowercase()]; at = CellRange(a.row, a.col, b?.row ?: a.row, b?.col ?: a.col).norm() }
                return ""
            }
        })
        val s = sheet ?: return false; val g = at ?: return false
        if (n != 1 || back.isNotEmpty() || (g.rows > 1 && g.cols > 1) || g.rows.toLong() * g.cols > 20_000) return false
        val num = x.local == "numRef"; val c = x.child(if (num) "numCache" else "strCache") ?: return false
        val pts = LinkedHashMap<Int, String>(); var i = 0
        for (r in g.top..g.bottom) for (k in g.left..g.right) {
            if (visOnly && (s.rowH.size(r) <= 0f || s.colW.size(k) <= 0f)) continue
            when (val v = value(s, r, k)) {
                null -> {}
                is Double -> if (num) pts[i] = SheetNumber.file(v) else return false      // tampilannya bergantung format selnya
                is FormulaEngine.FErr -> if (v === FormulaEngine.LATER) return false else if (num) pts[i] = v.code
                is Boolean -> if (!num) return false
                else -> if (!num) pts[i] = v.toString()
            }
            i++
        }
        val old = c.els.filter { it.local == "pt" }.associate { (it.int("idx") ?: -1) to (it.child("v")?.text ?: "") }
        if (c.child("ptCount")?.int("val") == i && old.size == pts.size && old.all { (k, v) -> pts[k]?.let { it == v || (num && near(it, v)) } == true }) return false
        val p = c.pfx; val ext = c.els.filter { it.local == "extLst" }; val fmt = c.child("formatCode")
        c.kids.clear(); fmt?.let { c.kids.add(it) }
        c.kids.add(XmlEl(p + "ptCount").also { it["val"] = i.toString() })
        for ((k, v) in pts) c.kids.add(XmlEl(p + "pt").also { e -> e["idx"] = k.toString(); e.kids.add(XmlEl(p + "v").also { it.text = v }) })
        c.kids.addAll(ext)
        return true
    }
    private fun near(a: String, b: String): Boolean { val x = a.toDoubleOrNull() ?: return false; val y = b.toDoubleOrNull() ?: return false; return kotlin.math.abs(x - y) <= 1e-12 * maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) }

    private fun comments(part: String, sh: Remap.Shift, item: String) = edit(part) { root ->
        var ch = false
        val box = if (item == "comment") root.child("commentList") ?: return@edit false else root
        box.kids.removeAll { k -> k is XmlEl && k.local == item && run { val r = k["ref"] ?: return@run false; val n = sh.cell(r); if (n != r) ch = true; if (n == null) true else { k["ref"] = n; false } } }
        ch
    }

    /** Kotak komentar & kontrol lama (VML): baris/kolomnya harus sama dengan daftar komentarnya. */
    private fun vml(part: String, sh: Remap.Shift) {
        val d = pk.text(part)?.let { t -> try { XmlEl.doc(t.replace(BR, "<br/>")) } catch (_: java.io.IOException) { throw XlsxKeepException("Kotak komentar di berkas ini tidak terbaca.") } } ?: return
        var ch = false
        fun anchor(c: XmlEl, dr: Int, dc: Int) {
            val a = c.child("Anchor") ?: return; val v = a.text.split(',').map { it.trim().toIntOrNull() ?: return }; if (v.size != 8) return
            a.text = v.mapIndexed { i, x -> when (i) { 0, 4 -> maxOf(0, x + dc); 2, 6 -> maxOf(0, x + dr); else -> x } }.joinToString(", ")
        }
        fun go(p: XmlEl) {
            p.kids.removeAll { k ->
                if (k !is XmlEl) return@removeAll false
                val c = k.child("ClientData") ?: run { go(k); return@removeAll false }
                val r = c.child("Row")?.text?.trim()?.toIntOrNull(); val l = c.child("Column")?.text?.trim()?.toIntOrNull()
                if (c["ObjectType"] == "Note" && r != null && l != null) {
                    val nr = sh.rows.toNew(r); val nl = sh.cols.toNew(l)
                    if (nr < 0 || nl < 0) { ch = true; return@removeAll true }
                    if (nr != r || nl != l) { c.child("Row")!!.text = nr.toString(); c.child("Column")!!.text = nl.toString(); anchor(c, nr - r, nl - l); ch = true }
                } else {
                    c.child("Anchor")?.text?.split(',')?.map { it.trim().toIntOrNull() ?: 0 }?.takeIf { it.size == 8 && sh.moved }?.let { v -> anchor(c, sh.rows.atOrAfter(v[2]) - v[2], sh.cols.atOrAfter(v[0]) - v[0]); ch = true }
                    for (f in c.els) if (f.local in FMLA) { val n = remap.formula(f.text, sh); if (n != f.text) { f.text = n; ch = true } }
                }
                false
            }
        }
        go(d.root)
        if (ch) fresh[part] = d.bytes()
    }

    /** Tabel pivot: letaknya bergeser utuh; bila barisnya terpotong, isinya tetap sebagai sel biasa. */
    private fun pivot(rel: XlsxPackage.Rel, slot: Slot, sh: Remap.Shift) = edit(rel.target) { root ->
        val l = root.child("location") ?: return@edit false
        val was = l["ref"]?.let { CellRec.range(it) } ?: return@edit false
        val now = sh.range(was)
        if (now != null && now.rows == was.rows && now.cols == was.cols) { l["ref"] = now.ref(); now != was }
        else { unlink(slot.path, rel.id); cutPivots.add(rel.target); notes.add("Tabel pivot “${root["name"].orEmpty()}” menjadi sel biasa karena baris atau kolomnya dihapus sebagian."); false }
    }

    private fun sideParts() {
        for (slot in slots) if (slot.meta != null) {
            val sh = shiftOf(slot)
            for (r in pk.rels(slot.path).values) if (!r.external && pk.has(r.target)) when {
                r.isA("drawing") -> drawing(r.target, slot)
                remap.identity -> {}
                r.isA("comments") -> if (sh.moved) comments(r.target, sh, "comment")
                r.type.endsWith("/threadedComment") -> if (sh.moved) comments(r.target, sh, "threadedComment")
                r.isA("vmlDrawing") -> vml(r.target, sh)
                r.isA("pivotTable") -> if (sh.moved) pivot(r, slot, sh)
                r.type.endsWith("/ctrlProp") -> edit(r.target) { root -> var ch = false; for (n in FMLA_ATTR) root[n]?.let { v -> val f = remap.formula(v, sh); if (f != v) { root[n] = f; ch = true } }; ch }
            }
        }
        for (slot in slots) {
            val list = slot.sheet?.objects.orEmpty().filter { it.made && !it.gone && it.own != null }; if (list.isEmpty()) continue
            val had = if (slot.meta == null) null else pk.rels(slot.path).values.firstOrNull { it.isA("drawing") && !it.external && pk.has(it.target) }?.target
            parts.add(slot.path, had, list)?.let { drawn[slot] = it }
        }
        for (p in pk.entries.keys) {
            val t = typeOf[p.lowercase()] ?: continue; if (p in redrawn) continue
            if (t.endsWith("drawingml.chart+xml") || t.endsWith("chartex+xml")) try { chart(p) } catch (e: XlsxKeepException) { throw e } catch (_: java.io.IOException) {}
            else if (t.endsWith("pivotCacheDefinition+xml") && !remap.identity) edit(p) { root ->
                val w = root.all("worksheetSource").firstOrNull() ?: return@edit false
                val s = w["sheet"]?.let { shifts[it.lowercase()] } ?: return@edit false
                if (s.name == null || (s.name == s.old && !s.moved)) return@edit false
                w["sheet"] = s.name; w["ref"]?.let { r -> CellRec.range(r)?.let { s.range(it) }?.let { w["ref"] = it.ref() } }
                true
            }
        }
    }

    // ---------- workbook ----------

    private fun workbook() {
        val d = pk.book; val root = d.root; val p = root.pfx
        val box = root.child("sheets")!!; val old = box.els.filter { it.local == "sheet" }
        val rels = relsDoc(pk.main)
        // rantai hitung dibuat ulang oleh Excel; yang lama tidak lagi cocok
        rels.root.kids.removeAll { it is XmlEl && it["Type"].orEmpty().endsWith("/calcChain") }
        if (!macroOut && pk.macro) { rels.root.kids.removeAll { it is XmlEl && it["Type"].orEmpty().endsWith("/vbaProject") }; notes.add("Makro tidak ikut karena disimpan sebagai .xlsx.") }

        val sheetType = rels.root.els.firstOrNull { it["Type"].orEmpty().endsWith("/worksheet") }?.get("Type") ?: "http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet"
        var id = (old.maxOfOrNull { it.int("sheetId") ?: 0 } ?: 0) + 1; var rid = 1
        val ids = rels.root.els.mapNotNullTo(HashSet()) { it["Id"] }
        val rp = root.attrs.entries.firstOrNull { it.key.startsWith("xmlns:") && it.value.endsWith("officeDocument/2006/relationships") || it.key.startsWith("xmlns:") && it.value.endsWith("officeDocument/relationships") }?.key?.substring(6)
            ?: "r".also { root["xmlns:r"] = "http://schemas.openxmlformats.org/officeDocument/2006/relationships" }
        orphanCaches(root)
        val index = HashMap<Int, Int>()
        val list = slots.mapIndexed { i, s ->
            val m = s.meta
            if (m != null) {
                index[m.index] = i
                old[m.index].also { e ->
                    val sd = s.sheet ?: return@also
                    if (e["name"] != sd.name) e["name"] = sd.name
                    if (sd.hidden != (m.state == "hidden")) e["state"] = if (sd.hidden) "hidden" else null
                }
            } else {
                while (!ids.add("rId$rid")) rid++
                rels.root.kids.add(XmlEl(rels.root.pfx + "Relationship").also { it["Id"] = "rId$rid"; it["Type"] = sheetType; it["Target"] = XlsxPackage.relative(pk.main, s.path) })
                types.root.kids.add(XmlEl(types.root.pfx + "Override").also { it["PartName"] = "/" + s.path; it["ContentType"] = SHEET_TYPE })
                XmlEl(p + "sheet").also { it["name"] = s.sheet!!.name; it["sheetId"] = (id++).toString(); if (s.sheet.hidden) it["state"] = "hidden"; it["$rp:id"] = "rId$rid" }
            }
        }
        for (m in pk.sheets) if (m.index !in index) (old[m.index]["r:id"] ?: old[m.index]["id"])?.let { x -> rels.root.kids.removeAll { it is XmlEl && it["Id"] == x } }
        box.kids.clear(); box.kids.addAll(list)

        for (v in root.child("bookViews")?.els.orEmpty()) {
            val a = v.int("activeTab") ?: 0
            var n = index[a] ?: slots.indexOfFirst { it.meta != null && it.meta.index > a && visible(it) }
            if (n < 0 || !visible(slots[n])) n = slots.indexOfFirst { visible(it) }
            if (n != a) v["activeTab"] = n.toString()
            v["firstSheet"]?.toIntOrNull()?.let { f -> v["firstSheet"] = (index[f] ?: 0).toString() }
        }
        if (index.size < pk.sheets.size) root.kids.removeAll { it is XmlEl && it.local == "customWorkbookViews" }

        root.child("definedNames")?.let { names ->
            names.kids.removeAll { k ->
                if (k !is XmlEl) return@removeAll false
                val own = k.int("localSheetId"); val home = own?.let { pk.sheets.getOrNull(it) }
                if (own != null) k["localSheetId"] = (index[own] ?: return@removeAll true).toString()
                val n = k["name"].orEmpty(); val f = k.text; val sh = home?.let { shifts[it.name.lowercase()] }
                if (n == "_xlnm._FilterDatabase" && sh != null) CellRec.range(f.substringAfterLast('!'))?.let { if (sh.rows.toNew(it.top) < 0) return@removeAll true }
                val g = remap.formula(f, sh)
                if (g != f) { if (n.startsWith("_xlnm.") && g.contains("#REF!")) return@removeAll true; k.text = g }
                false
            }
            if (names.els.isEmpty()) root.kids.remove(names)
        }

        fun part(n: String) = root.child(n) ?: XmlEl(p + n).also { c ->
            val rank = BOOK.indexOf(n); val at = root.kids.indexOfFirst { it is XmlEl && BOOK.indexOf(it.local).let { i -> i < 0 || i > rank } && it.local in BOOK }
            if (at < 0) root.kids.add(c) else root.kids.add(at, c)
        }
        // nama tersembunyi yang selalu menemani saringan lembar di Excel
        for ((i, slot) in slots.withIndex()) {
            val s = slot.sheet ?: continue; val g = s.filters.firstOrNull { it.table == null }?.let { SheetFilters.range(s, it) }
            val was = root.child("definedNames")?.els?.firstOrNull { it["name"] == "_xlnm._FilterDatabase" && it.int("localSheetId") == i }
            if (g == null) { if (was != null && s.hadFilter) { val box2 = root.child("definedNames")!!; box2.kids.remove(was); if (box2.els.isEmpty()) root.kids.remove(box2) }; continue }
            fun abs(r: Int, c: Int) = "$" + CellRange.colName(c) + "$" + (r + 1)
            val text = FormulaRefs.prefix(s.name) + abs(g.top, g.left) + ":" + abs(g.bottom, g.right)
            if (was != null) { if (was.text != text) was.text = text } else part("definedNames").kids.add(XmlEl(p + "definedName").also { it["name"] = "_xlnm._FilterDatabase"; it["localSheetId"] = i.toString(); it["hidden"] = "1"; it.text = text })
        }

        val calc = part("calcPr")
        calc["fullCalcOnLoad"] = "1"        // rumus yang belum dihitung di sini dihitung ulang saat dibuka
        fresh[pk.main] = d.bytes()

        // daftar judul lembar di sifat dokumen
        if (slots.size != pk.sheets.size || slots.withIndex().any { (i, s) -> s.meta?.index != i || nameOf(s) != s.meta.name })
            pk.rels("").values.firstOrNull { it.isA("extended-properties") && pk.has(it.target) }?.let { r -> edit(r.target) { it.kids.removeAll { k -> k is XmlEl && (k.local == "TitlesOfParts" || k.local == "HeadingPairs") } } }
        pk.rels("").values.firstOrNull { it.isA("core-properties") && pk.has(it.target) }?.let { r -> edit(r.target) { c ->
            c.child("modified")?.let { m -> m.text = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT).also { it.timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date()); true } == true
        } }
        if (relsDoc("").root.kids.removeAll { it is XmlEl && it["Type"].orEmpty().contains("digital-signature") }) notes.add("Tanda tangan digital dilepas karena isi berkasnya berubah.")
    }

    /**
     * Tanpa penanda ini Excel menganggap rumus larik sebagai larik lama yang ukurannya tetap. Bentuknya sama persis dengan
     * yang ditulis Excel; metadata yang sudah ada dipertahankan.
     */
    private fun dynamicMeta(): Int {
        val rel = pk.rels(pk.main).values.firstOrNull { it.type.endsWith("/sheetMetadata") && !it.external && pk.has(it.target) }
        val part = rel?.target ?: "xl/metadata.xml"
        val d = (if (rel != null) pk.doc(part) else null) ?: XmlEl.doc("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<metadata xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:xda=\"http://schemas.microsoft.com/office/spreadsheetml/2017/dynamicarray\"/>")
        val root = d.root; val p = root.pfx
        fun box(n: String): XmlEl = root.child(n) ?: XmlEl(p + n).also { e -> val at = root.kids.indexOfFirst { it is XmlEl && META.indexOf(it.local) > META.indexOf(n) }; if (at < 0) root.kids.add(e) else root.kids.add(at, e) }
        fun count(e: XmlEl) { e["count"] = e.els.size.toString() }
        val types = box("metadataTypes")
        var t = types.els.indexOfFirst { it["name"] == "XLDAPR" }
        if (t < 0) { t = types.els.size; types.kids.add(XmlEl(p + "metadataType").also { e -> e["name"] = "XLDAPR"; e["minSupportedVersion"] = "120000"; for (k in listOf("copy", "pasteAll", "pasteValues", "merge", "splitFirst", "rowColShift", "clearFormats", "clearComments", "assign", "coerce", "cellMeta")) e[k] = "1" }); count(types) }
        val future = root.els.firstOrNull { it.local == "futureMetadata" && it["name"] == "XLDAPR" } ?: XmlEl(p + "futureMetadata").also { e -> e["name"] = "XLDAPR"; val at = root.kids.indexOfFirst { it is XmlEl && META.indexOf(it.local) > META.indexOf("futureMetadata") }; if (at < 0) root.kids.add(e) else root.kids.add(at, e) }
        var v = future.els.indexOfFirst { b -> b.all("dynamicArrayProperties").any { it.on("fDynamic") && !it.on("fCollapsed") } }
        if (v < 0) { v = future.els.size; future.kids.add(XmlEl.parse("<${p}bk><${p}extLst><${p}ext uri=\"{bdbb8cdc-fa1e-496e-a857-3c3f30c029c3}\"><xda:dynamicArrayProperties xmlns:xda=\"http://schemas.microsoft.com/office/spreadsheetml/2017/dynamicarray\" fDynamic=\"1\" fCollapsed=\"0\"/></${p}ext></${p}extLst></${p}bk>")); count(future) }
        val cells = box("cellMetadata")
        var c = cells.els.indexOfFirst { b -> b.els.size == 1 && b.els[0].int("t") == t + 1 && b.els[0].int("v") == v }
        if (c < 0) { c = cells.els.size; cells.kids.add(XmlEl.parse("<${p}bk><${p}rc t=\"${t + 1}\" v=\"$v\"/></${p}bk>")); count(cells) } else if (rel != null) return c + 1
        fresh[part] = d.bytes()
        if (rel == null) {
            val r = relsDoc(pk.main).root; var i = 1; while (r.els.any { it["Id"] == "rId$i" }) i++
            r.kids.add(XmlEl(r.pfx + "Relationship").also { it["Id"] = "rId$i"; it["Type"] = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/sheetMetadata"; it["Target"] = XlsxPackage.relative(pk.main, part) })
            this.types.root.kids.add(XmlEl(this.types.root.pfx + "Override").also { it["PartName"] = "/$part"; it["ContentType"] = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheetMetadata+xml" })
        }
        return c + 1
    }

    // ---------- menulis ----------

    /** [notes] = catatan untuk pengguna; [tables] = banyaknya tabel per lembar yang SENGAJA dijadikan sel biasa. */
    class Written(val notes: List<String>, val tables: Map<SheetData, Int>)

    /** Tulis paket ke [tmp]. */
    fun write(tmp: File): Written {
        finishTables(); sideParts(); workbook()
        if (sheets.any { s -> s.rows.any { row -> row.any { it.valStr.length > 1 && it.valStr[0] == '=' && it.kept == null && FxShape.of(it.valStr).array } } }) dynamic = dynamicMeta()
        val stylesPart = pk.part("styles") ?: "xl/styles.xml".also { p ->
            val r = relsDoc(pk.main).root; var i = 1; while (r.els.any { it["Id"] == "rId$i" }) i++
            r.kids.add(XmlEl(r.pfx + "Relationship").also { it["Id"] = "rId$i"; it["Type"] = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles"; it["Target"] = XlsxPackage.relative(pk.main, p) })
            types.root.kids.add(XmlEl(types.root.pfx + "Override").also { it["PartName"] = "/$p"; it["ContentType"] = "application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml" })
        }
        // bagian yang tidak lagi terjangkau (lembar terhapus beserta grafiknya, rantai hitung) tidak ikut
        val drop = reach { p -> pk.rels(p).values.filter { !it.external }.map { it.target } } - reach { links(it) }
        val dead = drop + drop.map { pk.relPath(it) }
        val bySheet = slots.associateBy { it.path }
        for ((p, d) in relDocs) fresh[pk.relPath(p).let { pk.real(it) ?: it }] = d.bytes()
        contentTypes(dead)

        ZipOutputStream(FileOutputStream(tmp).buffered(1 shl 16)).use { zip ->
            fun put(n: String, b: ByteArray) { zip.putNextEntry(ZipEntry(n)); zip.write(b); zip.closeEntry() }
            put("[Content_Types].xml", types.bytes())
            val done = hashSetOf("[Content_Types].xml")
            fun light(n: String) { val b = fresh[n] ?: return; if (n !in dead && done.add(n)) put(n, b) }
            light("_rels/.rels")
            val late = setOf(stylesPart, strings.path)
            for ((n, e) in pk.entries) {
                if (n in done || n in dead || n in late || n.equals("[Content_Types].xml", true)) continue
                if (n in fresh) { light(n); continue }
                done.add(n)
                val slot = bySheet[n]
                if (slot != null && slot.meta!!.kind != XlsxSheetMeta.CHART) { zip.putNextEntry(ZipEntry(n)); sheet(slot, zip); zip.closeEntry(); continue }
                copy(n, e, zip)
            }
            for (s in slots) if (s.meta == null) { zip.putNextEntry(ZipEntry(s.path)); sheet(s, zip); zip.closeEntry() }
            for (n in fresh.keys) light(n)
            // terakhir: baru lengkap setelah semua lembar ditulis
            strings.path?.let { n -> if (strings.dirty) { zip.putNextEntry(ZipEntry(n)); text(zip) { strings.write(it) }; zip.closeEntry() } else copy(n, pk.entries[n]!!, zip) }
            val real = pk.part("styles")
            if (real != null && !styles.dirty) copy(real, pk.entries[real]!!, zip) else { zip.putNextEntry(ZipEntry(stylesPart)); text(zip) { styles.write(it) }; zip.closeEntry() }
        }
        return Written(notes.toList(), slots.filter { it.sheet != null && it.path in goneTables }.associate { it.sheet!! to goneTables[it.path]!!.size })
    }

    private inline fun text(zip: ZipOutputStream, f: (java.io.Writer) -> Unit) { val w = BufferedWriter(OutputStreamWriter(zip, Charsets.UTF_8), 1 shl 16); f(w); w.flush() }

    /** Gambar dan berkas lain yang sudah padat disalin tanpa dikompres ulang. */
    private fun copy(n: String, e: ZipEntry, zip: ZipOutputStream) {
        val z = ZipEntry(n)
        if (e.size >= 0 && e.crc >= 0 && n.substringAfterLast('.').lowercase() in PACKED) { z.method = ZipEntry.STORED; z.size = e.size; z.compressedSize = e.size; z.crc = e.crc }
        zip.putNextEntry(z); pk.open(n)!!.use { it.copyTo(zip, 1 shl 16) }; zip.closeEntry()
    }

    private fun sheet(slot: Slot, zip: ZipOutputStream) = text(zip) { w ->
        val s = slot.sheet; val sh = shiftOf(slot)
        val reader = { CellText(strings.list) { n -> n.lowercase() in shifts } }
        val p = SheetPatch(slot.path, s, slot.meta?.let { s?.origin }, sh, remap, styles, strings, reader(), SheetTail(sh, remap, goneTables[slot.path].orEmpty()), calc, dynamic, currency, s?.let { forced[it] }.orEmpty(),
            if (s == null || slot.meta == null || s.arrays.isEmpty()) emptySet() else looseArrays(slot, reader()), drawn[slot]?.let { id -> { x: String -> parts.element(x, id) } })
        if (slot.meta == null) p.create(pk.book.root["xmlns"] ?: pk.book.root["xmlns:" + pk.book.root.pfx.trimEnd(':')] ?: "http://schemas.openxmlformats.org/spreadsheetml/2006/main", w)
        else pk.open(slot.path)!!.use { p.write(RawXml(RawXml.reader(it)), w) }
        if (p.trimmed > 0) notes.add("${p.trimmed} sel di ${nameOf(slot)} berisi teks lebih dari 32.767 huruf dan dipotong (batas Excel).")
    }

    /** Rumus larik yang sebagian selnya diubah/terhapus: Excel akan menimpa isian pengguna, jadi lariknya dilepas menjadi nilai. */
    private fun looseArrays(slot: Slot, cells: CellText): Set<Long> {
        val s = slot.sheet!!; val sh = shiftOf(slot); val out = HashSet<Long>(); val k = CellRec()
        for (a in s.arrays) { val n = sh.range(a); if (n == null || n.rows != a.rows || n.cols != a.cols) out.add(SheetData.cellKey(a.top, a.left)) }
        pk.open(slot.path)!!.use { ins ->
            val x = RawXml(RawXml.reader(ins)); var r = -1; var c = -1
            while (true) {
                if (x.next() == RawXml.END) break
                if (!x.isOpen) continue
                if (x.isName("row")) { r = x.int("r")?.minus(1) ?: (r + 1); c = -1; continue }
                if (!x.isName("c")) continue
                k.read(x, c, null); k.r = r; c = k.c; cells.of(k)
                val a = s.arrays.firstOrNull { it.contains(r, c) } ?: continue
                if (r == a.top && c == a.left) continue
                val nr = sh.rows.toNew(r); val nc = sh.cols.toNew(c)
                if (nr >= 0 && nc >= 0 && s.cell(nr, nc)?.valStr.orEmpty() != cells.text) out.add(SheetData.cellKey(a.top, a.left))
            }
        }
        for (a in s.arrays) if (SheetData.cellKey(a.top, a.left) in out) sh.range(a)?.let { notes.add("Rumus larik di ${s.name} (${it.ref()}) disimpan sebagai nilai karena sebagian selnya berubah.") }
        return out
    }

    private fun contentTypes(dead: Set<String>) {
        val low = dead.mapTo(HashSet()) { "/" + it.lowercase() }
        types.root.kids.removeAll { it is XmlEl && it.local == "Override" && it["PartName"].orEmpty().lowercase() in low }
        val main = types.root.els.firstOrNull { it.local == "Override" && it["PartName"].orEmpty().trimStart('/').equals(pk.main, true) } ?: return
        val now = main["ContentType"].orEmpty()
        val want = if (macroOut) "application/vnd.ms-excel.sheet.macroEnabled.main+xml" else "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"
        // templat (.xltx) & add-in dibuka Excel sebagai jenis lain: hasil simpan selalu buku kerja biasa
        if (!now.equals(want, true)) main["ContentType"] = want
    }

    private companion object {
        val META = listOf("metadataTypes", "metadataStrings", "mdxMetadata", "futureMetadata", "cellMetadata", "valueMetadata", "extLst")
        const val SHEET_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"
        val PACKED = setOf("png", "jpg", "jpeg", "gif", "wmz", "emz", "mp4", "m4v", "mp3", "wdp", "jxr")
        val BR = Regex("<br\\s*>", RegexOption.IGNORE_CASE)
        val FMLA = setOf("FmlaLink", "FmlaRange", "FmlaGroup", "FmlaPict", "FmlaTxbx")
        val FMLA_ATTR = listOf("fmlaLink", "fmlaRange", "fmlaGroup", "fmlaTxbx")
        val BOOK = listOf("fileVersion", "fileSharing", "workbookPr", "workbookProtection", "bookViews", "sheets", "functionGroups", "externalReferences", "definedNames", "calcPr",
            "oleSize", "customWorkbookViews", "pivotCaches", "smartTagPr", "smartTagTypes", "webPublishing", "fileRecoveryPr", "webPublishObjects", "extLst")
    }
}
