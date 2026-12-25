package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Peta baris/kolom, penulis ulang rujukan rumus, nama fungsi berkas, dan pembaca angka. */
class SheetRefsTest {

    /** Peta dibandingkan dengan daftar biasa yang disisipi/dihapus sungguhan, 400 urutan acak. */
    @Test
    fun lineMapMatchesRealList() {
        val rnd = Random(7)
        repeat(400) {
            var m = LineMap.IDENTITY
            val list = (0 until 60).toMutableList()
            repeat(1 + rnd.nextInt(8)) {
                val n = 1 + rnd.nextInt(6)
                if (rnd.nextBoolean()) { val p = rnd.nextInt(list.size); repeat(n) { list.add(p, -1) }; m = m.insert(p, n) }
                else { val p = rnd.nextInt(maxOf(1, list.size - 8)); repeat(n) { list.removeAt(p) }; m = m.delete(p, n) }
            }
            for (i in list.indices) assertEquals("$m ke-$i", list[i], m.toOld(i))
            for (o in 0 until 60) {
                assertEquals("$m asal $o", list.indexOf(o), m.toNew(o))
                assertEquals("$m ≥$o", list.indexOfFirst { it >= o }.let { if (it < 0) list.size else it }, m.atOrAfter(o))
                assertEquals("$m ≤$o", list.indexOfLast { it in 0..o }, m.atOrBefore(o))
            }
            assertEquals(m, LineMap.decode(m.encode()))
        }
        assertTrue(LineMap.IDENTITY.insert(3, 2).delete(3, 2).identity)          // sisip lalu hapus = semula
        assertEquals(LineMap.IDENTITY, LineMap.decode("rusak"))
    }

    @Test
    fun rangesFollowExcelRules() {
        val m = LineMap.IDENTITY.insert(3, 2)
        assertEquals(listOf(1, 6), m.range(1, 4, 100)!!.toList())                // sisip di tengah: memanjang
        assertEquals(listOf(0, 2), m.range(0, 2, 100)!!.toList())                // sisip tepat sesudah: tetap
        assertEquals(listOf(0, 99), m.range(0, 99, 100)!!.toList())              // kolom utuh tetap utuh
        assertNull(LineMap.IDENTITY.delete(2, 3).range(2, 4, 100))
        assertEquals(listOf(2, 3), LineMap.IDENTITY.delete(2, 3).range(3, 6, 100)!!.toList())
    }

    @Test
    fun rewriterUnderstandsFullExcelSyntax() {
        fun ins(f: String, sheet: String? = "Data", home: Boolean = true) = FormulaRefs.structural(f, true, 1, 2, sheet, home)
        assertEquals("=Lain!A5+A7", ins("=Lain!A5+A5"))                          // lembar lain tidak ikut (dulu ikut bergeser)
        assertEquals("='Data'!A7", ins("='Data'!A5", "Data", false))
        assertEquals("=DATA!\$A\$7+B5", ins("=DATA!\$A\$5+B5", "data", false))
        assertEquals("=SUM(A:A)+SUM(4:7)", ins("=SUM(A:A)+SUM(2:5)"))
        assertEquals("=[1]Data!A5+'[Buku.xlsx]Data'!A5", ins("=[1]Data!A5+'[Buku.xlsx]Data'!A5"))
        assertEquals("=Stok[Masuk]+Stok[[#This Row],[A5]]+A7", ins("=Stok[Masuk]+Stok[[#This Row],[A5]]+A5"))
        assertEquals("=LOG10(A7)&\"A5\"&Q1_total&TAX.A5+{1,2;3}", ins("=LOG10(A5)&\"A5\"&Q1_total&TAX.A5+{1,2;3}"))
        assertEquals("=Jan:Mar!A5", ins("=Jan:Mar!A5"))
        assertEquals("=SUM(#REF!,'It''s'!#REF!)", ins("=SUM(#REF!,'It''s'!#REF!)"))
        assertEquals("=A1048574", FormulaRefs.structural("=A1048576", true, 0, -2))
        assertEquals("=SUM(\$D:\$F)", FormulaRefs.structural("=SUM(\$C:\$E)", false, 0, 1))
        // salin: rujukan relatif lembar lain ikut bergeser, baris/kolom utuh hanya pada sumbunya
        assertEquals("=Lain!B3+SUM(B:B)+3:3", FormulaRefs.shift("=Lain!A2+SUM(A:A)+2:2", 1, 1))
        assertEquals("=Lain!#REF!", FormulaRefs.shift("=Lain!A1", -1, 0))
    }

    @Test
    fun renameAndDeleteSheet() {
        assertEquals("='Data 2024'!A1+'Data 2024'!Total+B1", FormulaRefs.renamed("=Data!A1+data!Total+B1", "Data", "Data 2024"))
        assertEquals("=Baru!A1", FormulaRefs.renamed("='Lama''s'!A1", "Lama's", "Baru"))
        assertEquals("=SUM(#REF!)+Lain!A1", FormulaRefs.renamed("=SUM(Data!A1:B2)+Lain!A1", "Data", null))
        assertEquals("=\"Data!A1\"&Datang!A1", FormulaRefs.renamed("=\"Data!A1\"&Datang!A1", "Data", "X"))
        assertEquals("'Jan 1:Mar'!", FormulaRefs.prefix("Jan 1", "Mar"))
        assertEquals("'A1'!", FormulaRefs.prefix("A1")); assertEquals("'2024'!", FormulaRefs.prefix("2024")); assertEquals("Größe!", FormulaRefs.prefix("Größe"))
    }

