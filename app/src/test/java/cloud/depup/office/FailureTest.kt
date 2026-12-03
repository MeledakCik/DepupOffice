package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

/** Modul 12: taksonomi kegagalan, pesan aman tanpa jalur, retry terbatas hanya untuk kegagalan sementara. */
class FailureTest {
    @Test fun classifiesCommonFailures() {
        assertEquals(Failure.Kind.STORAGE_FULL, Failure.kind(IOException("write failed: ENOSPC (No space left on device)")))
        assertEquals(Failure.Kind.PERMISSION, Failure.kind(FileNotFoundException("/storage/x.docx: open failed: EACCES (Permission denied)")))
        assertEquals(Failure.Kind.NOT_FOUND, Failure.kind(FileNotFoundException("/storage/x.docx: open failed: ENOENT (No such file or directory)")))
        assertEquals(Failure.Kind.PROTECTED, Failure.kind(SecurityException("password required or incorrect password")))
        assertEquals(Failure.Kind.PERMISSION, Failure.kind(SecurityException("Permission Denial: reading uri")))
        assertEquals(Failure.Kind.CORRUPT, Failure.kind(java.util.zip.ZipException("invalid END header")))
        assertEquals(Failure.Kind.NETWORK, Failure.kind(java.net.SocketTimeoutException()))
        assertEquals(Failure.Kind.CANCELLED, Failure.kind(InterruptedException()))
        assertEquals(Failure.Kind.OUT_OF_MEMORY, Failure.kind(OutOfMemoryError()))
        // penyebab dibungkus: tetap dikenali
        assertEquals(Failure.Kind.STORAGE_FULL, Failure.kind(RuntimeException("x", IOException("ENOSPC"))))
    }

    @Test fun messagesNeverLeakPathsOrClassNames() {
        for (k in Failure.Kind.values()) {
            val m = Failure.message(k)
            assertFalse(m, m.contains('/')); assertFalse(m, m.contains("Exception"))
        }
        assertNull(Failure.userText(FileNotFoundException("/storage/emulated/0/Documents/rahasia.docx: open failed: ENOENT")))
        assertNull(Failure.userText(IllegalStateException("java.lang.NullPointerException")))
        assertEquals("Gagal membaca file PDF", Failure.userText(IllegalStateException("Gagal membaca file PDF")))
    }

    @Test fun onlyTransientFailuresAreAutoRetried() {
        assertTrue(Failure.transient(Failure.Kind.NETWORK))
        for (k in listOf(Failure.Kind.PERMISSION, Failure.Kind.STORAGE_FULL, Failure.Kind.CORRUPT, Failure.Kind.CANCELLED))
            assertFalse(Failure.transient(k))
    }

    @Test fun retryRecoversFromTransientWithBoundedBackoff() {
        val waits = ArrayList<Long>()
        var calls = 0
        val r = Retry.run(sleep = { waits += it }, random = { 0.5 }) {
            calls++; if (calls < 3) throw java.net.SocketTimeoutException() else "ok"
        }
        assertEquals("ok", r); assertEquals(3, calls); assertEquals(listOf(500L, 1000L), waits)
    }

    @Test fun retryGivesUpAfterThreeRetries() {
        var calls = 0
        try { Retry.run<Unit>(sleep = {}) { calls++; throw java.net.ConnectException() }; fail() } catch (_: java.net.ConnectException) {}
        assertEquals(4, calls)   // 1 + 3 ulang, tidak tanpa batas
    }

    @Test fun permanentFailuresAreNotRetried() {
        var calls = 0
        try { Retry.run<Unit>(sleep = {}) { calls++; throw IOException("ENOSPC") }; fail() } catch (_: IOException) {}
        assertEquals(1, calls)
    }

    @Test fun retryRespectsDeadline() {
        var t = 0L; var calls = 0
        try {
            Retry.run<Unit>(deadlineMs = 700, sleep = { t += it }, now = { t }, random = { 0.5 }) { calls++; throw java.net.SocketTimeoutException() }
            fail()
        } catch (_: java.net.SocketTimeoutException) {}
        assertEquals(2, calls)   // jeda 500 masuk tenggat, jeda 1000 berikutnya melewati 700 → berhenti
    }

    @Test fun retryAfterHeaderIsHonoured() {
        val waits = ArrayList<Long>(); var calls = 0
        Retry.run(sleep = { waits += it }, random = { 0.5 }) { calls++; if (calls == 1) throw Retry.After(3000, "sibuk") else Unit }
        assertEquals(listOf(3000L), waits)
    }
}
