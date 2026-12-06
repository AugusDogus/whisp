package whisp.chat.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import whisp.chat.core.SecureStoreException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

class EncryptedFileStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** The same AES-GCM construction as [KeystoreCipher], with a software key. */
    private class SoftwareCipher : ValueCipher {
        private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun seal(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(associatedData)
            return iv + cipher.doFinal(plaintext)
        }

        override fun open(sealed: ByteArray, associatedData: ByteArray): ByteArray = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12))
            cipher.updateAAD(associatedData)
            cipher.doFinal(sealed, 12, sealed.size - 12)
        } catch (e: AEADBadTagException) {
            throw SecureStoreException.Failure("authentication failed")
        }
    }

    private val directory by lazy { folder.newFolder("secure") }
    private val store by lazy { EncryptedFileStore(directory, SoftwareCipher()) }

    @Test
    fun `round trips and replaces values`() {
        store.set("whisp.core.session.v1", "first".toByteArray())
        store.set("whisp.core.session.v1", "second".toByteArray())

        assertArrayEquals("second".toByteArray(), store.get("whisp.core.session.v1"))
    }

    @Test
    fun `missing keys read as null and delete succeeds`() {
        assertNull(store.get("absent"))
        store.delete("absent")
    }

    @Test
    fun `delete removes the value`() {
        store.set("k", byteArrayOf(1, 2, 3))
        store.delete("k")
        assertNull(store.get("k"))
    }

    @Test
    fun `values are not stored in plaintext and file names hide keys`() {
        store.set("whisp.core.session.v1", "cookie=secret".toByteArray())

        val files = directory.listFiles().orEmpty()
        assertTrue(files.none { it.name.contains("session") })
        assertTrue(files.none { String(it.readBytes()).contains("secret") })
    }

    @Test(expected = SecureStoreException.Failure::class)
    fun `a value moved to another key fails authentication`() {
        store.set("a", "alpha".toByteArray())
        store.set("b", "beta".toByteArray())
        val files = directory.listFiles().orEmpty().sortedBy { it.name }
        val (first, second) = files
        val firstBytes = first.readBytes()
        first.writeBytes(second.readBytes())
        second.writeBytes(firstBytes)

        store.get("a")
    }
}
