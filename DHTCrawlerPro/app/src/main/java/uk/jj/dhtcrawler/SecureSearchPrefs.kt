// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.content.Context
import android.content.SharedPreferences
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The Android sandbox and backup exclusions remain in place. Sensitive fields
 * are protected separately with a key derived from the open catalogue key.
 * Callers never retain that key between operations or read plaintext fallback
 * values after migration. Lock ordering is CatalogueKey then SharedPreferences.
 */
object SecureSearchPrefs {
    private val names = setOf("history", "presets", "blocked", "allowed")
    private const val prefix = "protected.search.v1."
    private val random = SecureRandom()
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun requireName(name:String) { require(name in names) { "Unknown search setting" } }

    private fun cipher(mode: Int, root: ByteArray, nonce: ByteArray, name: String): Cipher {
        val key = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(root, "HmacSHA256"))
            doFinal("uk.jj.dhtcrawlerpro/search-preferences/v1".toByteArray())
        }
        try {
            return Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD((prefix + name).toByteArray())
            }
        } finally { key.fill(0) }
    }
    private fun encode(root:ByteArray, name:String, value:String):String {
        val nonce = ByteArray(12).also(random::nextBytes)
        val clear = value.toByteArray()
        try {
            val bytes = nonce + cipher(Cipher.ENCRYPT_MODE,root,nonce,name).doFinal(clear)
            return Base64.getEncoder().encodeToString(bytes)
        } finally { clear.fill(0) }
    }
    private fun decode(root:ByteArray, name:String, value:String):String {
        val blob = Base64.getDecoder().decode(value)
        require(blob.size >= 28)
        val clear = cipher(Cipher.DECRYPT_MODE,root,blob.copyOfRange(0,12),name).doFinal(blob,12,blob.size-12)
        try { return clear.toString(Charsets.UTF_8) } finally { clear.fill(0) }
    }

    /** One atomic preferences file replacement, before the session is published. */
    internal fun migrate(c: Context, root: ByteArray) {
        val p = prefs(c)
        var edit: SharedPreferences.Editor? = null
        for (name in names) {
            val old = p.getString(name, null)
            val encoded = p.getString(prefix + name, null)
            val current = encoded?.let { decode(root, name, it) }
            if (old == null) continue
            if (current != null && current != old) throw IOException("Search settings conflict. No changes were made.")
            if (edit == null) edit = p.edit()
            val protected = encoded ?: encode(root, name, old)
            check(decode(root, name, protected) == old)
            edit.putString(prefix + name, protected).remove(name)
        }
        if (edit?.commit() == false) throw IOException("Unable to protect search settings. Check free storage and retry.")
    }

    internal fun hasProtectedData(c:Context):Boolean = names.any { prefs(c).contains(prefix + it) }
    internal fun erase(c:Context):Boolean {
        val p = prefs(c)
        val e = p.edit()
        for (name in names) e.remove(name).remove(prefix + name)
        return e.commit() && names.none { p.contains(it) || p.contains(prefix + it) }
    }
    fun get(c:Context, key:String, default:String=""):String = synchronized(CatalogueKey) {
        requireName(key)
        val root = CatalogueKey.keyForWrapping()
        try {
            prefs(c).getString(prefix + key, null)?.let { decode(root, key, it) } ?: default
        } finally { root.fill(0) }
    }
    fun put(c: Context, key: String, value: String?) = update(c, mapOf(key to value))
    fun update(c:Context, values:Map<String,String?>) = synchronized(CatalogueKey) {
        val root = CatalogueKey.keyForWrapping()
        try {
            val e = prefs(c).edit()
            for ((key,value) in values) {
                requireName(key)
                if (value == null) e.remove(prefix + key)
                else e.putString(prefix + key, encode(root, key, value))
                e.remove(key)
            }
            // Apply follows SharedPreferences' ordered write queue and precedes a later erase commit.
            e.apply()
        } finally { root.fill(0) }
    }
}
