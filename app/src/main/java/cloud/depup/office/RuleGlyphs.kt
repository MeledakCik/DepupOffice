package cloud.depup.office

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Ikon format bersyarat, digambar sendiri sebagai vektor ([Scene]) di kotak 16 × 16. Dipakai bersama oleh kisi, pratinjau
 * (SVG), dan cetakan, jadi ikonnya sama di mana-mana. Murni (tanpa Android).
 */
internal object RuleGlyphs {
    // urutan warna: 0 merah, 1 kuning, 2 hijau, 3 abu-abu, 4 hitam, 5 merah muda, 6 biru
    private const val RED = 0; private const val YELLOW = 1; private const val GREEN = 2; private const val GRAY = 3; private const val BLACK = 4; private const val PINK = 5; private const val BLUE = 6
    private val INK = intArrayOf(0xFFE0483E.toInt(), 0xFFF2B01E.toInt(), 0xFF2E9E5B.toInt(), 0xFF7D8590.toInt(), 0xFF3A3F46.toInt(), 0xFFF3A49E.toInt(), 0xFF3B74C4.toInt())
    private val NAMES = listOf("merah", "kuning", "hijau", "abu-abu", "hitam", "merah muda", "biru")
    private const val PALE = 0xFFD5DAE1.toInt(); private const val WHITE = 0xFFFFFFFF.toInt()

    // nomor ikon = bentuk × 10 + warna (bentuk bertingkat: + tingkatnya)
    private const val UP = 10; private const val UP_RIGHT = 20; private const val RIGHT = 30; private const val DOWN_RIGHT = 40; private const val DOWN = 50
    private const val FLAG = 60; private const val DISC = 70; private const val LAMP = 80; private const val DIAMOND = 90; private const val WARN = 100
    private const val CHECK_IN = 110; private const val MARK_IN = 120; private const val CROSS_IN = 130; private const val CHECK = 140; private const val MARK = 150; private const val CROSS = 160
    private const val STAR = 170; private const val RISE = 180; private const val DASH = 190; private const val FALL = 200
    private const val SIGNAL = 210; private const val PIE = 220; private const val BOXES = 230

    class Set(val name: String, val label: String, val glyphs: IntArray) { val size get() = glyphs.size; /** Hanya ada di Excel 2010 ke atas. */ val later get() = name in LATER }
    private val LATER = setOf("3Stars", "3Triangles", "5Boxes")

    /** Semua set, dari ikon nilai terendah ke tertinggi. */
    val sets: List<Set> = listOf(
        Set("3Arrows", "3 panah", intArrayOf(DOWN + RED, RIGHT + YELLOW, UP + GREEN)),
        Set("3ArrowsGray", "3 panah abu-abu", intArrayOf(DOWN + GRAY, RIGHT + GRAY, UP + GRAY)),
        Set("3Triangles", "3 segitiga", intArrayOf(FALL + RED, DASH + YELLOW, RISE + GREEN)),
        Set("4Arrows", "4 panah", intArrayOf(DOWN + RED, DOWN_RIGHT + YELLOW, UP_RIGHT + YELLOW, UP + GREEN)),
        Set("4ArrowsGray", "4 panah abu-abu", intArrayOf(DOWN + GRAY, DOWN_RIGHT + GRAY, UP_RIGHT + GRAY, UP + GRAY)),
        Set("5Arrows", "5 panah", intArrayOf(DOWN + RED, DOWN_RIGHT + YELLOW, RIGHT + YELLOW, UP_RIGHT + YELLOW, UP + GREEN)),
        Set("5ArrowsGray", "5 panah abu-abu", intArrayOf(DOWN + GRAY, DOWN_RIGHT + GRAY, RIGHT + GRAY, UP_RIGHT + GRAY, UP + GRAY)),
        Set("3TrafficLights1", "3 lampu", intArrayOf(DISC + RED, DISC + YELLOW, DISC + GREEN)),
        Set("3TrafficLights2", "3 lampu berbingkai", intArrayOf(LAMP + RED, LAMP + YELLOW, LAMP + GREEN)),
        Set("3Signs", "3 rambu", intArrayOf(DIAMOND + RED, WARN + YELLOW, DISC + GREEN)),
        Set("4TrafficLights", "4 lampu", intArrayOf(DISC + BLACK, DISC + RED, DISC + YELLOW, DISC + GREEN)),
        Set("4RedToBlack", "Merah ke hitam", intArrayOf(DISC + BLACK, DISC + GRAY, DISC + PINK, DISC + RED)),
        Set("3Symbols", "3 tanda dalam lingkaran", intArrayOf(CROSS_IN + RED, MARK_IN + YELLOW, CHECK_IN + GREEN)),
        Set("3Symbols2", "3 tanda", intArrayOf(CROSS + RED, MARK + YELLOW, CHECK + GREEN)),
        Set("3Flags", "3 bendera", intArrayOf(FLAG + RED, FLAG + YELLOW, FLAG + GREEN)),
        Set("3Stars", "3 bintang", intArrayOf(STAR, STAR + 1, STAR + 2)),
        Set("4Rating", "4 batang", intArrayOf(SIGNAL + 1, SIGNAL + 2, SIGNAL + 3, SIGNAL + 4)),
        Set("5Rating", "5 batang", intArrayOf(SIGNAL, SIGNAL + 1, SIGNAL + 2, SIGNAL + 3, SIGNAL + 4)),
        Set("5Quarters", "5 perempat lingkaran", intArrayOf(PIE, PIE + 1, PIE + 2, PIE + 3, PIE + 4)),
        Set("5Boxes", "5 kotak", intArrayOf(BOXES, BOXES + 1, BOXES + 2, BOXES + 3, BOXES + 4)))
    private val byName = sets.associateBy { it.name }
    fun of(name: String): Set? = byName[name]
    fun label(name: String, own: Boolean = false): String = if (own) "Ikon pilihan sendiri" else "Ikon: " + (byName[name]?.label ?: name)

