package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pustaka fungsi rumus, larik yang meluber, nama & tabel, dan bentuk rumus di berkas. */
class FxLibTest {

    // ---------- alat ----------

    /** Lembar dari "A1" to "isi"; ukurannya mengikuti isinya, paling kecil [rows]×[cols]. */
    private fun sheet(name: String, vararg cells: Pair<String, String>, rows: Int = 12, cols: Int = 8): SheetData {
        val s = SheetData(name, cols = cols); while (s.rows.size < rows) s.rows.add(mutableListOf())
        for ((a, v) in cells) { val r = CellRec.range(a)!!; s.ensure(r.top, r.left).valStr = v; s.cols = maxOf(s.cols, r.left + 1) }
        return s
    }
    private fun engine(vararg s: SheetData, defs: Map<String, String> = emptyMap()) = BookEngine({ s.toList() }, { "Rp" }, { defs.keys }, { false }, { defs })
    private fun BookEngine.at(s: SheetData, a: String): Any? = CellRec.range(a)!!.let { value(s, it.top, it.left) }
    /** Isi rentang sebagai teks: kolom dipisah "|", baris dipisah "/". */
    private fun BookEngine.area(s: SheetData, a: String): String = CellRec.range(a)!!.let { g -> (g.top..g.bottom).joinToString("/") { r -> (g.left..g.right).joinToString("|") { c -> text(s, r, c) } } }

    private fun column(vararg v: String, col: String = "A", from: Int = 1) = v.mapIndexed { i, x -> "$col${from + i}" to x }.toTypedArray()

    // ---------- pembanding ----------

    /**
     * Lebih dari 500 rumus dengan hasil yang dihitung LibreOffice (kasus yang aturannya berbeda dari Excel tidak
     * dimasukkan). Lembar D-nya sama dengan yang dipakai saat menghitung di sana.
     */
    @Test
    fun matchesReferenceTable() {
        val d = sheet("D", cols = 10, rows = 20)
        fun put(c: Int, r0: Int, vararg v: String) = v.forEachIndexed { i, x -> if (x.isNotEmpty()) d.ensure(r0 + i, c).valStr = x }
        put(0, 0, "3", "8", "-2.5", "15", "7.25", "0", "42", "8", "19", "1"); put(1, 0, "2", "5", "4", "10", "3", "1", "20", "6", "9", "2")
        put(2, 0, "Apel", "jeruk", "Mangga", "apel merah", "Pisang raja", "salak 10", "Apel", "DUKU", "nangka", "ab-12.5")
        val days = listOf(2024 to 131, 2024 to 229, 2023 to 1225, 2025 to 701, 2026 to 1225, 2020 to 229, 2024 to 1006, 2022 to 817, 2024 to 331, 2019 to 1130)
        put(3, 0, *days.map { (y, md) -> FormulaEngine.serial(y, md / 100, md % 100).toInt().toString() }.toTypedArray())
        put(4, 0, "5", "teks", "TRUE", "", "12", "7", "FALSE", "3.5", "", "2"); d.cell(5, 4)!!.keep = FxKeep("7", "7", FxKeep.TEXT)
        put(5, 0, "1", "3", "5", "7", "9", "11", "13", "15", "17", "19"); put(6, 0, "x", "y", "x", "z", "y", "x", "y", "z", "x", "y")
        put(8, 0, "-10000", "3000", "4200", "6800", "-500", "2100"); put(9, 0, *(0 until 6).map { (FormulaEngine.serial(2023, 1, 1) + 97 * it).toInt().toString() }.toTypedArray())
        listOf(listOf("Nama", "Umur", "Kota", "Gaji"), listOf("Ani", "25", "Bandung", "4500"), listOf("Budi", "31", "Cimahi", "5200"), listOf("Cici", "28", "Bandung", "6100"), listOf("Dodi", "45", "Garut", "3900"), listOf("Eka", "31", "Cimahi", "7000"))
            .forEachIndexed { i, r -> r.forEachIndexed { c, x -> d.ensure(12 + i, c).valStr = x } }
        listOf(listOf("Kota", "Umur"), listOf("Bandung", ">26"), listOf("Cimahi", "")).forEachIndexed { i, r -> r.forEachIndexed { c, x -> d.ensure(12 + i, 6 + c).valStr = x } }
        val f = sheet("F", cols = 1); val e = engine(d, f); val wrong = ArrayList<String>(); var n = 0
        for (line in javaClass.getResourceAsStream("/fx/cases.tsv")!!.reader().readLines()) {
            val (fx, kind, want) = line.split('\t', limit = 3); n++
            val got = e.of(f).evalFormula(fx)
            val ok = when (kind) {
                "n" -> want.toDouble().let { w -> (got ?: 0.0).let { g -> g is Double && Math.abs(g - w) <= 1e-9 * maxOf(1e-3, Math.abs(w)) } }
                "b" -> (if (got is Double) got != 0.0 else got) == (want == "true"); "e" -> got.toString() == want; else -> (got ?: "") == want
            }
            if (!ok) wrong.add("$fx → $got, seharusnya $want")
        }
        assertEquals(emptyList<String>(), wrong); assertTrue(n > 500)
    }

