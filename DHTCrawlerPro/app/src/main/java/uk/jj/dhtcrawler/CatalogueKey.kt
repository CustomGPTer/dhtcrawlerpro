// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.content.Context
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Seals small secrets with a key that never leaves this phone's security chip. */
interface DeviceSeal {
    fun seal(data: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
    fun forget()
}

class AndroidSeal(private val alias: String) : DeviceSeal {
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(create: Boolean): SecretKey {
        (store().getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "The security chip's key for this catalogue is not available." }
        fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256)
            .setRandomizedEncryptionRequired(true).setIsStrongBoxBacked(strongBox).build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        return try { generator.init(spec(true)); generator.generateKey() } catch (_: StrongBoxUnavailableException) { generator.init(spec(false)); generator.generateKey() }
    }
    override fun seal(data: ByteArray): ByteArray { val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(true)) }; val iv = c.iv; require(iv.size == 12); return iv + c.doFinal(data) }
    override fun open(sealed: ByteArray): ByteArray { require(sealed.size > 28) { "Sealed key is damaged" }; val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, sealed.copyOfRange(0, 12))) }; return c.doFinal(sealed.copyOfRange(12, sealed.size)) }
    override fun forget() { try { store().deleteEntry(alias) } catch (_: Exception) { } }
}

/**
 * Wrong-password limits, the same rules as the Torus File Manager vault.
 * Waits grow with each wrong password and are timed with the phone's monotonic clock, which the
 * user cannot change. A restart does not shorten a wait: after a new boot the wait starts again in full.
 */
class CatalogueGuard(private val file: File, private val elapsed: () -> Long, private val bootId: () -> Long) {
    class LockedOut(val remainingMs: Long) : IllegalStateException("Too many wrong passwords. Try again in ${describe(remainingMs)}.")
    class Erased : IllegalStateException("Too many wrong passwords. The catalogue has been erased, as set in Settings.")
    companion object {
        const val ERASE_AFTER = 10
        fun waitFor(failures: Int): Long = when {
            failures <= 3 -> 0L
            failures == 4 -> 30_000L
            failures == 5 -> 60_000L
            failures == 6 -> 5 * 60_000L
            failures == 7 -> 15 * 60_000L
            failures == 8 -> 30 * 60_000L
            failures == 9 -> 60 * 60_000L
            else -> 3 * 60 * 60_000L
        }
        fun describe(ms: Long): String { val s = ((ms + 999) / 1000).coerceAtLeast(1); return when {
            s < 60 -> "$s seconds"
            s < 3600 -> { val m = (s + 59) / 60; if (m == 1L) "1 minute" else "$m minutes" }
            else -> { val h = s / 3600; val m = (s % 3600 + 59) / 60; (if (h == 1L) "1 hour" else "$h hours") + if (m > 0) " $m minutes" else "" }
        } }
    }
    private data class State(val failures: Int, val waitMs: Long, val start: Long, val boot: Long, val erase: Boolean)
    private fun read(): State = runCatching {
        val m = file.readLines(Charsets.UTF_8).filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        require(m["v"] == "1"); State(m.getValue("failures").toInt(), m.getValue("waitMs").toLong(), m.getValue("start").toLong(), m.getValue("boot").toLong(), m.getValue("erase").toBoolean())
    }.getOrElse {
        // A damaged record must never relax the limits: treat it as the longest wait.
        if (file.exists()) State(ERASE_AFTER - 1, waitFor(ERASE_AFTER), elapsed(), bootId(), false).also { runCatching { write(it) } } else State(0, 0, 0, -1, false)
    }
    private fun write(s: State) { file.parentFile?.mkdirs(); val part = File(file.parentFile, "${file.name}-${UUID.randomUUID()}.partial"); try { FileOutputStream(part).use { it.write("v=1\nfailures=${s.failures}\nwaitMs=${s.waitMs}\nstart=${s.start}\nboot=${s.boot}\nerase=${s.erase}\n".toByteArray(Charsets.UTF_8)); it.fd.sync() }; Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) } finally { part.delete() } }
    @get:Synchronized val failures: Int get() = read().failures
    @get:Synchronized val eraseEnabled: Boolean get() = read().erase
    @Synchronized fun setErase(on: Boolean) { write(read().copy(erase = on)) }
    @Synchronized fun remaining(): Long {
        val s = read(); if (s.waitMs <= 0) return 0
        val now = elapsed(); val boot = bootId()
        if (boot != s.boot || now < s.start) { write(s.copy(start = now, boot = boot)); return s.waitMs }
        return (s.waitMs - (now - s.start)).coerceAtLeast(0)
    }
    @Synchronized fun check() { val r = remaining(); if (r > 0) throw LockedOut(r) }
    /** Records a wrong password. Returns true when the catalogue must now be erased. */
    @Synchronized fun failed(): Boolean { val s = read(); val n = s.failures + 1; write(State(n, waitFor(n), elapsed(), bootId(), s.erase)); return s.erase && n >= ERASE_AFTER }
    @Synchronized fun succeeded() { val s = read(); if (s.failures != 0 || s.waitMs != 0L) write(State(0, 0, 0, -1, s.erase)) }
    @Synchronized fun resetAfterErase() { val s = read(); write(State(0, 0, 0, -1, s.erase)) }
}

