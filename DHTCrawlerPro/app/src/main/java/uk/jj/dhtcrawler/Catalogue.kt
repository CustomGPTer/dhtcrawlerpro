// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.content.ContentValues
import android.content.Context
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper
import android.net.Uri
import java.security.MessageDigest
import java.util.Locale

data class Entry @JvmOverloads constructor(val hash: String, val title: String, val size: Long = -1, val files: String = "", val category: String = "Other", val added: Long = System.currentTimeMillis(), val favourite: Boolean = false, val checked: Long = 0, val peers: Int = -1, val seeds: Int = -1, val crawled: Boolean = false, val titleEn: String = "", val opened: Boolean = false, val junk: Boolean = false, val gkey: String = "", val privateTorrent: Boolean = false, val totalFiles: Int = -1, val lastAttempt:Long = 0) {
    val groupKey get() = gkey.ifEmpty { GroupKey.of(title, category, hash) }
    val listedFiles get() = if (files.isBlank()) 0 else files.count { it == '\n' } + 1
    val fileCount get() = if (totalFiles >= 0) totalFiles else listedFiles
    val incomplete get() = fileCount > listedFiles || (totalFiles < 0 && files.length >= if (crawled) 4000 else 250000)
    // The full list reaches the filters. Store whole filenames within a CursorWindow-safe preview.
    fun withStorageLimit(): Entry {
        if (files.length <= 250_000) return this
        return copy(files=files.take(files.lastIndexOf('\n',250_000).coerceAtLeast(0)), totalFiles=fileCount)
    }
}

/**
 * The catalogue database (Pro): a plain SQLite file in the app's private storage, so crawling and searching
 * run at full speed. The optional password locks the app's screens; it does not encrypt the catalogue.
 * Built for 500,000+ entries: counts are kept in memory instead of re-counted, and the crawler's
 * clear-out uses its own index. Catalogues from 1.0.7 and earlier are converted by [CatalogueUpgrade].
 */