    /** Aturan yang di Excel berbeda dari LibreOffice, atau sering keliru. */
    @Test
    fun followsExcelWhereOthersDiffer() {
        val s = sheet("S", "A1" to "5", "A2" to "TRUE", "A3" to "teks", "A4" to "2.5", "B1" to "0.29", "C1" to "25/12/2026", rows = 6, cols = 4); val e = engine(s).of(s)
        fun f(x: String) = e.evalFormula(x)
        assertEquals(7.5, f("=SUM(A1:A6)")); assertEquals(2.0, f("=COUNT(A1:A6)")); assertEquals(3.75, f("=AVERAGE(A1:A6)"))     // TRUE di dalam rentang tidak dihitung
        assertEquals(8.5, f("=SUM(A1:A6,TRUE)")); assertEquals(29.0, f("=INT(B1*100)"))
        assertEquals("a1TRUE", f("=CONCATENATE(\"a\",1,TRUE)")); assertEquals(4.0, f("=TYPE(TRUE)"))
        assertEquals(0.555, f("=PERCENTRANK({1,2,3,4,5,6,7,8,9,10},6)")); assertEquals(2.68, f("=ROUND(2.675,2)"))
        assertEquals(2026.0, f("=YEAR(C1)")); assertEquals(46382.0, f("=C1+1"))       // teks tanggal dihitung sebagai tanggal
        assertEquals("#VALUE!", f("=A3+1").toString()); assertEquals("#NUM!", f("=SQRT(-1)").toString()); assertEquals("#DIV/0!", f("=AVERAGE(A5:A6)").toString())
        assertEquals("#N/A", f("=VLOOKUP(9,A1:B4,2,FALSE)").toString()); assertEquals("#REF!", f("=INDEX(A1:B4,9,1)").toString())
        assertEquals(1048574.0, f("=COUNTBLANK(D:D)-2")); assertEquals(1048571.0, f("=COUNTIF(A:A,\"\")-1"))
        assertEquals(12.0, f("=IF(A1>1,,3)+12"))                                     // argumen yang dikosongkan = 0
    }

    // ---------- larik ----------

    @Test
    fun arraysSpillIntoEmptyCells() {
        val s = sheet("S", *column("Budi", "Ani", "Citra", "Ani"), *column("70", "95", "80", "60", col = "B"), "D1" to "=FILTER(A1:B4,B1:B4>65)", "G1" to "=SORT(UNIQUE(A1:A4))", "H1" to "=G1#", "D6" to "=SUM(D1:E3)", "D7" to "=COUNTA(D1#)")
        val e = engine(s)
        assertEquals("Budi|70/Ani|95/Citra|80/|", e.area(s, "D1:E4")); assertEquals("Ani/Budi/Citra/", e.area(s, "G1:G4")); assertEquals("Ani/Budi/Citra/", e.area(s, "H1:H4"))
        assertEquals(245.0, e.at(s, "D6")); assertEquals(6.0, e.at(s, "D7"))          // sel lain bisa merujuk luberannya
        assertEquals("D1:E3", e.of(s).spillAt(1, 4)!!.ref()); assertNull(e.of(s).spillAt(3, 3))
        // data berubah → luberannya ikut; terhalang isi lain → #SPILL!
        s.cell(3, 1)!!.valStr = "66"; e.clear(); assertEquals("Budi|70/Ani|95/Citra|80/Ani|66", e.area(s, "D1:E4"))
        s.ensure(2, 4).valStr = "isi"; e.clear(); assertEquals("#SPILL!", e.at(s, "D1").toString()); assertEquals("", e.text(s, 1, 3)); assertEquals("isi", e.text(s, 2, 4))
    }