/**
 * The catalogue's encryption key (Pro).
 *
 * The database is always encrypted (SQLCipher, AES-256) with a random 256-bit key. That key is stored
 * in catalogue.key, sealed by a key held in this phone's security chip, so the database cannot be read
 * on any other device. With the optional password switched on, the key is also wrapped with a key
 * derived from the password by Argon2id (64 MB, 3 passes), exactly as the Torus File Manager vault does,
 * and the catalogue cannot be opened until the password (or enrolled biometrics) is given.
 *
 * File layout: "DHTPKEY1", mode byte (0 = phone only, 1 = password), then a sealed blob. In password
 * mode the sealed blob is: salt(16) memoryKb(4) passes(4) lanes(4), then iv(12) + AES-GCM(key) whose
 * associated data is the header.
 */
object CatalogueKey {
    class Locked : IllegalStateException("The catalogue is locked.")
    class KeyLost(cause: Throwable?) : IllegalStateException("This catalogue's key could not be read on this phone.", cause)
    class WrongPassword(val waitMs: Long) : IllegalArgumentException(if (waitMs > 0) "Incorrect password. Too many wrong passwords: try again in ${CatalogueGuard.describe(waitMs)}." else "Incorrect password.")
    class NotEnoughMemory : IOException("Not enough free memory to check the password. Close other apps and try again.")

    const val MIN_PASSWORD = 8
    private val MAGIC = "DHTPKEY1".toByteArray(Charsets.US_ASCII)
    private const val DEVICE: Byte = 0
    private const val PASSWORD: Byte = 1
    private const val HEADER = KeyWrap.HEADER
    /** Argon2id: 64 MB and 3 passes, or 32 MB and 4 passes on a phone short of memory (as the vault). */
    var kdfChoices = listOf(Argon2.Params(65536, 3, 1), Argon2.Params(32768, 4, 1))
    /** Replaced in tests. */
    var seal: DeviceSeal = AndroidSeal("dhtcrawlerpro-catalogue-v1")
    var guardFactory: (Context) -> CatalogueGuard = { c -> CatalogueGuard(File(c.filesDir, "catalogue-guard"), { SystemClock.elapsedRealtime() }, { runCatching { android.provider.Settings.Global.getInt(c.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1).toLong() }.getOrDefault(-1L) }) }
    /** Hook run when the catalogue is erased; the app closes the database and stops the crawler. */
    var onErase: (Context) -> Unit = {}

    private val random = SecureRandom()
    @Volatile private var dek: ByteArray? = null

    private fun file(c: Context) = File(c.filesDir, "catalogue.key")
    fun guard(c: Context) = guardFactory(c)
    val isOpen get() = dek != null

    private fun readFile(c: Context): ByteArray? { val f = file(c); if (!f.isFile) return null; val b = f.readBytes(); if (b.size < MAGIC.size + 1 + 29 || !b.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) throw KeyLost(null); return b }
    private fun mode(b: ByteArray) = b[MAGIC.size]
    private fun body(b: ByteArray) = b.copyOfRange(MAGIC.size + 1, b.size)
    private fun write(c: Context, mode: Byte, sealed: ByteArray) {
        val f = file(c); val part = File(c.filesDir, "catalogue.key-${UUID.randomUUID()}.partial")
        try { FileOutputStream(part).use { it.write(MAGIC + byteArrayOf(mode) + sealed); it.fd.sync() }; Files.move(part.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) } finally { part.delete() }
    }

