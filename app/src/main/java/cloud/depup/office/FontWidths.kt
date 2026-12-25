package cloud.depup.office

/**
 * Lebar huruf Carlito (metriknya sama dengan Calibri) tanpa Android: untuk menata grafik & bentuk di pratinjau HTML dan
 * di uji JVM. Keluarga lain diperkirakan dari sana; huruf di luar ASCII memakai lebar rata-rata.
 */
internal object FontWidths : TextMeter {
    private const val PLAIN = "463,667,821,1020,1038,1464,1397,452,621,621,1020,1020,511,627,517,791,1038,1038,1038,1038,1038,1038,1038,1038,1038,1038,548,548,1020,1020,1020,949,1831,1185,1114,1092,1260,1000,941,1292,1276,516,653,1064,861,1751,1322,1356,1058,1378,1112,941,998,1314,1162,1822,1063,998,959,628,791,628,1020,1020,596,981,1076,866,1076,1019,625,964,1076,470,490,931,470,1636,1076,1080,1076,1076,714,801,686,1076,925,1464,887,927,809,644,943,644,1020"
    private const val HEAVY = "463,667,898,1020,1038,1493,1443,478,638,638,1020,1020,528,627,547,880,1038,1038,1038,1038,1038,1038,1038,1038,1038,1038,565,565,1020,1020,1020,949,1840,1241,1148,1084,1291,999,940,1305,1292,546,678,1120,866,1790,1349,1385,1090,1405,1153,968,1014,1337,1211,1856,1128,1064,979,665,880,665,1020,1020,615,1011,1099,857,1099,1031,648,971,1099,503,523,983,503,1666,1099,1101,1099,1099,728,817,710,1099,969,1526,941,970,814,704,973,704,1020"
    private fun table(s: String) = s.split(',').let { v -> IntArray(v.size) { v[it].toInt() } }
    private val plain by lazy { table(PLAIN) }
    private val heavy by lazy { table(HEAVY) }

    override fun width(s: String, size: Double, bold: Boolean, italic: Boolean, font: String): Double {
        val t = if (bold) heavy else plain; var n = 0L
        for (c in s) n += if (c.code in 32..126) t[c.code - 32] else if (c.code >= 0x2E80) 2048 else 1060
        val k = when (OxUtil.metricFont(font)) { "DpMetricA" -> 1.0; "DpMetricMono" -> return s.length * 0.6 * size; "DpMetricSans" -> 1.1; "DpMetricB" -> 1.06; else -> 0.98 }
        return n * size * k / 2048
    }
}