    @Test
    fun operatorsAndFunctionsWorkOnRanges() {
        val s = sheet("S", *column("1", "2", "3"), *column("10", "20", "30", col = "B"), "C1" to "=A1:A3*B1:B3", "D1" to "=IF(A1:A3>1,\"ya\",\"tidak\")", "E1" to "=LEFT({\"abc\",\"xyz\"},2)", "E3" to "=SUM(IF(A1:A3>1,B1:B3))", "E4" to "=VLOOKUP({3;1},A1:B3,2,FALSE)", "F4" to "=A1:A3+{1,2}")
        val e = engine(s)
        assertEquals("10/40/90", e.area(s, "C1:C3")); assertEquals("tidak/ya/ya", e.area(s, "D1:D3")); assertEquals("ab|xy", e.area(s, "E1:F1")); assertEquals(50.0, e.at(s, "E3")); assertEquals("30/10", e.area(s, "E4:E5"))
        assertEquals("2|3/3|4/4|5", e.area(s, "F4:G6"))
        val o = e.of(s); fun f(x: String) = (o.evalAny(x) as? Arr)?.let { a -> (0 until a.h).joinToString("/") { i -> (0 until a.w).joinToString("|") { j -> a.at(i, j).let { v -> if (v is Double) SheetNumber.file(v) else v.toString() } } } } ?: o.evalAny(x)
        assertEquals("1|2|3/4|5|6", f("=SEQUENCE(2,3)")); assertEquals("5/3/1", f("=SEQUENCE(3,1,5,-2)")); assertEquals("1|2/2|4", f("={1;2}*{1,2}"))
        assertEquals("3|30/2|20/1|10", f("=SORT(A1:B3,1,-1)")); assertEquals("3/1/2", f("=SORTBY(A1:A3,{2;3;1})"))
        assertEquals("2|20/3|30", f("=TAKE(A1:B3,-2)")); assertEquals("10/20", f("=DROP(A1:B3,-1,1)")); assertEquals("10|1/20|2/30|3", f("=CHOOSECOLS(A1:B3,2,1)")); assertEquals("3|30/1|10", f("=CHOOSEROWS(A1:B3,-1,1)"))
        assertEquals("1/2/3/10/20/30", f("=VSTACK(A1:A3,B1:B3)")); assertEquals("1|10|x/2|20|#N/A/3|30|#N/A", f("=HSTACK(A1:B3,\"x\")")); assertEquals("1/10/2/20/3/30", f("=TOCOL(A1:B3)")); assertEquals("1|2|3|10|20|30", f("=TOROW(A1:B3,0,TRUE)"))
        assertEquals("1|2/3|-", f("=WRAPROWS(A1:A3,2,\"-\")")); assertEquals("1|3/2|-", f("=WRAPCOLS(A1:A3,2,\"-\")")); assertEquals("1|2|3/10|20|30", f("=TRANSPOSE(A1:B3)"))
        assertEquals("a|b/c|#N/A", f("=TEXTSPLIT(\"a,b;c\",\",\",\";\")")); assertEquals("#CALC!", f("=FILTER(A1:A3,A1:A3>9)").toString()); assertEquals("kosong", f("=FILTER(A1:A3,A1:A3>9,\"kosong\")"))
        assertEquals("2|20", f("=XLOOKUP(2,A1:A3,A1:B3)")); assertEquals("tak ada", f("=XLOOKUP(9,A1:A3,B1:B3,\"tak ada\")")); assertEquals(20.0, o.evalFormula("=XLOOKUP(2.5,A1:A3,B1:B3,,-1)")); assertEquals(30.0, o.evalFormula("=XLOOKUP(2.5,A1:A3,B1:B3,,1)"))
        assertEquals(3.0, f("=XMATCH(3,A1:A3)")); assertEquals("a-b", f("=TEXTBEFORE(\"a-b-c\",\"-\",-1)")); assertEquals("b-c", f("=TEXTAFTER(\"a-b-c\",\"-\")")); assertEquals("#N/A", f("=TEXTAFTER(\"abc\",\"-\")").toString())
        assertEquals("08-12", f("=REGEXEXTRACT(\"telp 08-12\",\"[0-9]+-[0-9]+\")")); assertEquals("x##", f("=REGEXREPLACE(\"x12\",\"[0-9]\",\"#\")"))
    }

