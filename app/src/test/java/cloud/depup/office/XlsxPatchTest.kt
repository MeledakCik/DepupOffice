package cloud.depup.office

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Menyimpan .xlsx tidak boleh menghilangkan isi yang tidak dikenal DepUp. Berkas ujinya sintetis (xlsx/rich.xlsx:
 * grafik, gambar, kotak teks, format bersyarat, validasi, komentar, tabel, sparkline, nama rentang, panel beku, saringan,
 * pengaturan cetak, rumus yang belum didukung, lembar tersembunyi & sangat tersembunyi, lembar grafik).
 */
class XlsxPatchTest {
    private class Work(val src: File, val sheets: MutableList<SheetData>, val names: Set<String>) {
        val engine = BookEngine({ sheets }, { "Rp" }, { names })
        operator fun get(n: String) = sheets.first { it.name == n }
        fun save(out: File = File.createTempFile("hasil", ".xlsx"), engine: BookEngine = this.engine): Saved {
            engine.clear()
            val r = XlsxPatch.save(src, out, sheets, engine)
            return Saved(out, r)
        }
    }
    private class Saved(val file: File, val report: XlsxPatch.Report) {
        private val zip = ZipFile(file).use { z -> z.entries().asSequence().associate { it.name to z.getInputStream(it).readBytes() } }
        val parts get() = zip.keys
        fun bytes(n: String) = zip[n] ?: throw AssertionError("$n hilang")
        operator fun get(n: String) = String(bytes(n), Charsets.UTF_8)
        fun read() = XlsxBook.read(file)!!
    }

    private fun open(name: String, change: ((MutableMap<String, ByteArray>) -> Unit)? = null): Work {
        val f = File.createTempFile("asal", ".xlsx"); f.deleteOnExit()
        val raw = javaClass.getResourceAsStream("/xlsx/$name")!!.readBytes()
        if (change == null) f.writeBytes(raw) else {
            val m = LinkedHashMap<String, ByteArray>()
            java.util.zip.ZipInputStream(raw.inputStream()).use { z -> while (true) { val e = z.nextEntry ?: break; m[e.name] = z.readBytes() } }
            change(m); pack(f, m)
        }
        return work(f)
    }
    private fun work(f: File): Work { val b = XlsxBook.read(f)!!; return Work(f, b.sheets.toMutableList(), b.names) }
    private fun pack(f: File, m: Map<String, ByteArray>) = ZipOutputStream(f.outputStream().buffered()).use { z -> for ((n, b) in m) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }

    /** Buku kerja satu lembar dari XML mentah. */
    private fun raw(sheet: String, sst: List<String>? = null): Work {
        val ns = "http://schemas.openxmlformats.org"; val m = LinkedHashMap<String, ByteArray>()
        fun rel(i: Int, t: String, to: String) = "<Relationship Id=\"rId$i\" Type=\"$ns/officeDocument/2006/relationships/$t\" Target=\"$to\"/>"
        fun part(n: String, s: String) { m[n] = s.toByteArray() }
        part("[Content_Types].xml", "<Types xmlns=\"$ns/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/></Types>")
        part("_rels/.rels", "<Relationships xmlns=\"$ns/package/2006/relationships\">" + rel(1, "officeDocument", "xl/workbook.xml") + "</Relationships>")
        part("xl/workbook.xml", "<workbook xmlns=\"$ns/spreadsheetml/2006/main\" xmlns:r=\"$ns/officeDocument/2006/relationships\"><sheets><sheet name=\"Data\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>")
        part("xl/_rels/workbook.xml.rels", "<Relationships xmlns=\"$ns/package/2006/relationships\">" + rel(1, "worksheet", "worksheets/sheet1.xml") + (if (sst != null) rel(2, "sharedStrings", "sharedStrings.xml") else "") + "</Relationships>")
        part("xl/worksheets/sheet1.xml", "<worksheet xmlns=\"$ns/spreadsheetml/2006/main\"><sheetData>$sheet</sheetData></worksheet>")
        if (sst != null) part("xl/sharedStrings.xml", "<sst xmlns=\"$ns/spreadsheetml/2006/main\">" + sst.joinToString("") { "<si>$it</si>" } + "</sst>")
        val f = File.createTempFile("mentah", ".xlsx"); f.deleteOnExit(); pack(f, m)
        return work(f)
    }
    private fun cells(xml: String): Map<String, String> = Regex("<c r=\"([A-Z]+[0-9]+)\"[^>]*?(?:/>|>.*?</c>)").findAll(xml).associate { it.groupValues[1] to it.value }

    // ---------- tanpa suntingan ----------

