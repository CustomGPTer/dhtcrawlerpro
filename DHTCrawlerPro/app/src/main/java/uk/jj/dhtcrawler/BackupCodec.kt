// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import java.io.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.DigestInputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupSnapshot(val entries: List<Entry>, val preferences: Map<String, String>)
data class BackupInfo(val count: Int, val preferences: Map<String, String>, val version: Int, val digest: String)

/**
 * DHTCBK02 streams a sequence of authenticated frames. Each archive has a new random
 * salt and random initial 96-bit nonce. XOR with the frame counter makes every nonce
 * unique within that archive. AAD binds the header, frame sequence and plaintext length.
 * A final authenticated empty frame is mandatory, followed by physical EOF.
 * DHTCBK01 uses its original single bounded GCM message and can still be read.
 */
object BackupCodec {
    const val MAX_PLAIN = 16 * 1024 * 1024 // Legacy reader only.
    const val MAX_ENTRIES = 2_000_000 // 1M crawler limit plus protected and personal entries.
    private const val CHUNK = 128 * 1024
    private const val FIELD_BYTES = 4_000_000
    private val v1 = "DHTCBK01".toByteArray(Charsets.US_ASCII)
    private val v2 = "DHTCBK02".toByteArray(Charsets.US_ASCII)
    private val rng = SecureRandom()
    private val hex = Regex("[a-f0-9]{40}")
    val booleanPrefs = linkedMapOf(
        "vpnNotice" to true, "metered" to false, "compact" to false, "historyEnabled" to false,
        "cleanTitles" to true, "groupVersions" to true, "trackers" to false, "translateShow" to true,
        "crawlVpnOnly" to false, "crawlPauseSaver" to true, "crawlSkipAdult" to true,
        "crawlSkipBlocked" to true, "crawlUltraGuard" to true
    )
    val intPrefs = linkedMapOf("crawlNodes" to 10_000, "crawlLimit" to 500_000, "crawlDailyMb" to 250)
    val stringPrefs = linkedMapOf("crawlNetwork" to "wifi", "crawlSpeed" to "normal")
    val sensitiveKeys = setOf("history", "presets", "blocked", "allowed")
    val preferenceKeys = booleanPrefs.keys + intPrefs.keys + stringPrefs.keys + sensitiveKeys
    private val oldKeys = setOf("vpnNotice", "metered", "compact", "historyEnabled", "history", "presets", "blocked", "allowed")

    private fun cancelled(cancel: AtomicBoolean) {
        if (cancel.get() || Thread.currentThread().isInterrupted) throw CancellationException()
    }

    fun validate(e: Entry) {
        require(hex.matches(e.hash) && e.title.isNotBlank() && e.title.length <= 2000 &&
            e.files.length <= 1_000_000 && e.category in Categories.all && e.titleEn.length <= 2000 &&
            e.size >= -1 && e.added >= 0 && e.checked >= 0 && e.peers >= -1 && e.seeds >= -1 &&
            e.totalFiles >= -1 && e.lastAttempt >= 0 && e.gkey.length <= 4000) { "A catalogue entry cannot be backed up. The original catalogue is unchanged." }
    }

    private fun derive(pass: CharArray, header: ByteArray, legacy: Boolean): ByteArray {
        val spec = PBEKeySpec(pass, header.copyOfRange(8, 24), if (legacy) 210_000 else 600_000, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }

    private fun cipher(mode: Int, key: ByteArray, header: ByteArray, index: Long, length: Int): Cipher {
        val nonce = header.copyOfRange(24, 36)
        if (index >= 0) for (i in 0..7) nonce[11-i] = (nonce[11-i].toInt() xor (index ushr (i * 8)).toInt()).toByte()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(header)
            if (index >= 0) updateAAD(ByteBuffer.allocate(12).putLong(index).putInt(length).array())
        }
    }

