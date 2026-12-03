package cloud.depup.office

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock

/**
 * Beban kerja adaptif terhadap daya & suhu (Modul 14 Power & Thermal Efficiency).
 *
 * Sinyal dari OS (bukan tebakan suhu): Mode Hemat Daya & status termal (API 29+). Tingkat:
 *  - [NORMAL]      semua jalan; prefetch terbatas sesuai anggaran.
 *  - [CONSTRAINED] hemat daya / termal sedang: kerja OPSIONAL ditunda (prefetch sampul, pemanasan editor), kaca turun
 *                  satu tingkat (blur/dispersi lebih ringan) — efek dekoratif dikurangi sebelum kualitas konten.
 *  - [CRITICAL]    termal berat: + animasi dekoratif (pantulan, denyut kerangka) dimatikan, kaca paling ringan.
 * Input, simpan dokumen, aksesibilitas & kualitas ekspor TIDAK pernah dikurangi. Turun seketika; naik kembali hanya
 * setelah kondisi stabil [RECOVER_MS] (hysteresis — tidak berganti-ganti mode).
 */
object Power {
    const val NORMAL = 0; const val CONSTRAINED = 1; const val CRITICAL = 2
    const val RECOVER_MS = 30_000L

    /** Kebijakan murni (diuji tanpa perangkat). */
    class Policy(private val recoverMs: Long = RECOVER_MS) {
        var level = NORMAL; private set
        private var betterSince = 0L
        /** [thermal] = PowerManager.THERMAL_STATUS_* (0 none … 6 shutdown). */
        fun update(powerSave: Boolean, thermal: Int, now: Long): Int {
            val target = when {
                thermal >= 3 -> CRITICAL                          // SEVERE ke atas
                thermal >= 2 || powerSave -> CONSTRAINED          // MODERATE atau hemat daya
                else -> NORMAL
            }
            if (target >= level) { level = target; betterSince = 0L }
            else {
                if (betterSince == 0L) betterSince = now
                if (now - betterSince >= recoverMs) { level -= 1; betterSince = if (level > target) now else 0L }   // naik bertahap
            }
            return level
        }
    }

    private val policy = Policy()
    @Volatile var level = NORMAL; private set
    @Volatile private var powerSave = false
    @Volatile private var thermal = 0
    private var app: Context? = null

    /** Kerja opsional (prefetch, pemanasan, sampul di muka) boleh jalan. */
    val optionalAllowed get() = level == NORMAL && !Perf.pressured
    /** Animasi dekoratif (pantulan, denyut) boleh jalan. */
    val decorAllowed get() = level < CRITICAL
    /** Lantai tingkat kaca (0 penuh … 2 paling ringan), digabung dengan [GlassPerf]. */
    val glassFloor get() = level

    fun init(ctx: Context) {
        val c = ctx.applicationContext; app = c
        val pm = c.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        powerSave = try { pm.isPowerSaveMode } catch (_: Throwable) { false }
        if (Build.VERSION.SDK_INT >= 29) {
            thermal = try { pm.currentThermalStatus } catch (_: Throwable) { 0 }
            try { pm.addThermalStatusListener(c.mainExecutor) { s -> thermal = s; recompute() } } catch (_: Throwable) {}
        }
        try {
            androidx.core.content.ContextCompat.registerReceiver(c, object : BroadcastReceiver() {
                override fun onReceive(x: Context, i: Intent) { powerSave = try { pm.isPowerSaveMode } catch (_: Throwable) { false }; recompute() }
            }, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (_: Throwable) {}
        recompute()
    }

    private val recheck = Runnable { recompute() }

    @Synchronized private fun recompute() {
        val before = level
        level = policy.update(powerSave, thermal, SystemClock.elapsedRealtime())
        // pemulihan bertahap butuh pemeriksaan ulang meski OS tidak mengirim kejadian baru
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        h.removeCallbacks(recheck)
        val target = if (thermal >= 3) CRITICAL else if (thermal >= 2 || powerSave) CONSTRAINED else NORMAL
        if (level > target) h.postDelayed(recheck, RECOVER_MS + 500L)
        if (before != level && level > before) Perf.trim(pressure = false)   // lepas cache yang bisa dibangun ulang
    }

    fun label(): String = when (level) {
        CRITICAL -> "termal berat"
        CONSTRAINED -> if (powerSave) "hemat daya" else "termal sedang"
        else -> "normal"
    }
}
