package com.gnet.app.download

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Part encryption format "gnet-download-v1", shared with
 * scripts/gnet_download.py (GitHub Actions side):
 *
 *  - Key: PBKDF2-HMAC-SHA256(passphrase, salt[16], iterations, 32 bytes)
 *  - Each part i is an independent AES-256-GCM encryption of plaintext
 *    slice i of the file: nonce = nonceBase[8] || uint32BE(i),
 *    AAD = "gnet-download-v1" || uint32BE(i), tag (16 bytes) appended
 *    to the ciphertext — exactly what Python `AESGCM.encrypt` and
 *    javax.crypto `AES/GCM/NoPadding` both produce/consume.
 *  - salt, nonceBase and iterations travel in manifest.json; the
 *    passphrase never leaves the phone / the workflow dispatch payload
 *    is NOT used for it: the workflow reads it from the repo secret
 *    GNET_DOWNLOAD_PASSPHRASE (see README), so it must match the value
 *    entered in the app.
 */
object PartCrypto {

    const val FORMAT = "gnet-download-v1"
    const val DEFAULT_ITERATIONS = 200_000
    const val TAG_BYTES = 16

    fun deriveKey(
        passphrase: String,
        salt: ByteArray,
        iterations: Int,
    ): SecretKeySpec {
        val spec = PBEKeySpec(
            passphrase.toCharArray(), salt, iterations, 256,
        )
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }

    fun nonceFor(nonceBase: ByteArray, index: Int): ByteArray {
        require(nonceBase.size == 8) { "nonce base must be 8 bytes" }
        return nonceBase + byteArrayOf(
            (index ushr 24).toByte(), (index ushr 16).toByte(),
            (index ushr 8).toByte(), index.toByte(),
        )
    }

    fun aadFor(index: Int): ByteArray =
        FORMAT.toByteArray(Charsets.UTF_8) + byteArrayOf(
            (index ushr 24).toByte(), (index ushr 16).toByte(),
            (index ushr 8).toByte(), index.toByte(),
        )

    /** Decrypt one part file into [out], streaming. Returns bytes written. */
    fun decryptPart(
        partFile: File,
        index: Int,
        key: SecretKeySpec,
        nonceBase: ByteArray,
        out: OutputStream,
    ): Long {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, key,
            GCMParameterSpec(128, nonceFor(nonceBase, index)),
        )
        cipher.updateAAD(aadFor(index))
        var written = 0L
        partFile.inputStream().buffered().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                val plain = cipher.update(buf, 0, n)
                if (plain != null && plain.isNotEmpty()) {
                    out.write(plain)
                    written += plain.size
                }
            }
            // Verifies the GCM tag; throws AEADBadTagException on a
            // wrong passphrase or corrupted part.
            val tail = cipher.doFinal()
            if (tail.isNotEmpty()) {
                out.write(tail)
                written += tail.size
            }
        }
        return written
    }

    fun sha256Hex(file: File): String =
        file.inputStream().buffered().use { sha256Hex(it) }

    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
