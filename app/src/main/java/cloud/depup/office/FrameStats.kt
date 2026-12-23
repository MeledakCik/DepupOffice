package cloud.depup.office

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.FrameMetrics
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Pengukuran & kebersihan rendering (Modul 03 Rendering Performance).
 *
 * 1. [FrameStats] "Pantau kelancaran" (Setelan): mengukur SETIAP frame dari FrameMetrics sistem — bukan FPS rata-rata —
 *    lalu menampilkan pil kecil: refresh rate, p95 durasi frame, dan persentase frame yang melewati deadline
 *    (target awal modul: < 1 % pada skenario normal). Dihitung di thread latar; pil diperbarui sekali per detik.
 *    Modul 04: juga latensi INPUT → frame — dari waktu sentuhan (MotionEvent) sampai frame berikutnya selesai dirender
 *    (perkiraan dari sisi aplikasi; belum termasuk presentasi layar) — p95, target awal ≤ 100 ms.
 * 2. Overdraw: bila isi layar sudah menutup seluruh jendela dengan latar pekat, latar JENDELA (yang tertutup penuh)
 *    tidak digambar lagi — satu lapisan layar penuh lebih sedikit tiap frame. Dipulihkan otomatis bila isi layar diganti.
 */
object FrameStats : Application.ActivityLifecycleCallbacks {
    private const val PREF = "perf"
    private const val KEY = "frame_hud"
    @Volatile var on = false; private set

    private const val N = 600                         // ± 5–10 detik terakhir
    private val dur = FloatArray(N)                    // ms
    private val missed = BooleanArray(N)
    private var count = 0; private var idx = 0
    private var hz = 60f
    private val sorted = FloatArray(N)
    private val lat = FloatArray(N)                    // ms input → frame selesai
    private var latCount = 0; private var latIdx = 0
    @Volatile private var pendingInput = 0L            // nanoTime sentuhan yang belum terlihat di frame
    private var origCb: Window.Callback? = null

    private val worker by lazy { HandlerThread("depup-frame").apply { start() }.let { Handler(it.looper) } }
    private val main = Handler(Looper.getMainLooper())
    private var listener: Any? = null                 // Window.OnFrameMetricsAvailableListener (API 24+)
    private var hud: TextView? = null
    private var host: Activity? = null
    private var attachedAt = 0L
    @Volatile private var heapPeak = 0L
    @Volatile private var nativePeak = 0L