    private class FramesOut(val dst: DataOutputStream, val key: ByteArray, val header: ByteArray, val cancel: AtomicBoolean) : OutputStream() {
        private val buf = ByteArray(CHUNK)
        private var n = 0
        private var seq = 0L
        override fun write(b: Int) {
            if (n == CHUNK) emit()
            buf[n++] = b.toByte()
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            var i = off
            while (i < off + len) {
                if (n == CHUNK) emit()
                val count = minOf(CHUNK - n, off + len - i)
                System.arraycopy(b, i, buf, n, count)
                n += count
                i += count
            }
        }
        private fun emit() {
            cancelled(cancel)
            val block = cipher(Cipher.ENCRYPT_MODE, key, header, seq++, n).doFinal(buf, 0, n)
            dst.writeInt(n)
            dst.write(block)
            n = 0
        }
        fun finish() {
            if (n > 0) emit()
            emit()
            dst.flush()
        }
        override fun close() { buf.fill(0) }
    }

    private class FramesIn(val src: DataInputStream, val key: ByteArray, val header: ByteArray, val cancel: AtomicBoolean) : InputStream() {
        private var frame = ByteArray(0)
        private var pos = 0
        private var seq = 0L
        private var done = false
        private fun availableFrame(): Boolean {
            if (done) return false
            if (pos < frame.size) return true
            cancelled(cancel)
            frame.fill(0)
            val n = src.readInt()
            require(n in 0..CHUNK) { "Damaged backup frame." }
            val encrypted = ByteArray(n + 16)
            src.readFully(encrypted)
            frame = cipher(Cipher.DECRYPT_MODE, key, header, seq++, n).doFinal(encrypted)
            pos = 0
            if (n == 0) {
                require(src.read() == -1) { "Unexpected data after the backup." }
                done = true
            }
            return !done
        }
        override fun read(): Int = if (availableFrame()) frame[pos++].toInt() and 255 else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!availableFrame()) return -1
            val n = minOf(len, frame.size - pos)
            System.arraycopy(frame, pos, b, off, n)
            pos += n
            return n
        }
        override fun close() { frame.fill(0) }
    }

    fun writeStream(output: OutputStream, pass: CharArray, settings: Map<String, String>, cancel: AtomicBoolean,
                    each: ((Entry) -> Unit) -> Unit): Int {
        require(pass.size in 8..128) { "Choose a passphrase of 8–128 characters." }
        cancelled(cancel)
        val header = v2 + ByteArray(28).also(rng::nextBytes)
        val key = derive(pass, header, false)
        try {
            cancelled(cancel)
            output.write(header)
            FramesOut(DataOutputStream(output), key, header, cancel).use { frames ->
                val out = DataOutputStream(frames)
                val prefs = settings.filterKeys { it in preferenceKeys }.toSortedMap()
                out.writeInt(prefs.size)
                for ((k, v) in prefs) {
                    checkSetting(k, v)
                    putText(out, k, 40)
                    putText(out, v, 1_000_000)
                }
                var count = 0
                each { e ->
                    cancelled(cancel)
                    require(count < MAX_ENTRIES) { "This backup exceeds the supported number of entries." }
                    validate(e)
                    out.writeByte(1)
                    putText(out, e.hash, 40)
                    putText(out, e.title, 8000)
                    out.writeLong(e.size)
                    putText(out, e.files, FIELD_BYTES)
                    putText(out, e.category, 40)
                    out.writeLong(e.added)
                    out.writeBoolean(e.favourite)
                    out.writeLong(e.checked)
                    out.writeInt(e.peers)
                    out.writeInt(e.seeds)
                    out.writeBoolean(e.crawled)
                    putText(out, e.titleEn, 8000)
                    out.writeBoolean(e.opened)
                    out.writeBoolean(e.junk)
                    putText(out, e.gkey, 16000)
                    out.writeBoolean(e.privateTorrent)
                    out.writeInt(e.totalFiles)
                    out.writeLong(e.lastAttempt)
                    count++
                }
                out.writeByte(0)
                out.writeInt(count)
                frames.finish()
                return count
            }
        } finally { key.fill(0) }
    }

    /**
     * Pass one validates the full file without a visitor. Pass two must visit entries
     * inside a transaction that commits only after this function returns successfully.
     * Comparing the complete file digest also rejects a changed document between passes.
     */
    fun readStream(input: InputStream, pass: CharArray, cancel: AtomicBoolean, expected: BackupInfo? = null,
                   visit: (Entry) -> Unit = {}): BackupInfo {
        require(pass.size in 8..128) { "Enter the backup passphrase." }
        cancelled(cancel)
        val digest = MessageDigest.getInstance("SHA-256")
        val src = DataInputStream(DigestInputStream(input.buffered(65536), digest))
        try {
            val header = ByteArray(36)
            src.readFully(header)
            val magic = header.copyOfRange(0, 8)
            val legacy = magic.contentEquals(v1)
            require(legacy || magic.contentEquals(v2)) { "This is not a supported DHT Crawler backup." }
            val key = derive(pass, header, legacy)
            try {
                val info = if (legacy) readLegacy(src, key, header, cancel, visit)
                else FramesIn(src, key, header, cancel).use { readRecords(DataInputStream(it), false, cancel, visit) }
                cancelled(cancel)
                val result = info.copy(digest = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
                require(expected == null || expected == result) { "This file changed after the preview. Reopen the backup." }
                return result
            } finally { key.fill(0) }
        } catch (_: AEADBadTagException) {
            error("Incorrect passphrase or damaged backup.")
        } catch (_: EOFException) {
            error("The backup is incomplete.")
        }
    }

    private fun readLegacy(src: DataInputStream, key: ByteArray, header: ByteArray, cancel: AtomicBoolean, visit: (Entry) -> Unit): BackupInfo {
        val buf = ByteArray(MAX_PLAIN + 16)
        var n = 0
        while (n < buf.size) {
            cancelled(cancel)
            val r = src.read(buf, n, minOf(65536, buf.size - n))
            if (r < 0) break
            n += r
        }
        require(n >= 16 && src.read() == -1) { "Invalid legacy backup size." }
        val plain = cipher(Cipher.DECRYPT_MODE, key, header, -1, n).doFinal(buf, 0, n)
        try { return readRecords(DataInputStream(ByteArrayInputStream(plain)), true, cancel, visit) }
        finally { plain.fill(0) }
    }

    private fun checkSetting(k: String, v: String) {
        val ok = when (k) {
            in booleanPrefs -> v == "true" || v == "false"
            "crawlSpeed" -> v in setOf("slow", "normal", "fast", "extra", "ultra")
            "crawlNetwork" -> v in setOf("wifi", "any", "wifi_charging")
            "crawlNodes" -> v.toIntOrNull() in 1000..100000
            "crawlLimit" -> v.toIntOrNull() in setOf(50000, 100000, 250000, 500000, 1000000)
            "crawlDailyMb" -> v.toIntOrNull() in setOf(0, 100, 250, 500, 1024, 2048)
            in sensitiveKeys -> true
            else -> false
        }
        require(ok) { "Invalid backup setting." }
    }

    private fun readRecords(data: DataInputStream, legacy: Boolean, cancel: AtomicBoolean, visit: (Entry) -> Unit): BackupInfo {
        val settings = LinkedHashMap<String, String>()
        val allowed = if (legacy) oldKeys else preferenceKeys
        val prefsCount = data.readInt()
        require(prefsCount in 0..allowed.size) { "Invalid backup settings." }
        repeat(prefsCount) {
            val k = getText(data, 40)
            require(k in allowed && k !in settings) { "Invalid backup setting name." }
            val v = getText(data, if (legacy) 200000 else 1_000_000)
            checkSetting(k, v)
            settings[k] = v
        }
        val oldCount = if (legacy) data.readInt().also { require(it in 0..50_000) } else -1
        val oldHashes = if (legacy) HashSet<String>() else null
        var count = 0
        while (true) {
            cancelled(cancel)
            if (legacy) {
                if (count == oldCount) break
            } else {
                val marker = data.readUnsignedByte()
                if (marker == 0) break
                require(marker == 1) { "Invalid backup record." }
            }
            require(count < MAX_ENTRIES) { "Too many entries in backup." }
            val hash = getText(data, 40)
            require(oldHashes?.add(hash) != false) { "Duplicate legacy backup entry." }
            val e = Entry(hash, getText(data, if (legacy) 2000 else 8000), data.readLong(),
                getText(data, if (legacy) 1_000_000 else FIELD_BYTES), getText(data, 40), data.readLong(),
                data.readBoolean(), data.readLong(), data.readInt(), data.readInt(),
                crawled = !legacy && data.readBoolean(), titleEn = if (legacy) "" else getText(data, 8000),
                opened = !legacy && data.readBoolean(), junk = !legacy && data.readBoolean(),
                gkey = if (legacy) "" else getText(data, 16000), privateTorrent = !legacy && data.readBoolean(),
                totalFiles = if (legacy) -1 else data.readInt(), lastAttempt = if (legacy) 0L else data.readLong())
            validate(e)
            // V1 preserved neither source nor private flag. Do not expose any file-based
            // record to public peers until the original torrent confirms its status.
            visit(if (legacy && e.files.isNotEmpty()) e.copy(privateTorrent = true) else e)
            count++
        }
        if (!legacy) require(data.readInt() == count) { "Incorrect backup entry count." }
        require(data.read() == -1) { "Unexpected backup data." }
        return BackupInfo(count, settings, if (legacy) 1 else 2, "")
    }

    // Small snapshot adapters retained for callers of the original codec.
    fun write(output: OutputStream, passphrase: CharArray, snapshot: BackupSnapshot) {
        writeStream(output, passphrase, snapshot.preferences, AtomicBoolean()) { visit -> snapshot.entries.forEach(visit) }
    }
    fun read(input: InputStream, passphrase: CharArray): BackupSnapshot {
        val entries = ArrayList<Entry>()
        val info = readStream(input, passphrase, AtomicBoolean()) { entries.add(it) }
        return BackupSnapshot(entries, info.preferences)
    }
    private fun putText(out: DataOutputStream, value: String, limit: Int) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        try {
            require(bytes.size <= limit) { "Backup field exceeds safe limits." }
            out.writeInt(bytes.size)
            out.write(bytes)
        } finally { bytes.fill(0) }
    }
    private fun getText(input: DataInputStream, limit: Int): String {
        val n = input.readInt()
        require(n in 0..limit) { "Invalid backup field." }
        if (n == 0) return ""
        val bytes = ByteArray(n)
        try {
            input.readFully(bytes)
            return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } finally { bytes.fill(0) }
    }
}

object ExportCodec {
    /** CSV text cells are quoted and cannot start a spreadsheet formula. */
    fun csvCell(value:String):String {val safe=if(value.trimStart().firstOrNull() in listOf('=','+','-','@')||value.firstOrNull() in listOf('\t','\r','\n')) "'$value" else value;return "\"${safe.replace("\"","\"\"")}\""}
    fun csvRow(e:Entry):String=listOf(e.hash,e.title,if(e.size<0)"" else e.size.toString(),e.category,e.files,if(e.favourite)"Yes" else "No",e.added.toString(),if(e.checked==0L)"" else e.checked.toString(),if(e.peers<0)"" else e.peers.toString(),if(e.seeds<0)"" else e.seeds.toString()).joinToString(",",transform=::csvCell)
    const val csvHeader="Infohash,Title,Bytes,Category,Files,Favourite,Added UTC ms,Checked UTC ms,Peer reports,Estimated seeds"
}
