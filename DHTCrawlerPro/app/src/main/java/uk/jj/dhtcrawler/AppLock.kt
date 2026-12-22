// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** App lock settings (Pro). The lock is the catalogue password: see [CatalogueKey]. Off by default. */
class LockStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("app_security", Context.MODE_PRIVATE)
    val enabled get() = CatalogueKey.passwordOn(context)
    val biometric get() = CatalogueBiometrics.enrolled(context)
    val timeout get() = prefs.getLong("timeout", 30_000L).coerceIn(0, 300_000L)
    fun setTimeout(value: Long) { prefs.edit().putLong("timeout", value.coerceIn(0, 300_000L)).apply() }
    val eraseAfterTen get() = CatalogueKey.guard(context).eraseEnabled
    fun setEraseAfterTen(on: Boolean) = CatalogueKey.guard(context).setErase(on)
    companion object {
        fun biometricAvailable(context: Context): Boolean = Build.VERSION.SDK_INT >= 30 && try { context.getSystemService(BiometricManager::class.java).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS } catch (_: Exception) { false }
    }
}

/**
 * Optional fingerprint or face unlock, as in the Torus File Manager vault: the catalogue key is
 * wrapped by an Android Keystore key that only works after a strong biometric check, and that key is
 * invalidated if a new fingerprint or face is added to the phone.
 */
object CatalogueBiometrics {
    private const val ALIAS = "dhtcrawlerpro-biometric-v1"
    private fun saved(c: Context) = File(c.filesDir, "catalogue-biometric")
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private data class Prompt(val owner:Activity, val signal:CancellationSignal)
    @Volatile private var active: Prompt? = null
    fun enrolled(c: Context) = saved(c).let { it.isFile && it.length() == 60L }
    fun forget(c: Context): Boolean {
        var ok = true
        val f = saved(c)
        for (file in listOf(f, File(f.parentFile, "catalogue-biometric.new"))) {
            if (file.exists() && (!file.delete() || file.exists())) ok = false
        }
        return try {
            val ks = store()
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
            ok && !ks.containsAlias(ALIAS)
        } catch (_: Exception) { false }
    }
    fun cancel(owner:Activity?=null) {
        val request = active ?: return
        if (owner != null && request.owner !== owner) return
        active = null
        request.signal.cancel()
    }
    private const val USE_PASSWORD = "Use your password to continue."

    /** Null is emitted only after a verified enrolment write. */
    @android.annotation.TargetApi(30)
    fun enroll(activity: Activity, onResult: (String?) -> Unit) {
        try {
            require(Build.VERSION.SDK_INT >= 30 && LockStore.biometricAvailable(activity)) { "Set up a fingerprint or face unlock on this phone first." }
            val session = CatalogueKey.generation
            require(CatalogueKey.isCurrent(session) && !CatalogueKey.uiLocked && CatalogueKey.passwordOn(activity)) { "Unlock the catalogue and turn on the password first." }
            check(forget(activity)) { "Could not clear the previous enrolment. Try again." }
            val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).setUserAuthenticationRequired(true)
                    .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG).setInvalidatedByBiometricEnrollment(true).build())
            }.generateKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            prompt(activity, "Turn on fingerprint or face unlock", cipher, "Cancel") { c, error ->
                if (c == null) { forget(activity); onResult(error ?: "Biometric setup cancelled."); return@prompt }
                val failure = try {
                    synchronized(CatalogueKey) {
                        check(CatalogueKey.isCurrent(session) && !CatalogueKey.uiLocked && CatalogueKey.passwordOn(activity))
                        val clear = CatalogueKey.keyForWrapping()
                        try {
                            val f = saved(activity)
                            val staging = File(f.parentFile, "catalogue-biometric.new")
                            val encoded = c.iv + c.doFinal(clear)
                            check(encoded.size == 60)
                            try {
                                java.io.FileOutputStream(staging).use { it.write(encoded); it.fd.sync() }
                                java.nio.file.Files.move(staging.toPath(), f.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                                check(f.readBytes().contentEquals(encoded) && store().containsAlias(ALIAS))
                            } finally { staging.delete() }
                        } finally { clear.fill(0) }
                    }
                    null
                } catch (_: Exception) { forget(activity); "Unable to save biometric unlock. Your password still works." }
                onResult(failure)
            }
        } catch (e: Exception) { onResult(e.message ?: "Biometric setup failed") }
    }

    /** A successful auth returns an explicit one-time ticket. Errors and fallback never return one. */
    @android.annotation.TargetApi(30)
    fun unlock(activity: Activity, request: String, onResult: (Intent?, String?) -> Unit) {
        try {
            require(Build.VERSION.SDK_INT >= 30 && enrolled(activity) && LockStore.biometricAvailable(activity))
            val bytes = saved(activity).readBytes()
            require(bytes.size == 60)
            val key = store().getKey(ALIAS, null) as SecretKey
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12))) }
            prompt(activity, "Unlock DHT Crawler Pro", cipher, "Use password") { c, error ->
                if (c == null) { onResult(null, error ?: USE_PASSWORD); return@prompt }
                val ticket = try {
                    CatalogueKey.unlockWith(activity, c.doFinal(bytes.copyOfRange(12, bytes.size)), request)
                } catch (_: Exception) { null }
                onResult(ticket, if (ticket == null) "Unable to unlock. Use your password." else null)
            }
        } catch (e: Exception) {
            if (e is android.security.keystore.KeyPermanentlyInvalidatedException) forget(activity)
            onResult(null, "Biometric unlock is unavailable. Use your password, then turn biometrics on again if needed.")
        }
    }

    @android.annotation.TargetApi(30)
    private fun prompt(activity: Activity, title: String, cipher: Cipher, negative: String, result: (Cipher?, String?) -> Unit) {
        cancel()
        val pending = Prompt(activity, CancellationSignal())
        active = pending
        fun resolve(c: Cipher?, error: String?) {
            if (active !== pending) return
            active = null
            if (activity.isFinishing || activity.isDestroyed) return
            if (c !== cipher) result(null, error ?: "Biometric authentication was not completed.")
            else result(c, null)
        }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) = resolve(r.cryptoObject?.cipher, null)
            override fun onAuthenticationError(code: Int, message: CharSequence) = resolve(null, message.toString())
        }
        try {
            BiometricPrompt.Builder(activity).setTitle(title).setSubtitle("Privacy by design").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButton(negative, activity.mainExecutor) { _, _ ->
                    resolve(null, if (negative == "Cancel") "Biometric setup cancelled." else USE_PASSWORD)
                    pending.signal.cancel()
                }.build().authenticate(BiometricPrompt.CryptoObject(cipher), pending.signal, activity.mainExecutor, callback)
        } catch (e: Exception) { cancel(activity); throw e }
    }
}
