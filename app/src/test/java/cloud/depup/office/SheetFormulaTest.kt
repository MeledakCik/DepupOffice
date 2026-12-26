package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mesin rumus editor Sheet: operator, fungsi gaya Excel, galat, rujukan melingkar, rantai panjang. */
class SheetFormulaTest {

    private class Grid(rows: List<List<String>>) : FormulaEngine.Source {
        val m = rows.map { it.toMutableList() }.toMutableList()
        override fun raw(r: Int, c: Int) = m.getOrNull(r)?.getOrNull(c)
        override fun rowCount() = m.size
        override fun colCount() = m.maxOfOrNull { it.size } ?: 0
        override fun number(text: String): Double? = text.replace("Rp", "").replace(".", "").replace(',', '.').trim().toDoubleOrNull()
    }

    private fun eng(vararg rows: List<String>) = FormulaEngine(Grid(rows.toList()))
    private fun FormulaEngine.f(x: String) = evalFormula(x)

    @Test
    fun arithmeticAndPrecedence() {
        val e = eng(listOf("2", "3"))
        assertEquals(14.0, e.f("=A1+B1*4"))
        assertEquals(20.0, e.f("=(A1+B1)*4"))
        assertEquals(8.0, e.f("=A1^3"))
        assertEquals(0.5, e.f("=50%"))
        assertEquals("#DIV/0!", e.f("=A1/0").toString())
        assertEquals("23", e.f("=A1&B1"))
        assertEquals(true, e.f("=A1<B1"))
        assertEquals(false, e.f("=A1=B1"))
    }

    @Test
    fun aggregatesIgnoreTextInRanges() {
        val e = eng(listOf("Qty"), listOf("2"), listOf("x"), listOf("5"), listOf(""))
        assertEquals(7.0, e.f("=SUM(A1:A100)"))
        assertEquals(3.5, e.f("=AVERAGE(A2:A5)"))
        assertEquals(2.0, e.f("=COUNT(A1:A5)"))
        assertEquals(4.0, e.f("=COUNTA(A1:A5)"))
        assertEquals(5.0, e.f("=MAX(A1:A5)"))
        assertEquals(0.0, e.f("=SUM(A3)"))   // satu sel teks diabaikan, seperti Excel
    }

    @Test
    fun logicAndText() {
        val e = eng(listOf("150", "Budi"))
        assertEquals("Lulus", e.f("=IF(A1>100,\"Lulus\",\"Tidak\")"))
        assertEquals("aman", e.f("=IFERROR(1/0,\"aman\")"))
        assertEquals("Budi Santoso", e.f("=CONCAT(B1,\" \",\"Santoso\")"))
        assertEquals("BUD", e.f("=UPPER(LEFT(B1,3))"))
        assertEquals(4.0, e.f("=LEN(B1)"))
        assertEquals("ud", e.f("=MID(B1,2,2)"))
        assertEquals(true, e.f("=AND(A1>1,B1=\"budi\")"))
        assertEquals(true, e.f("=ISERROR(1/0)"))
        // cabang yang tidak dipakai tidak dihitung
        assertEquals(1.0, e.f("=IF(TRUE,1,1/0)"))
    }

    @Test
    fun conditionalAndLookup() {
        val e = eng(
            listOf("Apel", "10"), listOf("Jeruk", "20"), listOf("Apel", "5"), listOf("Mangga", "40")
        )
        assertEquals(15.0, e.f("=SUMIF(A1:A4,\"Apel\",B1:B4)"))
        assertEquals(2.0, e.f("=COUNTIF(B1:B4,\">=20\")"))
        assertEquals(3.0, e.f("=COUNTIF(A1:A4,\"*e*\")"))   // Apel, Jeruk, Apel
        assertEquals(20.0, e.f("=VLOOKUP(\"jeruk\",A1:B4,2,FALSE)"))
        assertEquals("#N/A", e.f("=VLOOKUP(\"Nanas\",A1:B4,2,FALSE)").toString())
        assertEquals(4.0, e.f("=MATCH(\"Mangga\",A1:A4,0)"))
        assertEquals(40.0, e.f("=INDEX(B1:B4,4)"))
    }

    @Test
    fun roundingAndDates() {
        val e = eng(listOf("2,345"))
        assertEquals(2.35, e.f("=ROUND(A1,2)") as Double, 1e-9)
        assertEquals(2.4, e.f("=ROUNDUP(A1,1)") as Double, 1e-9)
        assertEquals(2.3, e.f("=ROUNDDOWN(A1,1)") as Double, 1e-9)
        assertEquals(45658.0, e.f("=DATE(2025,1,1)"))
        assertEquals(2025.0, e.f("=YEAR(DATE(2025,1,1))"))
        assertEquals(12.0, e.f("=MONTH(45657)"))
    }

    @Test
    fun cellReferencesCyclesAndErrors() {
        val g = Grid(listOf(listOf("=B1+1", "=A1+1"), listOf("=C9", "=FOO(1)")))
        val e = FormulaEngine(g)
        assertEquals("#SIKLUS!", e.value(0, 0).toString())
        assertEquals(null, e.value(1, 0))            // sel kosong
        assertEquals("#NAME?", e.value(1, 1).toString())
    }

    @Test
    fun longChainsDoNotOverflow() {
        val rows = ArrayList<List<String>>()
        rows.add(listOf("1"))
        for (i in 1 until 20_000) rows.add(listOf("=A$i+1"))
        val e = FormulaEngine(Grid(rows))
        assertEquals(20_000.0, e.value(19_999, 0))
    }

