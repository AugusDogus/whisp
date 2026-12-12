package whisp.chat.migration

import android.content.Context
import android.security.keystore.UserNotAuthenticatedException
import android.util.Base64
import org.json.JSONException
import org.json.JSONObject
import whisp.chat.core.LegacySecureItem
import whisp.chat.core.LegacySecureItems
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Android Keystore access, injectable so tests can use software keys. */
interface ExpoKeys {
    fun secretKey(alias: String): SecretKey?

    fun delete(alias: String)
}

object AndroidKeystoreKeys : ExpoKeys {
    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override fun secretKey(alias: String): SecretKey? = keyStore().getKey(alias, null) as? SecretKey

    override fun delete(alias: String) {
        val keyStore = keyStore()
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }
}

/**
 * Reads and deletes what the shipping Expo app stored through expo-secure-store 15
 * (`node_modules/expo-secure-store/android/.../SecureStoreModule.kt`, `AESEncryptor.kt`):
 *
 * - SharedPreferences file `SecureStore`, entry `<keychainService>-<key>` (whisp never
 *   set `keychainService`, so `key_v1-<key>`), or `<key>` for items written before
 *   keychain-aware keys existed.
 * - The entry is JSON `{ct, iv, tlen, scheme: "aes", usesKeystoreSuffix,
 *   keystoreAlias, requireAuthentication}`: `ct` and `iv` Base64, AES-256-GCM with
 *   `tlen` tag bits, the UTF-8 value as plaintext.
 * - The AES key is the Android Keystore entry `AES/GCM/NoPadding:key_v1:keystoreUnauthenticated`
 *   (`usesKeystoreSuffix`), or `AES/GCM/NoPadding:key_v1` for older items.
 *
 * Items with `requireAuthentication` are never read (whisp never wrote one; reading
 * would need a biometric prompt). The RSA `hybrid` scheme was only written below
 * API 23, which the Expo app never supported, so such items count as unreadable.
 */
class ExpoSecureStore(
    private val context: Context,
    private val keys: ExpoKeys = AndroidKeystoreKeys,
) {
    /**
     * Every readable item; a `key_v1-` entry wins over an older one for the same key.
     * An item that fails to decrypt is listed as unreadable on its own. Only a locked
     * Keystore, or a failure reading the preferences file itself, ends the read.
     */
    fun readAll(): LegacySecureItems {
        val current = sortedMapOf<String, String>()
        val older = sortedMapOf<String, String>()
        val unreadable = sortedSetOf<String>()
        for ((preference, raw) in preferences().all) {
            val name = keyName(preference) ?: continue
            val item = (raw as? String)?.let(::parse)
            if (item == null) {
                unreadable += name.key
                continue
            }
            if (item.optBoolean(REQUIRE_AUTHENTICATION, false)) continue
            val value = try {
                decrypt(item)
            } catch (e: UserNotAuthenticatedException) {
                return LegacySecureItems.Locked
            } catch (e: GeneralSecurityException) {
                null
            } catch (e: JSONException) {
                null
            } catch (e: RuntimeException) {
                // Per item: a Keystore `ProviderException`, bad Base64 (`IllegalArgumentException`),
                // or a cipher in a bad state makes this item unreadable, not the whole read.
                null
            }
            when {
                value == null -> unreadable += name.key
                name.current -> current[name.key] = value
                else -> older[name.key] = value
            }
        }
        val values = older + current
        return LegacySecureItems.Read(
            items = values.map { (key, value) -> LegacySecureItem(key, value) },
            unreadableKeys = unreadable.filterNot(values::containsKey),
        )
    }

    /**
     * Deletes every expo-secure-store item except [retained] keys. When nothing is
     * retained, also drops the preferences file and Expo's Keystore keys.
     */
    fun deleteAll(retained: Set<String>) {
        val preferences = preferences()
        val editor = preferences.edit()
        var kept = false
        for (preference in preferences.all.keys) {
            if (keyName(preference)?.key in retained) kept = true else editor.remove(preference)
        }
        check(editor.commit()) { "Deleting the previous whisp app's secure items failed; they were left in place." }
        if (!kept) {
            context.deleteSharedPreferences(PREFERENCES)
            for (alias in ALIASES) keys.delete(alias)
        }
    }

    private fun preferences() = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private class KeyName(val key: String, val current: Boolean)

    private fun keyName(preference: String): KeyName? = when {
        preference.startsWith(CURRENT_PREFIX) -> KeyName(preference.removePrefix(CURRENT_PREFIX), current = true)
        // `<otherService>-<key>` entries are not whisp's; `<key>` alone is the oldest format.
        preference.isEmpty() -> null
        else -> KeyName(preference, current = false)
    }

    private fun parse(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (e: JSONException) {
        null
    }

    private fun decrypt(item: JSONObject): String? {
        if (item.optString(SCHEME) != AES_SCHEME) return null
        val service = item.optString(KEYSTORE_ALIAS, KEYCHAIN_SERVICE).ifEmpty { KEYCHAIN_SERVICE }
        if (service != KEYCHAIN_SERVICE) return null
        val alias = if (item.optBoolean(USES_KEYSTORE_SUFFIX, false)) UNAUTHENTICATED_ALIAS else LEGACY_ALIAS
        val key = keys.secretKey(alias) ?: return null
        val tagBits = item.getInt(TAG_LENGTH)
        if (tagBits < MIN_TAG_BITS) return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(tagBits, Base64.decode(item.getString(IV), Base64.DEFAULT)),
        )
        return String(cipher.doFinal(Base64.decode(item.getString(CIPHERTEXT), Base64.DEFAULT)), Charsets.UTF_8)
    }

    companion object {
        const val PREFERENCES = "SecureStore"
        const val KEYCHAIN_SERVICE = "key_v1"
        private const val CURRENT_PREFIX = "$KEYCHAIN_SERVICE-"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val UNAUTHENTICATED_ALIAS = "$TRANSFORMATION:$KEYCHAIN_SERVICE:keystoreUnauthenticated"
        const val LEGACY_ALIAS = "$TRANSFORMATION:$KEYCHAIN_SERVICE"
        private val ALIASES = listOf(
            UNAUTHENTICATED_ALIAS,
            "$TRANSFORMATION:$KEYCHAIN_SERVICE:keystoreAuthenticated",
            LEGACY_ALIAS,
        )
        private const val SCHEME = "scheme"
        private const val AES_SCHEME = "aes"
        private const val KEYSTORE_ALIAS = "keystoreAlias"
        private const val USES_KEYSTORE_SUFFIX = "usesKeystoreSuffix"
        private const val REQUIRE_AUTHENTICATION = "requireAuthentication"
        private const val CIPHERTEXT = "ct"
        private const val IV = "iv"
        private const val TAG_LENGTH = "tlen"
        private const val MIN_TAG_BITS = 96
    }
}
