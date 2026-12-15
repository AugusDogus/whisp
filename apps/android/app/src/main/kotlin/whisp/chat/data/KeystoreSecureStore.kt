package whisp.chat.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import whisp.chat.core.SecureStore
import whisp.chat.core.SecureStoreException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * [SecureStore] for whisp-core: values are sealed with an AES-256-GCM key that never
 * leaves the Android Keystore and written to backup-excluded app storage.
 *
 * The key is usable once the device has been unlocked after boot, so background
 * sends (WorkManager, usually with the screen locked) can read the session and the
 * MLS storage key, matching iOS `AfterFirstUnlockThisDeviceOnly`. Values written by
 * the first builds (format 1, key requiring an unlocked device) are moved to the
 * current key the first time they are read while unlocked.
 */
class KeystoreSecureStore(context: Context) : SecureStore by EncryptedFileStore(
    directory = File(context.noBackupFilesDir, "secure-store"),
    cipher = KeystoreCipher(alias = "whisp.core.secure-store.v2", createIfMissing = true),
    legacyCiphers = mapOf(
        1.toByte() to KeystoreCipher(alias = "whisp.core.secure-store.v1", createIfMissing = false),
    ),
)

/** Seals and opens values. Implementations throw [SecureStoreException]. */
interface ValueCipher {
    /** Returns `iv || ciphertext || tag`. */
    fun seal(plaintext: ByteArray, associatedData: ByteArray): ByteArray

    fun open(sealed: ByteArray, associatedData: ByteArray): ByteArray
}

/** Optional zero-copy decryption from a slice of an existing buffer. */
internal interface SliceValueCipher : ValueCipher {
    fun openSlice(buffer: ByteArray, offset: Int, length: Int, associatedData: ByteArray): ByteArray
}

/**
 * One file per key, named by the key's SHA-256 so key names never touch the file
 * system. The key name is bound as associated data, so swapping files between keys
 * fails authentication instead of returning another key's value.
 *
 * Each file starts with a format byte naming the cipher that sealed it: writes use
 * [cipher] and [currentFormat]; files in an older format are opened with the
 * matching [legacyCiphers] entry and rewritten with [cipher].
 */
