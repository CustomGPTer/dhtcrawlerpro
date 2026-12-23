// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Sealed holding store cryptography (Pro). No Android code, so it is tested off the phone.
 *
 * While the catalogue is locked, the crawler can only encrypt. Each batch gets a fresh random
 * AES-256-GCM key, which is encrypted with RSA-3072 OAEP (SHA-256) to the holding store's public key.
 * The matching private key is stored encrypted with a key derived from the catalogue key, so it can
 * only be used after the catalogue is unlocked with the password or enrolled biometrics.
 *
 * Batch file: "DHTPINB1", key id(16), wrapped key length(2), wrapped key, iv(12), AES-GCM ciphertext.
 * The associated data is everything before the iv. The plaintext is padded to 16 KB steps so file
 * sizes reveal little about what was found.
 */
object InboxCrypto {
    private val MAGIC = "DHTPINB1".toByteArray(Charsets.US_ASCII)
    const val KEY_ID = 16
    const val PAD = 16 * 1024
    const val MAX_ENTRIES = 5000
    const val MAX_BLOB = 48 * 1024 * 1024
    private const val TITLE_BYTES = 64 * 1024
    private const val FILES_BYTES = 1024 * 1024
    private const val CATEGORY_BYTES = 64
    private val HASH = Regex("[0-9a-f]{40}")
    private fun oaep() = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)

    fun newKeyPair(random: SecureRandom): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(RSAKeyGenParameterSpec(3072, RSAKeyGenParameterSpec.F4), random) }.generateKeyPair()
    fun keyId(publicEncoded: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(publicEncoded).copyOf(KEY_ID)
    fun publicKey(encoded: ByteArray): PublicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encoded))

    /** Encrypts one batch to the public key. Nothing here can decrypt it again. */
    fun seal(pub: PublicKey, keyId: ByteArray, plain: ByteArray, random: SecureRandom): ByteArray {
        require(keyId.size == KEY_ID)
        val padded = ByteArray(((4 + plain.size + PAD - 1) / PAD) * PAD)
        val aes = ByteArray(32).also { random.nextBytes(it) }
        try {
            ByteBuffer.wrap(padded).putInt(plain.size).put(plain)
            val wrapped = Cipher.getInstance("RSA/ECB/OAEPPadding").run { init(Cipher.ENCRYPT_MODE, pub, oaep(), random); doFinal(aes) }
            val header = MAGIC + keyId + byteArrayOf((wrapped.size ushr 8).toByte(), wrapped.size.toByte()) + wrapped
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aes, "AES"), GCMParameterSpec(128, iv)); c.updateAAD(header)
            return header + iv + c.doFinal(padded)
        } finally { aes.fill(0); padded.fill(0) }
    }

    /** Reads the key id of a batch without decrypting it, or null if the file is not a batch. */
    fun keyIdOf(blob: ByteArray): ByteArray? = if (blob.size > MAGIC.size + KEY_ID && blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) blob.copyOfRange(MAGIC.size, MAGIC.size + KEY_ID) else null

    /** Decrypts a batch. Throws if it is damaged, altered or sealed to another key. */
    fun open(priv: PrivateKey, keyId: ByteArray, blob: ByteArray): ByteArray {
        require(blob.size in (MAGIC.size + KEY_ID + 2 + 12 + 16)..MAX_BLOB) { "Damaged batch" }
        require(blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) { "Not a batch" }
        require(blob.copyOfRange(MAGIC.size, MAGIC.size + KEY_ID).contentEquals(keyId)) { "Sealed to another key" }
        var p = MAGIC.size + KEY_ID
        val n = ((blob[p].toInt() and 255) shl 8) or (blob[p + 1].toInt() and 255); p += 2
        require(n in 256..1024 && blob.size > p + n + 12 + 16) { "Damaged batch" }
        val wrapped = blob.copyOfRange(p, p + n); p += n
        val header = blob.copyOfRange(0, p)
        val aes = Cipher.getInstance("RSA/ECB/OAEPPadding").run { init(Cipher.DECRYPT_MODE, priv, oaep()); doFinal(wrapped) }
        try {
            require(aes.size == 32) { "Damaged batch" }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(aes, "AES"), GCMParameterSpec(128, blob.copyOfRange(p, p + 12))); c.updateAAD(header)
            val padded = c.doFinal(blob, p + 12, blob.size - p - 12)
            try {
                val len = ByteBuffer.wrap(padded).int
                require(len in 0..(padded.size - 4)) { "Damaged batch" }
                return padded.copyOfRange(4, 4 + len)
            } finally { padded.fill(0) }
        } finally { aes.fill(0) }
    }

    private fun subKey(catalogueKey: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(catalogueKey, "HmacSHA256")); doFinal("dhtcrawlerpro-inbox-private-v1".toByteArray(Charsets.US_ASCII)) }
    private fun privateAad(keyId: ByteArray) = ("dhtcrawlerpro-inbox-v1:" + keyId.joinToString("") { "%02x".format(it) }).toByteArray(Charsets.US_ASCII)

    /** Encrypts the private key with a key derived from the catalogue key, bound to its public key. */
    fun protectPrivate(privateEncoded: ByteArray, keyId: ByteArray, catalogueKey: ByteArray, random: SecureRandom): ByteArray {
        val k = subKey(catalogueKey)
        try {
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv)); c.updateAAD(privateAad(keyId))
            return iv + c.doFinal(privateEncoded)
        } finally { k.fill(0) }
    }
    fun openPrivate(protected: ByteArray, keyId: ByteArray, catalogueKey: ByteArray): PrivateKey {
        require(protected.size in 1000..8192) { "Damaged key" }
        val k = subKey(catalogueKey)
        var encoded: ByteArray? = null
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, protected.copyOfRange(0, 12))); c.updateAAD(privateAad(keyId))
            encoded = c.doFinal(protected, 12, protected.size - 12)
            return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(encoded))
        } finally { k.fill(0); encoded?.fill(0) }
    }

    private fun DataOutputStream.text(s: String) { val b = s.toByteArray(Charsets.UTF_8); writeInt(b.size); write(b) }
    private fun DataInputStream.text(max: Int): String { val n = readInt(); require(n in 0..max) { "Damaged batch" }; val b = ByteArray(n); readFully(b); return String(b, Charsets.UTF_8) }

    fun encode(batch: List<Triple<Entry, Int, Int>>): ByteArray {
        require(batch.size <= MAX_ENTRIES)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { o ->
            o.writeByte(1); o.writeInt(batch.size)
            for ((e, peers, seeds) in batch) {
                o.text(e.hash); o.text(e.title); o.writeLong(e.size); o.text(e.files); o.text(e.category)
                o.writeLong(e.added); o.writeLong(e.checked); o.writeInt(peers); o.writeInt(seeds); o.writeInt(e.totalFiles)
                o.writeBoolean(e.privateTorrent)
            }
        }
        return bytes.toByteArray()
    }

    /** Strict reader: anything unexpected rejects the whole batch. */
    fun decode(plain: ByteArray): List<Triple<Entry, Int, Int>> {
        val i = DataInputStream(plain.inputStream())
        require(i.readByte().toInt() == 1) { "Unsupported batch" }
        val n = i.readInt(); require(n in 0..MAX_ENTRIES) { "Damaged batch" }
        val out = ArrayList<Triple<Entry, Int, Int>>(n)
        repeat(n) {
            val hash = i.text(40); require(HASH.matches(hash)) { "Damaged batch" }
            val title = i.text(TITLE_BYTES); val size = i.readLong(); val files = i.text(FILES_BYTES); val category = i.text(CATEGORY_BYTES)
            val added = i.readLong(); val checked = i.readLong(); val peers = i.readInt(); val seeds = i.readInt(); val total = i.readInt()
            val priv = i.readBoolean()
            require(size >= -1 && peers >= -1 && seeds >= -1 && total >= -1 && added >= 0 && checked >= 0) { "Damaged batch" }
            out.add(Triple(Entry(hash, title, size, files, category, added, checked = checked, crawled = true, privateTorrent = priv, totalFiles = total), peers, seeds))
        }
        require(i.read() == -1) { "Damaged batch" }
        return out
    }
}