    /** True when the optional password is switched on. */
    fun passwordOn(c: Context): Boolean = try { readFile(c)?.let { mode(it) == PASSWORD } ?: false } catch (_: Exception) { false }

    /**
     * Returns a copy of the key, creating it for a new catalogue. Throws [Locked] while the password
     * is on and has not been given, and [KeyLost] when this phone can no longer read the key.
     */
    @Synchronized fun ensure(c: Context): ByteArray {
        dek?.let { return it.clone() }
        val b = readFile(c)
        if (b == null) {
            // A new catalogue. A database left without its key could never be read, so start clean.
            deleteDatabase(c)
            val k = ByteArray(32).also { random.nextBytes(it) }
            write(c, DEVICE, seal.seal(k)); dek = k; return k.clone()
        }
        if (mode(b) == PASSWORD) throw Locked()
        val k = try { seal.open(body(b)) } catch (e: Exception) { throw KeyLost(e) }
        if (k.size != 32) { k.fill(0); throw KeyLost(null) }
        dek = k; return k.clone()
    }
    /** The database key in SQLCipher's raw-key form, so no slow passphrase step is needed. */
    fun sqlKey(c: Context): String { val k = ensure(c); try { return "x'" + k.joinToString("") { "%02x".format(it.toInt() and 255) } + "'" } finally { k.fill(0) } }

    private fun wrap(k: ByteArray, password: CharArray) = KeyWrap.wrap(k, password, kdfChoices, random)
    private fun unwrap(portable: ByteArray, password: CharArray) = KeyWrap.unwrap(portable, password)
    private fun portable(c: Context): ByteArray { val b = readFile(c) ?: throw KeyLost(null); require(mode(b) == PASSWORD) { "No password is set" }; return try { seal.open(body(b)) } catch (e: Exception) { throw KeyLost(e) } }

    /** Checks a password against the stored key, applying the wrong-password limits. Returns the key. */
    private fun checkPassword(c: Context, password: CharArray): ByteArray {
        val guard = guard(c)
        try {
            guard.check()
            val portable = portable(c)
            val k = try { unwrap(portable, password) } catch (e: NotEnoughMemory) { throw e } catch (e: KeyLost) { throw e } catch (e: Exception) {
                if (guard.failed()) { erase(c); guard.resetAfterErase(); throw CatalogueGuard.Erased() }
                throw WrongPassword(guard.remaining())
            }
            guard.succeeded(); return k
        } finally { password.fill('\u0000') }
    }
    /** Unlocks with the password. */
    fun unlock(c: Context, password: CharArray) {
        if (password.size < MIN_PASSWORD) { password.fill('\u0000'); guard(c).check(); throw IllegalArgumentException("Passwords have at least $MIN_PASSWORD characters.") }
        val k = checkPassword(c, password)
        synchronized(this) { dek?.fill(0); dek = k }
    }
    /** Unlocks with a key that biometrics released. */
    @Synchronized fun unlockWith(c: Context, k: ByteArray) {
        try { require(k.size == 32); val probe = portable(c); require(probe.size == HEADER + 60); dek?.fill(0); dek = k.clone(); guard(c).succeeded() } finally { k.fill(0) }
    }
    /** Key for wrapping with biometrics; only while open. */
    @Synchronized fun keyForWrapping(): ByteArray = dek?.clone() ?: throw Locked()

