package com.music.spotui.data.offline

/*
 * Deezer's `BF_CBC_STRIPE`: how a Deezer file is encrypted on their CDN.
 *
 * The file is cut into 2048-byte chunks and only every third one (0, 3, 6, …) is encrypted,
 * with Blowfish-CBC and the fixed IV 00 01 02 03 04 05 06 07. Every other chunk is stored as it
 * is. Each encrypted chunk is decrypted with a cipher of its own: the chaining does not carry
 * from one stripe to the next, and a cipher reused across non-adjacent chunks gives a file that
 * still starts with "fLaC" and reports the right length while every audio frame in it is noise.
 *
 * The key is the one Deezer hands out for the track (`decryptionKey`, sixteen ASCII bytes). When
 * the caller does not have it, it is derived from the track id: md5(id) as hex, then for each of
 * sixteen bytes `hex[i] ^ hex[i + 16] ^ secret[i]` with a public constant — the same sixteen
 * bytes, so both routes agree.
 *
 * The result is checked against the file's own md5, which Deezer publishes as the file's name on
 * its CDN (`md5Origin`). A wrong key cannot pass that check, which is what makes this verification
 * worth more than looking at the header.
 */

import android.util.Log
import java.io.File
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object DeezerCrypto {
    private const val TAG = "DeezerCrypto"

    /** Public constant every Deezer client carries. */
    private val SECRET = "g4el58wc0zvf9na1".toByteArray(Charsets.US_ASCII)
    private val IV = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
    private const val CHUNK = 2048

    /** md5(trackId) as hex, folded with [SECRET]: sixteen bytes, the Blowfish key. */
    fun keyFromId(trackId: String): ByteArray {
        val hex = MessageDigest.getInstance("MD5")
            .digest(trackId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .toByteArray(Charsets.US_ASCII)
        return ByteArray(16) { i -> (hex[i].toInt() xor hex[i + 16].toInt() xor SECRET[i].toInt()).toByte() }
    }

    /**
     * Decrypts [file] in place. [givenKey] is the `decryptionKey` the API returned, when there is
     * one; otherwise the key comes from [trackId]. [expectMd5] is the file's md5 as the service
     * publishes it — when given, a mismatch throws instead of keeping a broken file.
     */
    fun decryptInPlace(file: File, trackId: String, givenKey: String?, expectMd5: String?) {
        if (!file.isFile || file.length() == 0L) return
        val key = givenKey?.takeIf { it.length == 16 }?.toByteArray(Charsets.US_ASCII) ?: keyFromId(trackId)
        val out = File(file.parentFile, "${file.name}.dec")
        try {
            file.inputStream().use { input ->
                out.outputStream().use { output ->
                    val buffer = ByteArray(CHUNK)
                    var index = 0
                    while (true) {
                        var read = 0
                        while (read < CHUNK) {
                            val n = input.read(buffer, read, CHUNK - read)
                            if (n <= 0) break
                            read += n
                        }
                        if (read == 0) break
                        // A whole chunk on a stripe boundary is the only thing the cipher sees:
                        // the tail of the file and the chunks between stripes stay as they are.
                        if (index % 3 == 0 && read == CHUNK) {
                            val cipher = Cipher.getInstance("Blowfish/CBC/NoPadding")
                            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "Blowfish"), IvParameterSpec(IV))
                            output.write(cipher.doFinal(buffer, 0, CHUNK))
                        } else {
                            output.write(buffer, 0, read)
                        }
                        index++
                    }
                }
            }
            if (!looksLikeAudio(out)) throw java.io.IOException("decrypted file is not FLAC or MP4")
            if (!expectMd5.isNullOrBlank()) {
                val actual = md5Of(out)
                if (!actual.equals(expectMd5, ignoreCase = true)) {
                    throw java.io.IOException("decrypted file does not match its md5 ($actual, expected $expectMd5)")
                }
            }
            if (!out.renameTo(file)) {
                file.delete()
                if (!out.renameTo(file)) throw java.io.IOException("could not replace the encrypted file")
            }
            Log.i(TAG, "track $trackId decrypted, ${file.length()} bytes")
        } catch (e: Exception) {
            Log.w(TAG, "track $trackId: decryption failed: ${e.message}")
            out.delete()
            throw e
        }
    }

    private fun md5Of(file: File): String {
        val digest = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** "fLaC", an ID3 tag, or an MP4 (the "ftyp" box at offset 4). */
    private fun looksLikeAudio(file: File): Boolean {
        val head = ByteArray(12)
        val n = file.inputStream().use { it.read(head) }
        if (n < 4) return false
        val flac = head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() &&
            head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte()
        val id3 = head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()
        val mp4 = n >= 8 && String(head, 4, 4, Charsets.US_ASCII) == "ftyp"
        return flac || id3 || mp4
    }
}