    /** Nama ikon untuk pembaca layar. */
    fun say(g: Int): String {
        val k = g % 10; val c = NAMES.getOrElse(k) { "" }
        return when (g - k) {
            UP -> "panah naik $c"; UP_RIGHT -> "panah serong naik $c"; RIGHT -> "panah datar $c"; DOWN_RIGHT -> "panah serong turun $c"; DOWN -> "panah turun $c"
            FLAG -> "bendera $c"; DISC, LAMP -> "lampu $c"; DIAMOND -> "belah ketupat $c"; WARN -> "segitiga $c"
            CHECK_IN, CHECK -> "tanda centang $c"; MARK_IN, MARK -> "tanda seru $c"; CROSS_IN, CROSS -> "tanda silang $c"
            STAR -> listOf("bintang kosong", "bintang setengah", "bintang penuh").getOrElse(k) { "bintang" }
            RISE -> "segitiga naik $c"; DASH -> "garis datar $c"; FALL -> "segitiga turun $c"
            SIGNAL -> "$k dari 4 batang"; PIE -> "$k dari 4 bagian lingkaran"; BOXES -> "$k dari 4 kotak"
            else -> "ikon"
        }
    }

    private val made = HashMap<Int, Scene>()
    /** Gambar ikon [g]; hasilnya dipakai ulang. */
    @Synchronized fun scene(g: Int): Scene = made.getOrPut(g) { Scene(16.0, 16.0).also { draw(it, g - g % 10, g % 10) } }

    private fun solid(c: Int) = Ink(c)
    /** Bidang bersudut lunak: tepinya digaris dengan warnanya sendiri. */
    private fun Scene.soft(p: Outline, c: Int, w: Double = 1.0) = area(p, solid(c), Pen(c, w, round = true))
    private fun Scene.stroke(c: Int, w: Double, vararg v: Double) { val o = Outline().move(v[0], v[1]); for (i in 2 until v.size step 2) o.line(v[i], v[i + 1]); area(o, null, Pen(c, w, round = true)) }
    private fun Scene.disc(c: Int, r: Double = 6.9) = area(Outline().oval(8 - r, 8 - r, 8 + r, 8 + r), solid(c))

