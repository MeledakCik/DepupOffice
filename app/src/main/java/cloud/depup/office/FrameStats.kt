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

    private val worker by lazy { HandlerThread("depup-frame").apply { start() }.let { Handler(it.looper) } }
    private val main = Handler(Looper.getMainLooper())
    private var listener: Any? = null                 // Window.OnFrameMetricsAvailableListener (API 24+)
    private var hud: TextView? = null
    private var host: Activity? = null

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
        synchronized(this) { count = 0; idx = 0 }
        hz = try {
            (if (Build.VERSION.SDK_INT >= 30) a.display else @Suppress("DEPRECATION") a.windowManager.defaultDisplay)?.refreshRate ?: 60f
        } catch (_: Throwable) { 60f }
        val l = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
            val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
            val deadline = if (Build.VERSION.SDK_INT >= 31) m.getMetric(FrameMetrics.DEADLINE) else (1e9f / hz).toLong()
            synchronized(this) {
                dur[idx] = total / 1e6f; missed[idx] = total > deadline
                idx = (idx + 1) % N; if (count < N) count++
            }
        }
        listener = l
        try { a.window.addOnFrameMetricsAvailableListener(l, worker) } catch (_: Throwable) { listener = null; host = null; return }
        val tv = TextView(a).apply {
            textSize = 11f
            setTextColor(0xFFFFFFFF.toInt())
            typeface = android.graphics.Typeface.MONOSPACE
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = a.dp(10).toFloat(); setColor(0xB3000000.toInt()) }
            setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(4))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false; isFocusable = false
            elevation = a.dp(12).toFloat()
        }
        val decor = a.window.decorView as? ViewGroup ?: return
        decor.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = a.dp(34); rightMargin = a.dp(8)
        })
        hud = tv
        main.post(tick)
    }

    private fun detach(a: Activity) {
        main.removeCallbacks(tick)
        val l = listener
        if (l != null && Build.VERSION.SDK_INT >= 24) try { host?.window?.removeOnFrameMetricsAvailableListener(l as Window.OnFrameMetricsAvailableListener) } catch (_: Throwable) {}
        listener = null
        hud?.let { (it.parent as? ViewGroup)?.removeView(it) }
        hud = null; host = null
    }

    private val tick = object : Runnable {
        override fun run() {
            val tv = hud ?: return
            worker.post {
                val n: Int; var miss = 0
                synchronized(this@FrameStats) {
                    n = count
                    System.arraycopy(dur, 0, sorted, 0, n)
                    for (i in 0 until n) if (missed[i]) miss++
                }
                val text = if (n < 10) "${hz.toInt()} Hz · mengukur…" else {
                    java.util.Arrays.sort(sorted, 0, n)
                    val p95 = sorted[((n - 1) * 0.95f).toInt()]
                    val budget = 1000f / hz
                    String.format(java.util.Locale.ROOT, "%d Hz · p95 %.1f/%.1f ms · telat %.1f%%", hz.toInt(), p95, budget, miss * 100f / n)
                }
                main.post { if (hud === tv) tv.text = text }
            }
            main.postDelayed(this, 1000L)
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
