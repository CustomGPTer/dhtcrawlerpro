// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.content.Context
import android.content.Intent
import android.app.NotificationManager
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

/** Seals small secrets with a non-exportable Android Keystore key where available. */
interface DeviceSeal {
    fun seal(data: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
    fun forget()
}

class AndroidSeal(private val alias: String) : DeviceSeal {
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(create: Boolean): SecretKey {
        (store().getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "The device key for this catalogue is not available." }
        fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256)
            .setRandomizedEncryptionRequired(true).setIsStrongBoxBacked(strongBox).build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        return try { generator.init(spec(true)); generator.generateKey() } catch (_: StrongBoxUnavailableException) { generator.init(spec(false)); generator.generateKey() }
    }
    override fun seal(data: ByteArray): ByteArray { val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(true)) }; val iv = c.iv; require(iv.size == 12); return iv + c.doFinal(data) }
    override fun open(sealed: ByteArray): ByteArray { require(sealed.size > 28) { "Sealed key is damaged" }; val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, sealed.copyOfRange(0, 12))) }; return c.doFinal(sealed.copyOfRange(12, sealed.size)) }
    override fun forget() { val ks = store(); if (ks.containsAlias(alias)) ks.deleteEntry(alias); check(!ks.containsAlias(alias)) }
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
 * in catalogue.key, sealed with Android Keystore, so the database cannot be read
 * on any other device. With the optional password switched on, the key is also wrapped with a key
 * derived from the password by Argon2id (64 MB, 3 passes), exactly as the Torus File Manager vault does,
 * and the catalogue cannot be opened until the password (or enrolled biometrics) is given.
 *
 * File layout: "DHTPKEY1", mode byte (0 = phone only, 1 = password), then a sealed blob. In password
 * mode the sealed blob is: salt(16) memoryKb(4) passes(4) lanes(4), then iv(12) + AES-GCM(key) whose
 * associated data is the header.
 */
object CatalogueKey {
    open class Locked(message: String = "The catalogue is locked.") : IllegalStateException(message)
    class KeyLost(cause: Throwable?) : IllegalStateException("The catalogue key or protected settings cannot be read right now. Retry before considering a reset.", cause)
    class EraseFailed : IllegalStateException("The erase could not be verified. The catalogue is locked. Retry cleanup before creating a new one.")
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

    private fun eraseMarker(c: Context) = File(c.filesDir, "catalogue-erasing")
    /** The encrypted catalogue from 1.0.7 and earlier. A key is needed only to convert it. */
    internal fun legacyFiles(c:Context):List<File> = CatalogueUpgrade.family(c.getDatabasePath(CatalogueUpgrade.LEGACY))
    private fun databaseFiles(c:Context):List<File> = legacyFiles(c) +
        CatalogueUpgrade.family(c.getDatabasePath(Catalogue.FILE)) + CatalogueUpgrade.family(c.getDatabasePath(CatalogueUpgrade.TEMP))
    private fun readFile(c: Context): ByteArray? {
        try {
            if (erasing || eraseMarker(c).exists()) throw KeyLost(null)
            val f = file(c)
            if (!f.isFile) {
                // A missing key is never permission to destroy data or make a replacement key.
                if (f.exists() || legacyFiles(c).any { it.exists() } || SecureSearchPrefs.hasProtectedData(c)) throw KeyLost(null)
                return null
            }
            if (f.length() !in 38L..4096L) throw KeyLost(null)
            val b = f.readBytes()
            if (b.size < MAGIC.size + 1 + 29 || !b.copyOfRange(0, MAGIC.size).contentEquals(MAGIC) ||
                (mode(b) != PASSWORD && mode(b) != DEVICE)) throw KeyLost(null)
            return b
        } catch (e: KeyLost) { throw e } catch (e: Exception) { throw KeyLost(e) }
    }
    private fun mode(b: ByteArray) = b[MAGIC.size]
    private fun body(b: ByteArray) = b.copyOfRange(MAGIC.size + 1, b.size)
    private fun write(c: Context, mode: Byte, sealed: ByteArray) {
        val f = file(c); val part = File(c.filesDir, "catalogue.key-${UUID.randomUUID()}.partial")
        try { FileOutputStream(part).use { it.write(MAGIC + byteArrayOf(mode) + sealed); it.fd.sync() }; Files.move(part.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) } finally { part.delete() }
    }

    /** Access must fail closed if the key file cannot be read. */
    fun passwordOn(c: Context): Boolean = try { readFile(c)?.let { mode(it) == PASSWORD } ?: false } catch (_: Exception) { true }
    fun recoveryNeeded(c: Context): Boolean = try { readFile(c); false } catch (_: Exception) { true }