    @Test
    fun untouchedPartsStayByteIdentical() {
        val w = open("rich.xlsx"); val s = w.save()
        ZipFile(w.src).use { z ->
            for (e in z.entries()) {
                if (e.name in setOf("xl/workbook.xml", "docProps/core.xml", "xl/worksheets/sheet2.xml", "xl/worksheets/sheet3.xml")) continue   // waktu simpan & hasil hitung ulang
                assertArrayEquals(e.name, z.getInputStream(e).readBytes(), s.bytes(e.name))
            }
        }
        assertEquals(emptyList<String>(), s.report.notes)
        val i = s.report.inventory
        // bilah data yang terbagi di badan lembar dan di perluasannya dihitung satu aturan
        assertEquals(listOf(3, 2, 1, 2, 5, 2, 1, 3), listOf(i.charts, i.images, i.shapes, i.notes, i.rules, i.checks, i.tables, i.sparks))
        assertTrue(i.freeze && i.filter && i.page && i.protect)
        assertEquals(2, i.hiddenSheets); assertEquals(1, i.chartSheets)
    }

    @Test
    fun formulasDepupCannotComputeStayFormulas() {
        val w = open("rich.xlsx"); val p = w["Penjualan"]
        assertEquals("=XLOOKUP(\"Susu\",A2:A9,B2:B9)", p.cell(11, 1)!!.valStr)
        assertEquals(30.0, w.engine.value(p, 11, 1))              // hasil terakhir dari Excel
        val x = cells(w.save()["xl/worksheets/sheet1.xml"])
        assertTrue(x["B12"], x["B12"]!!.contains("_xlfn.XLOOKUP("))
        assertTrue(x["B11"], x["B11"]!!.contains("<f>SUMIFS("))
        assertTrue(x["B14"], x["B14"]!!.contains("t=\"array\" ref=\"B14:B15\""))
        assertTrue(x["B13"], x["B13"]!!.contains("'Rekap Akhir'!B2+1"))
    }

    @Test
    fun nothingEditedMeansTheSameFile() {
        val w = open("rich.xlsx"); val f = File.createTempFile("sama", ".xlsx")
        val r = XlsxPatch.save(w.src, f, w.sheets, w.engine, edited = false)
        assertArrayEquals(w.src.readBytes(), f.readBytes()); assertEquals(3, r.inventory.charts)
    }

    @Test
    fun keptListFollowsTheEditor() {
        val f = File.createTempFile("asal", ".xlsx"); f.writeBytes(javaClass.getResourceAsStream("/xlsx/rich.xlsx")!!.readBytes())
        val b = XlsxBook.read(f)!!; val now = b.sheets.toMutableList()
        assertEquals("3 grafik, 2 gambar, 1 bentuk, dan 13 jenis lainnya", XlsxInventory.summary(b.kept(now).items()))
        SheetOps.deleteRows(now, now[0], 2, 1)                     // baris berkomentar
        assertEquals(1, b.kept(now).notes)
        now.removeAt(0)
        val k = b.kept(now); assertEquals(listOf(1, 0, 0, 1), listOf(k.charts, k.images, k.notes, k.tables)); assertFalse(k.freeze)
        assertEquals(listOf("Grafik Besar", "Inti").toSet(), b.reserved.toSet())
    }

    @Test
    fun lightReadBringsBackEverythingButTheCells() {
        val f = File.createTempFile("asal", ".xlsx"); f.writeBytes(javaClass.getResourceAsStream("/xlsx/rich.xlsx")!!.readBytes())
        val a = XlsxBook.read(f)!!; val b = XlsxBook.read(f, light = true)!!
        for ((x, y) in a.sheets.zip(b.sheets)) {
            assertEquals(x.objects, y.objects); assertEquals(x.notes.keys, y.notes.keys); assertEquals(x.arrays, y.arrays); assertEquals(x.tables.map { it.ref }, y.tables.map { it.ref })
            assertEquals(x.origin!!.rows, y.origin!!.rows); assertEquals(x.origin!!.cols, y.origin!!.cols); assertEquals(x.rowH.sizes, y.rowH.sizes); assertEquals(0, y.rows.size)
            assertEquals(x.hint(20, 8), y.hint(20, 8))
        }
    }

    @Test
    fun detachedCopyKeepsWhatIsVisible() {
        val w = open("rich.xlsx"); val book = w.sheets.map { SheetOps.detached(it) }; val en = BookEngine({ book }); val f = File.createTempFile("nilai", ".xlsx")
        XlsxPatch.create(f, book, en)
        val b = XlsxBook.read(f)!!; val p = b.sheets[0]
        assertEquals("=XLOOKUP(\"Susu\",A2:A9,B2:B9)", p.cell(11, 1)!!.valStr); assertEquals("=B2*C2", p.cell(1, 3)!!.valStr); assertEquals("3273012345678901", p.cell(16, 0)!!.valStr)
        assertTrue("warna tabel ikut sebagai warna sel", b.sheets[2].cell(2, 1)!!.style.fill != 0)
    }

    // ---------- suntingan isi ----------