class EncryptedFileStore(
    private val directory: File,
    private val cipher: ValueCipher,
    private val legacyCiphers: Map<Byte, ValueCipher> = emptyMap(),
    private val currentFormat: Byte = CURRENT_FORMAT,
) : SecureStore {
    private val lock = Any()
    private val files = HashMap<String, File>(8)
    private val aads = HashMap<String, ByteArray>(8)
    private var directoryReady = false

    override fun get(key: String): ByteArray? = synchronized(lock) {
        val file = fileFor(key)
        val bytes = try {
            // Only absence means signed out. An inaccessible session must surface a storage error.
            Files.readAllBytes(file.toPath())
        } catch (_: NoSuchFileException) {
            return null
        } catch (e: IOException) {
            throw failure("read", key, e)
        }
        val format = bytes.firstOrNull()
        val aad = associatedData(key)
        if (format == currentFormat) return openBuffer(cipher, bytes, aad)
        val legacy = legacyCiphers[format] ?: throw SecureStoreException.Failure(
            "Secure item has an unknown format (version $format). It was left in place.",
        )
        val value = openBuffer(legacy, bytes, aad)
        // Best effort: a failed rewrite leaves the legacy file, readable next time.
        try {
            write(key, value)
        } catch (_: SecureStoreException) {
        }
        value
    }

    private fun openBuffer(active: ValueCipher, bytes: ByteArray, aad: ByteArray): ByteArray =
        if (active is SliceValueCipher) {
            active.openSlice(bytes, 1, bytes.size - 1, aad)
        } else {
            active.open(bytes.copyOfRange(1, bytes.size), aad)
        }

    override fun set(key: String, value: ByteArray): Unit = synchronized(lock) { write(key, value) }

    private fun write(key: String, value: ByteArray) {
        val sealed = cipher.seal(value, associatedData(key))
        val target = fileFor(key)
        val temporary = File(directory, "${target.name}.tmp")
        val raw = ByteArray(1 + sealed.size)
        raw[0] = currentFormat
        System.arraycopy(sealed, 0, raw, 1, sealed.size)
        try {
            if (!directoryReady) {
                if (!directory.isDirectory && !directory.mkdirs()) {
                    throw IOException("Could not create ${directory.name}")
                }
                directoryReady = true
            }
            FileOutputStream(temporary).use { output ->
                output.write(raw)
                output.fd.sync()
            }
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: IOException) {
            temporary.delete()
            throw failure("write", key, e)
        }
    }

    override fun delete(key: String): Unit = synchronized(lock) {
        try {
            Files.deleteIfExists(fileFor(key).toPath())
        } catch (e: IOException) {
            throw failure("delete", key, e)
        }
    }

    private fun fileFor(key: String): File = files.getOrPut(key) { File(directory, "${sha256Hex(key)}.bin") }

    private fun associatedData(key: String): ByteArray =
        aads.getOrPut(key) { "whisp.secure-store.v1:$key".toByteArray() }

    private fun failure(operation: String, key: String, cause: Exception) = SecureStoreException.Failure(
        "Could not $operation secure item ${sha256Hex(key).take(8)}: ${cause.javaClass.simpleName}. " +
            "Check free storage; existing items were not modified.",
    )

    private companion object {
        /** Format 1: sealed by the first builds' unlock-required key. */
        const val CURRENT_FORMAT: Byte = 2

        fun sha256Hex(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}

/**
 * AES-256-GCM with a non-exportable Android Keystore key, usable after the first
 * unlock since boot (no unlocked-device or user-authentication requirement), like
 * the Keychain's `AfterFirstUnlockThisDeviceOnly`. Before the first unlock the
 * credential-encrypted storage holding the files is unavailable anyway; a key that
 * still demands authentication surfaces as [SecureStoreException.Locked], which
 * Rust reports as `ProtectedDataUnavailable`.
 *
 * With [createIfMissing] false (a legacy key kept only to read old values), a
 * missing key is a failure instead of a new key.
 */
class KeystoreCipher(private val alias: String, private val createIfMissing: Boolean) : SliceValueCipher {
    @Volatile
    private var cachedKey: SecretKey? = null
    private val keyLock = Any()

    override fun seal(plaintext: ByteArray, associatedData: ByteArray): ByteArray = guarded("seal") {
        val cipher = threadCipher()
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(associatedData)
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "Keystore produced a ${iv.size}-byte IV" }
        val ciphertext = cipher.doFinal(plaintext)
        val out = ByteArray(IV_BYTES + ciphertext.size)
        System.arraycopy(iv, 0, out, 0, IV_BYTES)
        System.arraycopy(ciphertext, 0, out, IV_BYTES, ciphertext.size)
        out
    }

    override fun open(sealed: ByteArray, associatedData: ByteArray): ByteArray =
        openSlice(sealed, 0, sealed.size, associatedData)

    override fun openSlice(buffer: ByteArray, offset: Int, length: Int, associatedData: ByteArray): ByteArray = guarded("open") {
        if (length <= IV_BYTES) {
            throw SecureStoreException.Failure("Secure item is truncated. It was left in place.")
        }
        val cipher = threadCipher()
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, buffer, offset, IV_BYTES))
        cipher.updateAAD(associatedData)
        cipher.doFinal(buffer, offset + IV_BYTES, length - IV_BYTES)
    }

    private fun threadCipher(): Cipher {
        val existing = cipherCache.get()
        if (existing != null) return existing
        return Cipher.getInstance(TRANSFORMATION).also { cipherCache.set(it) }
    }

    private fun key(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(keyLock) {
            cachedKey?.let { return it }
            val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(alias, null) as? SecretKey
            val resolved = if (existing != null) {
                existing
            } else {
                if (!createIfMissing) {
                    throw SecureStoreException.Failure("Keystore key $alias is gone; the item it sealed cannot be read.")
                }
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
                generator.init(
                    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
                generator.generateKey()
            }
            cachedKey = resolved
            resolved
        }
    }

    private inline fun <T> guarded(operation: String, block: () -> T): T = try {
        block()
    } catch (e: SecureStoreException) {
        throw e
    } catch (e: UserNotAuthenticatedException) {
        cachedKey = null
        cipherCache.remove()
        throw SecureStoreException.Locked()
    } catch (e: AEADBadTagException) {
        throw SecureStoreException.Failure(
            "Secure item failed authentication during $operation; it is corrupt or the Keystore key was reset. " +
                "It was left in place; signing out clears it.",
        )
    } catch (e: GeneralSecurityException) {
        cachedKey = null
        cipherCache.remove()
        throw SecureStoreException.Failure("Keystore $operation failed: ${e.javaClass.simpleName}.")
    } catch (e: IllegalStateException) {
        cachedKey = null
        cipherCache.remove()
        throw SecureStoreException.Failure("Keystore $operation failed: ${e.message}.")
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val cipherCache = ThreadLocal<Cipher>()
    }
}
