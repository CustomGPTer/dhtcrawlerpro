// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.RandomAccessFile
import java.io.InputStream
import java.io.OutputStream
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object Magnets {
    /** Well-known public trackers, added so torrent clients find peers faster than with the DHT alone. */
    val trackers = listOf("udp://tracker.opentrackr.org:1337/announce", "udp://open.demonii.com:1337/announce", "udp://open.stealth.si:80/announce", "udp://tracker.torrent.eu.org:451/announce", "udp://exodus.desync.com:6969/announce", "udp://tracker.openbittorrent.com:6969/announce")
    fun link(e: Entry, withTrackers: Boolean): String = if (e.privateTorrent) "" else "magnet:?xt=urn:btih:${e.hash}&dn=${android.net.Uri.encode(e.title)}" + (if (e.size >= 0) "&xl=${e.size}" else "") + (if (withTrackers) trackers.joinToString("") { "&tr=" + android.net.Uri.encode(it) } else "")
}

/** Exports (HTML viewer page, CSV, magnet list, database backup) and database backup import. */
object Exporter {
    enum class Format(val label: String, val detail: String) {
        HTML("HTML page", "Search and copy in any browser, offline"),
        CSV("CSV spreadsheet", "Opens in Excel or Google Sheets"),
        MAGNETS("Magnet list (.txt)", "One link per line, ready to paste"),
        DATABASE("Database backup (.zip)", "Whole records plus the PC viewer; imports on another phone")
    }
    const val ZIP_ABOVE = 20_000
    private val iso = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.UK).apply { timeZone = TimeZone.getTimeZone("UTC") }
    private fun isoDate(ms: Long) = if (ms <= 0) "" else synchronized(iso) { iso.format(Date(ms)) } + " UTC"
    fun stamp(): String = SimpleDateFormat("yyyy-MM-dd", Locale.UK).format(Date())
    fun zipped(format: Format, count: Int) = format == Format.DATABASE || (format != Format.MAGNETS && count > ZIP_ABOVE)
    fun fileName(format: Format, count: Int): String { val base = "DHT Crawler Pro " + (if (format == Format.DATABASE) "backup " else "export ") + stamp()
        return base + when { zipped(format, count) -> ".zip"; format == Format.HTML -> ".html"; format == Format.CSV -> ".csv"; else -> ".txt" } }
    fun mime(format: Format, count: Int) = when { zipped(format, count) -> "application/zip"; format == Format.HTML -> "text/html"; format == Format.CSV -> "text/csv"; else -> "text/plain" }

    /** Writes the export. [each] streams the chosen entries. Returns the number written. */
    fun write(context: Context, format: Format, count: Int, title: String, trackers: Boolean, out: OutputStream, cancel: AtomicBoolean, each: ((Entry) -> Unit) -> Unit): Int {
        val inner = when (format) { Format.HTML -> "DHT Crawler Pro export.html"; Format.CSV -> "DHT Crawler Pro export.csv"; else -> "magnets.txt" }
        if (format == Format.DATABASE) return writeDatabase(context, title, trackers, out, cancel, each)
        if (!zipped(format, count)) return writeOne(context, format, title, trackers, out, cancel, each)
        ZipOutputStream(out).use { zip -> zip.putNextEntry(ZipEntry(inner)); val n = writeOne(context, format, title, trackers, NonClosing(zip), cancel, each); zip.closeEntry(); zip.finish(); return n }
    }

    private class NonClosing(val o: OutputStream) : OutputStream() { override fun write(b: Int) = o.write(b); override fun write(b: ByteArray, off: Int, len: Int) = o.write(b, off, len); override fun flush() = o.flush(); override fun close() = o.flush() }

    private fun writeOne(context: Context, format: Format, title: String, trackers: Boolean, out: OutputStream, cancel: AtomicBoolean, each: ((Entry) -> Unit) -> Unit): Int {
        var n = 0
        out.bufferedWriter(Charsets.UTF_8).use { w ->
            when (format) {
                Format.CSV -> { w.write(0xFEFF); w.write(CSV_HEADER); w.write("\r\n"); each { e -> check(cancel); w.write(csvRow(e, trackers)); w.write("\r\n"); n++ } }
                Format.MAGNETS -> each { e ->
                    check(cancel)
                    if (!e.privateTorrent) {
                        w.write(Magnets.link(e, trackers))
                        w.write("\n")
                        n++
                    }
                }
                else -> { val (head, tail) = template(context, title, "data", trackers, "Each file list is a 2,000-character preview. Export a database backup to search all stored names.")
                    w.write(head); var first = true; val cap = 2000
                    each { e -> check(cancel); if (!first) w.write(","); first = false; row(w, e, cap); n++ }
                    w.write(tail) }
            }
        }
        return n
    }
    private fun check(cancel: AtomicBoolean) { if (cancel.get()) throw CancellationException() }

    const val CSV_HEADER = "Clean title,Original name,Infohash,Magnet link,Size (bytes),Size,Type,File count,Files,Seeds,Peer reports,First seen,Last checked,Favourite,Source,English title,Private torrent"
    private fun size(n: Long): String { if (n < 0) return ""; if (n < 1024) return "$n B"; val u = listOf("KB", "MB", "GB", "TB", "PB"); var x = n / 1024.0; var i = 0; while (x >= 1024 && i < u.lastIndex) { x /= 1024; i++ }; return String.format(Locale.UK, "%.1f %s", x, u[i]) }
    fun csvRow(e: Entry, trackers: Boolean): String = listOf(CleanTitle.clean(e.title), e.title, e.hash, Magnets.link(e, trackers), if (e.size < 0) "" else e.size.toString(), size(e.size), Categories.label(e.category), e.fileCount.toString(), e.files, if (e.seeds < 0) "" else e.seeds.toString(), if (e.peers < 0) "" else e.peers.toString(), isoDate(e.added), isoDate(e.checked), if (e.favourite) "Yes" else "No", if (e.crawled) "Crawled" else "Imported", e.titleEn, if (e.privateTorrent) "Yes" else "No").joinToString(",", transform = ExportCodec::csvCell)

    /** JSON string safe to place inside a <script> block (no "<", line separators escaped). */
    fun js(s: String): String { val b = StringBuilder(s.length + 8); b.append('"')
        for (ch in s) when { ch == '"' -> b.append("\\\""); ch == '\\' -> b.append("\\\\"); ch == '<' -> b.append("\\u003c"); ch == '>' -> b.append("\\u003e"); ch == '&' -> b.append("\\u0026"); ch == '\n' -> b.append("\\n"); ch == '\r' -> b.append("\\r"); ch == '\t' -> b.append("\\t"); ch < ' ' || ch == ' ' || ch == ' ' -> b.append(String.format(Locale.ROOT, "\\u%04x", ch.code)); else -> b.append(ch) }
        return b.append('"').toString() }
    private fun row(w: Writer, e: Entry, cap: Int) { w.write("["); w.write(js(CleanTitle.clean(e.title))); w.write(","); w.write(js(e.title)); w.write(","); w.write(js(e.hash)); w.write(",${e.size},"); w.write(js(e.category)); w.write(","); w.write(js(e.files.take(cap))); w.write(",${e.seeds},${e.peers},${e.added},${e.checked},${e.favourite},${e.crawled},"); w.write(js(e.titleEn)); w.write(",${e.fileCount},${e.privateTorrent},${e.files.length > cap || e.incomplete}]") }

    /** Viewer page split around the data block. mode "data" embeds rows; "db" embeds sql.js so a backup file can be opened. */
    fun template(context: Context, title: String, mode: String, trackers: Boolean, note: String?): Pair<String, String> {
        val page = context.assets.open("viewer.html").use { it.readBytes().toString(Charsets.UTF_8) }
        val meta = "{\"title\":" + js(title) + ",\"mode\":" + js(mode) + ",\"app\":" + js("DHT Crawler Pro " + TorusApps.installedVersionName(context)) + ",\"exported\":" + System.currentTimeMillis() + ",\"trackers\":[" + (if (trackers) Magnets.trackers.joinToString(",") { js(it) } else "") + "]" + (if (note != null) ",\"note\":" + js(note) else "") + "}"
        var p = page
        if (mode == "db") { val code = context.assets.open("sqljs/sql-wasm.js").use { it.readBytes().toString(Charsets.UTF_8) }; val wasm = context.assets.open("sqljs/sql-wasm.wasm").use { android.util.Base64.encodeToString(it.readBytes(), android.util.Base64.NO_WRAP) }
            p = p.replace("/*__SQLJS__*/", code.replace("</", "<\\/") + "\nwindow.SQLJS_WASM=\"" + wasm + "\";") }
        val i = p.indexOf("__DATA__"); return p.substring(0, i).replace("__META__", meta) + (if (mode == "db") "" else "[") to (if (mode == "db") "[]" else "]") + p.substring(i + 8)
    }

    // Open both descriptors against an EMPTY private file. Unlink it before writing a
    // single catalogue byte. No named copy can survive process death. One SQLite
    // connection is kept throughout. If the phone cannot do this, fail before writing.
    private val activeTransfers = HashSet<AtomicBoolean>()
    private const val DB_LIMIT = 4L * 1024 * 1024 * 1024
    private val scratchPattern = Regex("""(?:import-catalogue|export-catalogue|dhtpc-[a-zA-Z0-9_-]+)\.db(?:-journal|-wal|-shm)?""")

    /** Called once at process startup and again by the catalogue erase operation. */
    @Synchronized fun cleanup(context: Context): Boolean {
        activeTransfers.forEach { it.set(true) }
        return try {
            val files = context.cacheDir.listFiles() ?: return false
            var ok = true
            for (file in files) {
                if (scratchPattern.matches(file.name) && file.exists() && !file.delete()) ok = false
            }
            ok
        } catch (_: Exception) { false }
    }

    @Suppress("DEPRECATION") // Keep the descriptor alive while the progress window is visible.
    private fun <T> staging(context: Context, readOnly: Boolean, cancel: AtomicBoolean,
                            block: (SQLiteDatabase, RandomAccessFile) -> T): T {
        val file = synchronized(this) {
            check(cancel)
            val tmp = File.createTempFile("dhtpc-", ".db", context.cacheDir)
            activeTransfers.add(cancel)
            tmp
        }
        try {
            RandomAccessFile(file, "rw").use { raw ->
                val mode = if (readOnly) SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE
                val builder = SQLiteDatabase.OpenParams.Builder()
                    .setOpenFlags(mode or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
                    .setIdleConnectionTimeout(Long.MAX_VALUE)
                    .setErrorHandler { /* No recovery side effects for a temporary import. */ }
                if (!readOnly) builder.setJournalMode("OFF").setSynchronousMode("OFF")
                val db = SQLiteDatabase.openDatabase(file, builder.build())
                try {
                    if (!readOnly) {
                        val journal = db.rawQuery("PRAGMA journal_mode", null).use { if (it.moveToFirst()) it.getString(0) else "" }
                        require(journal.equals("off", true)) { "Cannot stage this export privately on this device." }
                    }
                    db.execSQL("PRAGMA temp_store=MEMORY")
                    require(raw.length() == 0L && file.delete() && !file.exists()) { "Cannot open private temporary storage." }
                    check(cancel)
                    return block(db, raw)
                } finally { db.close() }
            }
        } finally {
            synchronized(this) {
                activeTransfers.remove(cancel)
                var clean = true
                for (suffix in listOf("", "-journal", "-wal", "-shm")) {
                    val part = File(file.path + suffix)
                    if (part.exists() && !part.delete()) clean = false
                }
                check(clean) { "Unable to clear temporary catalogue files." }
            }
        }
    }

    private fun writeDatabase(context: Context, title: String, trackers: Boolean, out: OutputStream, cancel: AtomicBoolean,
                              each: ((Entry) -> Unit) -> Unit): Int = staging(context, false, cancel) { db, raw ->
        var n = 0
        db.execSQL("CREATE TABLE entries (hash TEXT PRIMARY KEY, title TEXT NOT NULL, clean_title TEXT NOT NULL, title_en TEXT, magnet TEXT NOT NULL, size INTEGER NOT NULL, category TEXT NOT NULL, file_count INTEGER NOT NULL, files TEXT NOT NULL, seeds INTEGER NOT NULL, peers INTEGER NOT NULL, added INTEGER NOT NULL, checked INTEGER NOT NULL, favourite INTEGER NOT NULL, crawled INTEGER NOT NULL, opened INTEGER NOT NULL, junk INTEGER NOT NULL, private_torrent INTEGER NOT NULL, last_attempt INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE about (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        db.compileStatement("INSERT INTO entries VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)").use { ins ->
            db.beginTransaction()
            try {
                each { e ->
                    check(cancel)
                    ins.clearBindings()
                    ins.bindString(1, e.hash)
                    ins.bindString(2, e.title)
                    ins.bindString(3, CleanTitle.clean(e.title))
                    if (e.titleEn.isEmpty()) ins.bindNull(4) else ins.bindString(4, e.titleEn)
                    ins.bindString(5, Magnets.link(e, trackers))
                    ins.bindLong(6, e.size)
                    ins.bindString(7, e.category)
                    ins.bindLong(8, e.fileCount.toLong())
                    ins.bindString(9, e.files)
                    ins.bindLong(10, e.seeds.toLong())
                    ins.bindLong(11, e.peers.toLong())
                    ins.bindLong(12, e.added)
                    ins.bindLong(13, e.checked)
                    ins.bindLong(14, if (e.favourite) 1 else 0)
                    ins.bindLong(15, if (e.crawled) 1 else 0)
                    ins.bindLong(16, if (e.opened) 1 else 0)
                    ins.bindLong(17, if (e.junk) 1 else 0)
                    ins.bindLong(18, if (e.privateTorrent) 1 else 0)
                    ins.bindLong(19, e.lastAttempt)
                    check(ins.executeInsert() != -1L) { "A backup entry could not be saved." }
                    n++
                }
                check(cancel)
                for ((k,v) in listOf("app" to "DHT Crawler Pro", "version" to TorusApps.installedVersionName(context),
                    "exported_utc" to isoDate(System.currentTimeMillis()), "contents" to title,
                    "entries" to n.toString(), "format" to "dhtcrawler-backup-2")) {
                    db.execSQL("INSERT INTO about VALUES (?,?)", arrayOf(k, v))
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        // The entire single-file transaction is committed. There is no journal or WAL.
        require(raw.length() in 100L..DB_LIMIT) { "The PC database is too large for a 4 GiB transfer. Use an encrypted backup." }
        raw.seek(0)
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("catalogue.db"))
            val buffer = ByteArray(65536)
            while (true) {
                check(cancel)
                val size = raw.read(buffer)
                if (size < 0) break
                zip.write(buffer, 0, size)
            }
            zip.closeEntry()
            check(cancel)
            val (head, tail) = template(context, "DHT Crawler Pro backup", "db", trackers, null)
            zip.putNextEntry(ZipEntry("DHT Crawler Pro viewer.html"))
            zip.write((head + tail).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            check(cancel)
            zip.putNextEntry(ZipEntry("README.txt"))
            zip.write(README.replace("\n", "\r\n").toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            check(cancel)
            zip.finish()
        }
        n
    }
    private const val README = """DHT Crawler Pro database backup
===========================

catalogue.db
  Every entry with its stored file list, clean title, size, type,
  seeds, peer reports and dates. It is a standard SQLite database.
  Only public entries include magnets. Keep the original private torrent files.
  Older imports can have incomplete file lists or no saved private flag.
  Use this version of the app or later to preserve private flags when importing.

DHT Crawler Pro viewer.html
  Open it in any web browser (Chrome, Edge, Firefox, Safari) on a computer or
  phone, then choose catalogue.db. Search, filter, sort and copy public magnet links.
  For very large files, use a desktop SQLite viewer if the browser runs out of memory.
  It works offline and nothing is uploaded.

To move your catalogue to another phone
  In DHT Crawler Pro: Settings > Catalogue > Import database backup, then choose
  this zip file (or catalogue.db). Entries already on that phone are kept.

The file is not encrypted. Keep it somewhere private if you want it private.
"""

    class ImportResult(val read: Int, val added: Int)
    /** Open the complete ZIP or bare database before any target rows are changed.
     * Invalid records, cancellation or any later failure roll back the entire merge. */
    fun import(context: Context, input: InputStream, target: Catalogue, cancel: AtomicBoolean, progress: (Int) -> Unit): ImportResult =
        staging(context, true, cancel) { src, raw ->
            val buffered = input.buffered(65536)
            buffered.mark(8)
            val zipFile = buffered.read() == 80 && buffered.read() == 75
            buffered.reset()
            fun copy(from: InputStream) {
                val buf = ByteArray(65536)
                var total = 0L
                while (true) {
                    check(cancel)
                    val n = from.read(buf)
                    if (n < 0) break
                    total += n
                    require(total <= DB_LIMIT) { "That database exceeds the 4 GiB import limit." }
                    raw.write(buf, 0, n)
                }
            }
            if (zipFile) {
                ZipInputStream(buffered).use { zip ->
                    var found = false
                    var otherBytes = 0L
                    var names = 0
                    val skip = ByteArray(65536)
                    while (true) {
                        check(cancel)
                        val e = zip.nextEntry ?: break
                        require(++names <= 1000) { "Unexpected backup archive layout." }
                        if (!e.isDirectory && e.name.substringAfterLast('/').endsWith(".db", true)) {
                            require(!found) { "Select a backup containing a single database." }
                            copy(zip)
                            found = true
                        } else {
                            while (true) {
                                check(cancel)
                                val k = zip.read(skip)
                                if (k < 0) break
                                otherBytes += k
                                require(otherBytes <= 32L * 1024 * 1024) { "Unexpected files in backup archive." }
                            }
                        }
                        zip.closeEntry()
                    }
                    require(found) { "That zip has no catalogue.db in it." }
                }
            } else copy(buffered)
            check(cancel)
            raw.seek(0)
            val header = ByteArray(16)
            require(raw.read(header) == 16 && String(header, Charsets.US_ASCII) == "SQLite format 3\u0000") {
                "That isn't a DHT Crawler Pro database backup."
            }
            src.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='entries'", null).use {
                require(it.moveToFirst()) { "This database has no catalogue entries table." }
            }
            val cols = src.rawQuery("PRAGMA table_info(entries)", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }
            require("hash" in cols && "title" in cols) { "That isn't a DHT Crawler Pro database backup." }
            fun col(n: String, d: String) = if (n in cols) n else d
            val sql = "SELECT hash,title," + listOf(col("size", "-1"), col("files", "''"),
                col("category", "''"), col("added", "0"), col("favourite", "0"), col("checked", "0"),
                col("peers", "-1"), col("seeds", "-1"), col("crawled", col("source", "0")), col("title_en", "''"),
                col("opened", "0"), col("junk", "0"), col("private_torrent", col("is_private", "0")), col("file_count", "-1"), col("last_attempt", "0"))
                .joinToString(",") + " FROM entries"
            val hasPrivateFlag = "private_torrent" in cols || "is_private" in cols
            var read = 0
            val added = target.restoreStreaming({ cancel.get() }) { visit ->
                src.rawQuery(sql, null).use { c ->
                    while (c.moveToNext()) {
                        check(cancel)
                        val hash = (c.getString(0) ?: "").lowercase(Locale.ROOT)
                        val title = c.getString(1) ?: ""
                        val files = c.getString(3) ?: ""
                        val cat = c.getString(4).orEmpty().takeIf { it in Categories.all }
                            ?: TorrentImport.category(title + " " + files.replace('\n', ' '))
                        val addedAt = c.getLong(5).let { if (it <= 0) System.currentTimeMillis() else it }
                        fun flag(i: Int): Boolean {
                            val n = c.getLong(i)
                            require(!c.isNull(i) && n in 0L..1L) { "Invalid entry flag in the database backup." }
                            return n == 1L
                        }
                        val crawled = flag(10)
                        val privateTorrent = if (hasPrivateFlag) flag(14) else !crawled && files.isNotEmpty()
                        val entry = Entry(hash, title, c.getLong(2), files, cat, addedAt, flag(6),
                            c.getLong(7), c.getInt(8), c.getInt(9), crawled, c.getString(11).orEmpty(),
                            flag(12), flag(13), privateTorrent = privateTorrent, totalFiles = c.getInt(15), lastAttempt = c.getLong(16))
                        BackupCodec.validate(entry)
                        visit(entry)
                        if (++read % 1000 == 0) progress(read)
                    }
                }
                check(cancel)
            }
            ImportResult(read, added)
        }
}