    @Test
    fun editTouchesOnlyItsOwnCell() {
        val w = open("rich.xlsx"); val before = ZipFile(w.src).use { z -> String(z.getInputStream(z.getEntry("xl/worksheets/sheet1.xml")).readBytes()) }
        w["Penjualan"].type(1, 0, "Kopi susu <dingin> & gula")
        val s = w.save(); val a = cells(before); val b = cells(s["xl/worksheets/sheet1.xml"])
        assertEquals(a.keys, b.keys)
        assertEquals(setOf("A2"), a.keys.filter { a[it] != b[it] }.toSet())
        assertEquals("Kopi susu <dingin> & gula", s.read().sheets[0].cell(1, 0)!!.valStr)
        // grafik yang memakai sel itu sebagai label ikut berganti tanpa menunggu Excel
        assertTrue(s["xl/charts/chart1.xml"].contains("Kopi susu &lt;dingin&gt; &amp; gula"))
        assertFalse(s["xl/charts/chart1.xml"].contains("<c:v>Kopi</c:v>"))
    }

    @Test
    fun numbersKeepTheirValue() {
        val w = open("rich.xlsx"); val p = w["Penjualan"]
        val typed = listOf("3.14159", "0.075", "1234567.891", "0.00000001", "1.500", "1.234,5", "Rp 15.000", "12.05.2024", "0812345", "3273012345678901", "TRUE", "-7")
        typed.forEachIndexed { i, t -> p.type(30 + i, 0, t) }
        val x = cells(w.save()["xl/worksheets/sheet1.xml"])
        fun v(i: Int) = Regex("<v>([^<]*)").find(x["A${31 + i}"]!!)!!.groupValues[1]
        for ((i, d) in listOf(0 to 3.14159, 1 to 0.075, 2 to 1234567.891, 3 to 0.00000001, 4 to 1500.0, 5 to 1234.5, 6 to 15000.0, 11 to -7.0)) assertEquals(typed[i], d, v(i).toDouble(), 0.0)
        for (i in 7..9) assertTrue(typed[i], x["A${31 + i}"]!!.contains("t=\"s\""))
        assertTrue(x["A41"]!!.contains("t=\"b\""))
    }

    @Test
    fun textThatLooksLikeANumberStaysText() {
        val w = raw("<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\"><v>5</v></c></row><row r=\"2\"><c r=\"A2\" t=\"s\"><v>1</v></c><c r=\"B2\"><f>SUM(A1:B1)</f><v>5</v></c></row>", listOf("<t>1001</t>", "<t>=bukan rumus</t>"))
        val s = w["Data"]
        assertEquals(5.0, w.engine.value(s, 1, 1))                // Excel juga tidak menjumlahkan teks
        val a = s.cell(0, 0)!!.copy(); s.ensure(0, 0).take(s.cell(1, 0)!!); s.ensure(1, 0).take(a)       // diurutkan
        val x = cells(w.save()["xl/worksheets/sheet1.xml"])
        assertTrue(x["A2"], x["A2"]!!.contains("t=\"s\"")); assertTrue(x["A1"], x["A1"]!!.contains("t=\"s\"") && !x["A1"]!!.contains("<f>"))
    }

    @Test
    fun brokenFormulaIsSavedAsTextNotAsDamage() {
        val w = open("rich.xlsx"); w["Penjualan"].type(30, 0, "=SUM(A1:A3"); w["Penjualan"].type(31, 0, "=sum(b2;b3)")
        val s = w.save(); val x = cells(s["xl/worksheets/sheet1.xml"])
        assertFalse(x["A31"], x["A31"]!!.contains("<f>"))
        assertTrue(x["A32"], x["A32"]!!.contains("<f>SUM(B2,B3)</f>"))
    }

    @Test
    fun formatChangeKeepsHiddenAttributes() {
        val w = open("opx.xlsx"); val s = w.sheets[0]
        s.ensure(1, 1).let { it.style = it.style.copy(bold = true) }          // B2: indentasi 3, teks diputar 45°
        s.ensure(2, 1).let { it.style = it.style.copy(fill = 0xFFFFEE99.toInt()) }    // B3: tidak dikunci
        val out = w.save(); val st = XmlEl.doc(out["xl/styles.xml"]).root.child("cellXfs")!!.els; val x = cells(out["xl/worksheets/sheet1.xml"])
        fun xf(c: String) = st[Regex(" s=\"(\\d+)\"").find(x[c]!!)!!.groupValues[1].toInt()]
        assertEquals("3", xf("B2").child("alignment")!!["indent"]); assertEquals("45", xf("B2").child("alignment")!!["textRotation"])
        assertEquals("0", xf("B3").child("protection")!!["locked"])
        assertTrue(out.read().sheets[0].cell(1, 1)!!.style.bold)
    }

