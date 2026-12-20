// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.app.Activity
import android.content.Context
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
 * wrapped by a security-chip key that only works after a strong biometric check, and that key is
 * invalidated if a new fingerprint or face is added to the phone.
 */
object CatalogueBiometrics {
    private const val ALIAS = "dhtcrawlerpro-biometric-v1"
    private fun saved(c: Context) = File(c.filesDir, "catalogue-biometric")
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    @Volatile private var active: CancellationSignal? = null
    fun enrolled(c: Context) = saved(c).isFile
    fun forget(c: Context) { saved(c).delete(); try { store().deleteEntry(ALIAS) } catch (_: Exception) { } }
    fun cancel() { val s = active; active = null; s?.cancel() }

    /** Only reached on Android 11+ (checked first). */
    @android.annotation.TargetApi(30)
    fun enroll(activity: Activity, onResult: (String?) -> Unit) {
        try {
            require(Build.VERSION.SDK_INT >= 30 && LockStore.biometricAvailable(activity)) { "Set up a fingerprint or face unlock on this phone first." }
            require(CatalogueKey.isOpen && CatalogueKey.passwordOn(activity)) { "Turn on the password first." }
            forget(activity)
            val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).setUserAuthenticationRequired(true)
                    .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG).setInvalidatedByBiometricEnrollment(true).build())
            }.generateKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            prompt(activity, "Turn on fingerprint or face unlock", cipher) { c, error ->
                if (c == null) { onResult(error); return@prompt }
                try {
                    val clear = CatalogueKey.keyForWrapping()
                    try {
                        val f = saved(activity); val staging = File(f.parentFile, "catalogue-biometric.new")
                        try { java.io.FileOutputStream(staging).use { it.write(c.iv + c.doFinal(clear)); it.fd.sync() }; java.nio.file.Files.move(staging.toPath(), f.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING) } finally { staging.delete() }
                    } finally { clear.fill(0) }
                    onResult(null)
                } catch (e: Exception) { onResult(e.message ?: "Unable to turn on biometric unlock") }
            }
        } catch (e: Exception) { onResult(e.message ?: "Biometric setup failed") }
    }

    /** Only reached on Android 11+ (checked first). */
    @android.annotation.TargetApi(30)
    fun unlock(activity: Activity, onResult: (String?) -> Unit) {
        try {
            require(Build.VERSION.SDK_INT >= 30 && enrolled(activity) && LockStore.biometricAvailable(activity))
            val bytes = saved(activity).readBytes(); require(bytes.size > 28)
            val key = store().getKey(ALIAS, null) as SecretKey
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12))) }
            prompt(activity, "Unlock DHT Crawler Pro", cipher) { c, error ->
                if (c == null) { onResult(error); return@prompt }
                try { CatalogueKey.unlockWith(activity, c.doFinal(bytes.copyOfRange(12, bytes.size))); onResult(null) } catch (_: Exception) { onResult("Unable to unlock. Use your password.") }
            }
        } catch (_: Exception) { forget(activity); onResult("Fingerprint or face unlock is no longer available (a new fingerprint or face may have been added). Use your password, then turn it on again in Settings.") }
    }

    /** Only reached on Android 11+ (checked first). */
    @android.annotation.TargetApi(30)
    private fun prompt(activity: Activity, title: String, cipher: Cipher, result: (Cipher?, String?) -> Unit) {
        cancel(); val signal = CancellationSignal(); active = signal
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { if (active !== signal) return; active = null; result(r.cryptoObject?.cipher, null) }
            override fun onAuthenticationError(code: Int, message: CharSequence) { if (active !== signal) return; active = null; result(null, message.toString()) }
        }
        BiometricPrompt.Builder(activity).setTitle(title).setSubtitle("Privacy by design").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton("Use password", activity.mainExecutor) { _, _ -> if (active === signal) { active = null; signal.cancel(); result(null, null) } }
            .build().authenticate(BiometricPrompt.CryptoObject(cipher), signal, activity.mainExecutor, callback)
    }
}
