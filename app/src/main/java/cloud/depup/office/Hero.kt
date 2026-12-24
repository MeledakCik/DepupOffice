package cloud.depup.office

import android.app.Activity
import android.app.ActivityOptions
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowManager
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Buka & tutup layar seperti aplikasi di iPhone: ikon/kartu yang diketuk MEMBESAR menjadi layar penuh, dan saat
 * ditutup layar mengecil kembali ke ikon asalnya.
 *
 * - Layar tujuan sendiri yang bergerak, di atas potret layar asal yang ikut membesar tipis & meredup. Tanpa jendela
 *   transparan, jadi sama di Android 10 ke atas dan layar asal tidak perlu tetap hidup di belakang.
 * - Yang digerakkan wadah android.R.id.content, bukan isinya: layar memuat boleh diganti editor di tengah jalan.
 * - Satu nilai p (0 = ikon, 1 = penuh) digerakkan pegas; Kembali di tengah pembukaan membalik arah tanpa lompatan,
 *   dan gestur Kembali prediktif ([PreviewBack]) diteruskan dari ukuran yang sedang dipegang ibu jari.
 * - Hanya transform + potongan sudut (tanpa tata letak ulang). Animasi HP mati / HP sangat panas / layar asal
 *   dilindungi (FLAG_SECURE) / potret gagal cocok → transisi biasa.
 */
object Hero : Application.ActivityLifecycleCallbacks {
    /** Layar yang bisa tumbuh & kembali; masing-masing meneruskan finish() ke [close]. */
    private val screens = setOf(
        ViewerActivity::class.java.name, DocEditorActivity::class.java.name, SheetEditorActivity::class.java.name,
        NoteEditActivity::class.java.name, NotesActivity::class.java.name, PdfAnnotateActivity::class.java.name,
        VaultActivity::class.java.name, PrivacyPolicyActivity::class.java.name
    )

    private const val WAIT_SHOT_MS = 120L
    private const val OPEN_CAP_MS = 1500L
    private const val CLOSE_CAP_MS = 900L

    /** Asal pembukaan: kotak ikon di jendela asal, potret layar asal, dan potret ikonnya. Hanya di memori. */
    private class Origin(val src: WeakReference<Activity>, val parent: Origin?, val target: String, val box: Box, val radius: Float,
                         val winW: Int, val winH: Int, val dark: Boolean) {
        val at = SystemClock.uptimeMillis()
        val shots = CountDownLatch(2)
        @Volatile var screen: Bitmap? = null
        @Volatile var face: Bitmap? = null
        /** Awal potret [face] di dalam ikon utuh (≠ 0 hanya bila yang terpotret cuma bagian yang terlihat). */
        @Volatile var faceX = 0f
        @Volatile var faceY = 0f
        val alive get() = src.get()?.let { !it.isFinishing && !it.isDestroyed } == true
    }

    private var pending: Origin? = null
    private val stages = WeakHashMap<Activity, Stage>()
    private fun stage(a: Activity): Stage? = synchronized(stages) { stages[a] }
    private val worker by lazy { Handler(HandlerThread("hero").apply { start() }.looper) }

    fun init(app: Application) = app.registerActivityLifecycleCallbacks(this)

    /** Siapkan pembukaan [intent] dari tampilan [v]; null = layar itu tidak mendukung (pakai transisi lain). */
    fun launch(a: Activity, intent: Intent, v: View): Bundle? {
        val cls = intent.component?.className ?: return null
        val decor = a.window.decorView
        stage(a)?.leaving = SystemClock.uptimeMillis()
        if (cls !in screens || !Power.decorAllowed || decor.width <= 0 || decor.height <= 0) return null
        if (a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) return null
        val from = icon(v)
        val loc = IntArray(2)
        from.getLocationInWindow(loc)
        // ukuran asli, bukan ukuran sesaat ketika sedang tertekan
        val cx = loc[0] + from.width * from.scaleX / 2f
        val cy = loc[1] + from.height * from.scaleY / 2f
        val w = from.width.toFloat(); val h = from.height.toFloat()
        val box = Box(cx - w / 2f, cy - h / 2f, w, h)
        val r = minOf(minOf(w, h) / 2f, a.dp(if (from === v) 20 else 12).toFloat())
        val o = Origin(WeakReference(a), stage(a)?.origin, cls, box, r, decor.width, decor.height, C.dark)
        shoot(a, o, from)
        pending = o
        return ActivityOptions.makeCustomAnimation(a, 0, 0).toBundle()
    }