    @Test
    fun deletedTextDoesNotLingerInTheFile() {
        val w = open("rich.xlsx"); val p = w["Penjualan"]
        p.type(15, 0, "")                                          // "Catatan penting sekali"
        SheetOps.deleteRows(w.sheets, p, 16, 1)                    // baris NIK
        val s = w.save()
        for (n in s.parts) if (n.endsWith(".xml")) { assertFalse(n, s[n].contains("Catatan penting")); assertFalse(n, s[n].contains("3273012345678901")) }
        assertTrue("teks lembar yang tidak dimuat tetap ada", s["xl/sharedStrings.xml"].contains("inti"))
    }

    // ---------- struktur ----------

    @Test
    fun insertedRowsMoveEveryReference() {
        val w = open("rich.xlsx"); SheetOps.insertRows(w.sheets, w["Penjualan"], 3, 2)
        val s = w.save(); val x = s["xl/worksheets/sheet1.xml"]
        for (t in listOf("<autoFilter ref=\"A1:F11\"", "sqref=\"A2:F11\"", "sqref=\"B2:B11\"", "\$B\$12", "<hyperlink ref=\"A24\"", "<brk id=\"22\"", "<xm:sqref>C2:C11</xm:sqref>", "<xm:f>Penjualan!B6:F6</xm:f>")) assertTrue(t, x.contains(t))
        assertEquals("SUM(Penjualan!B2:B11)", Regex("<c r=\"B2\"[^>]*><f>([^<]*)").find(s["xl/worksheets/sheet2.xml"])!!.groupValues[1])
        assertTrue("lembar sangat tersembunyi ikut disesuaikan", s["xl/worksheets/sheet5.xml"].contains("Penjualan!B7"))
        val b = s["xl/workbook.xml"]; for (t in listOf("Penjualan!\$A\$1:\$F\$11", "Penjualan!\$D\$12")) assertTrue(t, b.contains(t))
        assertTrue(s["xl/charts/chart1.xml"].contains("Penjualan!\$B\$2:\$B\$11")); assertTrue(s["xl/charts/chart4.xml"].contains("Penjualan!\$D\$2:\$D\$11"))
        assertTrue(s["xl/comments1.xml"].contains("ref=\"B3\"") && s["xl/comments1.xml"].contains("ref=\"D8\""))
        assertTrue(s["xl/drawings/vmlDrawing1.vml"].contains("<x:Row>7</x:Row>"))
        assertEquals(15, w["Penjualan"].objects[0].r0)             // gambar di D14 turun dua baris
        assertTrue(s["xl/drawings/drawing1.xml"].contains("<xdr:row>15</xdr:row>"))
    }

    @Test
    fun deletedHeaderRowDropsFilterButKeepsRules() {
        val w = open("rich.xlsx"); SheetOps.deleteRows(w.sheets, w["Penjualan"], 0, 1)
        val s = w.save(); val x = s["xl/worksheets/sheet1.xml"]
        assertFalse(x.contains("<autoFilter")); assertFalse(s["xl/workbook.xml"].contains("_FilterDatabase"))
        assertTrue(x, x.contains("sqref=\"A1:F8\"") && x.contains("<formula>\$B1&gt;15</formula>"))
    }

    @Test
    fun conditionalFormatFollowsWhenItsFirstRowIsDeleted() {
        val w = open("rich.xlsx"); SheetOps.deleteRows(w.sheets, w["Penjualan"], 1, 1)       // baris pertama rentang format bersyarat
        assertTrue(w.save()["xl/worksheets/sheet1.xml"].contains("<formula>\$B2&gt;15</formula>"))
    }

    @Test
    fun frozenHeaderStaysFrozenWhenRowsAreInsertedAbove() {
        val w = open("rich.xlsx"); SheetOps.insertRows(w.sheets, w["Penjualan"], 0, 3)
        assertTrue(w.save()["xl/worksheets/sheet1.xml"].contains("<pane xSplit=\"1\" ySplit=\"4\" topLeftCell=\"B5\""))
    }

    @Test
    fun renamedSheetIsRenamedEverywhere() {
        val w = open("rich.xlsx"); SheetOps.rename(w.sheets, w["Penjualan"], "Jual's 2027")
        assertEquals("='Jual''s 2027'!D10/'Jual''s 2027'!B10", w["Rekap Akhir"].cell(2, 1)!!.valStr)
        val s = w.save()
        for (n in listOf("xl/workbook.xml", "xl/charts/chart1.xml", "xl/charts/chart4.xml", "xl/worksheets/sheet1.xml", "xl/worksheets/sheet2.xml", "xl/worksheets/sheet5.xml")) {
            assertTrue(n, s[n].contains("'Jual''s 2027'!")); assertFalse(n, Regex(">Penjualan!").containsMatchIn(s[n]))
        }
    }

