package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Ketikan bergaya Indonesia menjadi angka + format, sama seperti di Excel. */
class CellEntryTest {
    private val g = CellStyle.DEFAULT
    private fun s(t: String, st: CellStyle = g) = CellEntry.settle(t, st, "Rp")
    private fun check(t: String, want: Double, fmt: Int, code: String = "", st: CellStyle = g) {
        val r = s(t, st) ?: throw AssertionError("$t tidak dikenali")
        assertEquals(t, want, SheetNumber.parse(r.text)!!, 1e-12); assertEquals("$t: format", fmt, r.style.numFmt); assertEquals("$t: kode", code, r.style.fmt)
    }

    @Test
    fun moneyGroupsAndPercent() {
        check("Rp 15.000", 15000.0, CellNumFmt.CURRENCY); check("rp1.250.000,-", 1250000.0, CellNumFmt.CURRENCY); check("-Rp 5.000", -5000.0, CellNumFmt.CURRENCY)
        check("Rp 1.234,50", 1234.5, CellNumFmt.CURRENCY, "\"Rp\" #,##0.00"); check("$1,250", 1250.0, CellNumFmt.CURRENCY, "\"$\" #,##0")
        check("1.500.000", 1500000.0, CellNumFmt.THOUSANDS); check("1.500", 1500.0, CellNumFmt.THOUSANDS); check("1.234,56", 1234.56, CellNumFmt.NUMBER)
        check("12%", 0.12, CellNumFmt.PERCENT, "0%"); check("12,5%", 0.125, CellNumFmt.PERCENT, "0.00%")
    }

    @Test
    fun plainEntriesStayAsTyped() {
        for (t in listOf("12", "15000", "3.14159", "0.075", "15000,5", "0812345", "INV-001", "3273012345678901", "=A1+1", "192.168.1.1", "Kopi 3", "10 kg", "1/2", "12/2026", "2026", "")) assertNull(t, s(t))
    }

    @Test
    fun datesBecomeRealDates() {
        val d = FormulaEngine.serial(2026, 12, 25)
        for (t in listOf("25/12/2026", "25-12-2026", "25.12.2026", "25/12/26", "2026-12-25", "25 Des 2026", "25 Desember 2026", "25-Dec-2026")) check(t, d, CellNumFmt.DATE)
        check("25/12/2026 14:30", d + 14.5 / 24, CellNumFmt.DATE)
        for (t in listOf("31/02/2026", "25/13/2026", "00/12/2026", "25 Foo 2026", "1.234.56")) assertNull(t, s(t))
        // berkas Excel Mac lama menghitung mulai 1904
        assertEquals(d - 1462, SheetNumber.parse(CellEntry.settle("25/12/2026", g, "Rp", 1462)!!.text)!!, 0.0)
    }

    @Test
    fun formattedCellsKeepTheirFormat() {
        val pct = CellStyle(numFmt = CellNumFmt.PERCENT, fmt = "0.0%"); val day = CellStyle(numFmt = CellNumFmt.DATE, fmt = "yyyy-mm-dd"); val rp = CellStyle(numFmt = CellNumFmt.CURRENCY, fmt = "\"Rp\"#,##0")
        check("15", 0.15, CellNumFmt.PERCENT, "0.0%", pct); check("15%", 0.15, CellNumFmt.PERCENT, "0.0%", pct); assertNull(s("0.15", pct))
        check("1/2/2027", FormulaEngine.serial(2027, 2, 1), CellNumFmt.DATE, "yyyy-mm-dd", day); check("14:30", 14.5 / 24, CellNumFmt.DATE, "yyyy-mm-dd", day)
        assertNull(s("20000", rp)); assertNull(s("Rp 20.000", rp))
    }

    @Test
    fun formulaBarShowsWhatWasTyped() {
        fun e(t: String, st: CellStyle) = CellEntry.edit(SheetCell(t, st))
        for (t in listOf("25/12/2026", "05/01/2027", "12%", "12.5%", "25/12/2026 14:30")) { val r = s(t)!!; assertEquals(t, e(r.text, r.style)) }
        assertEquals("15000", e("15000", CellStyle(numFmt = CellNumFmt.CURRENCY))); assertEquals("belum", e("belum", CellStyle(numFmt = CellNumFmt.DATE))); assertEquals("=A1", e("=A1", CellStyle(numFmt = CellNumFmt.DATE)))
    }
}
