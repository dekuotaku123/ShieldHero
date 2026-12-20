package com.shieldhero.app.data.security

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * App PIN storage. The PIN is stretched with PBKDF2 and the hash + salt are kept in
 * EncryptedSharedPreferences, whose key lives in the Android Keystore.
 */
class PinStore(context: Context, fileName: String = "shield_secure") {
    @Suppress("DEPRECATION")
    private val prefs: SharedPreferences = try {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, fileName, key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (_: Exception) {
        // Keystore unavailable (rare, broken devices): fall back to private prefs. The value is still a PBKDF2 hash.
        context.getSharedPreferences("${fileName}_fallback", Context.MODE_PRIVATE)
    }

    fun hasPin(): Boolean = prefs.contains(KEY_HASH)

    fun setPin(pin: String) {
        require(isValidPin(pin)) { "PIN must be 4-12 digits" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit {
            putString(KEY_SALT, Base64.getEncoder().encodeToString(salt))
            putString(KEY_HASH, hash(pin, salt))
        }
    }

    fun verify(pin: String): Boolean {
        val salt = prefs.getString(KEY_SALT, null)?.let { Base64.getDecoder().decode(it) } ?: return false
        val expected = prefs.getString(KEY_HASH, null) ?: return false
        return MessageDigest.isEqual(hash(pin, salt).toByteArray(), expected.toByteArray())
    }

    fun clear() = prefs.edit { remove(KEY_HASH); remove(KEY_SALT) }

    companion object {
        private const val KEY_HASH = "pin_hash"
        private const val KEY_SALT = "pin_salt"

        fun isValidPin(pin: String) = pin.length in 4..12 && pin.all { it.isDigit() }

        fun hash(pin: String, salt: ByteArray): String {
            val spec = PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return Base64.getEncoder().encodeToString(bytes)
        }
    }
}
