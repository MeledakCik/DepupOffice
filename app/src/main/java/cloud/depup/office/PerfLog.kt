package cloud.depup.office

import android.content.Context
import java.io.File

/**
 * Log benchmark perangkat (Modul 16 Performance Testing). Aktif hanya saat "Pantau kelancaran" menyala.
 *
 * Tiap layar yang ditinggalkan menulis SATU baris CSV: kondisi uji (versi app, commit, refresh rate, daya/termal,
 * baterai) + hasil (jumlah frame, p50/p95/p99 durasi frame, % frame telat, latensi input p50/p95, puncak memori).
 * Startup (proses → frame pertama Beranda) dicatat terpisah, dingin vs hangat. Tidak ada isi dokumen / nama berkas.
 * Bandingkan dua log dengan tools/perf/compare.py (median, p95, regresi %).
 */
object PerfLog {
    const val HEADER = "waktu,versi,commit,skenario,layar,hz,sampel,p50_ms,p95_ms,p99_ms,telat_pct,input_p50_ms,input_p95_ms,heap_puncak_mb,native_puncak_mb,daya,termal,baterai_pct,durasi_s"

    class Summary(val n: Int, val p50: Float, val p95: Float, val p99: Float)

    /** Persentil dengan aturan nearest-rank (sama dengan tools/perf/compare.py). [v] boleh tidak terurut; disalin. */
    fun summarize(v: FloatArray, n: Int): Summary? {
        if (n <= 0) return null
        val s = v.copyOf(n); s.sort()
        fun pct(p: Double) = s[(Math.ceil(p * n).toInt() - 1).coerceIn(0, n - 1)]
        return Summary(n, pct(0.50), pct(0.95), pct(0.99))
    }

    /** Regresi (%) = (baru − baseline) / baseline × 100 — positif = lebih lambat. */
    fun regressionPct(baseline: Double, now: Double): Double = if (baseline <= 0.0) 0.0 else (now - baseline) / baseline * 100.0

    fun file(ctx: Context) = File(File(ctx.filesDir, "perf").apply { mkdirs() }, "perf-log.csv")

    /** Tambah satu baris (di penulis serial; tidak pernah di thread UI). Log dibatasi ± 2.000 baris terakhir. */
    fun append(ctx: Context, cols: List<Any?>) {
        val app = ctx.applicationContext
        val line = cols.joinToString(",") { c ->
            when (c) {
                null -> ""
                is Float -> String.format(java.util.Locale.ROOT, "%.2f", c)
                is Double -> String.format(java.util.Locale.ROOT, "%.2f", c)
                else -> c.toString().replace(',', ' ').replace('\n', ' ')
            }
        }
        Perf.writer.execute {
            try {
                val f = file(app)
                if (!f.exists() || f.length() == 0L) f.writeText(HEADER + "\n")
                f.appendText(line + "\n")
                if (f.length() > 400_000L) {
                    val keep = f.readLines().let { listOf(HEADER) + it.drop(1).takeLast(2000) }
                    val tmp = File(f.parentFile, f.name + Durable.PART)
                    tmp.writeText(keep.joinToString("\n", postfix = "\n"))
                    Durable.commit(tmp, f)
                }
            } catch (_: Throwable) {}
        }
    }

    fun clear(ctx: Context) { val app = ctx.applicationContext; Perf.writer.execute { try { file(app).delete() } catch (_: Throwable) {} } }

    /** Kolom kondisi yang sama untuk semua baris. */
    fun conditions(ctx: Context): Triple<String, Int, Int> {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
        val batt = try { bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1 } catch (_: Throwable) { -1 }
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val thermal = try { if (android.os.Build.VERSION.SDK_INT >= 29) pm?.currentThermalStatus ?: -1 else -1 } catch (_: Throwable) { -1 }
        return Triple(Power.label(), thermal, batt)
    }

