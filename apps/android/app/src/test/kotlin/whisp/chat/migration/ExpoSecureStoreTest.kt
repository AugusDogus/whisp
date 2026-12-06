package whisp.chat.migration

import android.app.Application
import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.LegacySecureItem
import whisp.chat.core.LegacySecureItems
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Software stand-ins for the Android Keystore entries expo-secure-store creates. */
class SoftwareKeys : ExpoKeys {
    val entries = mutableMapOf<String, SecretKey>()

    fun create(alias: String): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { entries[alias] = it }

    override fun secretKey(alias: String): SecretKey? = entries[alias]

    override fun delete(alias: String) {
        entries.remove(alias)
    }
}

/**
 * Writes SharedPreferences entries exactly like expo-secure-store 15:
 * `AESEncryptor.createEncryptedItem` (fresh IV from the cipher, `ct`/`iv` Base64
 * `NO_WRAP`, `tlen`), then `setItemImpl` (`scheme`) and `saveEncryptedItem`
 * (`usesKeystoreSuffix`, `keystoreAlias`, `requireAuthentication`) under `key_v1-<key>`.
 */
class ExpoSecureStoreFixture(private val context: Context, val keys: SoftwareKeys = SoftwareKeys()) {
    private val prefs = context.getSharedPreferences("SecureStore", Context.MODE_PRIVATE)

    fun set(key: String, value: String, legacy: Boolean = false, requireAuthentication: Boolean = false) {
        val alias = when {
            legacy -> ExpoSecureStore.LEGACY_ALIAS
            requireAuthentication -> "AES/GCM/NoPadding:key_v1:keystoreAuthenticated"
            else -> ExpoSecureStore.UNAUTHENTICATED_ALIAS
        }
        val secret = keys.secretKey(alias) ?: keys.create(alias)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        val gcm = cipher.parameters.getParameterSpec(GCMParameterSpec::class.java)
        val item = JSONObject()
            .put("ct", Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
            .put("iv", Base64.encodeToString(gcm.iv, Base64.NO_WRAP))
            .put("tlen", gcm.tLen)
            .put("scheme", "aes")
        val preference = if (legacy) {
            key
        } else {
            item.put("usesKeystoreSuffix", true)
                .put("keystoreAlias", "key_v1")
                .put("requireAuthentication", requireAuthentication)
            "key_v1-$key"
        }
        assertTrue(prefs.edit().putString(preference, item.toString()).commit())
    }

    fun preferenceKeys(): Set<String> = prefs.all.keys

    val store get() = ExpoSecureStore(context, keys)
}

private fun LegacySecureItems.asMap(): Map<String, String> =
    (this as LegacySecureItems.Read).items.associate { it.key to it.value }

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ExpoSecureStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixture = ExpoSecureStoreFixture(context)

    @Test
    fun `reads expo-secure-store items preferring the keychain-aware entry`() {
        val jar = """{"better-auth.session_token":{"value":"t.s","expires":null}}"""
        fixture.set("whisp_cookie", jar)
        fixture.set("whisp.mls.v1.dXNlci0x", "AGE-SECRET-KEY-1TEST")
        fixture.set("whisp_cookie", "stale", legacy = true)
        fixture.set("old_only", "legacy value", legacy = true)
        fixture.set("biometric", "never read", requireAuthentication = true)

        val read = fixture.store.readAll()

        assertEquals(
            mapOf("whisp_cookie" to jar, "whisp.mls.v1.dXNlci0x" to "AGE-SECRET-KEY-1TEST", "old_only" to "legacy value"),
            read.asMap(),
        )
        assertEquals(emptyList<String>(), (read as LegacySecureItems.Read).unreadableKeys)
    }

    @Test
    fun `an item whose Keystore key is gone is reported unreadable, not dropped`() {
        fixture.set("whisp.mls.v1.a", "key")
        fixture.keys.delete(ExpoSecureStore.UNAUTHENTICATED_ALIAS)

        val read = fixture.store.readAll() as LegacySecureItems.Read

        assertEquals(emptyList<LegacySecureItem>(), read.items)
        assertEquals(listOf("whisp.mls.v1.a"), read.unreadableKeys)
    }

    @Test
    fun `an install without the Expo app reads nothing`() {
        assertEquals(LegacySecureItems.Read(emptyList(), emptyList()), fixture.store.readAll())
    }

