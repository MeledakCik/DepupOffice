package cloud.depup.office

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files as NioFiles

/** Modul 15 (uji negatif): hanya hasil kerja yang boleh keluar lewat FileProvider; data pribadi app selalu ditolak. */
class SharePolicyTest {
    private val root = NioFiles.createTempDirectory("sp").toFile()
    private val files = File(root, "files").apply { mkdirs() }
    private val cache = File(root, "cache").apply { mkdirs() }
    private fun ok(f: File) = SharePolicy.allowed(f, files, cache)

    @Test fun workOutputsAreShareable() {
        assertTrue(ok(File(files, "DepUp Office/PDF/hasil.pdf")))
        assertTrue(ok(File(files, "DepupOffice/lama.docx")))
        assertTrue(ok(File(cache, "open_dok.docx")))
        assertTrue(ok(File(cache, "scan/halaman.jpg")))
        assertTrue(ok(File(cache, "vault_tmp/buka.pdf")))
        assertTrue(ok(File(root, "sdcard/Documents/DepUp Office/a.pdf")))   // penyimpanan publik pilihan pengguna
    }

    @Test fun privateAppDataIsDenied() {
        assertFalse(ok(File(files, "notes.json")))
        assertFalse(ok(File(files, "drafts/abc.docx")))
        assertFalse(ok(File(files, "sheet-drafts/abc.json")))
        assertFalse(ok(File(files, "vault/rahasia.enc")))
        assertFalse(ok(File(files, "signatures/ttd.png")))
        assertFalse(ok(File(files, "ttd/terakhir.png")))
        assertFalse(ok(File(cache, "unlocked/terdekripsi.docx")))
        assertFalse(ok(File(cache, "cari-isi/indeks.txt")))
        assertFalse(ok(File(cache, "sampul/x.jpg")))
        assertFalse(ok(files)); assertFalse(ok(cache))
    }

    @Test fun pathTraversalCannotEscapeAllowedFolder() {
        assertFalse(ok(File(files, "DepUp Office/../notes.json")))
        assertFalse(ok(File(files, "DepUp Office/../../files/vault/x")))
        assertFalse(ok(File(cache, "scan/../unlocked/x.docx")))
        // nama mirip tapi bukan folder yang diizinkan
        assertFalse(ok(File(files, "DepUp Office-evil/x.pdf")))
    }
}