    fun now(): String = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())

    // ------------------------------------------------------------------ membuka dokumen Office

    /**
     * Satu baris `buka_<jenis>`: mulai mengurai → isi siap tampil (sudah ditata), dan untuk Word satu baris
     * `tata_letak_docx`: lama pemenggalan halaman di WebView. Kolom layar memuat jumlah halaman (mis.
     * "ViewerActivity:500hal") agar dokumen beda ukuran tidak dibandingkan satu sama lain. Tanpa nama/isi berkas.
     */
    fun officeOpen(a: android.app.Activity, kind: String, totalMs: Long, layoutMs: Long, pages: Int) {
        if (!FrameStats.on || totalMs < 0) return
        val hz = try { (if (android.os.Build.VERSION.SDK_INT >= 30) a.display else @Suppress("DEPRECATION") a.windowManager.defaultDisplay)?.refreshRate ?: 60f } catch (_: Throwable) { 60f }
        val layar = if (pages > 0) "ViewerActivity:${pages}hal" else "ViewerActivity"
        val (daya, termal, batt) = conditions(a)
        append(a, listOf(now(), BuildConfig.VERSION_NAME, BuildConfig.GIT_SHA, "buka_$kind", layar, hz.toInt(),
            1, totalMs.toFloat(), totalMs.toFloat(), totalMs.toFloat(), null, null, null, null, null, daya, termal, batt, null))
        if (layoutMs >= 0) append(a, listOf(now(), BuildConfig.VERSION_NAME, BuildConfig.GIT_SHA, "tata_letak_$kind", layar, hz.toInt(),
            1, layoutMs.toFloat(), layoutMs.toFloat(), layoutMs.toFloat(), null, null, null, null, null, daya, termal, batt, null))
    }

    // ------------------------------------------------------------------ startup

    /** Pasang pengamat frame pertama Beranda (sekali). Murah: satu OnDrawListener yang langsung dilepas. */
    fun watchFirstFrame(a: android.app.Activity) {
        if (!FrameStats.on) { startupLogged = true; return }   // dinyalakan belakangan ≠ startup dingin
        val createdAt = android.os.SystemClock.uptimeMillis()
        val decor = a.window?.decorView ?: return
        val vto = decor.viewTreeObserver
        val l = object : android.view.ViewTreeObserver.OnDrawListener {
            var done = false
            override fun onDraw() {
                if (done) return
                done = true
                val hz = try { (if (android.os.Build.VERSION.SDK_INT >= 30) a.display else @Suppress("DEPRECATION") a.windowManager.defaultDisplay)?.refreshRate ?: 60f } catch (_: Throwable) { 60f }
                // frame pertama sedang digambar: catat setelah selesai (post), lalu lepaskan pengamat
                decor.post {
                    if (startupLogged) warmFrame(a, createdAt, hz) else startupFrame(a, hz)
                    try { decor.viewTreeObserver.removeOnDrawListener(this) } catch (_: Throwable) {}
                }
            }
        }
        try { vto.addOnDrawListener(l) } catch (_: Throwable) {}
    }

    @Volatile private var startupLogged = false

    /** Dipanggil saat frame pertama Beranda tergambar. Dingin = frame pertama di proses ini. */
    fun startupFrame(ctx: Context, hz: Float) {
        if (!FrameStats.on || android.os.Build.VERSION.SDK_INT < 24) return
        val cold = !startupLogged
        startupLogged = true
        val ms = android.os.SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis()
        if (!cold) return   // hangat diukur dari onCreate → frame (lihat [warmFrame])
        val (daya, termal, batt) = conditions(ctx)
        append(ctx, listOf(now(), BuildConfig.VERSION_NAME, BuildConfig.GIT_SHA, "startup_dingin", "MainActivity", hz.toInt(),
            1, ms.toFloat(), ms.toFloat(), ms.toFloat(), null, null, null, null, null, daya, termal, batt, null))
    }

    /** Startup hangat: activity dibuat ulang di proses yang sudah hidup → frame pertama. */
    fun warmFrame(ctx: Context, createdAt: Long, hz: Float) {
        if (!FrameStats.on || !startupLogged) { startupLogged = true; return }
        val ms = android.os.SystemClock.uptimeMillis() - createdAt
        val (daya, termal, batt) = conditions(ctx)
        append(ctx, listOf(now(), BuildConfig.VERSION_NAME, BuildConfig.GIT_SHA, "startup_hangat", "MainActivity", hz.toInt(),
            1, ms.toFloat(), ms.toFloat(), ms.toFloat(), null, null, null, null, null, daya, termal, batt, null))
    }
}
