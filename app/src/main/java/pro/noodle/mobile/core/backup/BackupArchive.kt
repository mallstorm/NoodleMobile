package pro.noodle.mobile.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

internal object BackupArchive {
    private val safePath = Regex("(?:[A-Za-z0-9_.-]+|(?:prefs|adapters)/[A-Za-z0-9_.-]+)\\.json|adapters/[A-Za-z0-9_.-]+\\.zip")

    fun readEntries(raw: ByteArray): Map<String, ByteArray> {
        val directoryCount = directoryEntryCount(raw)
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0
        var records = 0
        ZipInputStream(ByteArrayInputStream(raw)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                require(++records <= 1024) { "Слишком много записей в копии." }
                if (e.isDirectory) {
                    require(e.name == "adapters/" || e.name == "prefs/") { "Некорректная папка в копии." }
                    require(zip.read() == -1) { "Повреждённая запись ZIP." }
                    continue
                }
                require(safePath.matches(e.name) && e.name !in entries) { "Повторная или небезопасная запись в ZIP." }
                val bytes = readBounded(zip, BackupEnvelope.maxPayload - total)
                total += bytes.size
                entries[e.name] = bytes
            }
        }
        require(records == directoryCount) { "ZIP сохранён не полностью." }
        return entries
    }

    fun readBounded(input: InputStream, limit: Int): ByteArray {
        val buf = ByteArray(16 * 1024)
        val out = ByteArrayOutputStream()
        while (true) {
            val count = input.read(buf)
            if (count < 0) break
            require(count <= limit - out.size()) { "Резервная копия слишком большая." }
            out.write(buf, 0, count)
        }
        return out.toByteArray()
    }

    // ZipInputStream by itself accepts a truncated archive missing its central directory.
    private fun directoryEntryCount(raw: ByteArray): Int {
        fun num(i: Int) = raw[i].toInt() and 255
        fun short(i: Int) = num(i) or (num(i + 1) shl 8)
        fun int(i: Int) = short(i).toLong() or (short(i + 2).toLong() shl 16)
        for (i in raw.size - 22 downTo (raw.size - 65_557).coerceAtLeast(0)) {
            if (int(i) != 0x06054b50L || i + 22 + short(i + 20) != raw.size) continue
            val entries = short(i + 10)
            val offset = int(i + 16)
            require(short(i + 4) == 0 && short(i + 6) == 0 && short(i + 8) == entries &&
                entries in 1..1024 && offset + int(i + 12) == i.toLong() &&
                offset <= i - 46L && int(offset.toInt()) == 0x02014b50L) { "Повреждённый каталог ZIP." }
            return entries
        }
        error("ZIP пуст или сохранён не полностью.")
    }
}