    @Test
    fun letAndLambda() {
        val s = sheet("S", *column("1", "2", "3"), "C1" to "=BYROW(A1:B3,LAMBDA(r,SUM(r)*2))", "D1" to "=Pajak(200000)", rows = 5, cols = 5)
        val e = engine(s, defs = mapOf("pajak" to "_xlfn.LAMBDA(_xlpm.n,_xlpm.n*Tarif)", "tarif" to "0.11", "daftar" to "S!\$A\$1:\$A\$3")); val o = e.of(s)
        assertEquals("2/4/6", e.area(s, "C1:C3")); assertEquals(22000.0, e.at(s, "D1"))
        fun f(x: String) = o.evalFormula(x)
        assertEquals(11.0, f("=LET(x,5,y,x*2,y+1)")); assertEquals(49.0, f("=LAMBDA(x,x^2)(7)")); assertEquals(6.0, f("=REDUCE(0,A1:A3,LAMBDA(a,b,a+b))")); assertEquals(6.0, f("=SUM(Daftar)")); assertEquals(3.0, f("=MAX(MAP(A1:A3,LAMBDA(v,v)))"))
        assertEquals("tanpa", f("=LAMBDA(a,b,IF(ISOMITTED(b),\"tanpa\",b))(1)")); assertEquals("#NAME?", f("=NGAWUR(1)").toString()); assertEquals("#NAME?", f("=tidakAda+1").toString())
        assertEquals(12.0, ((o.evalAny("=MAKEARRAY(3,4,LAMBDA(r,c,r*c))") as Arr).at(2, 3)))
        assertEquals(6.0, ((o.evalAny("=SCAN(0,A1:A3,LAMBDA(a,b,a+b))") as Arr).at(2, 0)))
    }

    // ---------- tabel, baris tersembunyi ----------

    @Test
    fun tableReferencesAndSubtotals() {
        val s = sheet("Stok", *column("Barang", "Buku", "Pena", "Tas", "Jumlah"), *column("Masuk", "10", "20", "30", "=SUBTOTAL(109,[Masuk])", col = "B"), *column("Harga satuan", "5", "2", "9", "", col = "C"), "D2" to "=[@Masuk]*T1[@[Harga satuan]]", "F1" to "=SUM(T1[Masuk])", "F2" to "=T1[[#Headers],[Masuk]]", "F3" to "=ROWS(T1[#All])", "F4" to "=SUM(T1[[Masuk]:[Harga satuan]])", "F5" to "=SUM(T1[Salah])", rows = 8)
        s.tables = listOf(SheetTable("T1", CellRange(0, 0, 4, 3), false, 1, 1, false, null)); val e = engine(s)
        assertEquals(50.0, e.at(s, "D2")); assertEquals(60.0, e.at(s, "F1")); assertEquals("Masuk", e.at(s, "F2")); assertEquals(5.0, e.at(s, "F3")); assertEquals(76.0, e.at(s, "F4")); assertEquals(FormulaEngine.LATER, e.at(s, "F5"))
        assertEquals(60.0, e.at(s, "B5"))
        s.rowH.set(2, 0f); e.clear(); assertEquals(40.0, e.at(s, "B5")); assertEquals(60.0, e.at(s, "F1"))      // 109 melewati baris tersembunyi, SUM tidak
    }

    // ---------- bentuk di berkas ----------

