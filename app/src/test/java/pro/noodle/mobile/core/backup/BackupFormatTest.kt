package pro.noodle.mobile.core.backup

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class BackupFormatTest {
    private val password = "test-only passphrase 12".toCharArray()

    private fun zip(vararg pairs: Pair<String, String>): ByteArray = ByteArrayOutputStream().let { out ->
        ZipOutputStream(out).use { z ->
            pairs.forEach { (name, data) -> z.putNextEntry(ZipEntry(name)); z.write(data.toByteArray()); z.closeEntry() }
        }
        out.toByteArray()
    }

    @Test fun authenticatedRoundTripAndUniqueNonce() {
        val zip = zip("manifest.json" to """{"format":2}""", "studio.json" to """{"test":"fake-token"}""")
        val encrypted = BackupEnvelope.seal(zip, password)
        assertTrue(BackupEnvelope.encrypted(encrypted))
        assertFalse(encrypted.contentEquals(BackupEnvelope.seal(zip, password)))
        assertFalse(String(encrypted, Charsets.ISO_8859_1).contains("fake-token"))
        assertArrayEquals(zip, BackupEnvelope.open(encrypted, password))
    }

    @Test fun rejectsWrongPasswordTamperingAndTruncation() {
        val data = BackupEnvelope.seal(zip("manifest.json" to "{}"), password)
        assertThrows(IllegalStateException::class.java) { BackupEnvelope.open(data, "not the password".toCharArray()) }
        assertThrows(IllegalStateException::class.java) { BackupEnvelope.open(data.copyOf(data.size - 1), password) }
        data[30] = (data[30].toInt() xor 1).toByte()
        assertThrows(IllegalStateException::class.java) { BackupEnvelope.open(data, password) }
    }

    @Test fun readsCompleteLegacyZipAndRejectsEmptyAndTraversal() {
        val old = zip("manifest.json" to """{"format":1}""", "prefs/noodle_stream_rules.json" to "{}")
        assertEquals(2, BackupArchive.readEntries(old).size)
        assertThrows(IllegalStateException::class.java) { BackupArchive.readEntries(byteArrayOf()) }
        assertThrows(IllegalStateException::class.java) { BackupArchive.readEntries(old.copyOf(old.size - 22)) }
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.readEntries(zip("../manifest.json" to "{}")) }
    }
}