    @Test
    fun deletedSheetTakesItsPartsWithIt() {
        val w = open("rich.xlsx"); val p = w["Penjualan"]; w.sheets.remove(p); SheetOps.dropped(w.sheets, p.name)
        val s = w.save()
        for (n in listOf("xl/worksheets/sheet1.xml", "xl/charts/chart1.xml", "xl/drawings/drawing1.xml", "xl/comments1.xml", "xl/media/image1.png")) assertFalse(n, n in s.parts)
        assertTrue("xl/charts/chart3.xml" in s.parts && "xl/charts/chart4.xml" in s.parts)
        assertTrue(s["xl/worksheets/sheet2.xml"].contains("<c r=\"B2\" t=\"e\"><f>SUM(#REF!)</f><v>#REF!</v></c>"))
        val b = s["xl/workbook.xml"]; assertFalse(b.contains("Print_Area")); assertTrue(b.contains("name=\"Lokal\" localSheetId=\"0\""))
    }

    @Test
    fun newSheetsJoinTheBook() {
        val w = open("rich.xlsx")
        w.sheets.add(SheetData("Baru", mutableListOf(mutableListOf(SheetCell("Halo", CellStyle(bold = true)), SheetCell("=Penjualan!B2*2"))), 3).also { it.colW.set(0, 150f); it.merges.add(CellRange(2, 0, 3, 1)) })
        val b = w.save().read(); val n = b.sheets.last()
        assertEquals("Baru", n.name); assertEquals("=Penjualan!B2*2", n.cell(0, 1)!!.valStr); assertTrue(n.cell(0, 0)!!.style.bold)
        assertEquals(150f, n.colW.size(0), 0.01f); assertEquals(listOf(CellRange(2, 0, 3, 1)), n.merges.toList())
    }

    // ---------- tabel ----------

    @Test
    fun tableHeaderAndFormulasFollowARename() {
        val w = open("rich.xlsx"); w["Tabel"].type(2, 2, "Barang [masuk]")
        val s = w.save(); val t = s["xl/tables/table1.xml"]; val x = s["xl/worksheets/sheet3.xml"]
        assertTrue(t, t.contains("name=\"Barang [masuk]\""))
        assertTrue(x, x.contains("SUM(Stok[Barang '[masuk']])") && x.contains("Stok[[#This Row],[Barang '[masuk']]]"))
    }

    @Test
    fun tableGetsAUniqueTextHeader() {
        for ((typed, want) in listOf("Keluar" to "Keluar2", "" to "Kolom2", "2024" to "2024", "=1+1" to "2")) {
            val w = open("rich.xlsx"); w["Tabel"].ensure(2, 2).let { it.valStr = typed }
            val s = w.save(); val b = s.read().sheets.first { it.name == "Tabel" }
            assertTrue(typed, s["xl/tables/table1.xml"].contains("name=\"$want\""))
            assertEquals(want, b.cell(2, 2)!!.valStr); assertTrue(cells(s["xl/worksheets/sheet3.xml"])["C3"]!!.contains("t=\"s\""))
        }
    }

    @Test
    fun tableColumnsFollowTheSheet() {
        val w = open("rich.xlsx"); SheetOps.insertCols(w.sheets, w["Tabel"], 3, 1); SheetOps.deleteCols(w.sheets, w["Tabel"], 2, 1)
        val t = XmlEl.doc(w.save()["xl/tables/table1.xml"]).root
        assertEquals("B3:E8", t["ref"]); assertEquals(listOf("Barang", "Kolom2", "Keluar", "Sisa"), t.child("tableColumns")!!.els.map { it["name"] })
        assertTrue(t.child("tableColumns")!!.els[3].child("calculatedColumnFormula")!!.text.startsWith("#REF!-"))
    }

    @Test
    fun tableWithoutRowsBecomesPlainCells() {
        val w = open("rich.xlsx"); SheetOps.deleteRows(w.sheets, w["Tabel"], 3, 4)
        val s = w.save()
        assertFalse("xl/tables/table1.xml" in s.parts); assertFalse(s["xl/worksheets/sheet3.xml"].contains("tablePart"))
        assertEquals(1, s.report.notes.size)
    }

    // ---------- rumus bersama & larik ----------

    private val shared = "<row r=\"1\"><c r=\"A1\"><v>1</v></c><c r=\"B1\"><f t=\"shared\" ref=\"B1:B3\" si=\"0\">A1*2</f><v>2</v></c></row>" +
        "<row r=\"2\"><c r=\"A2\"><v>2</v></c><c r=\"B2\"><f t=\"shared\" si=\"0\"/><v>4</v></c></row><row r=\"3\"><c r=\"A3\"><v>3</v></c><c r=\"B3\"><f t=\"shared\" si=\"0\"/><v>6</v></c></row>"

    @Test
    fun sharedFormulaSurvivesLosingItsMaster() {
        val w = raw(shared); assertEquals("=A3*2", w["Data"].cell(2, 1)!!.valStr)
        w["Data"].type(0, 1, "9")
        val x = cells(w.save()["xl/worksheets/sheet1.xml"])
        assertTrue(x["B1"], x["B1"]!!.contains("<v>9</v>") && !x["B1"]!!.contains("<f")); assertTrue(x["B2"], x["B2"]!!.contains("<f>A2*2</f>")); assertTrue(x["B3"], x["B3"]!!.contains("<f>A3*2</f>"))
    }

