package com.inknotes.app.ui

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.inknotes.app.R
import com.inknotes.app.model.BiometricStore
import com.inknotes.app.model.Lock
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Fingerprint / face unlock for passwords, as a faster way in; the password always still works.
 *
 * After a password has been typed, its lock's key (the one that decrypts the notes) can be
 * sealed with an AES key that lives in the phone's secure hardware (Android Keystore) and can
 * be used only right after a strong fingerprint or face check. Unlocking then asks for that
 * check and unseals the lock's key, skipping the slow password stretching. Nothing that opens
 * the notes is stored in the clear, and the sealed keys (biometric.json) are never backed up:
 * a Keystore key can't leave the phone. Adding a new fingerprint makes Android void the
 * hardware key, so a newly added finger can't open anything until the password is typed again.
 */
object BiometricUnlock {
    private const val ALIAS = "inknotes_unlock_v1"
    private const val FILE = "biometric.json"
    private const val IV_BYTES = 12

    private fun file(c: Context) = File(c.filesDir, FILE)

    @Synchronized
    private fun load(c: Context): BiometricStore =
        BiometricStore.fromJson(runCatching { file(c).readText() }.getOrNull())

    @Synchronized
    private fun save(c: Context, s: BiometricStore) {
        val f = file(c)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(s.toJson())
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    /** The phone has a strong fingerprint / face sensor with a finger or face set up. */
    fun supported(c: Context): Boolean =
        BiometricManager.from(c).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /** Can the phone do it at all (sensor present, maybe nothing enrolled yet)? */
    fun hasHardware(c: Context): Boolean =
        BiometricManager.from(c).canAuthenticate(BIOMETRIC_STRONG) != BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE &&
            BiometricManager.from(c).canAuthenticate(BIOMETRIC_STRONG) != BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED

    fun isOn(c: Context): Boolean = !load(c).off

    /** Turning it off forgets every sealed key and the hardware key. */
    fun setOn(c: Context, on: Boolean) {
        if (!on) deleteHardwareKey()
        save(c, if (on) BiometricStore() else BiometricStore(off = true))
    }

    fun canUnlock(c: Context, keyId: String): Boolean {
        val s = load(c)
        return !s.off && s.has(keyId) && supported(c)
    }

    /** Forget sealed keys of passwords that were changed or removed. */
    fun prune(c: Context, liveKeyIds: Set<String>) {
        val s = load(c)
        if (s.prune(liveKeyIds)) save(c, s)
    }

    private fun forget(c: Context, keyId: String) {
        val s = load(c)
        s.sealed.remove(keyId)
        save(c, s)
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun deleteHardwareKey() {
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    private fun hardwareKey(create: Boolean): SecretKey? {
        (keyStore().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                // Every use needs its own fresh fingerprint / face check.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    private fun prompt(a: AppCompatActivity, title: CharSequence, subtitle: CharSequence?, negative: Int) =
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .apply { if (!subtitle.isNullOrBlank()) setSubtitle(subtitle) }
            .setNegativeButtonText(a.getString(negative))
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .build()

    /**
     * Ask for a fingerprint / face to open [lock]. [onKey] gets the lock's key; [onPassword]
     * runs when the person would rather type the password or it can't be used (too many tries,
     * a new fingerprint added); [onCancel] when they back out.
     */
    fun unlock(
        a: AppCompatActivity,
        lock: Lock,
        title: CharSequence,
        subtitle: CharSequence?,
        onKey: (ByteArray) -> Unit,
        onPassword: () -> Unit,
        onCancel: () -> Unit,
    ) {
        val sealed = load(a).sealed[lock.keyId]?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        if (sealed == null || sealed.size <= IV_BYTES) return onPassword()
        val cipher = try {
            val key = hardwareKey(create = false) ?: throw IllegalStateException("no key")
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV_BYTES))
                updateAAD(lock.keyId.toByteArray(Charsets.UTF_8))
            }
        } catch (e: KeyPermanentlyInvalidatedException) {
            // A fingerprint or face was added or removed: everything must be set up again.
            deleteHardwareKey()
            val s = load(a)
            s.sealed.clear()
            save(a, s)
            Toast.makeText(a, R.string.biometric_reset, Toast.LENGTH_LONG).show()
            return onPassword()
        } catch (e: Exception) {
            forget(a, lock.keyId)
            return onPassword()
        }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val key = runCatching { result.cryptoObject?.cipher?.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES) }.getOrNull()
                if (key == null || key.size != com.inknotes.app.model.Crypto.KEY_BYTES) {
                    forget(a, lock.keyId)
                    onPassword()
                } else {
                    onKey(key)
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                when (errorCode) {
                    BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_CANCELED -> onCancel()
                    // "Use password", too many tries, no sensor right now…: the password.
                    else -> onPassword()
                }
            }
        }
        BiometricPrompt(a, ContextCompat.getMainExecutor(a), callback)
            .authenticate(prompt(a, title, subtitle, R.string.biometric_use_password), BiometricPrompt.CryptoObject(cipher))
    }