    private fun draw(s: Scene, shape: Int, k: Int) {
        val c = INK.getOrElse(k) { INK[GRAY] }
        when (shape) {
            UP, UP_RIGHT, RIGHT, DOWN_RIGHT, DOWN -> {
                val a = when (shape) { UP -> 0.0; UP_RIGHT -> 45.0; RIGHT -> 90.0; DOWN_RIGHT -> 135.0; else -> 180.0 } * PI / 180
                val v = doubleArrayOf(8.0, 1.9, 13.2, 7.6, 10.2, 7.6, 10.2, 13.9, 5.8, 13.9, 5.8, 7.6, 2.8, 7.6)
                val o = Outline()
                for (i in v.indices step 2) { val x = v[i] - 8; val y = v[i + 1] - 8; val q = 8 + x * cos(a) - y * sin(a); val w = 8 + x * sin(a) + y * cos(a); if (i == 0) o.move(q, w) else o.line(q, w) }
                s.soft(o.close(), c)
            }
            FLAG -> { s.stroke(INK[GRAY], 1.4, 3.6, 1.6, 3.6, 14.6); s.soft(Outline().move(5.0, 2.2).line(13.6, 5.6).line(5.0, 9.0).close(), c) }
            DISC -> s.disc(c)
            LAMP -> { s.area(Outline().round(0.9, 0.9, 15.1, 15.1, 3.4), solid(INK[BLACK])); s.disc(c, 4.9) }
            DIAMOND -> s.soft(Outline().move(8.0, 1.5).line(14.5, 8.0).line(8.0, 14.5).line(1.5, 8.0).close(), c)
            WARN -> { s.soft(Outline().move(8.0, 1.9).line(14.6, 13.7).line(1.4, 13.7).close(), c) }
            CHECK_IN -> { s.disc(c); s.stroke(WHITE, 1.8, 4.7, 8.3, 7.0, 10.6, 11.4, 5.7) }
            MARK_IN -> { s.disc(c); s.stroke(WHITE, 1.9, 8.0, 4.2, 8.0, 8.6); s.area(Outline().oval(6.95, 10.4, 9.05, 12.5), solid(WHITE)) }
            CROSS_IN -> { s.disc(c); s.stroke(WHITE, 1.8, 5.4, 5.4, 10.6, 10.6); s.stroke(WHITE, 1.8, 10.6, 5.4, 5.4, 10.6) }
            CHECK -> s.stroke(c, 2.6, 2.6, 8.6, 6.4, 12.3, 13.4, 4.2)
            MARK -> { s.stroke(c, 2.8, 8.0, 2.4, 8.0, 9.0); s.area(Outline().oval(6.4, 11.4, 9.6, 14.6), solid(c)) }
            CROSS -> { s.stroke(c, 2.6, 3.4, 3.4, 12.6, 12.6); s.stroke(c, 2.6, 12.6, 3.4, 3.4, 12.6) }
            STAR -> {
                fun star(from: Int, to: Int): Outline { val o = Outline(); for (i in from..to) { val r = if (i % 2 == 0) 6.9 else 3.0; val a = (-90 + i * 36) * PI / 180; val x = 8 + r * cos(a); val y = 8.5 + r * sin(a); if (i == from) o.move(x, y) else o.line(x, y) }; return o.close() }
                if (k < 2) s.soft(star(0, 9), PALE, 0.8)
                if (k > 0) s.soft(if (k == 2) star(0, 9) else star(5, 10), INK[YELLOW], 0.8)
            }
            RISE -> s.soft(Outline().move(8.0, 3.4).line(14.2, 12.6).line(1.8, 12.6).close(), c)
            FALL -> s.soft(Outline().move(8.0, 12.6).line(14.2, 3.4).line(1.8, 3.4).close(), c)
            DASH -> s.area(Outline().round(1.6, 6.2, 14.4, 9.8, 1.2), solid(c))
            SIGNAL -> for (i in 0..3) { val h = 4.0 + i * 3.1; s.area(Outline().round(1.2 + i * 3.6, 14.6 - h, 4.0 + i * 3.6, 14.6, 0.9), solid(if (i < k) INK[BLUE] else PALE)) }
            PIE -> {
                s.disc(PALE)
                if (k == 4) s.disc(INK[BLACK]) else if (k > 0) s.area(Outline().move(8.0, 8.0).arc(8.0, 8.0, 6.9, 6.9, -90.0, 90.0 * k, true).close(), solid(INK[BLACK]))
            }
            BOXES -> for (i in 0..3) { val x = if (i % 2 == 0) 1.4 else 8.6; val y = if (i < 2) 8.6 else 1.4; s.area(Outline().round(x, y, x + 6.0, y + 6.0, 1.2), solid(if (i < k) INK[BLUE] else PALE)) }
        }
    }
}
