// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object FilterJson {
    fun write(f: SearchFilter): JSONObject = JSONObject().put("q", f.query).put("types", JSONArray(f.types.toList())).put("min", f.minBytes).put("max", f.maxBytes).put("seeds", f.minSeeds).put("fresh", f.fresh).put("seen", f.seenWithin).put("quality", JSONArray(f.quality.toList())).put("dead", f.hideDead).put("opened", f.hideOpened).put("junk", f.hideJunk).put("sort", f.sort)
    private fun set(a: JSONArray?, allowed: Collection<String>) = buildSet { if (a != null) for (i in 0 until minOf(a.length(), 20)) a.optString(i).takeIf { it in allowed }?.let { add(it) } }
    /** Reads 1.0.8 filters and the 1.0.7 preset fields (c = category, s = sort, a = availability). */
    fun read(o: JSONObject): SearchFilter {
        val oldSort = mapOf("Name" to "A–Z", "Seed estimate" to "Most seeds")
        val sort = o.optString("sort", oldSort[o.optString("s")] ?: o.optString("s", "Best match")).takeIf { it in SearchFilter.sorts } ?: "Best match"
        val types = if (o.has("types")) set(o.optJSONArray("types"), Categories.all) else o.optString("c").takeIf { it in Categories.all }?.let { setOf(it) } ?: emptySet()
        val a = o.optString("a")
        return SearchFilter(query = o.optString("q").take(500), types = types, minBytes = o.optLong("min", -1), maxBytes = o.optLong("max", -1), minSeeds = o.optInt("seeds", if (a == "Seed reports") 1 else 0).coerceIn(0, 100_000),
            fresh = o.optBoolean("fresh", a == "Peer reports" || a == "Seed reports"), seenWithin = o.optLong("seen", 0).coerceAtLeast(0), quality = set(o.optJSONArray("quality"), Quality.tags),
            hideDead = o.optBoolean("dead", false), hideOpened = o.optBoolean("opened", false), hideJunk = o.optBoolean("junk", true), sort = sort)
    }
}

data class Preset(val name: String, val filter: SearchFilter, val alert: Boolean = false, val since: Long = 0, val pending: Int = 0)

object Presets {
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    @Synchronized fun read(c: Context): List<Preset> = try { val a = JSONArray(prefs(c).getString("presets", "[]"))
        (0 until minOf(50, a.length())).mapNotNull { i -> val o = a.optJSONObject(i) ?: return@mapNotNull null; val n = o.optString("name").take(80); if (n.isBlank()) null else Preset(n, FilterJson.read(o), o.optBoolean("alert", false), o.optLong("since", 0), o.optInt("pending", 0)) }
    } catch (_: Exception) { emptyList() }
    @Synchronized fun write(c: Context, values: List<Preset>) { val a = JSONArray(); values.take(50).forEach { p -> a.put(FilterJson.write(p.filter).put("name", p.name).put("alert", p.alert).put("since", p.since).put("pending", p.pending)) }; prefs(c).edit().putString("presets", a.toString()).apply() }
    @Synchronized fun update(c: Context, name: String, change: (Preset) -> Preset) = write(c, read(c).map { if (it.name == name) change(it) else it })
}

/** Builds the word index for catalogues from before 1.0.8, in the background, a batch at a time. */
object SearchIndexer {
    private val running = AtomicBoolean(false)
    @Volatile var listener: (() -> Unit)? = null
    fun kick(context: Context) {
        val db = try { Catalogue.get(context) } catch (_: Exception) { return }
        if (!running.compareAndSet(false, true)) return
        Thread {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); var more = true; var n = 0
                while (more) { more = try { db.indexStep() } catch (_: Exception) { Thread.sleep(5000); true }; if (++n % 4 == 0 || !more) listener?.invoke(); Thread.sleep(40) }
            } catch (_: InterruptedException) { } finally { running.set(false) }
        }.apply { name = "search-index"; isDaemon = true }.start()
    }
}

/** Saved-search alerts: the crawler checks each alerting saved search for new finds, at most every few minutes. */
object SearchAlerts {
    private const val CHANNEL = "alerts"
    const val EXTRA_PRESET = "uk.jj.dhtcrawlerpro.preset"
    @Volatile private var lastCheck = 0L
    fun terms(c: Context, key: String) = c.getSharedPreferences("settings", Context.MODE_PRIVATE).getString(key, "").orEmpty().lineSequence().map { it.trim().take(100) }.filter { it.isNotEmpty() }.distinct().take(30).toList()
    fun check(c: Context, force: Boolean = false) {
        val now = System.currentTimeMillis(); if (!force && now - lastCheck < 5 * 60_000L) return; lastCheck = now
        val alerts = Presets.read(c).filter { it.alert }; if (alerts.isEmpty()) return
        val db = try { Catalogue.get(c) } catch (_: Exception) { return }; val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Saved-search alerts", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "New crawler finds that match a saved search" })
        for (p in alerts) {
            val since = if (p.since > 0) p.since else now
            val n = try { if (p.since > 0) db.countNew(p.filter, since, terms(c, "blocked"), terms(c, "allowed")) else 0 } catch (_: Exception) { continue }
            Presets.update(c, p.name) { it.copy(since = now, pending = it.pending + n) }
            if (n <= 0) continue
            val total = p.pending + n
            val open = PendingIntent.getActivity(c, p.name.hashCode(), Intent(c, MainActivity::class.java).putExtra(EXTRA_PRESET, p.name).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val text = String.format(Locale.UK, "%,d new %s for “%s”", total, if (total == 1) "match" else "matches", p.name)
            try { nm.notify(1000 + (p.name.hashCode() and 0x3ff), Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.launcher_mono).setContentTitle("Saved search").setContentText(text).setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_RECOMMENDATION).build()) } catch (_: Exception) { }
        }
    }
    fun clear(c: Context, name: String) { Presets.update(c, name) { it.copy(pending = 0) }; try { c.getSystemService(NotificationManager::class.java).cancel(1000 + (name.hashCode() and 0x3ff)) } catch (_: Exception) { } }
}
