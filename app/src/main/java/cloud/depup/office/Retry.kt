package cloud.depup.office

/**
 * Coba ulang terbatas dengan backoff (Modul 12): hanya kegagalan SEMENTARA ([Failure.transient]) & operasi yang aman
 * diulang. Default 3 percobaan ulang (jeda 0,5 · 1 · 2 dtk + jitter ±20 %) di bawah satu tenggat total. Kegagalan
 * permanen (izin, ruang penuh, format rusak) & pembatalan langsung diteruskan tanpa diulang.
 */
object Retry {
    class After(val ms: Long, cause: String) : java.io.IOException(cause)   // server meminta jeda (Retry-After)

    fun <T> run(
        delaysMs: LongArray = longArrayOf(500, 1000, 2000),
        deadlineMs: Long = 60_000L,
        transient: (Throwable) -> Boolean = { it is After || Failure.transient(Failure.kind(it)) },
        sleep: (Long) -> Unit = { Thread.sleep(it) },
        now: () -> Long = { System.currentTimeMillis() },
        random: () -> Double = { Math.random() },
        block: (attempt: Int) -> T,
    ): T {
        val end = now() + deadlineMs
        var attempt = 0
        while (true) {
            try { return block(attempt) } catch (t: Throwable) {
                if (attempt >= delaysMs.size || !transient(t)) throw t
                val base = (t as? After)?.ms ?: delaysMs[attempt]
                val wait = (base * (0.8 + 0.4 * random())).toLong()
                if (now() + wait > end) throw t
                sleep(wait)
                attempt++
            }
        }
    }
}