/**
 * The holding store the crawler writes to while the app is locked (Pro).
 *
 * Nothing written here can be read back until the catalogue is unlocked: the files are encrypted to
 * a public key, and the private key needs the catalogue key. Filters that need protected settings
 * (blocked keywords) and the duplicate check against the catalogue run when the batches are merged.
 * Plain text never reaches storage: batches are encrypted in memory before they are written.
 */
object CrawlInbox {
    const val MAX_BYTES = 256L * 1024 * 1024
    const val MAX_FILES = 4000
    private const val HEADROOM = 16L * 1024 * 1024
    private val PUB_MAGIC = "DHTPIPK1".toByteArray(Charsets.US_ASCII)
    private val PRIV_MAGIC = "DHTPISK1".toByteArray(Charsets.US_ASCII)
    private const val PREF = "crawlWhileLocked"

    class Result(val added: Int, val files: Int, val damaged: Int)

    private val random = SecureRandom()
    private val keyLock = Any()
    private val fileLock = Any()
    private class Pub(val id: ByteArray, val key: PublicKey)
    @Volatile private var pub: Pub? = null
    @Volatile private var usage: LongArray? = null

    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean(PREF, true)
    fun dir(c: Context) = File(c.filesDir, "crawl-inbox")
    private fun pubFile(c: Context) = File(c.filesDir, "crawl-inbox.pub")
    private fun privFile(c: Context) = File(c.filesDir, "crawl-inbox.priv")

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val part = File(target.parentFile, "${target.name}-${UUID.randomUUID()}.partial")
        try { FileOutputStream(part).use { it.write(bytes); it.fd.sync() }; Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) } finally { part.delete() }
    }

    /** The public key, read once and kept. Public keys are not secret; the phone seal stops them being swapped. */
    private fun publicKey(c: Context): Pub? {
        pub?.let { return it }
        synchronized(keyLock) {
            pub?.let { return it }
            return try {
                val f = pubFile(c); val p = privFile(c)
                if (!f.isFile || !p.isFile || f.length() !in 100L..4096L) return null
                val b = f.readBytes()
                if (!b.copyOfRange(0, PUB_MAGIC.size).contentEquals(PUB_MAGIC)) return null
                val encoded = CatalogueKey.seal.open(b.copyOfRange(PUB_MAGIC.size, b.size))
                Pub(InboxCrypto.keyId(encoded), InboxCrypto.publicKey(encoded)).also { pub = it }
            } catch (_: Exception) { null }
        }
    }

    /** True when the crawler can carry on while locked: switched on, password on and keys made. */
    fun ready(c: Context) = enabled(c) && CatalogueKey.passwordOn(c) && publicKey(c) != null

    /** Makes the key pair if needed. Needs the unlocked catalogue. Worker only (RSA key generation is slow). */
    fun ensureKeys(c: Context) {
        val dek = CatalogueKey.keyForWrapping()
        try {
            synchronized(keyLock) {
                val have = publicKey(c)
                if (have != null && runCatching { privateKey(c, have.id, dek) }.isSuccess) return
                pub = null
                val pair = InboxCrypto.newKeyPair(random)
                val pubEncoded = pair.public.encoded
                val id = InboxCrypto.keyId(pubEncoded)
                val privEncoded = pair.private.encoded
                val protected = try { InboxCrypto.protectPrivate(privEncoded, id, dek, random) } finally { privEncoded.fill(0) }
                atomicWrite(privFile(c), PRIV_MAGIC + CatalogueKey.seal.seal(protected))
                atomicWrite(pubFile(c), PUB_MAGIC + CatalogueKey.seal.seal(pubEncoded))
                pub = Pub(id, pair.public)
            }
        } finally { dek.fill(0) }
    }

    private fun privateKey(c: Context, id: ByteArray, dek: ByteArray): PrivateKey {
        val b = privFile(c).readBytes()
        require(b.size > PRIV_MAGIC.size && b.copyOfRange(0, PRIV_MAGIC.size).contentEquals(PRIV_MAGIC)) { "Damaged key" }
        val protected = CatalogueKey.seal.open(b.copyOfRange(PRIV_MAGIC.size, b.size))
        return InboxCrypto.openPrivate(protected, id, dek)
    }

    private fun batches(c: Context): List<File> {
        val d = dir(c)
        val all = d.listFiles() ?: return emptyList()
        // A partial file left by a crash holds only encrypted bytes, but it is never needed.
        all.filter { it.name.endsWith(".partial") }.forEach { it.delete() }
        return all.filter { it.isFile && it.name.endsWith(".box") }.sortedBy { it.name }
    }
    private fun measure(c: Context): LongArray = usage ?: synchronized(fileLock) {
        usage ?: batches(c).let { longArrayOf(it.size.toLong(), it.sumOf { f -> f.length() }) }.also { usage = it }
    }
    fun pending(c: Context): Int = measure(c)[0].toInt()
    fun full(c: Context): Boolean { val u = measure(c); return u[0] >= MAX_FILES || u[1] >= MAX_BYTES - HEADROOM }

    /** Encrypts and stores one batch. Returns false if there is no key or the store is full. */
    fun write(c: Context, batch: List<Triple<Entry, Int, Int>>): Boolean {
        if (batch.isEmpty()) return true
        val key = publicKey(c) ?: return false
        if (full(c)) return false
        val blob = batch.chunked(InboxCrypto.MAX_ENTRIES).map { part ->
            val plain = InboxCrypto.encode(part)
            try { InboxCrypto.seal(key.key, key.id, plain, random) } finally { plain.fill(0) }
        }
        synchronized(fileLock) {
            val d = dir(c); if (!d.isDirectory && !d.mkdirs()) return false
            val u = measure(c)
            if (u[0] + blob.size > MAX_FILES || u[1] + blob.sumOf { it.size.toLong() } > MAX_BYTES) return false
            for (b in blob) {
                val name = "%013d-%s".format(System.currentTimeMillis(), UUID.randomUUID())
                atomicWrite(File(d, "$name.box"), b)
                u[0]++; u[1] += b.size
            }
        }
        return true
    }

    /**
     * Decrypts up to [maxFiles] batches oldest first and hands each to [save], which must store it or
     * throw. A batch is deleted only after it has been stored. Damaged batches, or batches sealed to a
     * key that no longer exists, cannot be read by anyone and are deleted.
     */
    fun drain(c: Context, maxFiles: Int, save: (List<Triple<Entry, Int, Int>>) -> Int): Result {
        val files = synchronized(fileLock) { batches(c) }.take(maxFiles)
        if (files.isEmpty()) return Result(0, 0, 0)
        val dek = CatalogueKey.keyForWrapping()
        val key = try {
            val p = publicKey(c)
            if (p == null) null else runCatching { p.id to privateKey(c, p.id, dek) }.getOrNull()
        } finally { dek.fill(0) }
        var added = 0; var done = 0; var damaged = 0
        try {
            for (f in files) {
                val blob = try { synchronized(fileLock) { if (f.isFile && f.length() <= InboxCrypto.MAX_BLOB) f.readBytes() else null } } catch (_: Exception) { null }
                val batch = if (blob == null || key == null || InboxCrypto.keyIdOf(blob)?.contentEquals(key.first) != true) null else try {
                    val plain = InboxCrypto.open(key.second, key.first, blob)
                    try { InboxCrypto.decode(plain) } finally { plain.fill(0) }
                } catch (_: Exception) { null }
                if (batch == null) {
                    // Without the matching key a batch can never be opened, so keeping it helps no one.
                    if (key == null && blob != null && f.isFile && publicKey(c) != null) { /* key unreadable right now: keep for a retry */ continue }
                    delete(f); damaged++; continue
                }
                added += save(batch)
                delete(f); done++
            }
        } finally { usage = null }
        return Result(added, done, damaged)
    }

    private fun delete(f: File) = synchronized(fileLock) { f.delete() || !f.exists() }

    /** Removes everything waiting to be merged. Keeps the keys. */
    fun discard(c: Context): Boolean = synchronized(fileLock) {
        try {
            val all = dir(c).listFiles() ?: return@synchronized !dir(c).exists()
            all.map { it.delete() || !it.exists() }.all { it }
        } finally { usage = null }
    }

    /** Removes the store and its keys, for a full erase. */
    fun erase(c: Context): Boolean {
        var ok = discard(c)
        synchronized(keyLock) {
            pub = null
            for (f in listOf(pubFile(c), privFile(c))) if (f.exists() && (!f.delete() || f.exists())) ok = false
            c.filesDir.listFiles()?.filter { it.name.startsWith("crawl-inbox.") && it.name.endsWith(".partial") }?.forEach { if (!it.delete()) ok = false }
        }
        dir(c).delete()
        return ok
    }
}
