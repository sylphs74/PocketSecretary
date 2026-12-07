package io.github.sylphs74.pocketsecretary.backup

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * バックアップの暗号化：パスワード → Argon2id で鍵（256 bit） → AES-256-GCM。
 * ソルトとノンスは毎回ランダム。ヘッダー（KDF のパラメータなど）は AAD として認証し、改ざんを検出する。
 */
object BackupCrypto {
    /** 作成時の KDF パラメータ（メモリ 64 MiB・3 回・並列 1）。 */
    const val MEMORY_KIB = 64 * 1024
    const val ITERATIONS = 3
    const val PARALLELISM = 1

    /** 読み込み時に受け付ける上限（極端な値で端末を止められないように）。 */
    private const val MAX_MEMORY_KIB = 256 * 1024
    private const val MAX_ITERATIONS = 10
    private const val MAX_PARALLELISM = 4

    class WrongPasswordException : Exception("パスワードが違うか、ファイルが壊れている・書き換えられています")

    fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }

    fun deriveKey(password: CharArray, salt: ByteArray, memoryKiB: Int, iterations: Int, parallelism: Int): ByteArray {
        require(memoryKiB in 8 * 1024..MAX_MEMORY_KIB && iterations in 1..MAX_ITERATIONS && parallelism in 1..MAX_PARALLELISM) {
            "暗号化のパラメータが対応範囲外です"
        }
        require(salt.size in 16..64) { "暗号化のパラメータが不正です" }
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(memoryKiB)
            .withIterations(iterations)
            .withParallelism(parallelism)
            .build()
        val gen = Argon2BytesGenerator()
        gen.init(params)
        val key = ByteArray(32)
        gen.generateBytes(password, key)
        return key
    }

    fun encrypt(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return c.doFinal(plain)
    }

    fun decrypt(key: ByteArray, nonce: ByteArray, aad: ByteArray, cipher: ByteArray): ByteArray {
        require(nonce.size == 12) { "暗号化のパラメータが不正です" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return try {
            c.doFinal(cipher)
        } catch (e: AEADBadTagException) {
            throw WrongPasswordException()
        }
    }
}