    @Test
    fun fileFormRoundTrips() {
        fun out(shown: String) = CellOut.of(SheetCell(shown), "Rp") as CellOut.Fx
        fun check(shown: String, file: String, array: Boolean) { val x = out(shown); assertEquals(file, x.body); assertEquals(shown, array, x.array); assertEquals(shown, FxNames.cell(file, array)) }
        check("=SUM(A1:A3)", "SUM(A1:A3)", false)
        check("=FILTER(A1:B4,B1:B4>65)", "_xlfn._xlws.FILTER(A1:B4,B1:B4>65)", true)
        check("=XLOOKUP(A1,B:B,C:C)", "_xlfn.XLOOKUP(A1,B:B,C:C)", false)
        check("=SUM(A1:A3*2)", "SUM(A1:A3*2)", true); check("=SUMPRODUCT(A1:A3*2)", "SUMPRODUCT(A1:A3*2)", false)
        check("=@A1:A3*2", "A1:A3*2", false); check("=SUM(@A1:A3)", "SUM(_xlfn.SINGLE(A1:A3))", false); check("='Data 1'!A1+@'Data 1'!B1:B9", "'Data 1'!A1+'Data 1'!B1:B9", false)
        check("=LET(x,A1,x+1)", "_xlfn.LET(_xlpm.x,A1,_xlpm.x+1)", true)
        check("=VLOOKUP(A1,D:E,2,0)", "VLOOKUP(A1,D:E,2,0)", false); check("=VLOOKUP(A1:A3,D:E,2,0)", "VLOOKUP(A1:A3,D:E,2,0)", true)
        check("=T1[@Masuk]*2", "T1[@Masuk]*2", false); check("=INDEX(A1:B9,2,1)", "INDEX(A1:B9,2,1)", false)
        // rumus biasa dari berkas lama: rentang di tempat satu nilai = sel yang sebaris
        assertEquals("=@A1:A9*2+SUM(B1:B9)", FxNames.cell("A1:A9*2+SUM(B1:B9)", false)); assertEquals("=A1:A9*2", FxNames.cell("A1:A9*2", true))
        // argumen kurang / lebih tidak boleh ditulis sebagai rumus
        assertTrue(CellOut.of(SheetCell("=VLOOKUP(A1)"), "Rp") is String); assertTrue(CellOut.of(SheetCell("=ROUND(1)"), "Rp") is String); assertTrue(CellOut.of(SheetCell("=PI()"), "Rp") is CellOut.Fx)
    }

    @Test
    fun indonesianHabitsAreUnderstood() {
        assertEquals("SUM(A1,1.5)", FxNames.tidy("SUM(A1;1,5)")); assertEquals("A1*1.5", FxNames.tidy("A1*1,5")); assertEquals("(1.5+2)*A1", FxNames.tidy("(1,5+2)*A1"))
        assertEquals("SUM(1,5)", FxNames.tidy("SUM(1,5)")); assertEquals("SUM(A1,5)", FxNames.tidy("SUM(A1,5)")); assertEquals("IF(A1>1,\"1,5;\",0)", FxNames.tidy("IF(A1>1;\"1,5;\";0)")); assertEquals("SUM({1,2;3,4})", FxNames.tidy("SUM({1,2;3,4})"))
        assertEquals("SUM(\$A1:B2)+IF(TRUE,1,0)", FxNames.neat("sum(\$a1:b2)+if(true;1;0)")); assertEquals("XLOOKUP(A1,B:B,C:C)", FxNames.neat("xlookup(a1;b:b;c:c)")); assertEquals("LET(x,1,x)", FxNames.neat("let(x;1;x)"))
    }

    @Test
    fun shapesAreRecognisedFast() {
        for (f in listOf("=A1:A3", "=FILTER(A:A,B:B=1)", "=A1:A3*2", "=SEQUENCE(3)", "=TRANSPOSE(A1:B2)", "=INDEX(A1:C9,0,2)", "=UNIQUE(A1:A9)", "=IF(A1:A3>1,1,2)")) assertTrue(f, FxShape.spills(f))
        for (f in listOf("=A1", "=SUM(A1:A3)", "=SUM(A1:A3*2)", "=VLOOKUP(A1,D:E,2,0)", "=INDEX(A1:C9,3,2)", "=INDEX(A:A,MATCH(B1,C:C,0))", "=IF(SUM(A1:A9)>1,B1,C1)", "=XLOOKUP(A1,B:B,C:C)", "=@A1:A3", "teks", "=REDUCE(0,A1,LAMBDA(a,b,a+b))".replace("REDUCE", "SUM"))) assertFalse(f, FxShape.spills(f))
        assertEquals(FxShape.norm("=SUM(A12:B345)*7"), FxShape.norm("=SUM(A1:B9)*5")); assertTrue(FxShape.norm("=A5:A5") != FxShape.norm("=A5:A6"))
    }
}