    @Test
    fun `deleting keeps retained keys and their Keystore key`() {
        fixture.set("whisp_cookie", "{}")
        fixture.set("whisp.mls.v1.kept", "key")
        fixture.set("old", "x", legacy = true)

        fixture.store.deleteAll(setOf("whisp.mls.v1.kept"))

        assertEquals(setOf("key_v1-whisp.mls.v1.kept"), fixture.preferenceKeys())
        assertTrue(ExpoSecureStore.UNAUTHENTICATED_ALIAS in fixture.keys.entries)
        assertEquals(mapOf("whisp.mls.v1.kept" to "key"), fixture.store.readAll().asMap())
    }

    @Test
    fun `deleting everything also drops Expo's Keystore keys`() {
        fixture.set("whisp_cookie", "{}")
        fixture.set("old", "x", legacy = true)

        fixture.store.deleteAll(emptySet())
        fixture.store.deleteAll(emptySet())

        assertEquals(emptySet<String>(), fixture.preferenceKeys())
        assertFalse(ExpoSecureStore.UNAUTHENTICATED_ALIAS in fixture.keys.entries)
        assertFalse(ExpoSecureStore.LEGACY_ALIAS in fixture.keys.entries)
    }

    @Test
    fun `the install reads Expo's document and cache directories`() {
        fixture.set("whisp_cookie", "{}")
        val install = ExpoInstall(context, fixture.store, fixture.keys).read()

        assertEquals(context.filesDir.absolutePath, install.documentDir)
        assertEquals(context.cacheDir.absolutePath, install.cacheDir)
        assertEquals(null, install.sendReceiptDir)
        assertEquals(mapOf("whisp_cookie" to "{}"), install.secureItems.asMap())
    }

    @Test
    fun `a Keystore failure on one item makes only that item unreadable`() {
        fixture.set("whisp_cookie", "{}")
        fixture.set("whisp.mls.v1.old", "legacy key", legacy = true)
        // A ProviderException (a RuntimeException) from the Keystore for the older alias only.
        val keys = object : ExpoKeys {
            override fun secretKey(alias: String): SecretKey? =
                if (alias == ExpoSecureStore.LEGACY_ALIAS) {
                    throw java.security.ProviderException("keystore hiccup")
                } else {
                    fixture.keys.secretKey(alias)
                }

            override fun delete(alias: String) = Unit
        }

        val read = ExpoSecureStore(context, keys).readAll() as LegacySecureItems.Read

        assertEquals(listOf(LegacySecureItem("whisp_cookie", "{}")), read.items)
        assertEquals(listOf("whisp.mls.v1.old"), read.unreadableKeys)
    }

    @Test
    fun `a failing secure store read makes the secure items unavailable instead of throwing`() {
        val failing = object : android.content.ContextWrapper(context) {
            override fun getSharedPreferences(name: String?, mode: Int): android.content.SharedPreferences =
                throw IllegalStateException("preferences hiccup")
        }

        val install = ExpoInstall(failing, ExpoSecureStore(failing, fixture.keys), fixture.keys).read()

        val items = install.secureItems
        assertTrue("$items", items is LegacySecureItems.Unavailable)
        assertFalse((items as LegacySecureItems.Unavailable).reason.contains("preferences hiccup"))
    }

    @Test
    fun `retiring removes the Expo send vault and upload store`() {
        fixture.set("whisp_cookie", "{}")
        fixture.keys.create(ExpoInstall.SEND_VAULT)
        context.getSharedPreferences(ExpoInstall.SEND_VAULT, Context.MODE_PRIVATE).edit().putString("config", "x").commit()
        context.getSharedPreferences(ExpoInstall.UPLOAD_STORE, Context.MODE_PRIVATE).edit().putString("tasks", "{}").commit()

        ExpoInstall(context, fixture.store, fixture.keys).retire(emptySet())

        assertEquals(emptySet<String>(), fixture.preferenceKeys())
        assertFalse(ExpoInstall.SEND_VAULT in fixture.keys.entries)
        assertTrue(context.getSharedPreferences(ExpoInstall.SEND_VAULT, Context.MODE_PRIVATE).all.isEmpty())
        assertTrue(context.getSharedPreferences(ExpoInstall.UPLOAD_STORE, Context.MODE_PRIVATE).all.isEmpty())
    }
}