    // Never hold this object's monitor while asking the crawler to stop or a worker to finish.
    // Long password operations are serialised separately. Session checks are deliberately lock-free.
    private val credentials = Any()
    @Volatile private var erasing = false
    val erasingNow get() = erasing
    @Volatile var generation: Long = 0L
        private set
    @Volatile var uiLocked: Boolean = true
        private set
    fun isCurrent(session: Long): Boolean = !erasing && dek != null && generation == session
    private var challenge: String? = null
    @Volatile private var ticket: String? = null
    /** An unlock has succeeded and the activity has not collected its result yet. */
    val unlockPending: Boolean get() = ticket != null
    private const val TICKET = "uk.jj.dhtcrawlerpro.authenticated"

    private fun openSession(c: Context, k: ByteArray, locked: Boolean) {
        require(k.size == 32)
        try {
            SecureSearchPrefs.unprotect(c, k)
            dek?.fill(0)
            dek = k.clone()
            uiLocked = locked
        } catch (e: Exception) { throw KeyLost(e) }
        finally { k.fill(0) }
    }

    /** Creates a key only for an empty, new installation. Never removes an existing database. */
    @Synchronized fun ensure(c: Context): ByteArray {
        if (erasing) throw Locked()
        dek?.let { return it.clone() }
        val b = readFile(c)
        if (b == null) {
            val k = ByteArray(32).also { random.nextBytes(it) }
            try {
                write(c, DEVICE, seal.seal(k))
                openSession(c, k, false)
            } catch (e: Exception) { throw KeyLost(e) }
            finally { k.fill(0) }
        } else {
            if (mode(b) == PASSWORD) throw Locked()
            val k = try { seal.open(body(b)) } catch (e: Exception) { throw KeyLost(e) }
            if (k.size != 32) { k.fill(0); throw KeyLost(null) }
            openSession(c, k, false)
        }
        return keyForWrapping()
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
            val k = try { unwrap(portable, password) } catch (e: NotEnoughMemory) { throw e } catch (e: javax.crypto.BadPaddingException) {
                if (guard.failed()) { erase(c); throw CatalogueGuard.Erased() }
                throw WrongPassword(guard.remaining())
            } catch (e: Exception) { throw KeyLost(e) } finally { portable.fill(0) }
            try { guard.succeeded(); return k } catch (e: Exception) { k.fill(0); throw e }
        } finally { password.fill('\u0000') }
    }
    /** Each foreground unlock session can issue one ticket for the requesting activity.
     * A database held open by a service is never itself evidence of fresh authentication.
     */
    @Synchronized fun beginUnlock(): String {
        if (erasing) throw Locked()
        uiLocked = true
        ticket = null
        return UUID.randomUUID().toString().also { challenge = it }
    }
    @Synchronized fun cancelUnlock(c: Context, request: String) {
        if (challenge != request) return
        challenge = null
        ticket = null
        if (uiLocked) closeSession()
    }
    @Synchronized private fun issue(c:Context, request:String, k:ByteArray):Intent {
        if (request != challenge || erasing || ticket != null) throw Locked()
        openSession(c, k, true)
        val nonce = UUID.randomUUID().toString()
        ticket = nonce
        return Intent().putExtra(TICKET, nonce)
    }
    @Synchronized fun consumeUnlock(data:Intent?):Boolean {
        val expected = ticket ?: return false
        if (data?.getStringExtra(TICKET) != expected || !isOpen || erasing) return false
        challenge = null
        ticket = null
        uiLocked = false
        return true
    }
    fun unlock(c: Context, password: CharArray, request:String): Intent = synchronized(credentials) {
        try {
            if (password.size < MIN_PASSWORD) { guard(c).check(); throw IllegalArgumentException("Passwords have at least $MIN_PASSWORD characters.") }
            synchronized(this) { if (request != challenge || erasing || ticket != null) throw Locked() }
            val k = checkPassword(c, password)
            try { issue(c, request, k) } finally { k.fill(0) }
        } finally { password.fill('\u0000') }
    }
    /** The biometric key is supplied only by a successful prompt for the current request. */
    fun unlockWith(c: Context, k: ByteArray, request:String): Intent = synchronized(credentials) {
        try {
            require(k.size == 32)
            val probe = portable(c)
            try { require(probe.size == HEADER + 60) } finally { probe.fill(0) }
            guard(c).succeeded()
            issue(c, request, k)
        } finally { k.fill(0) }
    }
    @Synchronized fun keyForWrapping(): ByteArray = if (erasing) throw Locked() else dek?.clone() ?: throw Locked()

    /** Password changes require the same unlocked session at both ends of the expensive work. */
    private fun storePassword(c: Context, newPassword: CharArray, changing:Boolean) {
        try {
            require(newPassword.size >= MIN_PASSWORD) { "Use at least $MIN_PASSWORD characters" }
            val session = generation
            val k = synchronized(this) {
                if (uiLocked || passwordOn(c) != changing) throw Locked()
                keyForWrapping()
            }
            try {
                val blob = wrap(k, newPassword)
                synchronized(this) {
                    if (uiLocked || !isCurrent(session)) throw Locked()
                    write(c, PASSWORD, seal.seal(blob))
                }
            } finally { k.fill(0) }
            guard(c).succeeded()
        } finally { newPassword.fill('\u0000') }
    }
    fun setPassword(c:Context, newPassword:CharArray) = synchronized(credentials) { storePassword(c, newPassword, false) }
    fun changePassword(c: Context, old: CharArray, newPassword: CharArray) = synchronized(credentials) {
        try {
            require(newPassword.size >= MIN_PASSWORD) { "Use at least $MIN_PASSWORD characters" }
            if (uiLocked) throw Locked()
            checkPassword(c, old).fill(0)
            storePassword(c, newPassword, true)
        } finally { old.fill('\u0000'); newPassword.fill('\u0000') }
    }
    fun removePassword(c: Context, current: CharArray) = synchronized(credentials) {
        val session = generation
        if (uiLocked) { current.fill('\u0000'); throw Locked() }
        val k = checkPassword(c, current)
        try { synchronized(this) {
            if (uiLocked || !isCurrent(session)) throw Locked()
            write(c, DEVICE, seal.seal(k))
            CatalogueBiometrics.forget(c)
        } } finally { k.fill(0) }
    }

    /** Forgets the key. The catalogue is not encrypted, so it stays open for the crawler; the screens lock. */
    private fun closeSession() {
        if (dek == null) return
        ++generation
        dek?.fill(0)
        dek = null
    }
    @Suppress("UNUSED_PARAMETER")
    @Synchronized fun lock(c: Context, crawlerRunning: Boolean = false) {
        if (!passwordOn(c) || erasing) return
        uiLocked = true
        challenge = null
        ticket = null
        closeSession()
    }
    /** The crawler never needs the key, so stopping it changes nothing here. */
    @Suppress("UNUSED_PARAMETER")
    fun crawlerStopped(c:Context, paused:Boolean = false) { }
    private fun deleteChecked(f: File) = !f.exists() || (f.delete() && !f.exists())

    /** Destructive only after explicit reset confirmation or the opt-in wrong-password limit.
     * A durable marker prevents a partially erased session from silently reopening after a crash.
     */
    fun erase(c: Context) = synchronized(credentials) {
        val marker = eraseMarker(c)
        synchronized(this) {
            if (erasing) throw Locked()
            try { FileOutputStream(marker).use { it.write(1); it.fd.sync() } }
            catch (_: Exception) { throw EraseFailed() }
            erasing = true
            uiLocked = true
            challenge = null
            ticket = null
            ++generation
        }
        try {
            var ok = true
            fun step(action: () -> Boolean) { try { if (!action()) ok = false } catch (_: Exception) { ok = false } }
            step { CrawlerService.discardAndStop(c); true }
            step { onErase(c); true }
            step { synchronized(this) { closeSession() }; true }
            step { Catalogue.closeShared(); true }
            step { CrawlInbox.erase(c) }
            step { Exporter.cleanup(c) }
            step { SecureSearchPrefs.erase(c) }
            step { c.getSystemService(NotificationManager::class.java).cancelAll(); true }
            for (f in databaseFiles(c)) step { deleteChecked(f) }
            step { deleteChecked(file(c)) }
            step { seal.forget(); true }
            step { CatalogueBiometrics.forget(c) }
            step {
                val parts = c.filesDir.listFiles() ?: throw IOException()
                parts.filter { (it.name.startsWith("catalogue.key-") || it.name.startsWith("catalogue-guard-")) && it.name.endsWith(".partial") }
                    .map { deleteChecked(it) }.all { it }
            }
            step { guard(c).resetAfterErase(); true }
            if (!ok || !deleteChecked(marker)) throw EraseFailed()
        } finally { synchronized(this) { erasing = false } }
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
