package cloud.depup.office

import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Modul 09: kontrak aksesibilitas token semantik [C] diuji di KEDUA tema — teks ≥ 4,5:1 (WCAG AA), kontrol & lencana
 * non-teks ≥ 3:1. Gagal di sini = token diubah tanpa memeriksa kontras.
 */
class DesignTokensTest {
    @After fun reset() { C.dark = false }

    private fun lum(c: Int): Double {
        fun ch(v: Int): Double { val x = v / 255.0; return if (x <= 0.03928) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((c shr 16) and 255) + 0.7152 * ch((c shr 8) and 255) + 0.0722 * ch(c and 255)
    }
    private fun ratio(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

    private val text = listOf<Triple<String, () -> Int, () -> Int>>(
        Triple("TEXT/BG", { C.TEXT }, { C.BG }), Triple("TEXT/SURFACE", { C.TEXT }, { C.SURFACE }),
        Triple("TEXT/SURFACE2", { C.TEXT }, { C.SURFACE2 }), Triple("TEXT/SURFACE3", { C.TEXT }, { C.SURFACE3 }),
        Triple("MUTED/BG", { C.MUTED }, { C.BG }), Triple("MUTED/SURFACE", { C.MUTED }, { C.SURFACE }),
        Triple("MUTED/SURFACE2", { C.MUTED }, { C.SURFACE2 }), Triple("MUTED/SURFACE3", { C.MUTED }, { C.SURFACE3 }),
        Triple("ON_PRIMARY/PRIMARY", { C.ON_PRIMARY }, { C.PRIMARY }), Triple("ON_PRIMARY_C/PRIMARY_C", { C.ON_PRIMARY_C }, { C.PRIMARY_C }),
        Triple("ON_INK/INK", { C.ON_INK }, { C.INK }),
        Triple("SUCCESS_T/SUCCESS_C", { C.SUCCESS_T }, { C.SUCCESS_C }), Triple("WARN_T/WARN_C", { C.WARN_T }, { C.WARN_C }),
        Triple("ERROR_T/ERROR_C", { C.ERROR_T }, { C.ERROR_C }),
        Triple("ERROR/SURFACE", { C.ERROR }, { C.SURFACE }), Triple("SUCCESS/SURFACE", { C.SUCCESS }, { C.SURFACE }),
    )
    private val nonText = listOf<Triple<String, () -> Int, () -> Int>>(
        Triple("LINE_STRONG/SURFACE", { C.LINE_STRONG }, { C.SURFACE }), Triple("LINE_STRONG/BG", { C.LINE_STRONG }, { C.BG }),
        Triple("PRIMARY/SURFACE", { C.PRIMARY }, { C.SURFACE }), Triple("PRIMARY/BG", { C.PRIMARY }, { C.BG }),
        Triple("PDF_FG/PDF_BG", { C.PDF_FG }, { C.PDF_BG }), Triple("DOC_FG/DOC_BG", { C.DOC_FG }, { C.DOC_BG }),
        Triple("XLS_FG/XLS_BG", { C.XLS_FG }, { C.XLS_BG }), Triple("IMG_FG/IMG_BG", { C.IMG_FG }, { C.IMG_BG }),
    )

    private fun check(dark: Boolean) {
        C.dark = dark
        val bad = ArrayList<String>()
        for ((n, f, b) in text) ratio(f(), b()).let { if (it < 4.5) bad += "$n %.2f".format(it) }
        for ((n, f, b) in nonText) ratio(f(), b()).let { if (it < 3.0) bad += "$n %.2f".format(it) }
        assertTrue("Kontras gagal (${if (dark) "gelap" else "terang"}): $bad", bad.isEmpty())
    }

    @Test fun lightThemeMeetsWcagAa() = check(false)
    @Test fun darkThemeMeetsWcagAa() = check(true)

    @Test fun spacingScaleIsOnFourGrid() {
        listOf(Space.XXS, Space.XS, Space.SM, Space.MD, Space.LG, Space.XL, Space.XXL).forEach { assertTrue(it % 4 == 0) }
        assertTrue(Space.TOUCH >= 48)
    }
}