    fun init(app: Application) {
        on = app.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY, false)
        app.registerActivityLifecycleCallbacks(this)
    }

    fun set(a: Activity, v: Boolean) {
        a.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY, v).apply()
        on = v
        if (v) attach(a) else detach(a)
    }

    override fun onActivityResumed(a: Activity) {
        trimWindowBackground(a)
        if (on) attach(a)
    }
    override fun onActivityPaused(a: Activity) { if (host === a) detach(a) }
    override fun onActivityCreated(a: Activity, b: Bundle?) {}
    override fun onActivityStarted(a: Activity) {}
    override fun onActivityStopped(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
    override fun onActivityDestroyed(a: Activity) { if (host === a) detach(a) }

    // ------------------------------------------------------------------ pengukuran

    private fun attach(a: Activity) {
        if (Build.VERSION.SDK_INT < 24 || host === a) return
        detach(host ?: a)
        host = a
        synchronized(this) { count = 0; idx = 0; latCount = 0; latIdx = 0 }
        attachedAt = android.os.SystemClock.uptimeMillis(); heapPeak = 0L; nativePeak = 0L
        pendingInput = 0L
        // sentuhan dicatat lewat pembungkus Window.Callback (semua metode lain diteruskan apa adanya)
        val cb = a.window.callback
        if (cb != null && cb !is InputClock) { origCb = cb; a.window.callback = InputClock(cb) }
        hz = try {
            (if (Build.VERSION.SDK_INT >= 30) a.display else @Suppress("DEPRECATION") a.windowManager.defaultDisplay)?.refreshRate ?: 60f
        } catch (_: Throwable) { 60f }
        val l = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
            val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
            val deadline = if (Build.VERSION.SDK_INT >= 31) m.getMetric(FrameMetrics.DEADLINE) else (1e9f / hz).toLong()
            val inT = pendingInput
            val lt = if (inT != 0L && Build.VERSION.SDK_INT >= 26) {
                val vs = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
                if (vs >= inT - 2_000_000L) { pendingInput = 0L; (vs + total - inT) / 1e6f } else -1f
            } else -1f
            synchronized(this) {
                dur[idx] = total / 1e6f; missed[idx] = total > deadline
                idx = (idx + 1) % N; if (count < N) count++
                if (lt in 0f..2000f) { lat[latIdx] = lt; latIdx = (latIdx + 1) % N; if (latCount < N) latCount++ }
            }
        }
        listener = l
        try { a.window.addOnFrameMetricsAvailableListener(l, worker) } catch (_: Throwable) { listener = null; host = null; return }
        val tv = TextView(a).apply {
            textSize = 11f
            setTextColor(0xFFFFFFFF.toInt())
            typeface = android.graphics.Typeface.MONOSPACE
            background = G2Drawable().apply { cornerRadius = a.dp(10).toFloat(); setColor(0xB3000000.toInt()) }
            setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(4))
            contentDescription = "Pantau kelancaran. Ketuk untuk penjelasan"
            setOnClickListener { explain(a) }
            elevation = a.dp(12).toFloat()
        }
        val decor = a.window.decorView as? ViewGroup ?: return
        decor.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = a.dp(34); rightMargin = a.dp(8)
        })
        hud = tv
        main.post(tick)
    }

    /** "Ini untuk apa?" — arti tiap angka + cara mematikan, langsung dari kotaknya. */
    private fun explain(a: Activity) {
        if (a.isFinishing) return
        androidx.appcompat.app.AlertDialog.Builder(a)
            .setTitle("Kotak angka ini untuk apa?")
            .setMessage("Alat uji kelancaran aplikasi, bukan bagian dari dokumen Anda.\n\n" +
                "• Hz: berapa kali layar diperbarui per detik\n" +
                "• p95: waktu menggambar satu frame / batas idealnya. Lebih kecil lebih mulus\n" +
                "• telat: bagian frame yang melewati batas itu\n" +
                "• input→frame: jeda dari sentuhan sampai layar bereaksi\n" +
                "• heap / native: memori yang dipakai\n\n" +
                "Bisa dinyalakan lagi di Saya › Tampilan › Pantau kelancaran.")
            .setPositiveButton("Mengerti", null)
            .setNegativeButton("Sembunyikan") { _, _ ->
                set(a, false)
                if (a is MainActivity) a.recreate()   // sakelar di Setelan ikut mati
            }
            .show()
    }

    private fun detach(a: Activity) {
        main.removeCallbacks(tick)
        record(host)
        val l = listener
        if (l != null && Build.VERSION.SDK_INT >= 24) try { host?.window?.removeOnFrameMetricsAvailableListener(l as Window.OnFrameMetricsAvailableListener) } catch (_: Throwable) {}
        listener = null
        val w = host?.window
        if (w != null && w.callback is InputClock) origCb?.let { w.callback = it }
        origCb = null
        hud?.let { (it.parent as? ViewGroup)?.removeView(it) }
        hud = null; host = null
    }

    private val tick = object : Runnable {
        override fun run() {
            val tv = hud ?: return
            worker.post {
                val n: Int; var miss = 0; val ln: Int
                val lsorted = FloatArray(N)
                synchronized(this@FrameStats) {
                    n = count
                    System.arraycopy(dur, 0, sorted, 0, n)
                    for (i in 0 until n) if (missed[i]) miss++
                    ln = latCount
                    System.arraycopy(lat, 0, lsorted, 0, ln)
                }
                val text = if (n < 10) "${hz.toInt()} Hz · mengukur…" else {
                    java.util.Arrays.sort(sorted, 0, n)
                    val p95 = sorted[((n - 1) * 0.95f).toInt()]
                    val budget = 1000f / hz
                    val frame = String.format(java.util.Locale.ROOT, "%d Hz · p95 %.1f/%.1f ms · telat %.1f%%", hz.toInt(), p95, budget, miss * 100f / n)
                    if (ln < 5) frame else {
                        java.util.Arrays.sort(lsorted, 0, ln)
                        frame + String.format(java.util.Locale.ROOT, "\ninput→frame p50 %.0f · p95 %.0f ms", lsorted[(ln - 1) / 2], lsorted[((ln - 1) * 0.95f).toInt()])
                    }
                }
                // Modul 07: memori — heap Java terpakai/batas + native; pantau saat buka-tutup dokumen berulang
                val rt = Runtime.getRuntime()
                heapPeak = maxOf(heapPeak, rt.totalMemory() - rt.freeMemory())
                nativePeak = maxOf(nativePeak, android.os.Debug.getNativeHeapAllocatedSize())
                val mem = String.format(java.util.Locale.ROOT, "\nheap %d/%d MB · native %d MB",
                    (rt.totalMemory() - rt.freeMemory()) shr 20, rt.maxMemory() shr 20,
                    android.os.Debug.getNativeHeapAllocatedSize() shr 20)
                val pw = if (Power.level != Power.NORMAL) " · ${Power.label()}" else ""   // Modul 14
                main.post { if (hud === tv) tv.text = "Uji kelancaran (ketuk: info)\n" + text + mem + pw }
            }
            main.postDelayed(this, 1000L)
        }
    }

    /** Modul 16: satu baris log benchmark untuk layar yang baru ditinggalkan (≥ 30 frame agar bermakna). */
    private fun record(a: Activity?) {
        a ?: return
        val dCopy: FloatArray; val lCopy: FloatArray; val n: Int; val ln: Int; var miss = 0
        synchronized(this) {
            n = count; ln = latCount
            dCopy = dur.copyOf(n); lCopy = lat.copyOf(ln)
            for (i in 0 until n) if (missed[i]) miss++
        }
        if (n < 30) return
        val f = PerfLog.summarize(dCopy, n) ?: return
        val inp = if (ln >= 5) PerfLog.summarize(lCopy, ln) else null
        val (daya, termal, batt) = PerfLog.conditions(a)
        PerfLog.append(a, listOf(PerfLog.now(), BuildConfig.VERSION_NAME, BuildConfig.GIT_SHA, "sesi_layar", a.javaClass.simpleName,
            hz.toInt(), n, f.p50, f.p95, f.p99, miss * 100f / n, inp?.p50, inp?.p95,
            (heapPeak shr 20).toInt(), (nativePeak shr 20).toInt(), daya, termal, batt,
            (android.os.SystemClock.uptimeMillis() - attachedAt) / 1000))
    }

    /** Mencatat waktu sentuhan (turun / geser / angkat) lalu meneruskan semuanya ke callback asli tanpa perubahan. */
    private class InputClock(private val d: Window.Callback) : Window.Callback by d {
        override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
            // eventTime = jam monotonik yang sama dengan cap vsync FrameMetrics
            if (pendingInput == 0L) pendingInput = e.eventTime * 1_000_000L
            return d.dispatchTouchEvent(e)
        }
    }

    // ------------------------------------------------------------------ overdraw

    /**
     * Latar jendela tertutup penuh oleh isi berlatar pekat → tidak usah digambar (hemat satu isian layar penuh/frame).
     * Dicek ulang tiap kali isi layar diganti (mis. layar memuat → editor); bila isi baru tidak pekat, latar dipulihkan.
     */
    private fun trimWindowBackground(a: Activity) {
        val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        val decor = a.window.decorView
        if (content.getTag(R.id.window_bg_trim) == null) {
            content.setTag(R.id.window_bg_trim, a.window.decorView.background)
            content.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(p: View?, c: View?) { restore(a, content); content.post { evaluate(a, content, decor) } }
                override fun onChildViewRemoved(p: View?, c: View?) { restore(a, content) }
            })
        }
        content.post { evaluate(a, content, decor) }
    }

    private fun restore(a: Activity, content: ViewGroup) {
        val bg = content.getTag(R.id.window_bg_trim) as? android.graphics.drawable.Drawable ?: return
        if (a.window.decorView.background == null) a.window.setBackgroundDrawable(bg)
    }

    private fun evaluate(a: Activity, content: ViewGroup, decor: View) {
        if (a.isFinishing || content.width == 0) return
        if (content.width != decor.width || content.height != decor.height) return   // tidak menutup seluruh jendela
        var v: View? = content.getChildAt(0)
        var depth = 0
        while (v != null && depth < 4) {
            if (v.width != content.width || v.height != content.height || v.alpha < 1f || v.visibility != View.VISIBLE) return
            val bg = v.background
            if (bg is ColorDrawable && (bg.color ushr 24) == 0xFF) { a.window.setBackgroundDrawable(null); return }
            v = (v as? ViewGroup)?.takeIf { it.childCount == 1 }?.getChildAt(0)
            depth++
        }
    }
}
