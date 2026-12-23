package cloud.depup.office

import org.junit.Assert.*
import org.junit.Test

class TableFitTest {
    /** Lembar persetujuan praktikum: kolom "No." sempit + kolom terakhir yang dulu terpotong. */
    @Test fun kolomSempitTidakMembuatTabelMelebihiAreaTulis() {
        val scale = 377f / 11906f                       // lebar kertas di HP 393dp, skala 1
        val avail = (9026 * scale).toInt()
        val c = TableFit.columns(listOf(562, 2246, 3930, 2288), 4, scale, avail)
        assertEquals(4, c.size)
        assertTrue("jumlah ${c.sum()} > $avail", c.sum() <= avail)
        assertTrue("kolom terakhir utuh", c[3] >= (2288 * scale).toInt() - 1)
    }

    @Test fun tabelLebihLebarDariKertasDiperkecilSebanding() {
        val c = TableFit.columns(listOf(4000, 8000, 4000), 3, 0.1f, 800)
        assertEquals(800, c.sum()); assertEquals(200, c[0]); assertEquals(400, c[1])
    }

    @Test fun tabelKecilTetapUkuranAslinya() = assertEquals(listOf(100, 200), TableFit.columns(listOf(1000, 2000), 2, 0.1f, 900))

    @Test fun kisiKosongDibagiRata() {
        assertEquals(listOf(100, 100, 100), TableFit.columns(emptyList(), 3, 0.1f, 300))
        assertEquals(listOf(100, 100, 100), TableFit.columns(listOf(0, 0, 0), 3, 0.1f, 300))
    }

    @Test fun kisiKurangKolomTetapMuat() {
        val c = TableFit.columns(listOf(3000, 3000), 4, 0.1f, 900)
        assertEquals(4, c.size); assertTrue(c.sum() <= 900); assertTrue(c.all { it > 0 })
    }

    @Test fun banyakKolomTidakPernahNolAtauMelebihi() {
        val c = TableFit.columns(List(60) { if (it % 7 == 0) 5 else 900 }, 60, 0.03f, 280)
        assertEquals(60, c.size); assertTrue(c.all { it >= 1 }); assertTrue("${c.sum()}", c.sum() <= 280)
    }
}
