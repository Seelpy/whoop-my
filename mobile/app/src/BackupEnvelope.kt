package local.wearable.tracker

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal object BackupEnvelope {
    private val marker = "RITM-1\n".toByteArray(Charsets.US_ASCII)
    private const val limit = 16 * 1024 * 1024

    fun write(output: OutputStream, password: CharArray, contents: ByteArray) {
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = cipher(Cipher.ENCRYPT_MODE, password, salt, nonce)
        val encrypted = cipher.doFinal(contents)
        require(marker.size + salt.size + nonce.size + encrypted.size <= limit) { "Резервная копия слишком велика." }
        output.write(marker)
        output.write(salt)
        output.write(nonce)
        output.write(encrypted)
    }

    fun read(input: InputStream, password: CharArray): ByteArray {
        val buffer = ByteArray(8192)
        val bytes = ByteArrayOutputStream()
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= limit)
            bytes.write(buffer, 0, count)
        }
        val payload = bytes.toByteArray()
        val header = marker.size
        require(payload.size >= header + 16 + 12 + 16)
        require(payload.copyOfRange(0, header).contentEquals(marker))
        val cipher = cipher(Cipher.DECRYPT_MODE, password, payload.copyOfRange(header, header + 16), payload.copyOfRange(header + 16, header + 28))
        return cipher.doFinal(payload, header + 28, payload.size - header - 28)
    }

    private fun cipher(mode: Int, password: CharArray, salt: ByteArray, nonce: ByteArray): Cipher {
        val params = PBEKeySpec(password, salt, 310_000, 256)
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(params).encoded }
        finally { params.clearPassword() }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(marker)
            }
        } finally { key.fill(0.toByte()) }
    }
}
