package pro.noodle.mobile.core.backup

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Fixed format v2: magic, 16-byte salt, 12-byte nonce, AES-256-GCM ciphertext and tag. */
internal object BackupEnvelope {
    private val magic = byteArrayOf(78, 79, 79, 68, 76, 69, 2, 0)
    private val rng = SecureRandom()
    private const val headerSize = 8 + 16 + 12
    const val maxPayload = 32 * 1024 * 1024
    const val maxFile = maxPayload + headerSize + 16

    fun encrypted(bytes: ByteArray) = bytes.size >= magic.size && magic.indices.all { bytes[it] == magic[it] }

    fun seal(bytes: ByteArray, password: CharArray): ByteArray {
        require(password.size in 12..256) { "Пароль копии: от 12 до 256 символов." }
        require(bytes.size in 1..maxPayload) { "Резервная копия слишком большая." }
        val salt = ByteArray(16).also(rng::nextBytes)
        val nonce = ByteArray(12).also(rng::nextBytes)
        val header = magic + salt + nonce
        return header + cipher(Cipher.ENCRYPT_MODE, password, header).doFinal(bytes)
    }

    fun open(bytes: ByteArray, password: CharArray): ByteArray {
        require(encrypted(bytes) && bytes.size in (headerSize + 17)..maxFile) { "Повреждённая резервная копия." }
        require(password.size in 1..256) { "Введите пароль резервной копии." }
        val header = bytes.copyOfRange(0, headerSize)
        return try {
            cipher(Cipher.DECRYPT_MODE, password, header).doFinal(bytes, headerSize, bytes.size - headerSize)
        } catch (_: AEADBadTagException) {
            error("Неверный пароль или повреждена резервная копия. Данные не изменены.")
        }
    }

    private fun cipher(mode: Int, password: CharArray, header: ByteArray): Cipher {
        val spec = PBEKeySpec(password, header.copyOfRange(8, 24), 600_000, 256)
        val bytes = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(bytes, "AES"), GCMParameterSpec(128, header.copyOfRange(24, headerSize)))
                updateAAD(header)
            }
        } finally { bytes.fill(0) }
    }
}