    @Test
    fun sharedFormulaIsWrittenOutWhenRowsMove() {
        val w = raw(shared); SheetOps.deleteRows(w.sheets, w["Data"], 0, 1); SheetOps.insertRows(w.sheets, w["Data"], 1, 1)
        val x = w.save()["xl/worksheets/sheet1.xml"]; val c = cells(x)
        assertFalse(x, x.contains("shared")); assertTrue(c["B1"], c["B1"]!!.contains("<f>A1*2</f>")); assertTrue(c["B3"], c["B3"]!!.contains("<f>A3*2</f>"))
    }

    @Test
    fun arrayFormulaIsReleasedWhenPartOfItIsEdited() {
        val w = open("rich.xlsx")
        w["Penjualan"].ensure(14, 1).valStr = "100"
        val s = w.save(); val x = cells(s["xl/worksheets/sheet1.xml"])
        assertFalse(x["B14"], x["B14"]!!.contains("<f")); assertTrue(x["B15"], x["B15"]!!.contains("<v>100</v>")); assertEquals(1, s.report.notes.size)
    }

    // ---------- ketahanan ----------

    @Test
    fun failedSaveLeavesTheOldFile() {
        val w = open("rich.xlsx"); val out = File.createTempFile("lama", ".xlsx").also { it.writeText("isi lama") }
        val broken = object : BookEngine({ w.sheets }) { override fun value(s: SheetData, r: Int, c: Int): Any? = throw IllegalStateException("mesin gagal") }
        try { w.save(out, broken); fail() } catch (_: IllegalStateException) {}
        assertEquals("isi lama", out.readText()); assertFalse(File(out.path + Durable.PART).exists())
    }

    @Test
    fun verifierCatchesALostCell() {
        val w = open("rich.xlsx"); val out = w.save().file
        w["Penjualan"].type(1, 1, "13")
        try { XlsxVerify.check(w.src, out, w.sheets); fail("beda isi harus ketahuan") } catch (e: XlsxVerify.Bad) { assertTrue(e.message, e.message!!.contains("B2")) }
    }

    @Test
    fun macrosStayWhenSavedAsXlsm() {
        val w = open("rich.xlsx") { m ->
            m["xl/vbaProject.bin"] = ByteArray(64) { it.toByte() }
            m["xl/_rels/workbook.xml.rels"] = String(m["xl/_rels/workbook.xml.rels"]!!).replace("</Relationships>", "<Relationship Id=\"rIdV\" Type=\"http://schemas.microsoft.com/office/2006/relationships/vbaProject\" Target=\"vbaProject.bin\"/></Relationships>").toByteArray()
            m["[Content_Types].xml"] = String(m["[Content_Types].xml"]!!).replace("</Types>", "<Default Extension=\"bin\" ContentType=\"application/vnd.ms-office.vbaProject\"/></Types>")
                .replace("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml", "application/vnd.ms-excel.sheet.macroEnabled.main+xml").toByteArray()
        }
        w["Penjualan"].type(1, 1, "13")
        val m = w.save(File.createTempFile("makro", ".xlsm"))
        assertEquals(64, m.bytes("xl/vbaProject.bin").size); assertTrue(m["[Content_Types].xml"].contains("macroEnabled")); assertTrue(m.report.inventory.macro)
        val x = w.save()
        assertFalse("xl/vbaProject.bin" in x.parts); assertFalse(x["[Content_Types].xml"].contains("macroEnabled")); assertEquals(1, x.report.notes.size)
    }

    @Test
    fun brandNewBookUsesTheSamePath() {
        val s = SheetData("Data", mutableListOf(mutableListOf(SheetCell("Harga", CellStyle(bold = true, fill = 0xFF22AA88.toInt())), SheetCell("Rp 15.000", CellStyle(numFmt = CellNumFmt.CURRENCY)), SheetCell("=B1*2"))), 3)
        val book = listOf(s); val en = BookEngine({ book }); val f = File.createTempFile("baru", ".xlsx")
        XlsxPatch.create(f, book, en)
        val b = XlsxBook.read(f)!!.sheets.single()
        assertEquals("Data", b.name); assertEquals("15000", b.cell(0, 1)!!.valStr); assertEquals(CellNumFmt.CURRENCY, b.cell(0, 1)!!.style.numFmt); assertEquals("=B1*2", b.cell(0, 2)!!.valStr)
    }