    /** Switches the password on (or changes it). The catalogue must be open. */
    fun setPassword(c: Context, newPassword: CharArray) {
        try {
            require(newPassword.size >= MIN_PASSWORD) { "Use at least $MIN_PASSWORD characters" }
            val k = keyForWrapping()
            try { val blob = wrap(k, newPassword); synchronized(this) { write(c, PASSWORD, seal.seal(blob)) } } finally { k.fill(0) }
            guard(c).succeeded()
        } finally { newPassword.fill('\u0000') }
    }
    fun changePassword(c: Context, old: CharArray, newPassword: CharArray) {
        try { require(newPassword.size >= MIN_PASSWORD) { "Use at least $MIN_PASSWORD characters" }; checkPassword(c, old).fill(0); setPassword(c, newPassword.copyOf()) } finally { old.fill('\u0000'); newPassword.fill('\u0000') }
    }
    /** Switches the password off after checking it. The catalogue stays encrypted and tied to this phone. */
    fun removePassword(c: Context, current: CharArray) {
        val k = checkPassword(c, current)
        try { synchronized(this) { write(c, DEVICE, seal.seal(k)); dek?.fill(0); dek = k.clone() } } finally { k.fill(0) }
        CatalogueBiometrics.forget(c)
    }
    /** Forgets the key in memory when the password is on and the crawler is not using the catalogue. */
    @Synchronized fun lock(c: Context, crawlerRunning: Boolean) {
        if (!passwordOn(c) || crawlerRunning) return
        Catalogue.closeShared(); dek?.fill(0); dek = null
    }

    fun deleteDatabase(c: Context) {
        val db = c.getDatabasePath("catalogue.db")
        for (suffix in listOf("", "-wal", "-shm", "-journal")) File(db.path + suffix).delete()
    }
    /** Erases the catalogue, its key and saved searches. The next start makes a new, empty catalogue. */
    @Synchronized fun erase(c: Context) {
        try { onErase(c) } catch (_: Exception) { }
        Catalogue.closeShared(); dek?.fill(0); dek = null
        deleteDatabase(c); file(c).delete(); seal.forget(); CatalogueBiometrics.forget(c)
        try { c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().remove("presets").remove("history").commit() } catch (_: Exception) { }
    }
}

/** Password wrapping of the catalogue key: Argon2id + AES-256-GCM, as the vault's identity. No Android code, so it is tested off the phone. */
object KeyWrap {
    const val HEADER = 28
    private fun argon(password: CharArray, salt: ByteArray, p: Argon2.Params): ByteArray {
        val bb = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(password)); val pw = ByteArray(bb.remaining()).also { bb.get(it) }
        try { return Argon2.hash(pw, salt, p, 32) } catch (_: OutOfMemoryError) { throw CatalogueKey.NotEnoughMemory() } finally { pw.fill(0); if (bb.hasArray()) bb.array().fill(0) }
    }
    private fun aad(header: ByteArray) = ("dhtcrawlerpro-key-v1:" + header.joinToString("") { "%02x".format(it) }).toByteArray(Charsets.UTF_8)
    fun wrap(k: ByteArray, password: CharArray, kdfChoices: List<Argon2.Params>, random: SecureRandom): ByteArray {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        for (p in kdfChoices) {
            val w = try { argon(password, salt, p) } catch (_: CatalogueKey.NotEnoughMemory) { System.gc(); continue }
            try {
                val header = salt + ByteBuffer.allocate(12).putInt(p.memoryKb).putInt(p.iterations).putInt(p.parallelism).array()
                val c = Cipher.getInstance("AES/GCM/NoPadding"); val iv = ByteArray(12).also { random.nextBytes(it) }
                c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(w, "AES"), GCMParameterSpec(128, iv)); c.updateAAD(aad(header))
                return header + iv + c.doFinal(k)
            } finally { w.fill(0) }
        }
        throw CatalogueKey.NotEnoughMemory()
    }
    /** Opens a password blob. Throws [NotEnoughMemory], or another exception for a wrong password. */
    fun unwrap(portable: ByteArray, password: CharArray): ByteArray {
        require(portable.size == HEADER + 12 + 48) { "Key record is damaged" }
        val header = portable.copyOfRange(0, HEADER); val b = ByteBuffer.wrap(header, 16, 12); val p = Argon2.Params(b.int, b.int, b.int)
        require(p.memoryKb in 8192..1_048_576 && p.iterations in 1..10 && p.parallelism in 1..4) { "Unsupported key settings" }
        val w = argon(password, header.copyOfRange(0, 16), p)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(w, "AES"), GCMParameterSpec(128, portable.copyOfRange(HEADER, HEADER + 12))); c.updateAAD(aad(header))
            val k = c.doFinal(portable.copyOfRange(HEADER + 12, portable.size)); require(k.size == 32); return k
        } finally { w.fill(0) }
    }
}
