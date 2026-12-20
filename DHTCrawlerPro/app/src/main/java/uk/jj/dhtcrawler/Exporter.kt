// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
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
    fun link(e: Entry, withTrackers: Boolean): String = "magnet:?xt=urn:btih:${e.hash}&dn=${android.net.Uri.encode(e.title)}" + (if (e.size >= 0) "&xl=${e.size}" else "") + (if (withTrackers) trackers.joinToString("") { "&tr=" + android.net.Uri.encode(it) } else "")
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
                Format.MAGNETS -> each { e -> check(cancel); w.write(Magnets.link(e, trackers)); w.write("\n"); n++ }
                else -> { val (head, tail) = template(context, title, "data", trackers, null)
                    w.write(head); var first = true; val cap = 2000
                    each { e -> check(cancel); if (!first) w.write(","); first = false; row(w, e, cap); n++ }
                    w.write(tail) }
            }
        }
        return n
    }
    private fun check(cancel: AtomicBoolean) { if (cancel.get()) throw CancellationException() }

    const val CSV_HEADER = "Clean title,Original name,Infohash,Magnet link,Size (bytes),Size,Type,File count,Files,Seeds,Peer reports,First seen,Last checked,Favourite,Source,English title"
    private fun size(n: Long): String { if (n < 0) return ""; if (n < 1024) return "$n B"; val u = listOf("KB", "MB", "GB", "TB", "PB"); var x = n / 1024.0; var i = 0; while (x >= 1024 && i < u.lastIndex) { x /= 1024; i++ }; return String.format(Locale.UK, "%.1f %s", x, u[i]) }
    fun csvRow(e: Entry, trackers: Boolean): String = listOf(CleanTitle.clean(e.title), e.title, e.hash, Magnets.link(e, trackers), if (e.size < 0) "" else e.size.toString(), size(e.size), Categories.label(e.category), e.fileCount.toString(), e.files.take(30_000), if (e.seeds < 0) "" else e.seeds.toString(), if (e.peers < 0) "" else e.peers.toString(), isoDate(e.added), isoDate(e.checked), if (e.favourite) "Yes" else "No", if (e.crawled) "Crawled" else "Imported", e.titleEn).joinToString(",", transform = ExportCodec::csvCell)

    /** JSON string safe to place inside a <script> block (no "<", line separators escaped). */
    fun js(s: String): String { val b = StringBuilder(s.length + 8); b.append('"')
        for (ch in s) when { ch == '"' -> b.append("\\\""); ch == '\\' -> b.append("\\\\"); ch == '<' -> b.append("\\u003c"); ch == '>' -> b.append("\\u003e"); ch == '&' -> b.append("\\u0026"); ch == '\n' -> b.append("\\n"); ch == '\r' -> b.append("\\r"); ch == '\t' -> b.append("\\t"); ch < ' ' || ch == ' ' || ch == ' ' -> b.append(String.format(Locale.ROOT, "\\u%04x", ch.code)); else -> b.append(ch) }
        return b.append('"').toString() }
    private fun row(w: Writer, e: Entry, cap: Int) { w.write("["); w.write(js(CleanTitle.clean(e.title))); w.write(","); w.write(js(e.title)); w.write(","); w.write(js(e.hash)); w.write(",${e.size},"); w.write(js(e.category)); w.write(","); w.write(js(e.files.take(cap))); w.write(",${e.seeds},${e.peers},${e.added},${e.checked},${e.favourite},${e.crawled},"); w.write(js(e.titleEn)); w.write("]") }

    /** Viewer page split around the data block. mode "data" embeds rows; "db" embeds sql.js so a backup file can be opened. */
    fun template(context: Context, title: String, mode: String, trackers: Boolean, note: String?): Pair<String, String> {
        val page = context.assets.open("viewer.html").use { it.readBytes().toString(Charsets.UTF_8) }
        val meta = "{\"title\":" + js(title) + ",\"mode\":" + js(mode) + ",\"app\":" + js("DHT Crawler Pro " + TorusApps.installedVersionName(context)) + ",\"exported\":" + System.currentTimeMillis() + ",\"trackers\":[" + (if (trackers) Magnets.trackers.joinToString(",") { js(it) } else "") + "]" + (if (note != null) ",\"note\":" + js(note) else "") + "}"
        var p = page.replace("__META__", meta)
        if (mode == "db") { val code = context.assets.open("sqljs/sql-wasm.js").use { it.readBytes().toString(Charsets.UTF_8) }; val wasm = context.assets.open("sqljs/sql-wasm.wasm").use { android.util.Base64.encodeToString(it.readBytes(), android.util.Base64.NO_WRAP) }
            p = p.replace("/*__SQLJS__*/", code.replace("</", "<\\/") + "\nwindow.SQLJS_WASM=\"" + wasm + "\";") }
        val i = p.indexOf("__DATA__"); return p.substring(0, i) + (if (mode == "db") "" else "[") to (if (mode == "db") "[]" else "]") + p.substring(i + 8)
    }

    private fun writeDatabase(context: Context, title: String, trackers: Boolean, out: OutputStream, cancel: AtomicBoolean, each: ((Entry) -> Unit) -> Unit): Int {
        val file = File(context.cacheDir, "export-catalogue.db"); file.delete(); File(file.path + "-journal").delete()
        var n = 0
        try {
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            try {
                db.execSQL("CREATE TABLE entries (hash TEXT PRIMARY KEY, title TEXT NOT NULL, clean_title TEXT NOT NULL, title_en TEXT, magnet TEXT NOT NULL, size INTEGER NOT NULL, category TEXT NOT NULL, file_count INTEGER NOT NULL, files TEXT NOT NULL, seeds INTEGER NOT NULL, peers INTEGER NOT NULL, added INTEGER NOT NULL, checked INTEGER NOT NULL, favourite INTEGER NOT NULL, crawled INTEGER NOT NULL, opened INTEGER NOT NULL, junk INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE about (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
                val ins = db.compileStatement("INSERT OR IGNORE INTO entries VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")
                db.beginTransaction(); var inBatch = 0
                try {
                    each { e -> check(cancel)
                        ins.clearBindings(); ins.bindString(1, e.hash); ins.bindString(2, e.title); ins.bindString(3, CleanTitle.clean(e.title)); if (e.titleEn.isEmpty()) ins.bindNull(4) else ins.bindString(4, e.titleEn); ins.bindString(5, Magnets.link(e, trackers)); ins.bindLong(6, e.size); ins.bindString(7, e.category); ins.bindLong(8, e.fileCount.toLong()); ins.bindString(9, e.files); ins.bindLong(10, e.seeds.toLong()); ins.bindLong(11, e.peers.toLong()); ins.bindLong(12, e.added); ins.bindLong(13, e.checked); ins.bindLong(14, if (e.favourite) 1 else 0); ins.bindLong(15, if (e.crawled) 1 else 0); ins.bindLong(16, if (e.opened) 1 else 0); ins.bindLong(17, if (e.junk) 1 else 0)
                        ins.executeInsert(); n++
                        if (++inBatch >= 2000) { db.setTransactionSuccessful(); db.endTransaction(); db.beginTransaction(); inBatch = 0 } }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                for ((k, v) in listOf("app" to "DHT Crawler Pro", "version" to TorusApps.installedVersionName(context), "exported_utc" to isoDate(System.currentTimeMillis()), "contents" to title, "entries" to n.toString(), "format" to "dhtcrawler-backup-1")) db.execSQL("INSERT INTO about VALUES (?,?)", arrayOf(k, v))
            } finally { db.close() }
            check(cancel)
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("catalogue.db")); file.inputStream().use { it.copyTo(zip, 65536) }; zip.closeEntry()
                val (head, tail) = template(context, "DHT Crawler Pro backup", "db", trackers, null)
                zip.putNextEntry(ZipEntry("DHT Crawler Pro viewer.html")); zip.write((head + tail).toByteArray(Charsets.UTF_8)); zip.closeEntry()
                zip.putNextEntry(ZipEntry("README.txt")); zip.write(README.replace("\n", "\r\n").toByteArray(Charsets.UTF_8)); zip.closeEntry()
                zip.finish()
            }
        } finally { file.delete(); File(file.path + "-journal").delete() }
        return n
    }
    private const val README = """DHT Crawler Pro database backup
===========================

catalogue.db
  Every entry with its full file list, clean title, magnet link, size, type,
  seeds, peer reports and dates. It is a standard SQLite database.

DHT Crawler Pro viewer.html
  Open it in any web browser (Chrome, Edge, Firefox, Safari) on a computer or
  phone, then choose catalogue.db. Search, filter, sort, copy magnet links.
  It works offline and nothing is uploaded.

To move your catalogue to another phone
  In DHT Crawler Pro: Settings > Catalogue > Import database backup, then choose
  this zip file (or catalogue.db). Entries already on that phone are kept.

The file is not encrypted. Keep it somewhere private if you want it private.
"""

    class ImportResult(val read: Int, val added: Int)
    /** Imports a backup zip (or a bare catalogue.db). Existing entries are never changed. */
    fun import(context: Context, input: java.io.InputStream, target: Catalogue, cancel: AtomicBoolean, progress: (Int) -> Unit): ImportResult {
        val file = File(context.cacheDir, "import-catalogue.db"); file.delete()
        try {
            val buffered = java.io.BufferedInputStream(input, 65536); buffered.mark(8)
            val sig = ByteArray(4); val got = buffered.read(sig); buffered.reset()
            val limit = 4L * 1024 * 1024 * 1024
            fun copy(from: java.io.InputStream) { file.outputStream().use { o -> val buf = ByteArray(65536); var total = 0L; while (true) { check(cancel); val r = from.read(buf); if (r < 0) break; total += r; require(total <= limit) { "That file is too large to import (over 4 GB)." }; o.write(buf, 0, r) } } }
            if (got == 4 && sig[0] == 'P'.code.toByte() && sig[1] == 'K'.code.toByte()) {
                ZipInputStream(buffered).use { zip -> var found = false
                    while (true) { val e = zip.nextEntry ?: break; if (!e.isDirectory && e.name.substringAfterLast('/').endsWith(".db", true)) { copy(zip); found = true; break } }
                    require(found) { "That zip has no catalogue.db in it." } }
            } else copy(buffered)
            val header = file.inputStream().use { val h = ByteArray(16); it.read(h); h }
            require(String(header, 0, 15, Charsets.US_ASCII) == "SQLite format 3") { "That isn't a DHT Crawler Pro database backup." }
            val src = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
            try {
                val cols = src.rawQuery("PRAGMA table_info(entries)", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }
                require("hash" in cols && "title" in cols) { "That isn't a DHT Crawler Pro database backup." }
                fun col(n: String, d: String) = if (n in cols) n else d
                val sql = "SELECT hash,title," + listOf(col("size", "-1"), col("files", "''"), col("category", "''"), col("added", "0"), col("favourite", "0"), col("checked", "0"), col("peers", "-1"), col("seeds", "-1"), if ("crawled" in cols) "crawled" else col("source", "0"), col("title_en", "''"), col("opened", "0"), col("junk", "0")).joinToString(",") + " FROM entries"
                var read = 0; var added = 0; val batch = ArrayList<Entry>(1000)
                val hex = Regex("[0-9a-f]{40}")
                src.rawQuery(sql, null).use { c ->
                    while (c.moveToNext()) { check(cancel); read++
                        val hash = (c.getString(0) ?: "").lowercase(Locale.ROOT); val title = (c.getString(1) ?: "").take(2000)
                        if (!hex.matches(hash) || title.isBlank()) continue
                        val files = (c.getString(3) ?: "").take(1_000_000); val cat = c.getString(4).orEmpty().takeIf { it in Categories.all } ?: TorrentImport.category(title + " " + files.replace('\n', ' '))
                        val added0 = c.getLong(5).let { if (it <= 0) System.currentTimeMillis() else it }
                        batch += Entry(hash, title, c.getLong(2).coerceAtLeast(-1), files, cat, added0, c.getInt(6) != 0, c.getLong(7).coerceAtLeast(0), c.getInt(8).coerceAtLeast(-1), c.getInt(9).coerceAtLeast(-1), c.getInt(10) == 1, (c.getString(11) ?: "").take(2000), c.getInt(12) != 0, c.getInt(13) != 0)
                        if (batch.size >= 1000) { added += target.importBatch(batch); batch.clear(); progress(read) } }
                }
                if (batch.isNotEmpty()) added += target.importBatch(batch)
                return ImportResult(read, added)
            } finally { src.close() }
        } finally { file.delete(); File(file.path + "-journal").delete(); File(file.path + "-wal").delete(); File(file.path + "-shm").delete() }
    }
}