    @Test
    fun hiddenSheetsAndSizesAreKept() {
        val w = open("rich.xlsx"); w["Rahasia"].hidden = false; w["Tabel"].hidden = true; w["Penjualan"].rowH.set(3, 50f); w["Penjualan"].colW.set(0, 200f); w["Penjualan"].colW.set(3, 0f)
        val s = w.save(); val b = s.read()
        assertEquals(listOf(false, false, true, false), b.sheets.map { it.hidden })
        assertEquals(50f, b.sheets[0].rowH.size(3), 0.5f); assertEquals(200f, b.sheets[0].colW.size(0), 0.01f); assertEquals(0f, b.sheets[0].colW.size(3), 0f)
        assertTrue("kolom lain tetap apa adanya", s["xl/worksheets/sheet1.xml"].contains("width=\"15.7109375\" style=\"1\" customWidth=\"1\" outlineLevel=\"1\""))
    }

    @Test
    fun sheetNamesFollowExcelRules() {
        assertNull(SheetOps.nameProblem("Laporan 2027", listOf("Data")))
        for (bad in listOf("", "Q1/Q2", "a".repeat(32), "'kutip", "History", "data")) assertNotNull(bad, SheetOps.nameProblem(bad, listOf("Data")))
        assertEquals("Q1_Q2", SheetOps.nameFor("Q1/Q2", emptyList())); assertEquals("Data (2)", SheetOps.nameFor("Data", listOf("data")))
    }

    /** Isi yang melayang di atas sel dan komentarnya: terbaca lengkap, dan tetap benar setelah barisnya bergeser. */
    @Test
    fun threadedCommentsAndObjectReach() {
        val office = "http://schemas.microsoft.com/office/2017/10/relationships"
        val w = open("rich.xlsx") { m ->
            fun add(n: String, x: String) { m[n] = String(m[n]!!).replace("</Relationships>", "$x</Relationships>").toByteArray() }
            add("xl/worksheets/_rels/sheet1.xml.rels", "<Relationship Id=\"rId9\" Type=\"$office/threadedComment\" Target=\"../threadedComments/threadedComment1.xml\"/>")
            add("xl/_rels/workbook.xml.rels", "<Relationship Id=\"rId99\" Type=\"$office/person\" Target=\"persons/person.xml\"/>")
            m["[Content_Types].xml"] = String(m["[Content_Types].xml"]!!).replace("</Types>", "<Override PartName=\"/xl/threadedComments/threadedComment1.xml\" ContentType=\"application/vnd.ms-excel.threadedcomments+xml\"/><Override PartName=\"/xl/persons/person.xml\" ContentType=\"application/vnd.ms-excel.person+xml\"/></Types>").toByteArray()
            m["xl/persons/person.xml"] = "<personList xmlns=\"http://schemas.microsoft.com/office/spreadsheetml/2018/threadedcomments\"><person displayName=\"Siti\" id=\"{P1}\"/><person displayName=\"Budi\" id=\"{P2}\"/></personList>".toByteArray()
            m["xl/threadedComments/threadedComment1.xml"] = ("<ThreadedComments xmlns=\"http://schemas.microsoft.com/office/spreadsheetml/2018/threadedcomments\"><threadedComment ref=\"B3\" personId=\"{P1}\" id=\"{T1}\"><text>Stoknya benar 8?</text></threadedComment>" +
                "<threadedComment ref=\"B3\" personId=\"{P2}\" id=\"{T2}\" parentId=\"{T1}\"><text>Sudah saya cek &amp; benar</text></threadedComment></ThreadedComments>").toByteArray()
        }
        val s = w["Penjualan"]; val n = s.noteAt(2, 1)!!
        assertEquals("Siti", n.author); assertEquals("Stoknya benar 8?", n.text); assertEquals(listOf("Budi: Sudah saya cek & benar"), n.replies.map { "${it.author}: ${it.text}" }); assertEquals("Kedua", s.noteAt(5, 3)!!.text)
        for (o in s.objects) { assertTrue("kisi sampai ke ${o.name}", o.r1 < s.rows.size && o.c1 < s.cols) }
        SheetOps.insertRows(w.sheets, s, 0, 4)
        val r = w.save(); assertTrue(r["xl/threadedComments/threadedComment1.xml"].contains("ref=\"B7\"")); assertEquals("Siti", r.read().sheets[0].noteAt(6, 1)!!.author)
        assertEquals("memperpanjang kisi tidak menulis baris kosong", -1, r["xl/worksheets/sheet1.xml"].indexOf("<row r=\"${s.rows.size}\"/>"))
    }

    // ---------- rumus larik ----------