class Catalogue private constructor(context: Context) : SQLiteOpenHelper(context, FILE, "", null, 6, 0,
    net.zetetic.database.DatabaseErrorHandler { _, _ ->
        throw IllegalStateException("Unable to read the existing database. It has been preserved.")
    }, null, true) {
    val session = generation
    private fun live() { if (!isCurrent(session)) throw CatalogueKey.Locked() }
    override val readableDatabase: SQLiteDatabase @Synchronized get() { live(); return super.readableDatabase }
    override val writableDatabase: SQLiteDatabase @Synchronized get() { live(); return super.writableDatabase }
    companion object {
        /** The plain catalogue. The encrypted file from 1.0.7 and earlier was "catalogue.db". */
        const val FILE = "index.db"
        @Volatile private var shared: Catalogue? = null
        /** Raised whenever the shared helper is closed (erase, restore, reset), so stale workers stop. */
        @Volatile var generation: Long = 1L
            private set
        fun isCurrent(session: Long): Boolean = session == generation && !CatalogueKey.erasingNow
        /** One helper per process so the activity and the crawler service share a single connection pool. */
        fun get(context: Context): Catalogue = synchronized(this) {
            shared?.takeIf { isCurrent(it.session) } ?: run {
                val app = context.applicationContext
                if (CatalogueKey.erasingNow) throw CatalogueKey.Locked()
                if (CatalogueUpgrade.blocksOpening(app)) throw CatalogueUpgrade.Pending()
                loadNative()
                Catalogue(app).also { shared = it }
            }
        }
        /** Closes the database; the next [get] opens it again. */
        fun closeShared() = synchronized(this) { generation++; shared?.let { try { it.close() } catch (_: Exception) { } }; shared = null }
        @Volatile private var nativeLoaded = false
        fun loadNative() { if (!nativeLoaded) { System.loadLibrary("sqlcipher"); nativeLoaded = true } }
        /** Columns for lists: file names are trimmed so a page of results stays small in memory. */
        private const val LIST_COLS = "hash,title,size,substr(files,1,20000) AS files,category,added,favourite,checked,peers,seeds,source,title_en,opened,junk,gkey,is_private,CASE WHEN file_count<0 AND length(files)>20000 THEN 1+length(files)-length(replace(files,char(10),'')) ELSE file_count END AS file_count,last_attempt"
    }
    @Volatile private var ready: Boolean? = null
    override fun onConfigure(db: SQLiteDatabase) { for (sql in listOf("PRAGMA cache_size=-16000", "PRAGMA synchronous=NORMAL", "PRAGMA busy_timeout=10000")) try { db.rawQuery(sql, null).use { it.moveToFirst() } } catch (_: Exception) { } }

    // ---- counts kept in memory (a full COUNT(*) over 500,000 rows every refresh would be wasteful)
    @Volatile private var total = -1L
    @Volatile private var crawledTotal = -1L
    private fun adjust(all: Int, crawled: Int) { synchronized(this) { if (total >= 0) total += all; if (crawledTotal >= 0) crawledTotal += crawled } }
    private fun recount() { synchronized(this) { total = -1; crawledTotal = -1 } }
    override fun onCreate(db: SQLiteDatabase) { db.execSQL("CREATE TABLE entries (hash TEXT PRIMARY KEY, title TEXT NOT NULL, size INTEGER NOT NULL, files TEXT NOT NULL, category TEXT NOT NULL, added INTEGER NOT NULL, favourite INTEGER NOT NULL DEFAULT 0, checked INTEGER NOT NULL DEFAULT 0, peers INTEGER NOT NULL DEFAULT -1, seeds INTEGER NOT NULL DEFAULT -1)"); db.execSQL("CREATE INDEX entries_added ON entries(added DESC)"); addSource(db); addTranslation(db); addSearch(db, 0); addPrivacy(db) }
    private fun addSource(db: SQLiteDatabase) { db.execSQL("ALTER TABLE entries ADD COLUMN source INTEGER NOT NULL DEFAULT 0"); db.execSQL("CREATE INDEX entries_source ON entries(source, added)") }
    /** lang: NULL until checked, "" for nothing to translate, else ru/zh/ja. title_en: NULL until translated, "" for no usable translation. */
    private fun addTranslation(db: SQLiteDatabase) { db.execSQL("ALTER TABLE entries ADD COLUMN lang TEXT"); db.execSQL("ALTER TABLE entries ADD COLUMN title_en TEXT"); db.execSQL("CREATE INDEX entries_lang ON entries(lang, title_en)") }
    /**
     * 1.0.8 search: opened/junk flags, a version-group key and a whole-word index (FTS4, external content).
     * Rows that existed before the upgrade (rowid <= base) are indexed in the background by [indexStep]; the
     * triggers only touch rows the index already covers, so the index never sees a delete for a row it lacks.
     */
    private fun addSearch(db: SQLiteDatabase, base: Long) {
        for (sql in SearchSchema.columns) db.execSQL(sql)
        db.execSQL("INSERT INTO search_meta VALUES ('base',?),('upto',0)", arrayOf<Any>(base))
        try { db.execSQL(SearchSchema.fts(true)) } catch (_: Exception) { db.execSQL(SearchSchema.fts(false)) }
        for (sql in SearchSchema.triggers) db.execSQL(sql)
    }
    private fun addPrivacy(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE entries ADD COLUMN is_private INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE entries ADD COLUMN file_count INTEGER NOT NULL DEFAULT -1")
        db.execSQL("ALTER TABLE entries ADD COLUMN last_attempt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE entries ADD COLUMN discovered INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE entries ADD COLUMN changed INTEGER NOT NULL DEFAULT 0")
        db.execSQL("INSERT INTO search_meta(k,v) VALUES ('changes',0)")
        db.execSQL("CREATE INDEX entries_changed ON entries(changed) WHERE source=1")
        db.execSQL("CREATE TABLE alert_seen(token TEXT NOT NULL, rid INTEGER NOT NULL, PRIMARY KEY(rid,token)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE alert_progress(token TEXT PRIMARY KEY, cursor INTEGER NOT NULL, pending INTEGER NOT NULL)")
        db.execSQL("CREATE TRIGGER alert_delete BEFORE DELETE ON entries BEGIN DELETE FROM alert_seen WHERE rid=old.rowid; END")
        db.execSQL("DROP INDEX IF EXISTS entries_evict")
        db.execSQL("CREATE INDEX IF NOT EXISTS entries_evict ON entries(source,favourite,(CASE WHEN seeds=0 AND peers=0 THEN 0 WHEN seeds<=0 AND peers<=0 THEN 1 ELSE 2 END),added)")
    }
    private fun nextChange(db: SQLiteDatabase): Long {
        db.execSQL("UPDATE search_meta SET v=v+1 WHERE k='changes'")
        return meta(db,"changes")
    }
    fun changeCursor() = meta(readableDatabase,"changes")
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { if(oldVersion<2){db.execSQL("ALTER TABLE entries ADD COLUMN checked INTEGER NOT NULL DEFAULT 0"); db.execSQL("ALTER TABLE entries ADD COLUMN peers INTEGER NOT NULL DEFAULT -1"); db.execSQL("ALTER TABLE entries ADD COLUMN seeds INTEGER NOT NULL DEFAULT -1")}; if(oldVersion<3) addSource(db); if(oldVersion<4) addTranslation(db); if(oldVersion<5) addSearch(db, db.rawQuery("SELECT IFNULL(MAX(rowid),0) FROM entries",null).use{it.moveToFirst();it.getLong(0)}); if(oldVersion<6) {
            addPrivacy(db)
            // Older releases discarded private flags. Quarantine unverified file imports.
            db.execSQL("UPDATE entries SET is_private=1 WHERE source=0 AND files<>''")
        } }

    // ---- background index build for catalogues from before 1.0.8
    private fun meta(db: SQLiteDatabase, k: String): Long = db.rawQuery("SELECT v FROM search_meta WHERE k=?", arrayOf(k)).use { if (it.moveToFirst()) it.getLong(0) else 0L }
    fun ftsReady(): Boolean = ready ?: readableDatabase.let { meta(it, "upto") >= meta(it, "base") }.also { if (it) ready = true }
    /** (indexed so far, rows to index) for the Search page while the word index is built. */
    fun indexProgress(): Pair<Long, Long> = readableDatabase.let { meta(it, "upto") to meta(it, "base") }
    /** Indexes the next batch of older rows (and refreshes their type and version group). Returns true while more remain. */
    fun indexStep(batch: Int = 1500): Boolean {
        val db = writableDatabase; db.beginTransaction()
        try {
            val upto = meta(db, "upto"); val base = meta(db, "base")
            if (upto >= base) { db.setTransactionSuccessful(); ready = true; return false }
            val update = db.compileStatement("UPDATE entries SET category=?, gkey=? WHERE rowid=?")
            var last = upto; var n = 0
            db.rawQuery("SELECT rowid,hash,title,substr(files,1,20000) FROM entries WHERE rowid>? AND rowid<=? ORDER BY rowid LIMIT ?", arrayOf(upto.toString(), base.toString(), batch.toString())).use { c ->
                while (c.moveToNext()) { n++; last = c.getLong(0); val title = c.getString(2); val files = c.getString(3) ?: ""
                    val cat = TorrentImport.category(title + " " + files.replace('\n', ' ')); update.bindString(1, cat); update.bindString(2, GroupKey.of(title, cat, c.getString(1))); update.bindLong(3, last); update.executeUpdateDelete() }
            }
            if (n < batch) last = base
            db.execSQL(SearchSchema.BACKFILL, arrayOf<Any>(upto, last))
            db.execSQL("UPDATE search_meta SET v=? WHERE k='upto'", arrayOf<Any>(last))
            db.setTransactionSuccessful()
            if (last >= base) { ready = true; return false }
            return true
        } finally { db.endTransaction() }
    }

    fun save(item: Entry) {
        val e = item.withStorageLimit()
        val db = writableDatabase
        db.beginTransaction()
        try {
            val v = ContentValues().apply {
                put("hash", e.hash); put("title", e.title); put("size", e.size)
                put("files", e.files); put("category", e.category); put("added", e.added)
                put("gkey", GroupKey.of(e.title, e.category, e.hash))
                put("is_private", if (e.privateTorrent) 1 else 0); put("file_count",e.totalFiles)
            }
            val exists = db.rawQuery("SELECT 1 FROM entries WHERE hash=?", arrayOf(e.hash)).use { it.moveToFirst() }
            if (!exists) db.insertOrThrow("entries",null,v)
            else {
                if (e.files.isEmpty()) v.clear()
                else {
                    v.remove("added") // A new .torrent import proves its flag via the hash of the original info bytes.
                    v.putNull("lang"); v.putNull("title_en")
                }
                if (e.privateTorrent) v.put("is_private",1)
                v.put("source",0)
                db.update("entries",v,"hash=?",arrayOf(e.hash))
            }
            live(); db.setTransactionSuccessful()
        } finally { db.endTransaction(); recount() }
    }
    fun known(hash:String):Boolean = readableDatabase.rawQuery("SELECT 1 FROM entries WHERE hash=? LIMIT 1",arrayOf(hash)).use{it.moveToFirst()}
    /** Saves crawler finds in one transaction. Existing entries are never overwritten. */
    fun saveCrawled(found:List<Triple<Entry,Int,Int>>):Int { val db=writableDatabase;var added=0;db.beginTransaction();try{val rev=nextChange(db);for((e,peers,seeds) in found){if(e.privateTorrent)continue;val v=ContentValues().apply{put("hash",e.hash);put("title",e.title);put("size",e.size);put("files",e.files);put("category",e.category);put("added",e.added);put("checked",e.checked);put("peers",peers);put("seeds",seeds);put("source",1);put("file_count",e.totalFiles);put("discovered",rev);put("changed",rev);put("gkey",GroupKey.of(e.title,e.category,e.hash))};if(db.insertWithOnConflict("entries",null,v,SQLiteDatabase.CONFLICT_IGNORE)!=-1L)added++ else check(known(e.hash)){"Unable to save crawler results."}};db.setTransactionSuccessful()}finally{db.endTransaction()};adjust(added,added);return added }
    // ---- translation (see TranslationWorker)
    fun unlabelled(limit:Int):List<Pair<String,String>> = readableDatabase.rawQuery("SELECT hash,title FROM entries WHERE lang IS NULL AND title_en IS NULL LIMIT ?",arrayOf(limit.toString())).use{c->buildList{while(c.moveToNext())add(c.getString(0) to c.getString(1))}}
    fun setLanguages(rows:List<Pair<String,String>>){val db=writableDatabase;db.beginTransaction();try{for((hash,lang) in rows){db.update("entries",ContentValues().apply{put("lang",lang);if(lang.isEmpty())put("title_en","")},"hash=?",arrayOf(hash))};db.setTransactionSuccessful()}finally{db.endTransaction()}}
    fun untranslated(lang:String,limit:Int):List<Pair<String,String>> = readableDatabase.rawQuery("SELECT hash,title FROM entries WHERE lang=? AND title_en IS NULL ORDER BY added DESC LIMIT ?",arrayOf(lang,limit.toString())).use{c->buildList{while(c.moveToNext())add(c.getString(0) to c.getString(1))}}
    fun setTranslations(rows:List<Pair<String,String>>){val db=writableDatabase;db.beginTransaction();try{val rev=nextChange(db);for((hash,en) in rows)db.update("entries",ContentValues().apply{put("title_en",en);put("changed",rev)},"hash=?",arrayOf(hash));db.setTransactionSuccessful()}finally{db.endTransaction()}}
    /** Per language: (translated, waiting). */
    fun translationCounts():Map<String,Pair<Int,Int>> = readableDatabase.rawQuery("SELECT lang, SUM(CASE WHEN title_en IS NULL THEN 0 ELSE 1 END), SUM(CASE WHEN title_en IS NULL THEN 1 ELSE 0 END) FROM entries WHERE lang IN ('ru','zh','ja') GROUP BY lang",null).use{c->buildMap{while(c.moveToNext())put(c.getString(0),c.getInt(1) to c.getInt(2))}}
    fun unlabelledCount():Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM entries WHERE lang IS NULL",null).use{it.moveToFirst();it.getInt(0)}
    fun clearTranslations(){writableDatabase.execSQL("UPDATE entries SET title_en=NULL WHERE lang IN ('ru','zh','ja')")}
    fun crawledCount():Int { crawledTotal.let { if (it >= 0) return it.toInt() }; val n = readableDatabase.rawQuery("SELECT COUNT(*) FROM entries WHERE source=1",null).use{it.moveToFirst();it.getLong(0)}; synchronized(this){ crawledTotal = n }; return n.toInt() }
    /**
     * Keeps the crawler's share of the catalogue under the chosen limit (Pro). Removes dead entries first
     * (no seeds reported), oldest first, then the oldest of the rest. Never removes favourites, your own
     * imports, or anything that matches one of your saved searches.
     */
    fun pruneCrawled(limit:Int, keep:List<SearchFilter> = emptyList(), blocked:List<String> = emptyList(), allowed:List<String> = emptyList()):Int {
        if(crawledCount() <= limit) return 0
        val db=writableDatabase
        var removed=0
        // Read and recheck protections in the same write transaction. Any failed query rolls back.
        db.beginTransaction()
        try {
            var over=db.rawQuery("SELECT COUNT(*) FROM entries WHERE source=1",null).use { it.moveToFirst();it.getInt(0) }-limit
            var skip=0
            val order="(CASE WHEN seeds=0 AND peers=0 THEN 0 WHEN seeds<=0 AND peers<=0 THEN 1 ELSE 2 END),added"
            val candidatesSql="SELECT hash FROM entries WHERE source=1 AND favourite=0 ORDER BY $order LIMIT ? OFFSET ?"
            val filters=keep.map{ built(it,blocked,allowed) }
            while(over>0 && skip<limit+over) {
                live()
                val want=minOf(400, over+50)
                val batch=db.rawQuery(candidatesSql,arrayOf(want.toString(),skip.toString())).use { c -> buildList { while(c.moveToNext())add(c.getString(0)) } }
                if(batch.isEmpty())break
                val kept=HashSet<String>()
                val marks=batch.joinToString(","){"?"}
                for (f in filters) {
                    db.rawQuery("SELECT hash FROM entries WHERE hash IN ($marks) AND (${f.where})",(batch+f.args).toTypedArray()).use { c -> while(c.moveToNext())kept.add(c.getString(0)) }
                }
                val drop=batch.filterNot(kept::contains).take(over)
                val n=if(drop.isEmpty())0 else db.delete("entries","source=1 AND favourite=0 AND hash IN (${drop.joinToString(","){"?"}})",drop.toTypedArray())
                removed+=n; over-=n; skip+=batch.size-n
                if(batch.size<want)break
            }
            // The advertised 10% overflow exception only applies after all filters succeeded.
            val excess=over-limit/10
            if(excess>0) removed+=db.delete("entries","source=1 AND favourite=0 AND hash IN (SELECT hash FROM entries WHERE source=1 AND favourite=0 ORDER BY $order LIMIT ?)",arrayOf(excess.toString()))
            live(); db.setTransactionSuccessful()
        } finally { db.endTransaction(); recount() }
        return removed
    }
    fun clearCrawled():Int { val n = writableDatabase.delete("entries","source=1 AND favourite=0",null); recount(); return n }
    fun count(): Int { total.let { if (it >= 0) return it.toInt() }; val n = readableDatabase.rawQuery("SELECT COUNT(*) FROM entries",null).use { it.moveToFirst(); it.getLong(0) }; synchronized(this){ total = n }; return n.toInt() }
    fun favouriteCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM entries WHERE favourite=1",null).use { it.moveToFirst(); it.getInt(0) }
    fun databaseBytes():Long {val file=java.io.File(readableDatabase.path ?: return 0L);return file.length()+java.io.File(file.path+"-wal").length()}
    fun quickCheck():String = readableDatabase.rawQuery("PRAGMA quick_check(1)",null).use{if(it.moveToFirst())it.getString(0) else "No result"}
    fun clearStaleReports():Int = writableDatabase.update("entries",ContentValues().apply{put("checked",0L);put("peers",-1);put("seeds",-1)},"checked>0 AND checked<?",arrayOf((System.currentTimeMillis()-86_400_000L).toString()))
    fun favourite(hash:String, value:Boolean) { writableDatabase.update("entries",ContentValues().apply { put("favourite",if(value) 1 else 0) },"hash=?",arrayOf(hash)) }
    fun markOpened(hash:String) { writableDatabase.update("entries",ContentValues().apply { put("opened",1) },"hash=? AND opened=0",arrayOf(hash)) }
    fun setJunk(hash:String, value:Boolean) { writableDatabase.update("entries",ContentValues().apply { put("junk",if(value) 1 else 0) },"hash=?",arrayOf(hash)) }
    fun delete(hash:String) { writableDatabase.delete("entries","hash=?",arrayOf(hash)); recount() }
    fun clear() {
        val db=writableDatabase
        db.beginTransaction()
        try {
            db.delete("entries",null,null)
            db.delete("alert_progress",null,null)
            db.delete("alert_seen",null,null)
            live(); db.setTransactionSuccessful()
        } finally { db.endTransaction(); recount() }
    }
    fun recordAvailability(hash:String, result: AvailabilityCheck.Result) {
        val now=System.currentTimeMillis()
        val v=ContentValues().apply{
            put("last_attempt",now)
            if (result.replies>0 && (result.peers>=0 || result.seeds>=0)) {
                put("checked",now);put("peers",result.peers);put("seeds",result.seeds)
            }
        }
        writableDatabase.update("entries",v,"hash=? AND is_private=0",arrayOf(hash))
    }
    private fun entry(c:android.database.Cursor):Entry {
        fun i(n:String)=c.getColumnIndex(n)
        fun str(n:String)=i(n).let{if(it>=0&&!c.isNull(it))c.getString(it) else ""}
        fun int(n:String,d:Int)=i(n).let{if(it>=0&&!c.isNull(it))c.getInt(it) else d}
        fun long(n:String,d:Long)=i(n).let{if(it>=0&&!c.isNull(it))c.getLong(it) else d}
        return Entry(str("hash"),str("title"),long("size",-1),str("files"),str("category").ifEmpty{"Other"},long("added",0),int("favourite",0)!=0,long("checked",0),int("peers",-1),int("seeds",-1),int("source",0)==1,str("title_en"),int("opened",0)!=0,int("junk",0)!=0,str("gkey"),int("is_private",0)==1,int("file_count",-1),long("last_attempt",0))
    }
    fun get(hash:String):Entry? = readableDatabase.rawQuery("SELECT * FROM entries WHERE hash=?",arrayOf(hash)).use{if(it.moveToFirst())entry(it) else null}
    fun forEachEntry(visit:(Entry)->Unit) { readableDatabase.query("entries",null,null,null,null,null,"hash ASC").use{c->while(c.moveToNext())visit(entry(c))} }
    /** A stream commits only when the final authentication record and expected digest have passed. */
    fun restoreStreaming(cancelled:()->Boolean, each:((Entry)->Unit)->Unit):Int {
        val db=writableDatabase
        var added=0
        db.beginTransaction()
        try {
            each { item ->
                live()
                if(cancelled())throw java.util.concurrent.CancellationException()
                val e=item.withStorageLimit()
                if(insertRestored(db,e,e.crawled)) added++
                else if(!known(e.hash)) error("Unable to restore the catalogue. Check free storage.")
                else if(e.privateTorrent) db.execSQL("UPDATE entries SET is_private=1,source=0 WHERE hash=?",arrayOf<Any>(e.hash))
            }
            live()
            if(cancelled())throw java.util.concurrent.CancellationException()
            db.setTransactionSuccessful()
        } finally {db.endTransaction();recount()}
        return added
    }
    private fun insertRestored(db:SQLiteDatabase,e:Entry,crawled:Boolean):Boolean { val v=ContentValues().apply{put("hash",e.hash);put("title",e.title);put("size",e.size);put("files",e.files);put("category",e.category);put("added",e.added);put("favourite",if(e.favourite)1 else 0);put("checked",e.checked);put("peers",e.peers);put("seeds",e.seeds);put("source",if(crawled&&!e.privateTorrent)1 else 0);put("discovered",-1);put("changed",-1);put("is_private",if(e.privateTorrent)1 else 0);put("file_count",e.totalFiles);put("last_attempt",e.lastAttempt);put("opened",if(e.opened)1 else 0);put("junk",if(e.junk)1 else 0);put("gkey",GroupKey.of(e.title,e.category,e.hash));if(e.titleEn.isNotEmpty()){put("title_en",e.titleEn);put("lang",TitleScript.detect(e.title))}};return db.insertWithOnConflict("entries",null,v,SQLiteDatabase.CONFLICT_IGNORE)!=-1L }
    // ---- search
    private fun built(f:SearchFilter,blocked:List<String>,allowed:List<String>,addedAfter:Long=0,gkey:String?=null)=SearchSql.build(f,ftsReady(),System.currentTimeMillis(),blocked,allowed,addedAfter,gkey)
    fun search(f:SearchFilter,limit:Int,offset:Int,blocked:List<String> = emptyList(),allowed:List<String> = emptyList()):List<Entry> { val b=built(f,blocked,allowed);return readableDatabase.rawQuery("SELECT $LIST_COLS FROM entries WHERE ${b.where} ORDER BY ${b.order} LIMIT ? OFFSET ?",(b.args+b.orderArgs+limit.toString()+offset.toString()).toTypedArray()).use{c->buildList{while(c.moveToNext())add(entry(c))}} }
    /** (results, distinct version groups). */
    fun countMatches(f:SearchFilter,blocked:List<String> = emptyList(),allowed:List<String> = emptyList()):Pair<Int,Int> { val b=built(f,blocked,allowed);return readableDatabase.rawQuery("SELECT COUNT(*),COUNT(DISTINCT IFNULL(gkey,'#'||hash)) FROM entries WHERE ${b.where}",b.args.toTypedArray()).use{it.moveToFirst();it.getInt(0) to it.getInt(1)} }
    /** Each alert has its own durable high water mark. A later translation may produce
     * a first match, never a second notification for an already matched entry. */
    fun collectAlerts(p:Preset,blocked:List<String>,allowed:List<String>):Pair<Int,Int> {
        val db=writableDatabase
        val b=built(p.filter,blocked,allowed)
        db.beginTransaction()
        try {
            val top=meta(db,"changes")
            val (cursor,old)=db.rawQuery("SELECT cursor,pending FROM alert_progress WHERE token=?",arrayOf(p.token)).use {
                if(it.moveToFirst()) it.getLong(0) to it.getInt(1) else p.floor to p.pending
            }
            var fresh=0
            if(top>cursor){
                val sql="""INSERT OR IGNORE INTO alert_seen(token,rid)
                    SELECT ?,rowid FROM entries WHERE source=1 AND is_private=0
                    AND changed>? AND changed<=? AND discovered>=0
                    AND (discovered>? OR (discovered=0 AND added>?)) AND (${b.where})"""
                db.execSQL(sql,arrayOf<Any>(p.token,cursor,top,p.floor.coerceAtLeast(0),p.since,*b.args.toTypedArray()))
                fresh=db.rawQuery("SELECT changes()",null).use{it.moveToFirst();it.getInt(0)}
                db.execSQL("INSERT OR REPLACE INTO alert_progress(token,cursor,pending) VALUES (?,?,?)",arrayOf<Any>(p.token,top,old+fresh))
            }
            live()
            db.setTransactionSuccessful()
            return fresh to old+fresh
        } finally { db.endTransaction() }
    }
    fun acknowledge(token:String){
        writableDatabase.execSQL("UPDATE alert_progress SET pending=0 WHERE token=?",arrayOf<Any>(token))
    }
    fun retireAlerts(tokens:Set<String>){
        if(tokens.isEmpty())return
        val db=writableDatabase
        val args=tokens.toTypedArray()
        val marks=tokens.joinToString(","){"?"}
        db.beginTransaction()
        try {
            db.delete("alert_seen","token IN ($marks)",args)
            db.delete("alert_progress","token IN ($marks)",args)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun versionCounts(f:SearchFilter,keys:Collection<String>,blocked:List<String> = emptyList(),allowed:List<String> = emptyList()):Map<String,Int> { val real=keys.filter{!it.startsWith("#")}.distinct().take(200);if(real.isEmpty())return emptyMap();val b=built(f,blocked,allowed);return readableDatabase.rawQuery("SELECT gkey,COUNT(*) FROM entries WHERE ${b.where} AND gkey IN (${real.joinToString(","){"?"}}) GROUP BY gkey",(b.args+real).toTypedArray()).use{c->buildMap{while(c.moveToNext())put(c.getString(0),c.getInt(1))}} }
    fun versions(f:SearchFilter,gkey:String,blocked:List<String> = emptyList(),allowed:List<String> = emptyList()):List<Entry> { val b=built(f.copy(sort="Most seeds"),blocked,allowed,gkey=gkey);return readableDatabase.rawQuery("SELECT $LIST_COLS FROM entries WHERE ${b.where} ORDER BY ${b.order} LIMIT 200",(b.args+b.orderArgs).toTypedArray()).use{c->buildList{while(c.moveToNext())add(entry(c))}} }
    /** Streams every match with full file lists, for exports. */
    fun forEachMatching(f:SearchFilter,blocked:List<String> = emptyList(),allowed:List<String> = emptyList(),visit:(Entry)->Unit) { val b=built(f,blocked,allowed);readableDatabase.rawQuery("SELECT * FROM entries WHERE ${b.where} ORDER BY ${b.order}",(b.args+b.orderArgs).toTypedArray()).use{c->while(c.moveToNext())visit(entry(c))} }
    fun list(query:String="", favourites:Boolean=false, sort:String="Newest", limit:Int=150, offset:Int=0, blocked:List<String> = emptyList(), allowed:List<String> = emptyList()):List<Entry> = search(SearchFilter(query=query,favourites=favourites,sort=sort),limit,offset,blocked,allowed)
}

object TorrentImport {
    fun magnet(input:String): Entry {
        val value=input.trim(); require(value.length<=65_536 && value.startsWith("magnet:?",true)) { "Enter a valid magnet link (maximum 64 KB)." }
        val fields=value.substringAfter('?').split('&').mapNotNull { val parts=it.split('=',limit=2); if(parts.size==2) Uri.decode(parts[0]) to Uri.decode(parts[1]) else null }
        val raw=fields.firstOrNull { it.first=="xt" && it.second.startsWith("urn:btih:",true) }?.second?.substringAfterLast(':') ?: error("This link has no BitTorrent v1 infohash.")
        val hash=when { raw.matches(Regex("[0-9a-fA-F]{40}"))->raw.lowercase(Locale.ROOT); raw.matches(Regex("[A-Za-z2-7]{32}"))->decode32(raw);else->error("The magnet infohash is invalid.") }
        val name=fields.firstOrNull { it.first=="dn" }?.second?.take(500)?.ifBlank { hash } ?: hash
        val size=fields.firstOrNull { it.first=="xl" }?.second?.toLongOrNull()?.takeIf{it>=0}?:-1L
        return Entry(hash,name,size,category=category(name))
    }
    private fun decode32(s:String):String { var bits=0;var value=0;val out=ArrayList<Byte>(); for(c in s.uppercase(Locale.ROOT)){ val digit="ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c);value=(value shl 5) or digit;bits+=5;if(bits>=8){bits-=8;out.add((value shr bits).toByte());value=value and ((1 shl bits)-1)} };return out.joinToString(""){"%02x".format(it.toInt() and 255)} }
    private val games=Regex("\\b(fitgirl|dodi|elamigos|codex|skidrow|plaza|cpy|empress|tenoke|gog|razor1911|steamrip|darksiders)\\b|\\.(nsp|xci)(\\s|$)")
    fun category(s:String):String { val x=s.lowercase(Locale.ROOT);return when { games.containsMatchIn(x.take(600))->"Games";Regex("\\.(mp4|mkv|avi|mov|webm)(\\s|$)").containsMatchIn(x)->"Video";Regex("\\.(mp3|flac|wav|ogg|m4a)(\\s|$)").containsMatchIn(x)->"Audio";Regex("\\.(pdf|epub|mobi|txt)(\\s|$)").containsMatchIn(x)->"Books";Regex("\\.(apk|exe|msi|iso|deb)(\\s|$)").containsMatchIn(x)->"Applications";Regex("\\.(zip|rar|7z|tar|gz|tgz|bz2|xz)(\\s|$)").containsMatchIn(x)->"Archive";Regex("\\.(jpg|jpeg|png|gif|webp)(\\s|$)").containsMatchIn(x)->"Images";else->"Other" } }
    fun torrent(bytes:ByteArray):Entry {
        require(bytes.size in 1..8_388_608) { "Torrent metadata must be under 8 MB." }
        val parser=Parser(bytes); val root=parser.read(0) as? Obj ?: error("Not a torrent dictionary."); require(parser.pos==bytes.size) { "Unexpected trailing data." }
        val info=root.fields["info"] as? Obj ?: error("Missing torrent info.")
        val pieces=(info.fields["pieces"] as? Str)?.bytes ?: error("Only BitTorrent v1 and hybrid metadata is supported.")
        val pieceLength=(info.fields["piece length"] as? Num)?.value ?: error("Missing piece length.")
        require(pieceLength>0 && pieces.size%20==0){"Invalid piece structure."}
        val hash=MessageDigest.getInstance("SHA-1").digest(bytes.copyOfRange(info.start,info.end)).joinToString(""){"%02x".format(it.toInt() and 255)}
        val name=(info.fields["name.utf-8"]?:info.fields["name"]).asText().take(500).ifBlank{hash}
        val list=info.fields["files"] as? Arr;require(list==null||list.values.isNotEmpty()){ "Missing file entries." };var total=0L;val names=mutableListOf<String>()
        if(list!=null) { for (item in list.values) { val file=item as? Obj ?: error("Invalid file entry."); val length=(file.fields["length"] as? Num)?.value ?: error("Missing file length.");require(length>=0);total=Math.addExact(total,length);val path=(file.fields["path.utf-8"]?:file.fields["path"]) as? Arr; names+=path?.values?.joinToString("/"){it.asText().replace('\n',' ').replace('\r',' ')}?.ifBlank{"Unnamed"}?:"Unnamed" } }
        else { total=(info.fields["length"] as? Num)?.value?:error("Missing file length.");require(total>=0);names+=name }
        val expectedPieces=if(total==0L)0L else (total-1)/pieceLength+1
        require(pieces.size/20L==expectedPieces){"Piece count does not match the torrent length."}
        val fileText=names.joinToString("\n")
        val restricted = when(val flag=info.fields["private"]) {
            null -> false
            is Num -> flag.value!=0L
            else -> true
        }
        return Entry(hash,name,total,fileText,category(name+" "+fileText.replace('\n',' ')), privateTorrent=restricted,totalFiles=names.size)
    }
    private sealed interface Node
    private data class Obj(val fields:Map<String,Node>,val start:Int,val end:Int):Node
    private data class Arr(val values:List<Node>):Node
    private data class Num(val value:Long):Node
    private data class Str(val bytes:ByteArray):Node
    private fun Node?.asText()=(this as? Str)?.bytes?.toString(Charsets.UTF_8)?:""
    private class Parser(val data:ByteArray) {
        var pos=0;var nodes=0
        fun read(depth:Int):Node { require(depth<=40 && ++nodes<=200000 && pos<data.size){"Metadata exceeds safety limits."};val start=pos
            return when(data[pos].toInt().toChar()) {
                'd' -> {pos++;val map=LinkedHashMap<String,Node>();while(peek()!='e'){val key=string().bytes.toString(Charsets.UTF_8);require(!map.containsKey(key)){"Duplicate dictionary key."};map[key]=read(depth+1)};pos++;Obj(map,start,pos)}
                'l' -> {pos++;val list=ArrayList<Node>();while(peek()!='e') list+=read(depth+1);pos++;Arr(list)}
                'i' -> {pos++;val n=pos;while(peek()!='e'){pos++;require(pos-n<=21)};val number=data.copyOfRange(n,pos).toString(Charsets.US_ASCII).toLong();pos++;Num(number)}
                in '0'..'9' -> string()
                else -> error("Invalid torrent encoding.")
            }
        }
        private fun peek():Char { require(pos<data.size){"Unexpected end of metadata."};return data[pos].toInt().toChar() }
        private fun string():Str { val start=pos;while(peek()!=':'){require(peek() in '0'..'9' && pos-start<8);pos++};val len=data.copyOfRange(start,pos).toString(Charsets.US_ASCII).toInt();pos++;require(len>=0 && len<=data.size-pos);val value=data.copyOfRange(pos,pos+len);pos+=len;return Str(value) }
    }
}