    /**
     * Just after [lock]'s password was typed: offer (once per password) to open it with a
     * fingerprint / face from now on. [then] runs when that is settled either way.
     */
    fun offer(a: AppCompatActivity, lock: Lock, key: ByteArray, name: CharSequence?, then: () -> Unit) {
        val s = load(a)
        if (s.off || s.has(lock.keyId) || lock.keyId in s.declined || !supported(a)) return then()
        val keyCopy = key.copyOf()
        var settled = false
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.biometric_offer_title)
            .setMessage(if (name.isNullOrBlank()) a.getString(R.string.biometric_offer_msg_plain) else a.getString(R.string.biometric_offer_msg, name))
            .setPositiveButton(R.string.biometric_offer_yes) { _, _ ->
                settled = true
                enroll(a, lock, keyCopy, then)
            }
            .setNegativeButton(R.string.biometric_offer_no) { _, _ ->
                settled = true
                val st = load(a)
                st.declined += lock.keyId
                save(a, st)
                keyCopy.fill(0)
                then()
            }
            .setOnDismissListener { if (!settled) { keyCopy.fill(0); then() } }
            .show()
    }

    private fun enroll(a: AppCompatActivity, lock: Lock, key: ByteArray, then: () -> Unit) {
        val cipher = try {
            val hw = try {
                hardwareKey(create = true)
            } catch (e: KeyPermanentlyInvalidatedException) {
                deleteHardwareKey()
                hardwareKey(create = true)
            } ?: throw IllegalStateException("no key")
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                try {
                    init(Cipher.ENCRYPT_MODE, hw)
                } catch (e: KeyPermanentlyInvalidatedException) {
                    // Fingerprints changed since the key was made: start over with a new one.
                    deleteHardwareKey()
                    load(a).let { s -> s.sealed.clear(); save(a, s) }
                    init(Cipher.ENCRYPT_MODE, hardwareKey(create = true))
                }
                updateAAD(lock.keyId.toByteArray(Charsets.UTF_8))
            }
        } catch (e: Exception) {
            Toast.makeText(a, R.string.biometric_failed, Toast.LENGTH_LONG).show()
            key.fill(0)
            return then()
        }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val c = result.cryptoObject?.cipher
                val sealed = runCatching { c!!.iv + c.doFinal(key) }.getOrNull()
                key.fill(0)
                if (sealed == null || c!!.iv.size != IV_BYTES) {
                    Toast.makeText(a, R.string.biometric_failed, Toast.LENGTH_LONG).show()
                } else {
                    val s = load(a)
                    s.sealed[lock.keyId] = Base64.getEncoder().encodeToString(sealed)
                    s.declined -= lock.keyId
                    save(a, s)
                    Toast.makeText(a, R.string.biometric_on, Toast.LENGTH_SHORT).show()
                }
                then()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                key.fill(0)
                then()
            }
        }
        BiometricPrompt(a, ContextCompat.getMainExecutor(a), callback)
            .authenticate(prompt(a, a.getString(R.string.biometric_offer_title), null, android.R.string.cancel), BiometricPrompt.CryptoObject(cipher))
    }
}
