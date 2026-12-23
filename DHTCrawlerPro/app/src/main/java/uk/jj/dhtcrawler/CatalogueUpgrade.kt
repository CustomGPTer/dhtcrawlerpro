// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * One-off conversion from 1.0.7 and earlier, where the catalogue was encrypted with SQLCipher and finds made
 * while locked waited in an encrypted holding store. Runs once the key is available: at the first unlock with
 * a password, or the first time the app opens without one.
 *
 * 1. The encrypted catalogue is copied into a new plain file (sqlcipher_export), checked row for row, then
 *    put in place. The encrypted file is removed only after the plain copy is complete and checked.
 * 2. Anything waiting in the holding store is added, with the usual filters, and the store and its keys
 *    are removed.
 * A crash at any point leaves the encrypted catalogue in place and the conversion starts again next time.
 */
object CatalogueUpgrade {
    const val LEGACY = "catalogue.db"
    const val TEMP = "index-upgrade.db"
    class Pending : CatalogueKey.Locked("The catalogue is being updated. Open DHT Crawler Pro to finish.")

    fun family(db: File): List<File> = listOf("", "-wal", "-shm", "-journal").map { File(db.path + it) }
    private fun legacy(c: Context) = c.getDatabasePath(LEGACY)
    private fun inboxLeft(c: Context): Boolean =
        CrawlInbox.dir(c).let { d -> d.exists() && (d.listFiles()?.isNotEmpty() ?: true) } ||
        File(c.filesDir, "crawl-inbox.pub").exists() || File(c.filesDir, "crawl-inbox.priv").exists()

    /** Cheap file checks only. The app runs [run] when this is true and the key is available. */
    fun needed(c: Context): Boolean = legacy(c).exists() || inboxLeft(c)
    /** Only the encrypted catalogue blocks opening; leftover holding-store batches are merged into the open catalogue. */
    fun blocksOpening(c: Context): Boolean = legacy(c).exists()

    /** Needs the unlocked key. [progress] gets plain status lines for the screen. Returns entries added from the holding store. */
    @Synchronized fun run(c: Context, progress: (String) -> Unit): Int {
        val app = c.applicationContext
        if (!needed(app)) return 0
        if (legacy(app).exists()) convert(app, progress)
        var added = 0
        if (inboxLeft(app)) {
            progress("Adding what was found while locked…")
            added = CrawlerService.mergeLegacyInbox(app) { n -> progress(String.format(java.util.Locale.UK, "Adding what was found while locked… %,d", n)) }
            if (!CrawlInbox.erase(app)) throw IOException("Could not remove the old holding store. Please retry.")
        }
        return added
    }

    private fun convert(c: Context, progress: (String) -> Unit) {
        val old = legacy(c)
        val temp = c.getDatabasePath(TEMP)
        val target = c.getDatabasePath(Catalogue.FILE)
        family(temp).forEach { it.delete() }
        // A plain catalogue left beside the encrypted one can only be an interrupted earlier attempt.
        if (target.exists()) { Catalogue.closeShared(); family(target).forEach { it.delete() } }
        val needed = family(old).sumOf { if (it.exists()) it.length() else 0L } + 64L * 1024 * 1024
        val free = old.parentFile?.usableSpace ?: 0L
        if (free < needed) throw IOException(String.format(java.util.Locale.UK,
            "Not enough free storage to update the catalogue. Free up about %s and try again.", CrawlerState.size(needed - free)))
        progress("Updating your catalogue… this can take a few minutes for a large catalogue. Keep the app open.")
        Catalogue.loadNative()
        val key = CatalogueKey.sqlKey(c)
        val rows: Long
        val version: Int
        // ATTACH inherits the main connection's open flags, so it must be allowed to create the new file.
        if (!temp.exists() && !temp.createNewFile()) throw IOException("Could not create the updated catalogue. Check free storage and retry.")
        val db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(old.path, key, null,
            net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE or net.zetetic.database.sqlcipher.SQLiteDatabase.CREATE_IF_NECESSARY, null, null)
        try {
            rows = db.rawQuery("SELECT COUNT(*) FROM entries", null).use { if (it.moveToFirst()) it.getLong(0) else 0L }
            version = db.rawQuery("PRAGMA user_version", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            db.execSQL("ATTACH DATABASE '" + temp.path.replace("'", "''") + "' AS plain KEY ''")
            try {
                db.rawQuery("SELECT sqlcipher_export('plain')", null).use { it.moveToFirst() }
                db.execSQL("PRAGMA plain.user_version = $version")
            } finally { db.execSQL("DETACH DATABASE plain") }
        } finally { db.close() }
        progress("Checking the updated catalogue…")
        val check = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(temp.path, "", null,
            net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE, null, null)
        try {
            val copied = check.rawQuery("SELECT COUNT(*) FROM entries", null).use { if (it.moveToFirst()) it.getLong(0) else -1L }
            val v = check.rawQuery("PRAGMA user_version", null).use { if (it.moveToFirst()) it.getInt(0) else -1 }
            if (copied != rows || v != version) throw IOException("The updated catalogue did not match. Nothing was changed. Please retry.")
        } finally { check.close() }
        family(temp).drop(1).forEach { it.delete() }
        if (!temp.renameTo(target)) throw IOException("Could not put the updated catalogue in place. Please retry.")
        for (f in family(old).reversed()) if (f.exists() && !f.delete()) throw IOException("Could not remove the old encrypted catalogue. Please retry.")
    }
}