    @Test
    fun supportedDetection() {
        assertTrue(FormulaEngine.supported("=SUM(A1:A3)+IF(B1>2,1,0)"))
        assertTrue(FormulaEngine.supported("=XLOOKUP(A1,B:B,C:C)"))
        assertTrue(!FormulaEngine.supported("=CUBEVALUE(\"x\",A1)")); assertTrue(!FormulaEngine.supported("=VLOOKUP(A1)"))
        assertTrue(!FormulaEngine.supported("=Sheet2!A1"))
    }

    // ---------- antar lembar, kolom utuh, dan rumus yang belum didukung ----------

    /** Buku kerja mini: nama lembar → sel. */
    private fun book(cells: Map<String, Map<String, String>>, kept: Map<String, Any?> = emptyMap()): (String) -> FormulaEngine {
        val made = HashMap<String, FormulaEngine>()
        lateinit var get: (String) -> FormulaEngine?
        get = { n -> cells.entries.firstOrNull { it.key.equals(n, true) }?.let { (name, m) ->
            made.getOrPut(name) { FormulaEngine(object : FormulaEngine.Source {
                override fun raw(r: Int, c: Int) = m[CellRange.a1(r, c)]
                override fun rowCount() = 20
                override fun colCount() = 6
                override fun number(text: String) = SheetNumber.parse(text)
                override fun stored(r: Int, c: Int) = kept["$name!${CellRange.a1(r, c)}"]?.let { FormulaEngine.Stored(it, it is String) }
                override fun sheet(name: String) = get(name)
                override fun hasName(name: String) = name == "TotalJual"
            }) }
        } }
        return { get(it)!! }
    }

    @Test
    fun crossSheetAndWholeColumn() {
        val b = book(mapOf(
            "Jan 24" to mapOf("A1" to "Kopi", "B1" to "10", "A2" to "Teh", "B2" to "0.075", "C1" to "=Rekap!A1"),
            "Rekap" to mapOf("A1" to "=SUM('Jan 24'!B:B)", "A2" to "='jan 24'!B1*2", "A3" to "=VLOOKUP(\"Teh\",'Jan 24'!A:B,2,FALSE)", "A4" to "=SUM('Jan 24'!\$1:\$1)",
                "A5" to "=Hilang!A1", "A6" to "=COUNTIF('Jan 24'!A:A,\"T*\")", "B1" to "='Jan 24'!C1", "C1" to "=C2", "C2" to "='Jan 24'!D1")
        ))("Rekap")
        assertEquals(10.075, b.value(0, 0)); assertEquals(20.0, b.value(1, 0)); assertEquals(0.075, b.value(2, 0))
        assertEquals("#REF!", b.value(4, 0).toString()); assertEquals(1.0, b.value(5, 0)); assertEquals(10.075, b.value(0, 1))
        // baris utuh: B1 + C1 (= A1 lembar ini)
        assertEquals(20.075, b.value(3, 0) as Double, 1e-9)
    }

    @Test
    fun crossSheetCycleIsReported() {
        val b = book(mapOf("A" to mapOf("A1" to "=B!A1+1"), "B" to mapOf("A1" to "=A!A1+1")))("A")
        assertEquals("#SIKLUS!", b.value(0, 0).toString())
    }

    @Test
    fun unsupportedFormulasKeepExcelResult() {
        val b = book(mapOf("S" to mapOf("A1" to "=CUBEVALUE(\"x\",C1)", "A2" to "=A1*2", "A3" to "=GETPIVOTDATA(\"a\",B1)", "A4" to "=TotalJual+1", "A5" to "=NGAWUR(1)", "A6" to "=SUM(1",
            "A7" to "=IFERROR(A3,\"ganti\")", "A8" to "=TotalJual*3", "B5" to "== Judul ==")), mapOf("S!A1" to 41.0, "S!A8" to 9.0, "S!B5" to "== Judul =="))("S")
        assertEquals(41.0, b.value(0, 0)); assertEquals(82.0, b.value(1, 0))
        assertEquals(FormulaEngine.LATER, b.value(2, 0)); assertEquals(FormulaEngine.LATER, b.value(3, 0))
        assertEquals("#NAME?", b.value(4, 0).toString()); assertEquals("#ERROR!", b.value(5, 0).toString()); assertEquals("== Judul ==", b.value(4, 1))
        // galat yang ditangkap IFERROR bukan "belum didukung": hasilnya tidak boleh tampak seolah sudah dihitung
        assertEquals(FormulaEngine.LATER, b.value(6, 0))
        assertEquals(9.0, b.value(7, 0)); assertTrue(b.isBorrowed(7, 0)); assertTrue(!b.isBorrowed(1, 0))
    }

    @Test
    fun supportedNeedsRealSyntaxAndSheets() {
        assertTrue(FormulaEngine.supported("=SUM(A:A)+'Data 1'!B2") { it == "Data 1" })
        assertTrue(!FormulaEngine.supported("=SUM(A:A)+'Data 2'!B2") { it == "Data 1" })
        assertTrue(!FormulaEngine.supported("=TotalJual*2")); assertTrue(!FormulaEngine.supported("=Stok[Masuk]")); assertTrue(!FormulaEngine.supported("=SUM(1"))
        assertTrue(FormulaEngine.supported("=SUM(#REF!)")); assertTrue(!FormulaEngine.supported("=[1]Data!A1"))
    }
}