    @Test
    fun newFunctionNamesRoundTrip() {
        val file = "_xlfn.XLOOKUP(A1,B:B,_xlfn._xlws.FILTER(C:C,D:D>0))&_xlfn.CONCAT(\"_xlfn.X\",A1)"
        val shown = "XLOOKUP(A1,B:B,FILTER(C:C,D:D>0))&CONCAT(\"_xlfn.X\",A1)"
        assertEquals(shown, FxNames.toShow(file)); assertEquals(file, FxNames.toFile(shown))
        assertEquals("AVERAGE(A1:B2)", FxNames.toFile("avg(a1:b2)"))
        assertEquals("IF(A1>1,\"a;b\",TRUE)", FxNames.toFile("if(a1>1;\"a;b\";true)"))
        assertEquals("_xlfn.BARU(A1)", FxNames.toShow("_xlfn.BARU(A1)"))          // tak dikenal: dibiarkan supaya bisa ditulis balik
    }

    @Test
    fun syntaxGuardsAgainstRepairPrompt() {
        for (ok in listOf("SUM(A1:A3)", "-A1%+2^-3", "IF(A1>=1,,\"\"\"x\"\"\")", "'It''s'!A1:B2", "{1,2;3,4}*2", "Stok[[#This Row],[A]]", "[1]Data!A1", "A1:INDEX(B:B,3)",
            "SUM((A1:A2,B3))", "A1:B2 B1:C3", "1.5E-3", "#REF!+1", "PI()", "A1#", "@A1", "Jan:Mar!A1", "1/3", "nama_saya", "A1<>B1", "TRUE")) assertTrue(ok, FxSyntax.valid(ok))
        for (no in listOf("", "SUM(A1:A3", "A1+*2", "A1+", "\"buka", "(1,2", "1.2.3", "5A", ")", "A1)", "SUM(,", "== Judul ==", "'x'A1", "12abc")) assertFalse(no, FxSyntax.valid(no))
    }

    @Test
    fun numbersAreReadOneWay() {
        fun p(s: String) = SheetNumber.parse(s)
        val yes = mapOf("3.14159" to 3.14159, "0.075" to 0.075, "0,075" to 0.075, "1.2340" to 1.234, "1.500" to 1500.0, "1,500" to 1500.0, "12,5" to 12.5, "3,14159" to 3.14159,
            "1234.567" to 1234.567, "1.234.567,89" to 1234567.89, "1,234,567.89" to 1234567.89, "1 000 000" to 1e6, "Rp 15.000" to 15000.0, "Rp. 15.000,-" to 15000.0, "-Rp5.000" to -5000.0,
            "Rp -5.000" to -5000.0, "\$1,234.5" to 1234.5, "€ 2,50" to 2.5, "15.000 Rp" to 15000.0, "-5" to -5.0, "+7" to 7.0, ".5" to 0.5, ",5" to 0.5, "12." to 12.0, "0" to 0.0,
            "1.23456789012345E+20" to 1.23456789012345E20, "1E-30" to 1e-30, "0.00000001" to 1e-8, "999999999999999" to 999999999999999.0)
        for ((k, v) in yes) assertEquals(k, v, p(k))
        // dulu tersimpan sebagai angka yang salah
        for (t in listOf("12.05.2024", "192.168.1.1", "0812345", "081.234.567", "3273012345678901", "2024 2025", "1.2.3", "5-3", "12E5", "INV-001", "1.234,567,8", "1.23,45", "", " ", "-", "Rp", "1/2", "12:30", "00", "5%"))
            assertNull(t, p(t))
    }

    @Test
    fun fileNumbersSurviveTheCell() {
        val r = Random(3)
        val list = arrayListOf("1.234", "-1.234", "0.125", "1234.567", "12.345", "1E-8", "4.0000000000000001E-2", "1.2345678901234567E+20", "9007199254740993", "123456789012345678", "0", "-0.5", "1e300", "45601", "0.1")
        repeat(4000) { list.add(java.lang.Double.toString(Double.fromBits(r.nextLong()).takeIf { it.isFinite() } ?: 1.0)); list.add((r.nextInt(2_000_000) / 1000.0).toString()); list.add((r.nextInt(100_000) / 100.0).toString()) }
        for (v in list) assertEquals("$v → ${SheetNumber.text(v)}", v.toDouble(), SheetNumber.parse(SheetNumber.text(v)))
        assertEquals("0.125", SheetNumber.text("0.125")); assertEquals("15000", SheetNumber.text("15000.0"))
        for (v in list) assertEquals(v.toDouble(), SheetNumber.file(v.toDouble()).toDouble(), 0.0)
        assertEquals("1.0E-8", SheetNumber.file(1e-8))                              // dulu tersimpan 0
    }
}