    /** Baris lebar → sampul/ikon persegi di kirinya (seperti ikon aplikasi); selain itu tampilan itu sendiri. */
    private fun icon(v: View): View {
        if (v !is ViewGroup || v.width < v.height * 2.2f) return v
        var best: View? = null
        fun look(g: ViewGroup, depth: Int) {
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (!c.isShown || c.height <= 0) continue
                if (c.width.toFloat() / c.height in 0.6f..1.5f && c.width in v.dp(28)..v.dp(80)) { best = c; return }
                if (c is ViewGroup && depth < 2) { look(c, depth + 1); if (best != null) return }
            }
        }
        look(v, 0)
        return best ?: v
    }

    /** Potret layar asal & ikonnya bersamaan dengan dibukanya layar tujuan — tidak menunda pembukaan. */
    private fun shoot(a: Activity, o: Origin, from: View) {
        // memori tertekan / hemat daya: setengah ukuran, 2 bait per piksel (±1/8 memori)
        val small = Perf.pressured || !Power.optionalAllowed
        fun copy(src: Rect, w: Int, h: Int, cfg: Bitmap.Config, done: (Bitmap) -> Unit) {
            try {
                val b = Bitmap.createBitmap(maxOf(1, w), maxOf(1, h), cfg)
                PixelCopy.request(a.window, src, b, { r ->
                    if (r == PixelCopy.SUCCESS) { b.prepareToDraw(); done(b) }
                    o.shots.countDown()
                }, worker)
            } catch (_: Throwable) { o.shots.countDown() }
        }
        val all = Rect(0, 0, o.winW, o.winH)
        val face = Rect(o.box.l.toInt(), o.box.t.toInt(), (o.box.l + o.box.w).toInt(), (o.box.t + o.box.h).toInt())
        if (small) copy(all, o.winW / 2, o.winH / 2, Bitmap.Config.RGB_565) { o.screen = it }
        else copy(all, o.winW, o.winH, Bitmap.Config.ARGB_8888) { o.screen = it }
        if (all.contains(face) && !face.isEmpty) { copy(face, face.width(), face.height(), Bitmap.Config.ARGB_8888) { o.face = it }; return }
        // Kartu terpotong tepi layar (mis. kartu kedua di korsel): layar tidak memuat gambar utuhnya, jadi kartunya
        // digambar langsung. Tidak bisa (bitmap GPU) → pakai bagian yang terlihat.
        val drawn = drawWhole(from)
        val seen = Rect(face)
        if (drawn != null) { o.face = drawn; o.shots.countDown() }
        else if (seen.intersect(all) && !seen.isEmpty) {
            o.faceX = seen.left - o.box.l; o.faceY = seen.top - o.box.t
            copy(seen, seen.width(), seen.height(), Bitmap.Config.ARGB_8888) { o.face = it }
        } else o.shots.countDown()
    }

    private fun drawWhole(v: View): Bitmap? = try {
        Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)); it.prepareToDraw() }
    } catch (_: Throwable) { null }

    /**
     * Ganti finish(): true = layar sedang mengecil ke asalnya dan akan menutup dirinya sendiri sesudahnya;
     * false = tutup seperti biasa.
     */
    fun close(a: Activity): Boolean = stage(a)?.close() ?: false

    fun closing(a: Activity): Boolean = stage(a)?.phase == CLOSING

    /** Gestur Kembali mulai: tampilkan layar asal di belakang. false = tidak ada asal yang bisa dituju. */
    fun showBehind(a: Activity): Boolean = stage(a)?.showBehind() ?: false
    fun hideBehind(a: Activity) { stage(a)?.hideBehind() }

    /** Dari thread pemuat: tunggu animasi buka selesai supaya layar berat tidak dibangun di tengah gerak (maks. 0,9 dtk). */
    fun awaitOpen(a: Activity) {
        if (Looper.myLooper() == Looper.getMainLooper()) return
        try { stage(a)?.opened?.await(900L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    private const val WAITING = 0
    private const val OPENING = 1
    private const val OPEN = 2
    private const val CLOSING = 3
    private const val DONE = 4

    private class Stage(val a: Activity, var origin: Origin) : Choreographer.FrameCallback {
        var phase = WAITING
        var leaving = 0L
        var resumed = false
        val opened = CountDownLatch(1)
        private val main = Handler(Looper.getMainLooper())
        private val spring = HeroSpring(0f, 1f, 235f, 1f)
        private var last = 0L
        private var full: Box? = null          // kotak "penuh"; saat menutup dari gestur = ukuran yang dipegang jari
        private var heldRadius = 0f
        private var clipL = 0f; private var clipW = 0f; private var clipH = 0f; private var clipR = 0f
        private var content: ViewGroup? = null
        private var behind: Behind? = null
        private var face: Face? = null
        private var oldContentBg: android.graphics.drawable.Drawable? = null
        private var dressed = false
        private val cap = Runnable { if (phase == OPENING || phase == WAITING) settle() else if (phase == CLOSING) finalizeClose(true) }

        private val outline = object : ViewOutlineProvider() {
            // sudut bundar biasa selama bergerak: potongan jalur G2 seukuran layar terlalu berat per frame di HP murah
            override fun getOutline(view: View, o: Outline) {
                o.setRoundRect(clipL.toInt(), 0, (clipL + clipW + 0.5f).toInt(), (clipH + 0.5f).toInt(), clipR)
            }
        }

        private fun decor() = a.window.decorView as? ViewGroup

        fun prepare() {
            val d = decor(); val c = a.findViewById<ViewGroup>(android.R.id.content)
            if (d == null || c == null) { settle(); return }
            content = c
            main.postDelayed(cap, OPEN_CAP_MS)
            // dipasang sekarang supaya sudah ditata saat frame pertama digambar (bukan ditambahkan di tengah penggambaran)
            attachBehind(d); attachFace(d)
            var first = 0L
            d.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (phase != WAITING) { remove(); return true }
                    val now = SystemClock.uptimeMillis()
                    if (first == 0L) first = now
                    // layar asal masih tampil selama frame pertama ditahan: tidak ada kedip
                    if (origin.shots.count > 0L && now - first < WAIT_SHOT_MS) { d.postInvalidateOnAnimation(); return false }
                    remove()
                    if (origin.screen == null || d.width != origin.winW || d.height != origin.winH) { settle(); return true }
                    phase = OPENING
                    dress()
                    apply()
                    run()
                    return true
                }
                private fun remove() { d.viewTreeObserver.let { if (it.isAlive) it.removeOnPreDrawListener(this) } }
            })
        }

        /** Pasang latar (potret), potongan sudut, dan lapisan ikon. */
        private fun dress() {
            val d = decor() ?: return
            val c = content ?: return
            attachBehind(d); attachFace(d)
            if (dressed) return
            dressed = true
            oldContentBg = c.background
            if (c.background == null) c.background = ColorDrawable((d.background as? ColorDrawable)?.color?.takeIf { it ushr 24 == 0xFF } ?: C.BG)
            c.outlineProvider = outline
            c.clipToOutline = true
            c.pivotX = 0f; c.pivotY = 0f
        }

        private fun attachFace(d: ViewGroup) {
            if (face == null) { val o = origin; face = Face(a, o.box.w, o.box.h, { o.faceX }, { o.faceY }) { o.face }.also { d.addView(it, ViewGroup.LayoutParams(MATCH, MATCH)) } }
        }

        private fun attachBehind(d: ViewGroup) {
            if (behind == null) { val o = origin; behind = Behind(a) { o.screen }.also { d.addView(it, 0, ViewGroup.LayoutParams(MATCH, MATCH)) } }
        }

        private fun undress() {
            val c = content
            if (dressed && c != null) {
                c.scaleX = 1f; c.scaleY = 1f; c.translationX = 0f; c.translationY = 0f
                c.pivotX = c.width / 2f; c.pivotY = c.height / 2f
                c.clipToOutline = false
                c.outlineProvider = ViewOutlineProvider.BACKGROUND
                c.background = oldContentBg
                oldContentBg = null
                c.invalidate()
            }
            dressed = false
            face?.let { (it.parent as? ViewGroup)?.removeView(it) }; face = null
            behind?.let { (it.parent as? ViewGroup)?.removeView(it) }; behind = null
        }

        private fun apply() {
            val c = content ?: return
            val w = c.width.toFloat(); val h = c.height.toFloat()
            if (w <= 0f || h <= 0f) return
            val p = spring.x
            val box = origin.box.lerp(full ?: Box(0f, 0f, w, h), p)
            val pose = HeroPose.of(box, w, h)
            c.scaleX = pose.scale; c.scaleY = pose.scale
            c.translationX = pose.tx - c.left; c.translationY = pose.ty - c.top
            // sudut ikon → sudut layar HP, lalu rata tepat sebelum penuh
            val edge = a.dp(30) * ((1f - p) * 8f).coerceIn(0f, 1f)
            val r = maxOf(origin.radius + (edge - origin.radius) * p.coerceIn(0f, 1f), heldRadius * p).coerceAtLeast(0f)
            clipL = pose.clipL; clipW = pose.clipW; clipH = pose.clipH; clipR = r / pose.scale
            c.invalidateOutline()
            behind?.set(p)
            face?.set(box, r, 1f - p / FACE_UNTIL)
        }

        private fun run() { last = 0L; Choreographer.getInstance().removeFrameCallback(this); Choreographer.getInstance().postFrameCallback(this) }

        override fun doFrame(now: Long) {
            if (phase != OPENING && phase != CLOSING) return
            if (last != 0L) spring.step((now - last) / 1e9f)
            last = now
            apply()
            when {
                !(if (phase == CLOSING) spring.landed else spring.resting) -> Choreographer.getInstance().postFrameCallback(this)
                phase == OPENING -> settle()
                else -> finalizeClose(true)
            }
        }

        /** Terbuka penuh: semua alat bantu dilepas, layar kembali biasa. */
        private fun settle() {
            if (phase == CLOSING || phase == DONE) return
            phase = OPEN
            main.removeCallbacks(cap)
            Choreographer.getInstance().removeFrameCallback(this)
            undress()
            opened.countDown()
            // selama layar terbuka cukup potret kecil (dilihat hanya saat meredup): ±10 MB → ±1,3 MB
            val o = origin
            val b = o.screen ?: return
            if (b.width >= o.winW) worker.post {
                try {
                    val s = Bitmap.createScaledBitmap(b, maxOf(1, b.width / 2), maxOf(1, b.height / 2), true)
                    o.screen = s.copy(Bitmap.Config.RGB_565, false) ?: s
                } catch (_: Throwable) {}
            }
        }

        /** Asal yang masih bisa dituju. Layar perantara yang sudah ditutup (Pembaca → Edit) dilewati ke asalnya. */
        private fun home(): Origin? {
            var o: Origin? = origin
            while (o != null && !o.alive) o = o.parent
            val d = decor() ?: return null
            return o?.takeIf { it.screen != null && it.dark == C.dark && it.winW == d.width && it.winH == d.height }
        }

        private fun canReturn() = resumed && content != null && Motion.on() && Power.decorAllowed &&
            SystemClock.uptimeMillis() - leaving > 1200L && home() != null

        fun close(): Boolean {
            if (phase == CLOSING) return true
            if (phase == DONE || phase == WAITING || !canReturn()) return false
            val c = content ?: return false
            if (phase == OPEN) {
                origin = home()!!
                hold(c)
                spring.x = 1f; spring.v = 0f
            }
            phase = CLOSING
            opened.countDown()
            dress()
            face?.isClickable = true     // sentuhan ditahan selama menutup
            // gambar layar sekali sebagai satu tekstur; frame berikutnya hanya memindahkannya
            c.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            spring.target = 0f; spring.k = 260f; spring.zeta = 0.84f
            main.removeCallbacks(cap)
            main.postDelayed(cap, CLOSE_CAP_MS)
            apply()
            run()
            return true
        }

        /** Ambil alih posisi yang sedang dipegang gestur Kembali: gerak menutup berlanjut dari situ. */
        private fun hold(c: ViewGroup) {
            full = null; heldRadius = 0f
            val v = c.getChildAt(0) ?: return
            val s = v.scaleX
            if (s < 0.999f || v.translationX != 0f) {
                full = Box(v.translationX + v.pivotX * (1f - s), v.translationY + v.pivotY * (1f - s), c.width * s, c.height * s)
                heldRadius = a.dp(28) * ((1f - s) / 0.10f).coerceIn(0f, 1f)
            }
            v.animate().cancel()
            v.scaleX = 1f; v.scaleY = 1f; v.translationX = 0f
            v.clipToOutline = false
            v.outlineProvider = ViewOutlineProvider.BACKGROUND
        }

        private fun finalizeClose(fade: Boolean) {
            if (phase == DONE) return
            phase = DONE
            main.removeCallbacks(cap)
            Choreographer.getInstance().removeFrameCallback(this)
            a.finish()
            // potret melebur ke layar asal yang sebenarnya (daftarnya bisa sudah berubah)
            @Suppress("DEPRECATION")
            if (fade) a.overridePendingTransition(0, R.anim.hero_out)
        }

        fun showBehind(): Boolean {
            if (phase == OPENING || phase == WAITING) settle()
            if (phase != OPEN || !canReturn()) return false
            origin = home() ?: return false
            attachBehind(decor() ?: return false)
            behind?.set(1f)
            return true
        }

        fun hideBehind() { if (phase == OPEN) undress() }

        /** Layar ditinggalkan di tengah animasi (Beranda, layar lain dibuka): langsung ke keadaan akhir. */
        fun paused() {
            resumed = false
            if (phase == OPENING) settle() else if (phase == CLOSING) finalizeClose(false)
        }

        fun gone() {
            main.removeCallbacks(cap)
            Choreographer.getInstance().removeFrameCallback(this)
            phase = DONE
            opened.countDown()
        }
    }

    private const val FACE_UNTIL = 0.34f

    /** Potret layar asal: membesar tipis & meredup saat layar tujuan terbuka. */
    private class Behind(ctx: Context, shot: () -> Bitmap?) : View(ctx) {
        private val bmp by lazy(LazyThreadSafetyMode.NONE, shot)
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dst = android.graphics.RectF()
        private var p = 0f
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        fun set(v: Float) { p = v.coerceIn(0f, 1f); invalidate() }
        override fun onDraw(c: Canvas) {
            val b = bmp
            if (b == null) { c.drawColor(C.BG); return }
            val g = 0.04f * p
            dst.set(-width * g, -height * g, width * (1f + g), height * (1f + g))
            c.drawBitmap(b, null, dst, paint)
            c.drawColor(((0x66 * p).toInt() shl 24))
        }
    }

    /** Potret ikon di atas layar yang masih kecil; melebur ke isi layar saat membesar, muncul lagi saat mendarat. */
    private class Face(ctx: Context, private val fullW: Float, private val fullH: Float,
                       private val offX: () -> Float, private val offY: () -> Float, shot: () -> Bitmap?) : View(ctx) {
        private val bmp by lazy(LazyThreadSafetyMode.NONE, shot)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val shader by lazy(LazyThreadSafetyMode.NONE) { bmp?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) } }
        private val m = Matrix()
        private var box = Box(0f, 0f, 0f, 0f)
        private var r = 0f
        private var alpha01 = 0f
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        fun set(b: Box, radius: Float, alpha: Float) {
            val al = alpha.coerceIn(0f, 1f)
            if (al == 0f && alpha01 == 0f) return
            box = b; r = radius; alpha01 = al
            invalidate()
        }
        override fun onDraw(c: Canvas) {
            if (alpha01 <= 0f || bmp == null) return
            val f = FaceFit.of(box, fullW, fullH, offX(), offY())
            m.setScale(f.scale, f.scale)
            m.postTranslate(f.tx, f.ty)
            val sh = shader ?: return
            sh.setLocalMatrix(m)
            paint.shader = sh
            paint.alpha = (alpha01 * 255).toInt()
            c.drawRoundRect(box.l, box.t, box.l + box.w, box.t + box.h, r, r, paint)
        }
    }

    // ------------------------------------------------------------------ siklus hidup

    override fun onActivityCreated(a: Activity, saved: Bundle?) {
        val o = pending ?: return
        if (o.target != a.javaClass.name) return
        pending = null
        if (saved != null || a.isFinishing || SystemClock.uptimeMillis() - o.at > 3000L || !Motion.on()) return
        synchronized(stages) { stages[a] = Stage(a, o) }
    }
    override fun onActivityPostCreated(a: Activity, saved: Bundle?) { if (!a.isFinishing) stage(a)?.prepare() }
    override fun onActivityStarted(a: Activity) {}
    override fun onActivityResumed(a: Activity) { stage(a)?.resumed = true }
    override fun onActivityPaused(a: Activity) { stage(a)?.paused() }
    override fun onActivityStopped(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
    override fun onActivityDestroyed(a: Activity) { synchronized(stages) { stages.remove(a) }?.gone() }
}