    @Test
    fun dynamicArraysStayAliveAfterReopening() {
        val w = open("dyn.xlsx"); val d = w["Data"]; val e = w.engine
        fun row(s: SheetData, en: BookEngine, r: Int) = (4..6).joinToString("|") { en.text(s, r, it) }
        // luberan dari berkas dihitung lagi, bukan isi mati; tanggalnya tampil seperti di sumbernya
        assertEquals("", d.cell(2, 4)?.valStr.orEmpty()); assertEquals("Ani|95|19/12/2025", row(d, e, 2)); assertEquals("", row(d, e, 4).replace("|", ""))
        assertEquals("=SUM((B2:B5>65)*B2:B5)", d.cell(7, 0)!!.valStr); assertEquals(245.0, e.value(d, 7, 0)); assertEquals(610.0, e.value(d, 8, 0))
        // larik lama beberapa sel tetap terkunci; rumus biasa memakai sel yang sebaris
        assertEquals(FxKeep.ARRAY, d.cell(9, 0)!!.kept!!.kind); assertEquals(1, d.arrays.size); assertEquals("=@B2:B5*2", d.cell(2, 8)!!.valStr); assertEquals(190.0, e.value(d, 2, 8)); assertEquals("#VALUE!", e.value(d, 11, 0).toString())

        // tanpa suntingan: lembarnya sama persis
        val same = w.save(); assertEquals(String(ZipFile(w.src).use { z -> z.getInputStream(z.getEntry("xl/worksheets/sheet1.xml")).readBytes() }), same["xl/worksheets/sheet1.xml"])

        // data berubah: luberannya bertambah satu baris, rentang & isinya ikut tersimpan
        d.cell(4, 1)!!.valStr = "90"; val s = w.save(); val x = cells(s["xl/worksheets/sheet1.xml"])
        assertTrue(x["E2"], x["E2"]!!.contains("cm=\"1\"") && x["E2"]!!.contains("ref=\"E2:G5\"")); assertTrue(x["E5"], x["E5"]!!.contains("t=\"str\"") && x["E5"]!!.contains("<v>Dewi</v>")); assertTrue(x["G5"]!!.contains("<v>46030</v>"))
        val b = s.read(); val en = BookEngine({ b.sheets }); assertEquals("Dewi|90|08/01/2026", row(b.sheets[0], en, 4)); assertEquals("", b.sheets[0].cell(4, 4)?.valStr.orEmpty())

        // baris disisipkan di atasnya: rumus dan luberannya ikut turun
        SheetOps.insertRows(w.sheets, d, 1, 2); val m = cells(w.save()["xl/worksheets/sheet1.xml"])
        assertTrue(m["E4"], m["E4"]!!.contains("ref=\"E4:G7\"") && m["E4"]!!.contains("FILTER(A4:C7,B4:B7&gt;65)")); assertTrue(m["E7"]!!.contains("Dewi")); assertFalse("E3" in m)

        // luberannya menyusut: sisa isi lama tidak tertinggal
        for (r in 4..6) d.cell(r, 1)!!.valStr = "1"; val z = cells(w.save()["xl/worksheets/sheet1.xml"])
        assertTrue(z["E4"]!!.contains("ref=\"E4:G4\"")); assertFalse(z["E5"].orEmpty().contains("<v>"))
    }

    @Test
    fun newDynamicArraysCarryExcelMetadata() {
        val s = SheetData("Data", mutableListOf(mutableListOf(SheetCell("b"), SheetCell("=SORT(A1:A3)")), mutableListOf(SheetCell("a")), mutableListOf(SheetCell("c"), SheetCell(""), SheetCell("=SUM(LEN(A1:A3))"))), 3)
        val en = BookEngine({ listOf(s) }); val f = File.createTempFile("larik", ".xlsx"); XlsxPatch.create(f, listOf(s), en)
        ZipFile(f).use { z ->
            fun part(n: String) = z.getInputStream(z.getEntry(n)).reader().readText()
            val x = cells(part(z.entries().asSequence().first { it.name.startsWith("xl/worksheets/sheet") }.name))
            assertTrue(x["B1"], x["B1"]!!.contains("cm=\"1\"") && x["B1"]!!.contains("<f t=\"array\" ref=\"B1:B3\">_xlfn._xlws.SORT(A1:A3)</f><v>a</v>")); assertTrue(x["B3"]!!.contains("<v>c</v>")); assertTrue(x["C3"]!!.contains("ref=\"C3\""))
            // penandanya sama dengan yang ditulis Excel
            val want = javaClass.getResourceAsStream("/xlsx/dyn.xlsx")!!.use { ins -> java.util.zip.ZipInputStream(ins).let { q -> var t = ""; while (true) { val e = q.nextEntry ?: break; if (e.name == "xl/metadata.xml") t = q.readBytes().toString(Charsets.UTF_8) }; t } }
            fun flat(t: String): String { val r = XmlEl.doc(t).root; fun go(e: XmlEl): String { return e.local + e.attrs.filterKeys { !it.startsWith("xmlns") }.toSortedMap() + e.els.joinToString("", "(", ")") { go(it) } }; return go(r) }
            assertEquals(flat(want), flat(part("xl/metadata.xml"))); assertTrue(part("[Content_Types].xml").contains("sheetMetadata+xml")); assertTrue(part("xl/_rels/workbook.xml.rels").contains("sheetMetadata"))
        }
        val b = XlsxBook.read(f)!!.sheets[0]; val e2 = BookEngine({ listOf(b) }); assertEquals("abc", (0..2).joinToString("") { e2.text(b, it, 1) }); assertEquals(3.0, e2.value(b, 2, 2))
    }
}
