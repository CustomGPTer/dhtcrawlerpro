// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** User-chosen crawler settings, stored with the app's other settings on this device. */
object CrawlerSettings {
    val networkModes = linkedMapOf("wifi" to "Wi-Fi only", "any" to "Any allowed connection", "wifi_charging" to "Wi-Fi and charging")
    val speeds = linkedMapOf("slow" to "Gentle", "normal" to "Normal", "fast" to "Fast", "extra" to "Extra fast", "ultra" to "Ultra")
    val limits = listOf(50_000, 100_000, 250_000, 500_000, 1_000_000)
    val dataLimits = linkedMapOf(100 to "100 MB", 250 to "250 MB", 500 to "500 MB", 1024 to "1 GB", 2048 to "2 GB", 0 to "No limit")
    private fun p(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun enabled(c: Context) = p(c).getBoolean("crawlEnabled", false)
    fun setEnabled(c: Context, v: Boolean) = p(c).edit().putBoolean("crawlEnabled", v).apply()
    fun network(c: Context) = p(c).getString("crawlNetwork", "wifi").takeIf { it in networkModes } ?: "wifi"
    fun speed(c: Context) = p(c).getString("crawlSpeed", "normal").takeIf { it in speeds } ?: "normal"
    fun requireVpn(c: Context) = p(c).getBoolean("crawlVpnOnly", false)
    fun pauseSaver(c: Context) = p(c).getBoolean("crawlPauseSaver", true)
    fun skipAdult(c: Context) = p(c).getBoolean("crawlSkipAdult", true)
    fun skipBlocked(c: Context) = p(c).getBoolean("crawlSkipBlocked", true)
    fun limit(c: Context) = p(c).getInt("crawlLimit", 500_000).takeIf { it in limits } ?: 500_000
    /** Daily estimate for cellular, metered, and unknown transports. */
    fun dailyMb(c: Context) = p(c).getInt("crawlDailyMb", 250).takeIf { it in dataLimits } ?: 250
    fun allowMetered(c: Context) = p(c).getBoolean("metered", false)
    /** Slider stops for how many DHT nodes the crawler keeps and samples. */
    val nodeSteps = listOf(1_000, 2_000, 4_000, 6_000, 8_000, 10_000, 15_000, 20_000, 25_000, 30_000, 40_000, 50_000, 75_000, 100_000)
    fun nodes(c: Context) = p(c).getInt("crawlNodes", CrawlEngine.DEFAULT_NODES).let { v -> nodeSteps.minByOrNull { kotlin.math.abs(it - v) } ?: CrawlEngine.DEFAULT_NODES }
    /** Ultra runs only on Wi-Fi while charging unless the user turns this off; otherwise it runs at Extra fast. */
    fun ultraGuard(c: Context) = p(c).getBoolean("crawlUltraGuard", true)
    fun engineSpeed(c: Context, wifi: Boolean = true, charging: Boolean = true) = when (speed(c)) { "slow" -> CrawlEngine.SLOW; "fast" -> CrawlEngine.FAST; "extra" -> CrawlEngine.EXTRA_FAST; "ultra" -> if (!ultraGuard(c) || (wifi && charging)) CrawlEngine.ULTRA else CrawlEngine.EXTRA_FAST; else -> CrawlEngine.NORMAL }
}

/** Live crawler status shared with the interface, plus per-day counters kept on this device. */
object CrawlerState {
    @Volatile var status = "Off"
    @Volatile var crawling = false
    @Volatile var stats: CrawlEngine.Stats? = null
    @Volatile var savedThisRun = 0L
    /** " · Ultra", or the reason Ultra is held at Extra fast. */
    @Volatile var speedNote = ""
    @Volatile var skippedThisRun = 0L
    /** Found while the app was locked and kept encrypted in the holding store. */
    @Volatile var heldThisRun = 0L
    private fun p(c: Context) = c.getSharedPreferences("crawler_stats", Context.MODE_PRIVATE)
    private fun today() = SimpleDateFormat("yyyyMMdd", Locale.UK).format(Date())
    @Synchronized fun rollDay(c: Context) { val prefs = p(c); if (prefs.getString("day", "") != today()) prefs.edit().putString("day", today()).putLong("bytes", 0).putLong("mobile", 0).putLong("saved", 0).apply() }
    fun bytesToday(c: Context): Long { rollDay(c); return p(c).getLong("bytes", 0) }
    fun mobileToday(c: Context): Long { rollDay(c); return p(c).getLong("mobile", 0) }
    fun savedToday(c: Context): Long { rollDay(c); return p(c).getLong("saved", 0) }
    fun savedTotal(c: Context) = p(c).getLong("total", 0)
    @Synchronized fun addBytes(c: Context, n: Long, mobile: Boolean) { if (n <= 0) return; rollDay(c); val prefs = p(c); prefs.edit().putLong("bytes", prefs.getLong("bytes", 0) + n).putLong("mobile", prefs.getLong("mobile", 0) + if (mobile) n else 0).apply() }
    @Synchronized fun addSaved(c: Context, n: Int) { if (n <= 0) return; rollDay(c); val prefs = p(c); prefs.edit().putLong("saved", prefs.getLong("saved", 0) + n).putLong("total", prefs.getLong("total", 0) + n).apply() }
    fun line(c: Context): String {
        if (CrawlerService.stopping) return "Stopping…"
        if (!CrawlerSettings.enabled(c)) return "Off · switch on to discover public torrents automatically"
        if (!CrawlerService.alive) return "Crawler is off · stop and start again to retry"
        val s = stats
        return if (crawling && s != null) "Crawling%s · %,d DHT nodes · %,d queued · %,d fetching".format(Locale.UK, speedNote, s.nodes, s.queued, s.activeFetches) else status
    }
    fun numbers(c: Context) = "Found today %,d · this run %,d · data today %s".format(Locale.UK, savedToday(c), savedThisRun, size(bytesToday(c)))
    fun size(n: Long): String = when { n < 1024 * 1024 -> "%.0f KB".format(Locale.UK, n / 1024.0); n < 1024L * 1024 * 1024 -> "%.1f MB".format(Locale.UK, n / 1048576.0); else -> "%.2f GB".format(Locale.UK, n / 1073741824.0) }
}

/**
 * Runs the crawler as a visible foreground service. It waits, without using the network, whenever the
 * user's conditions (Wi-Fi, charger, VPN, Battery Saver, data limit) are not met, and resumes by itself.
 */
class CrawlerService : Service() {
    companion object {
        const val ACTION_STOP = "uk.jj.dhtcrawlerpro.action.STOP_CRAWLER"
        private const val CHANNEL = "crawler"
        private const val NOTIFICATION = 7
        @Volatile var alive = false
            private set
        @Volatile var stopping = false
            private set
        @Volatile private var current: CrawlerService? = null
        private const val MAX_BUFFER_CHARS = 2_000_000
        private const val LATCH = "crawlerVpnLatched"
        const val LOCKED = "Locked · open DHT Crawler Pro and unlock the catalogue to resume"
        const val HELD_FULL = "Locked · the encrypted holding store is full. Unlock DHT Crawler Pro to add what was found"
        // A single control queue serialises teardown and restart across service instances.
        private val control = Executors.newSingleThreadScheduledExecutor()
        private val writes = Any()
        private val maintenance = AtomicInteger()
        private val revision = AtomicLong()
        private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
        // Older releases had no explicit permission for direct restarts.
        // An absent choice always waits for VPN until a confirmed Start.
        private fun latched(c: Context) = prefs(c).getBoolean(LATCH, true)
        fun start(c: Context, requireVpn: Boolean = false) {
            val vpn = DhtPath.current(c.getSystemService(ConnectivityManager::class.java))?.link?.vpn == true
            prefs(c).edit().putBoolean(LATCH, requireVpn || CrawlerSettings.requireVpn(c) || vpn).apply()
            retry(c)
        }
        fun retry(c: Context) {
            CrawlerSettings.setEnabled(c, true)
            CrawlerState.status = "Starting…"
            c.startForegroundService(Intent(c, CrawlerService::class.java))
        }
        fun stop(c: Context) {
            CrawlerSettings.setEnabled(c, false)
            current?.requestStop()
            c.stopService(Intent(c, CrawlerService::class.java))
            if (!alive) CrawlerState.status = "Off"
        }

        /** Worker only. Invalidate work first, then wait for any in-flight write.
         * No wait on the UI thread, service callback, or Android looper. */
        fun <T> withoutPendingSaves(c: Context, action: () -> T): T {
            maintenance.incrementAndGet()
            revision.incrementAndGet()
            try {
                AndroidDht.cancelAll()
                current?.route?.close()
                return synchronized(writes) {
                    current?.discardBuffer()
                    action()
                }
            } finally {
                maintenance.decrementAndGet()
                if (CrawlerSettings.enabled(c)) current?.signal()
            }
        }

        fun discardAndStop(c: Context) {
            withoutPendingSaves(c) {
                val owner = current
                stop(c)
                // The key owner is about to erase the database. Drain any
                // remaining read operations before it closes the helper.
                owner?.engine?.stop()
            }
        }
        /** Adds everything found while locked to the catalogue. Worker only; needs the unlocked catalogue. */
        fun mergeHeld(c: Context): Int {
            if (CrawlInbox.pending(c) == 0) return 0
            val catalogue = Catalogue.get(c)
            return synchronized(writes) {
                val epoch = revision.get()
                val added = mergeInto(c, catalogue, Int.MAX_VALUE)
                if (added > 0) { prune(c, catalogue, epoch); try { SearchAlerts.check(c, force = true) } catch (_: Exception) {} }
                added
            }
        }

        /** Hold [writes]. Applies every filter that could not run while locked, then saves. */
        private fun mergeInto(c: Context, catalogue: Catalogue, maxFiles: Int): Int {
            if (maintenance.get() > 0 || !CatalogueKey.isCurrent(catalogue.session)) return 0
            val epoch = revision.get()
            val skipAdult = CrawlerSettings.skipAdult(c)
            // Read before decrypting anything. If the blocked list cannot be read, nothing is merged.
            val blocked = if (CrawlerSettings.skipBlocked(c)) SecureSearchPrefs.get(c, "blocked", "").lineSequence()
                .map { it.trim() }.filter { it.isNotEmpty() }.take(30).toList() else emptyList()
            val r = CrawlInbox.drain(c, maxFiles) { batch ->
                if (revision.get() != epoch || maintenance.get() > 0 || !CatalogueKey.isCurrent(catalogue.session)) throw CatalogueKey.Locked()
                val keep = batch.filter { (e, _, _) ->
                    val text = e.title + "\n" + e.files
                    !e.privateTorrent && !(skipAdult && adult.containsMatchIn(text)) && blocked.none { text.contains(it, true) }
                }
                CrawlerState.skippedThisRun += batch.size - keep.size
                if (keep.isEmpty()) 0 else catalogue.saveCrawled(keep)
            }
            if (r.added > 0) {
                CrawlerState.addSaved(c, r.added)
                TranslationWorker.kick(c)
                SearchIndexer.kick(c)
            }
            return r.added
        }

        /** Decode every protection rule before invoking any destructive operation.
         * A missing key, bad preset or malformed filter must skip the entire prune. */
        private fun prune(c: Context, catalogue: Catalogue, epoch: Long) {
            try {
                val keep = Presets.read(c).map { it.filter }.filter { it.query.isNotBlank() }
                val blocked = SearchAlerts.terms(c, "blocked")
                val allowed = SearchAlerts.terms(c, "allowed")
                if (revision.get() == epoch && maintenance.get() == 0 && CatalogueKey.isCurrent(catalogue.session))
                    catalogue.pruneCrawled(CrawlerSettings.limit(c), keep, blocked, allowed)
            } catch (_: Exception) { /* Never prune without protection rules. */ }
        }
        private val adult = Regex("\\b(xxx|porn\\w*|nsfw|hentai|milf|nude|naked|erotic\\w*|onlyfans|fetish|brazzers|camgirl\\w*|sex\\w*)\\b", RegexOption.IGNORE_CASE)
    }

    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    @Volatile private var engine: CrawlEngine? = null
    @Volatile private var route: AndroidRoute? = null
    @Volatile private var db: Catalogue? = null
    /** True while the run is writing to the encrypted holding store because the catalogue is locked. */
    @Volatile private var holdingRun = false
    /** Refreshed every tick, so per-item checks never touch storage. */
    @Volatile private var holdReady = false
    @Volatile private var commanded = false
    @Volatile private var closing = false
    @Volatile private var watchReady = false
    @Volatile private var charging = false
    @Volatile private var battery = 100
    private val signalled = AtomicBoolean()
    private val watch = RouteWatch({ route }, ::signal)
    private var timer: ScheduledFuture<*>? = null
    private var runRevision = -1L
    private val buffer = ArrayList<Triple<Entry, Int, Int>>()
    private val buffered = HashSet<String>()
    private var bufferChars = 0
    private var wake: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var countedBytes = 0L
    private var lastNotice = ""
    private var lastRefresh = 0L
    private var lastAlerts = 0L
    private var lastLocks = 0L
    private var lastFlush = 0L
    private val policyChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "crawlVpnOnly" && CrawlerSettings.requireVpn(this)) {
            prefs(this).edit().putBoolean(LATCH, true).apply()
        }
        if (key == "crawlEnabled" || key == "crawlVpnOnly" || key == "metered" ||
            key == "crawlNetwork" || key == "crawlDailyMb" || key == "crawlPauseSaver" || key == "crawlWhileLocked") {
            route?.close()
            signal()
        }
    }

    private fun usable(epoch: Long, catalogue: Catalogue) =
        revision.get() == epoch && maintenance.get() == 0 && CatalogueKey.isCurrent(catalogue.session)
    /** A holding run is valid only while the catalogue stays closed. */
    private fun holding(epoch: Long) =
        revision.get() == epoch && maintenance.get() == 0 && !CatalogueKey.isOpen && holdReady
    private fun valid(epoch: Long, catalogue: Catalogue?) = if (catalogue == null) holding(epoch) else usable(epoch, catalogue)

    private fun discardBuffer() = synchronized(buffer) {
        buffer.clear()
        buffered.clear()
        bufferChars = 0
    }

    // In a holding run the catalogue is closed: duplicates and blocked keywords are dealt with on merge.
    private fun sink(epoch: Long, catalogue: Catalogue?, connection: DhtRoute) = object : CrawlEngine.Sink {
        override fun known(hash: String) = !valid(epoch, catalogue) || connection.revoked ||
            synchronized(buffer) { hash in buffered } || (catalogue != null && try { catalogue.known(hash) } catch (_: Exception) { true })

        override fun found(entry: Entry, peers: Int, seeds: Int) {
            if (entry.privateTorrent || !valid(epoch, catalogue) || connection.revoked) return
            val text = entry.title + "\n" + entry.files
            val skip = CrawlerSettings.skipAdult(this@CrawlerService) && adult.containsMatchIn(text) ||
                (catalogue != null && CrawlerSettings.skipBlocked(this@CrawlerService) && try {
                    SecureSearchPrefs.get(this@CrawlerService, "blocked", "").lineSequence()
                        .map { it.trim() }.filter { it.isNotEmpty() }.take(30).any { text.contains(it, true) }
                } catch (_: Exception) { true })
            if (skip) {
                synchronized(buffer) { CrawlerState.skippedThisRun++ }
                return
            }
            // Evaluate every captured filename before applying the storage limit.
            val item = entry.withStorageLimit()
            val chars = item.title.length + item.files.length + 128
            synchronized(buffer) {
                if (!valid(epoch, catalogue) || connection.revoked || closing) return
                if (bufferChars + chars > MAX_BUFFER_CHARS || buffer.size >= 5000) {
                    CrawlerState.skippedThisRun++
                    signal()
                    return
                }
                if (buffered.add(item.hash)) {
                    buffer.add(Triple(item, peers, seeds))
                    bufferChars += chars
                    if (bufferChars >= MAX_BUFFER_CHARS / 2 || buffer.size >= 1000) signal()
                }
            }
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL || i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0 && scale > 0) battery = level * 100 / scale
            signal()
        }
    }

    private fun signal() {
        if (!closing && signalled.compareAndSet(false, true)) control.execute {
            signalled.set(false)
            tick()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Background crawler", NotificationManager.IMPORTANCE_LOW).apply { description = "Shown while DHT Crawler Pro is discovering public torrents"; setShowBadge(false) })
        startInForeground("Starting…")
        current = this
        alive = true
        stopping = false
        CrawlerState.status = "Starting…"
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        prefs(this).registerOnSharedPreferenceChangeListener(policyChanged)
        try { cm.registerDefaultNetworkCallback(watch); watchReady = true } catch (_: Exception) {}
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !CrawlerSettings.enabled(this)) {
            CrawlerSettings.setEnabled(this, false)
            requestStop()
            stopSelf()
            return START_NOT_STICKY
        }
        commanded = true
        if (timer == null) {
            control.execute { CrawlerState.savedThisRun = 0; CrawlerState.skippedThisRun = 0; CrawlerState.heldThisRun = 0 }
            timer = control.scheduleWithFixedDelay(::tick, 0, 1, TimeUnit.SECONDS)
        }
        return START_STICKY
    }

    private fun requestStop() {
        closing = true
        stopping = true
        CrawlerState.status = "Stopping…"
        route?.close() // Cancels TCP, UDP and DNS immediately, even if a write is in flight.
    }

    override fun onDestroy() {
        requestStop()
        timer?.cancel(false)
        prefs(this).unregisterOnSharedPreferenceChangeListener(policyChanged)
        try { unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
        try { cm.unregisterNetworkCallback(watch) } catch (_: Exception) {}
        control.execute {
            try { pause(final = true) }
            finally {
                if (current === this) {
                    current = null
                    alive = false
                    stopping = false
                    CrawlerState.status = "Off"
                }
                CatalogueKey.crawlerStopped(applicationContext)
            }
        }
        super.onDestroy()
    }

    private fun startInForeground(text: String) {
        val n = notification(text)
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(NOTIFICATION, n)
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, CrawlerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.launcher_mono)
            .setContentTitle(if (CrawlerState.crawling) "Crawling the DHT" else "Background crawler")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop crawler", stop).build())
            .build()
    }

    private fun validRun() = !closing && current === this && CrawlerSettings.enabled(this) && maintenance.get() == 0

    private fun blocker(path: DhtPath): String? {
        if (!watchReady || !watch.allows(path.network)) return "Waiting for network permission"
        if (latched(this) && !path.link.vpn)
            return if (CrawlerSettings.requireVpn(this)) "Waiting for a VPN"
                else "VPN required for this session · stop and start to choose a new connection."
        val mode = CrawlerSettings.network(this)
        path.link.blocker(CrawlerSettings.requireVpn(this), CrawlerSettings.allowMetered(this), mode != "any")?.let { return it }
        if (mode == "wifi_charging" && !charging) return "Waiting for the charger"
        if (!charging && CrawlerSettings.pauseSaver(this) && getSystemService(PowerManager::class.java).isPowerSaveMode)
            return "Paused while Battery Saver is on"
        if (!charging && battery < 15) return "Paused · battery below 15%"
        return null
    }

    private fun allowance(path: DhtPath): Long {
        val mb = CrawlerSettings.dailyMb(this)
        if (!path.link.mobileBudget || mb == 0) return Long.MAX_VALUE
        return mb * 1_048_576L - CrawlerState.mobileToday(this)
    }

    private fun tick() {
        if (!commanded || closing || current !== this) return
        if (!CrawlerSettings.enabled(this)) { requestStop(); stopSelf(); return }
        val reason = try { evaluate() }
        catch (_: CatalogueKey.Locked) { LOCKED }
        catch (_: Exception) { "Paused · catalogue or network unavailable. Retrying…" }
        if (reason != null) {
            route?.close()
            CrawlerState.status = reason
            try { pause(final = false) } catch (_: Exception) {}
        }
        if (!commanded || closing || current !== this) return
        val now = android.os.SystemClock.elapsedRealtime()
        val stats = engine?.stats
        val text = if (stats != null && CrawlerState.crawling && holdingRun)
            "Locked · %,d found, stored encrypted until you unlock · %s today".format(Locale.UK, CrawlerState.heldThisRun, CrawlerState.size(CrawlerState.bytesToday(this)))
        else if (stats != null && CrawlerState.crawling)
            "%,d found this run · %,d queued · %s today".format(Locale.UK, CrawlerState.savedThisRun, stats.queued, CrawlerState.size(CrawlerState.bytesToday(this)))
        else CrawlerState.status
        if (text != lastNotice && (now - lastRefresh >= 5000 || !CrawlerState.crawling || lastNotice.isEmpty())) {
            lastNotice = text
            lastRefresh = now
            try { getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(text)) } catch (_: Exception) {}
        }
    }

    private fun evaluate(): String? {
        if (maintenance.get() > 0) return "Paused for catalogue maintenance"
        holdReady = CrawlInbox.ready(this)
        // Never keep the catalogue key in memory while locked and idle once the holding store can take over.
        if (engine == null && CatalogueKey.uiLocked && !CatalogueKey.unlockPending && CatalogueKey.isOpen && holdReady) {
            CatalogueKey.crawlerStopped(applicationContext, true)
        }
        if (!watchReady) return "Network monitoring unavailable · stop and start to retry"
        val path = DhtPath.current(cm) ?: return "Waiting for an internet connection"
        blocker(path)?.let { return it }
        // Attribute the last bytes to the old route before checking the next allowance.
        val sessionChanged = if (holdingRun) CatalogueKey.isOpen || !holdReady
            else db?.let { CatalogueKey.isCurrent(it.session) } != true
        // When the app locks, hand over to the holding store so the catalogue key can be cleared.
        val handOver = !holdingRun && CatalogueKey.uiLocked && !CatalogueKey.unlockPending && holdReady
        if (engine != null && (route?.revoked != false || route?.path != path ||
            revision.get() != runRevision || sessionChanged || handOver)) {
            pause(final = false)
        }
        countBytes()
        if (allowance(path) <= 0) return "Paused · daily mobile data limit reached"
        val now = android.os.SystemClock.elapsedRealtime()
        val speed = CrawlerSettings.engineSpeed(this, path.link.wifiOnly, charging)
        CrawlerState.speedNote = when {
            CrawlerSettings.speed(this) != "ultra" -> ""
            speed == CrawlEngine.ULTRA -> " · Ultra"
            else -> " · Extra fast until on Wi-Fi and charging"
        }
        if (engine == null) {
            if (!validRun()) return "Paused"
            val epoch = revision.get()
            val catalogue: Catalogue? = if (CatalogueKey.uiLocked && !CatalogueKey.unlockPending && holdReady) null else try {
                Catalogue.get(this).also { it.readableDatabase }
            } catch (_: CatalogueKey.Locked) { null }
            catch (_: Exception) { return "Catalogue unavailable · check storage or open the app" }
            if (catalogue == null) {
                if (!holdReady) return LOCKED
                if (CrawlInbox.full(this)) return HELD_FULL
            }
            if (!valid(epoch, catalogue) || !validRun()) return "Paused"
            db = catalogue
            holdingRun = catalogue == null
            runRevision = epoch
            if (catalogue != null && CatalogueKey.passwordOn(this) && CrawlInbox.enabled(this)) {
                try { CrawlInbox.ensureKeys(this) } catch (_: Exception) { }
            }
            if (path.link.vpn && !latched(this)) {
                // Save before sending. A process restart must not turn VPN loss into direct traffic.
                if (!prefs(this).edit().putBoolean(LATCH, true).commit()) return "Cannot save VPN protection · paused"
            }
            val connection = AndroidRoute(cm, path, allowance(path)) {
                validRun() && valid(epoch, catalogue) && blocker(path) == null
            }
            route = connection
            val next = CrawlEngine(sink(epoch, catalogue, connection))
            next.speed = speed
            next.maxNodes = CrawlerSettings.nodes(this)
            engine = next
            countedBytes = 0L
            try {
                connection.verify()
                next.start(connection)
                connection.verify()
            } catch (_: Exception) { return "Paused · the selected network is not ready" }
            CrawlerState.stats = next.stats
            CrawlerState.crawling = true
            CrawlerState.status = if (holdingRun) "Crawling while locked" else "Crawling"
            if (!holdingRun) SearchIndexer.kick(this)
            acquireLocks()
            lastLocks = now
        }
        engine?.let { it.speed = speed; it.maxNodes = CrawlerSettings.nodes(this) }
        if (now - lastLocks >= 600_000L) { acquireLocks(); lastLocks = now }
        if (now - lastFlush >= 4000L || synchronized(buffer) { bufferChars >= MAX_BUFFER_CHARS / 2 || buffer.size >= 1000 }) {
            flush()
            lastFlush = now
        }
        if (holdingRun && CrawlInbox.full(this)) { pause(final = false); return HELD_FULL }
        if (!holdingRun && now - lastAlerts >= 30_000L) {
            checkAlerts(false)
            lastAlerts = now
        }
        return null
    }

    /** Must run on the serial control worker. Keep the key lease until after
     * all worker threads exit and the last permitted batch has been written. */
    private fun pause(final: Boolean) {
        val wasUsingDb = db != null
        try {
            route?.close()
            engine?.stop()
            countBytes()
            if (wasUsingDb || holdingRun) flush()
            if (wasUsingDb) checkAlerts(true)
        } finally {
            route = null
            engine = null
            db = null
            holdingRun = false
            discardBuffer()
            releaseLocks()
            CrawlerState.stats = null
            CrawlerState.crawling = false
            if (!final && wasUsingDb) CatalogueKey.crawlerStopped(applicationContext, true)
        }
    }

    private fun countBytes() {
        val stats = engine?.stats ?: return
        val total = stats.bytesIn.get() + stats.bytesOut.get()
        if (total > countedBytes) {
            CrawlerState.addBytes(this, total - countedBytes, route?.path?.link?.mobileBudget == true)
            countedBytes = total
        }
    }

    private fun checkAlerts(force: Boolean) = synchronized(writes) {
        val catalogue = db ?: return@synchronized
        if (usable(runRevision, catalogue)) {
            try { SearchAlerts.check(this, force = force) } catch (_: Exception) {}
        }
    }

    private fun flush() = synchronized(writes) {
        if (holdingRun) { hold(); return@synchronized }
        val catalogue = db ?: return@synchronized
        if (!usable(runRevision, catalogue)) {
            // The lock closed the catalogue mid-run: keep what was found, encrypted. Clear and erase discard.
            if (revision.get() == runRevision && maintenance.get() == 0 && !CatalogueKey.isOpen && holdReady) hold() else discardBuffer()
            return@synchronized
        }
        // Anything found while locked goes in first, a few batches at a time.
        try { if (CrawlInbox.pending(this) > 0) mergeInto(this, catalogue, 8) } catch (_: Exception) { }
        val batch = synchronized(buffer) { buffer.toList() }
        if (batch.isEmpty()) return@synchronized
        val added = catalogue.saveCrawled(batch)
        synchronized(buffer) {
            buffer.subList(0, batch.size).clear()
            batch.forEach {
                buffered.remove(it.first.hash)
                bufferChars -= it.first.title.length + it.first.files.length + 128
            }
        }
        if (!usable(runRevision, catalogue)) return@synchronized
        if (added > 0) {
            CrawlerState.savedThisRun += added
            CrawlerState.addSaved(this, added)
            TranslationWorker.kick(this)
            checkAlerts(false)
        }
        prune(this, catalogue, runRevision)
    }

    /** Encrypts the buffer into the holding store. Hold [writes]. */
    private fun hold() {
        val batch = synchronized(buffer) { buffer.toList() }
        if (batch.isEmpty()) return
        if (revision.get() != runRevision || maintenance.get() > 0) { discardBuffer(); return }
        val stored = try { CrawlInbox.write(this, batch) } catch (_: Exception) { false }
        synchronized(buffer) {
            if (buffer.size >= batch.size) buffer.subList(0, batch.size).clear() else buffer.clear()
            batch.forEach {
                buffered.remove(it.first.hash)
                bufferChars -= it.first.title.length + it.first.files.length + 128
            }
            if (bufferChars < 0 || buffer.isEmpty()) bufferChars = buffer.sumOf { it.first.title.length + it.first.files.length + 128 }
        }
        if (stored) CrawlerState.heldThisRun += batch.size
        else { CrawlerState.skippedThisRun += batch.size; signal() }
    }
    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wake == null) wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DHTCrawlerPro:crawl").apply { setReferenceCounted(false) }
        wake?.acquire(60 * 60 * 1000L)
        try {
            if (wifiLock == null) wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DHTCrawlerPro:crawl").apply { setReferenceCounted(false) }
            wifiLock?.acquire()
        } catch (_: Exception) { }
    }

    private fun releaseLocks() {
        try { if (wake?.isHeld == true) wake?.release() } catch (_: Exception) { }
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) { }
    }
}

/** Restarts the crawler after a reboot or an app update, only if the user left it switched on. */
class CrawlerBootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!CrawlerSettings.enabled(c)) return
        try { c.startForegroundService(Intent(c, CrawlerService::class.java)) } catch (_: Exception) { }
    }
}
