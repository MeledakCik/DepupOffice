package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Modul 06: dirty diturunkan dari revisi; edit selama simpan tetap dirty; tulisan lama tak membersihkan versi baru. */
class RevisionTest {
    @Test fun freshDocumentIsClean() { assertFalse(Revision().dirty) }

    @Test fun editMakesDirtyAndCommitCleans() {
        val r = Revision()
        r.edit(); assertTrue(r.dirty)
        r.committed(r.current); assertFalse(r.dirty)
    }

    @Test fun editDuringSaveStaysDirty() {
        val r = Revision()
        repeat(12) { r.edit() }
        val saving = r.current          // revisi 12 sedang ditulis
        r.edit()                        // pengguna membuat revisi 13
        r.committed(saving)
        assertTrue(r.dirty)
        assertEquals(12L, r.saved)
        r.committed(r.current); assertFalse(r.dirty)
    }

    @Test fun lateOldCommitNeverRegressesNewerSave() {
        val r = Revision()
        r.edit(); val a = r.current
        r.edit(); val b = r.current
        r.committed(b)                  // simpan terbaru selesai lebih dulu
        r.committed(a)                  // tulisan lama tiba belakangan
        assertEquals(b, r.saved); assertFalse(r.dirty)
    }

    @Test fun commitOfUnknownRevisionIgnored() {
        val r = Revision()
        r.edit()
        r.committed(99L)
        assertTrue(r.dirty)
    }
}
