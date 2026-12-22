// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Autonomous DHT crawler. Pure JVM code with no Android dependencies so it can be tested off-device.
 *
 * Discovery: BEP 51 sample_infohashes across the DHT, plus announce_peer messages sent to this node.
 * Metadata: BEP 9 / BEP 10 ut_metadata from peers found with get_peers, verified against the infohash.
 * Privacy: node and peer addresses are kept in memory only and are never written to storage. A random
 * node ID and peer ID are used for every run, and no client name or version is sent.
 */
class CrawlEngine(
    private val sink: Sink,
    private val allowPrivate: Boolean = false,
    private val bootstrap: List<Pair<String, Int>> = defaultBootstrap,
) {
    interface Sink {
        fun known(hash: String): Boolean
        fun found(entry: Entry, peers: Int, seeds: Int)
    }

    data class Speed(val queriesPerSecond: Int, val fetchers: Int)

    class Stats {
        @Volatile var nodes = 0
        @Volatile var queued = 0
        @Volatile var activeFetches = 0
        val discovered = AtomicLong()
        val alreadyKnown = AtomicLong()
        val fetched = AtomicLong()
        val failed = AtomicLong()
        val bytesIn = AtomicLong()
        val bytesOut = AtomicLong()
        @Volatile var lastFound = 0L
    }

    companion object {
        val defaultBootstrap = listOf("router.bittorrent.com" to 6881, "dht.transmissionbt.com" to 6881, "router.utorrent.com" to 6881, "dht.libtorrent.org" to 25401)
        const val MIN_NODES = 1_000
        const val MAX_NODES = 100_000
        const val DEFAULT_NODES = 10_000
        const val MAX_METADATA = 4 * 1024 * 1024
        private const val QUEUE_LIMIT = 20_000
        private const val QUEUE_HIGH = 3_000
        private const val MAX_FETCHERS = 96
        val SLOW = Speed(12, 3)
        val NORMAL = Speed(40, 10)
        val FAST = Speed(100, 24)
        val EXTRA_FAST = Speed(250, 48)
        /** Pro: 600 DHT queries a second and 96 metadata fetches at once. */
        val ULTRA = Speed(600, 96)
    }

    @Volatile var speed: Speed = NORMAL
    /** How many DHT nodes to keep in the routing table. More nodes means more of the DHT is sampled. */
    @Volatile var maxNodes: Int = DEFAULT_NODES
        set(v) { field = v.coerceIn(MIN_NODES, MAX_NODES) }
    val stats = Stats()
    val running get() = active
    /** Local UDP port of the current run, or -1 when stopped. */
    val port: Int get() = socket?.localPort ?: -1

    private val random = SecureRandom()
    @Volatile private var nodeId = ByteArray(20).also(random::nextBytes)
    private val nodes = ConcurrentHashMap<InetSocketAddress, NodeInfo>()
    @Volatile private var snapshot: Array<InetSocketAddress> = emptyArray()
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val queue = LinkedBlockingDeque<Job>(QUEUE_LIMIT)
    private val seen = object : LinkedHashMap<String, Boolean>(4096, 0.75f, false) { override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 100_000 }
    private val txn = AtomicInteger(random.nextInt())
    private val secret = ByteArray(16).also(random::nextBytes)
    private val previousSecret = ByteArray(16)
    @Volatile private var secretRotated = System.currentTimeMillis()
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var active = false
    @Volatile private var generation = 0
    private val threads = ArrayList<Thread>()
    private var tokens = 0.0
    private var lastRefill = System.nanoTime()
    private var incomingWindow = 0L
    private var incomingCount = 0

    private class NodeInfo(@Volatile var id: ByteArray, @Volatile var seen: Long) {
        @Volatile var nextSample = 0L
        @Volatile var failures = 0
        @Volatile var noSample = false
    }
    class Reply(val body: Map<*, *>?, val error: Long?)
    private class Pending(val to: InetSocketAddress, val expires: Long, val callback: (Reply?) -> Unit)
    private data class Job(val hash: String, val hint: InetSocketAddress?)

    // ---------------------------------------------------------------- lifecycle

    // Worker code never takes the lifecycle monitor. A worker refilling tokens
    // can finish while stop() is waiting for it to exit.
    private val lifecycle = Any()
    @Volatile private var route: DhtRoute? = null

    /** Only for the loopback test fixtures. Production must supply a bound route. */
    fun start() {
        check(bootstrap.all { it.first == "127.0.0.1" })
        start(object : DhtRoute() {
            override fun permitted() = true
            override fun bind(socket: DatagramSocket) {}
            override fun bind(socket: Socket) {}
            override fun resolveHost(host: String) = listOf(InetAddress.getByAddress(byteArrayOf(127,0,0,1)))
        })
    }

    fun start(connection: DhtRoute) = synchronized(lifecycle) {
        if (active) {
            if (connection !== route) connection.close()
            return@synchronized
        }
        val gen = ++generation
        nodeId = ByteArray(20).also(random::nextBytes)
        route = connection
        try {
            val s = connection.datagram().apply {
                reuseAddress = true
                soTimeout = 500
                receiveBufferSize = 4 shl 20
                if (!isBound) bind(InetSocketAddress(0))
            }
            connection.verify()
            socket = s
            active = true
            threads += Thread({ receiveLoop(s, gen) }, "dht-receive")
            threads += Thread({ sampleLoop(gen) }, "dht-sampler")
            for (i in 0 until MAX_FETCHERS) threads += Thread({ fetchLoop(i, gen) }, "dht-fetch-$i")
            threads.forEach { it.isDaemon = true; it.start() }
        } catch (e: Throwable) {
            stop()
            throw e
        }
    }

    fun stop() = synchronized(lifecycle) {
        active = false
        generation++
        route?.close()
        socket = null
        threads.forEach { it.interrupt() }
        var interrupted = false
        for (thread in threads) {
            if (thread === Thread.currentThread()) continue
            while (thread.isAlive) try { thread.join() } catch (_: InterruptedException) { interrupted = true }
        }
        threads.clear()
        route = null
        pending.clear()
        queue.clear()
        seen.clear()
        nodes.clear()
        snapshot = emptyArray()
        stats.nodes = 0
        stats.queued = 0
        stats.activeFetches = 0
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun live(gen: Int) = active && gen == generation && route?.revoked == false && !Thread.currentThread().isInterrupted
    private fun incoming(n: Long) { stats.bytesIn.addAndGet(n); route?.account(n) }
    private fun outgoing(n: Long) { stats.bytesOut.addAndGet(n); route?.account(n) }

    // ---------------------------------------------------------------- UDP / KRPC

    private fun publicOk(a: InetSocketAddress): Boolean {
        val ip = a.address ?: return false
        if (a.port !in 1..65535) return false
        return if (allowPrivate) ip is Inet4Address else AvailabilityCheck.publicV4(ip)
    }

    @Synchronized private fun refill() {
        val now = System.nanoTime(); val rate = speed.queriesPerSecond.toDouble()
        tokens = minOf(rate, tokens + (now - lastRefill) / 1e9 * rate); lastRefill = now
    }
    @Synchronized private fun tryAcquire(): Boolean { refill(); if (tokens >= 1.0) { tokens -= 1.0; return true }; return false }
    private fun acquire(deadline: Long, gen: Int): Boolean {
        while (live(gen)) { if (tryAcquire()) return true; if (System.currentTimeMillis() > deadline) return false; Thread.sleep(15) }
        return false
    }

    private fun query(to: InetSocketAddress, method: String, args: Map<String, Any>, timeoutMs: Long = 2500, callback: (Reply?) -> Unit) {
        if (!publicOk(to) || route?.revoked != false) return callback(null)
        val s = socket ?: return callback(null)
        val key = txn.incrementAndGet() and 0xFFFF
        val t = byteArrayOf((key shr 8).toByte(), key.toByte())
        val packet = Bencode.encode(mapOf("t" to t, "y" to "q", "q" to method, "a" to args + ("id" to nodeId)))
        pending[key] = Pending(to, System.currentTimeMillis() + timeoutMs, callback)
        try { s.send(DatagramPacket(packet, packet.size, to)); outgoing(packet.size + 28L) }
        catch (_: Exception) { pending.remove(key)?.callback?.invoke(null) }
    }

    private fun send(to: InetSocketAddress, message: Map<String, Any>) {
        if (!publicOk(to) || route?.revoked != false) return
        val s = socket ?: return
        val packet = Bencode.encode(message)
        try { s.send(DatagramPacket(packet, packet.size, to)); outgoing(packet.size + 28L) } catch (_: Exception) { }
    }

    private fun receiveLoop(s: DatagramSocket, gen: Int) {
        val buf = ByteArray(65_536)
        while (live(gen)) {
            val p = DatagramPacket(buf, buf.size)
            try { s.receive(p) } catch (_: java.net.SocketTimeoutException) { continue } catch (_: Exception) { if (!live(gen)) return; continue }
            incoming(p.length + 28L)
            if (!live(gen)) break
            val from = InetSocketAddress(p.address, p.port)
            val msg = try { Bencode.decode(buf.copyOf(p.length), 2048, 8) as? Map<*, *> } catch (_: Exception) { null } ?: continue
            try { handle(msg, from) } catch (_: Exception) { }
        }
    }

    private fun handle(msg: Map<*, *>, from: InetSocketAddress) {
        val t = msg.bytes("t") ?: return
        when (msg.text("y")) {
            "r", "e" -> {
                if (t.size != 2) return
                val key = ((t[0].toInt() and 255) shl 8) or (t[1].toInt() and 255)
                val p = pending[key] ?: return
                if (p.to != from) return
                pending.remove(key)
                if (msg.text("y") == "r") {
                    val r = msg.dict("r") ?: return p.callback(null)
                    val id = r.bytes("id")
                    if (id != null && id.size == 20) addNode(from, id)
                    nodes[from]?.failures = 0
                    p.callback(Reply(r, null))
                } else {
                    val e = msg["e"] as? List<*>
                    p.callback(Reply(null, (e?.firstOrNull() as? Long) ?: 201L))
                }
            }
            "q" -> answer(msg, t, from)
        }
    }

    /** Behave as a normal, well-mannered DHT node for queries sent to us. */
    private fun answer(msg: Map<*, *>, t: ByteArray, from: InetSocketAddress) {
        val now = System.currentTimeMillis()
        synchronized(this) { if (now - incomingWindow > 1000) { incomingWindow = now; incomingCount = 0 }; if (++incomingCount > 250) return }
        if (!publicOk(from)) return
        val a = msg.dict("a") ?: return
        val id = a.bytes("id"); if (id == null || id.size != 20) return
        addNode(from, id)
        fun reply(r: Map<String, Any>) = send(from, mapOf("t" to t, "y" to "r", "r" to r + ("id" to nodeId)))
        when (msg.text("q")) {
            "ping" -> reply(emptyMap())
            "find_node" -> reply(mapOf("nodes" to compactNodes(a.bytes("target") ?: id)))
            "get_peers" -> {
                val hash = a.bytes("info_hash"); if (hash == null || hash.size != 20) return
                reply(mapOf("nodes" to compactNodes(hash), "token" to token(from.address, secret)))
                offer(hex(hash), null)
            }
            "announce_peer" -> {
                val hash = a.bytes("info_hash"); val tok = a.bytes("token")
                if (hash == null || hash.size != 20 || tok == null) return
                if (!tok.contentEquals(token(from.address, secret)) && !tok.contentEquals(token(from.address, previousSecret))) return
                val implied = (a.long("implied_port") ?: 0L) != 0L
                val port = if (implied) from.port else (a.long("port") ?: 0L).toInt()
                reply(emptyMap())
                offer(hex(hash), if (port in 1..65535) InetSocketAddress(from.address, port) else null)
            }
            "sample_infohashes" -> reply(mapOf("interval" to 21600, "num" to 0, "samples" to ByteArray(0), "nodes" to compactNodes(a.bytes("target") ?: id)))
            else -> send(from, mapOf("t" to t, "y" to "e", "e" to listOf(204, "Method Unknown")))
        }
    }

    private fun token(ip: InetAddress, key: ByteArray): ByteArray {
        val d = MessageDigest.getInstance("SHA-1"); d.update(key); d.update(ip.address); return d.digest().copyOf(4)
    }

    private fun addNode(a: InetSocketAddress, id: ByteArray) {
        if (!publicOk(a) || id.contentEquals(nodeId)) return
        val existing = nodes[a]
        if (existing != null) { existing.seen = System.currentTimeMillis(); existing.id = id; return }
        if (nodes.size >= maxNodes) {
            var worst: Map.Entry<InetSocketAddress, NodeInfo>? = null
            for ((i, e) in nodes.entries.withIndex()) {
                if (worst == null || e.value.failures > worst.value.failures || (e.value.failures == worst.value.failures && e.value.seen < worst.value.seen)) worst = e
                if (i > 48) break
            }
            worst?.let { nodes.remove(it.key) }
        }
        nodes[a] = NodeInfo(id, System.currentTimeMillis())
    }

    private fun parseNodes(compact: ByteArray?): List<Pair<InetSocketAddress, ByteArray>> {
        if (compact == null || compact.size % 26 != 0) return emptyList()
        val out = ArrayList<Pair<InetSocketAddress, ByteArray>>(compact.size / 26)
        for (i in 0 until compact.size / 26) {
            val off = i * 26
            val ip = InetAddress.getByAddress(compact.copyOfRange(off + 20, off + 24))
            val port = ((compact[off + 24].toInt() and 255) shl 8) or (compact[off + 25].toInt() and 255)
            val a = InetSocketAddress(ip, port)
            if (publicOk(a)) out += a to compact.copyOfRange(off, off + 20)
        }
        return out
    }

    private fun compactNodes(target: ByteArray): ByteArray {
        val best = closest(target, 8, healthyOnly = true)
        val out = java.io.ByteArrayOutputStream()
        for (e in best) { out.write(e.value.id); out.write(e.key.address.address); out.write(e.key.port shr 8); out.write(e.key.port and 255) }
        return out.toByteArray()
    }

    /** The [count] nodes nearest to [target] in one pass, so large tables stay cheap to search. */
    private fun closest(target: ByteArray, count: Int, healthyOnly: Boolean = false): List<Map.Entry<InetSocketAddress, NodeInfo>> =
        nearestTo(target, count, if (healthyOnly) nodes.entries.filter { it.value.failures == 0 } else nodes.entries) { it.value.id }

    /** Shrinks the table to the chosen size, dropping failing and least recently seen nodes first. */
    private fun trim() {
        val over = nodes.size - maxNodes
        if (over <= 0) return
        nodes.entries.sortedWith(compareByDescending<Map.Entry<InetSocketAddress, NodeInfo>> { it.value.failures }.thenBy { it.value.seen }).take(over).forEach { nodes.remove(it.key) }
    }

    private fun distance(a: ByteArray, b: ByteArray, target: ByteArray): Int {
        for (i in 0 until 20) { val x = (a[i].toInt() xor target[i].toInt()) and 255; val y = (b[i].toInt() xor target[i].toInt()) and 255; if (x != y) return x - y }
        return 0
    }

    // ---------------------------------------------------------------- discovery

    private fun offer(hash: String, hint: InetSocketAddress?) {
        // A hash first heard of without a peer may be offered again once someone announces a peer for it.
        val first = synchronized(seen) { val prev = seen[hash]; if (prev == true || (prev == false && hint == null)) return; seen[hash] = hint != null; prev == null }
        if (first) stats.discovered.incrementAndGet()
        val job = Job(hash, hint)
        if (hint != null) { if (!queue.offerFirst(job)) { queue.pollLast(); queue.offerFirst(job) } } else queue.offerLast(job)
        stats.queued = queue.size
    }

    private fun resolveBootstrap(): List<InetSocketAddress> = bootstrap.flatMap { (host, port) ->
        try { route?.dns(host).orEmpty().map { InetSocketAddress(it, port) }.filter(::publicOk).take(2) } catch (_: Exception) { emptyList() }
    }

    private fun sampleLoop(gen: Int) {
        var routers = emptyList<InetSocketAddress>()
        var lastBootstrap = 0L; var lastSnapshot = 0L; var tick = 0L
        while (live(gen)) {
            try {
                val now = System.currentTimeMillis()
                sweep(now)
                if (now - secretRotated > 600_000) { System.arraycopy(secret, 0, previousSecret, 0, 16); random.nextBytes(secret); secretRotated = now }
                if (now - lastSnapshot > 1000) { trim(); snapshot = nodes.keys.toTypedArray(); stats.nodes = snapshot.size; stats.queued = queue.size; lastSnapshot = now }
                if (snapshot.size < 40 && now - lastBootstrap > 4000) {
                    if (routers.isEmpty()) routers = resolveBootstrap()
                    for (r in routers) query(r, "find_node", mapOf("target" to randomId())) { rep -> rep?.body?.let { b -> parseNodes(b.bytes("nodes")).forEach { (a, id) -> addNode(a, id) } } }
                    for (a in snapshot.take(8)) findNode(a)
                    lastBootstrap = now
                    if (snapshot.isEmpty()) { Thread.sleep(500); continue }
                }
                if (queue.size >= maxOf(QUEUE_HIGH, speed.fetchers * 60) || !tryAcquire()) { Thread.sleep(20); continue }
                tick++
                // While the table is still filling, spend more queries finding nodes.
                val explore = if (snapshot.size < maxNodes * 9 / 10) 2L else 4L
                val target = if (tick % explore == 0L) null else pickSampleNode(now)
                if (target != null) sample(target) else snapshot.randomOrNull()?.let(::findNode)
            } catch (_: InterruptedException) { return } catch (_: Exception) { }
        }
    }

    private fun <T> Array<T>.randomOrNull(): T? = if (isEmpty()) null else this[random.nextInt(size)]
    private fun randomId() = ByteArray(20).also(random::nextBytes)

    private fun pickSampleNode(now: Long): InetSocketAddress? {
        repeat(10) {
            val a = snapshot.randomOrNull() ?: return null
            val n = nodes[a] ?: return@repeat
            if (!n.noSample && n.nextSample <= now) return a
        }
        return null
    }

    private fun findNode(a: InetSocketAddress) = query(a, "find_node", mapOf("target" to randomId())) { rep ->
        if (rep?.body != null) parseNodes(rep.body.bytes("nodes")).forEach { (addr, id) -> addNode(addr, id) } else if (rep == null) fail(a)
    }

    private fun sample(a: InetSocketAddress) {
        nodes[a]?.nextSample = System.currentTimeMillis() + 300_000
        query(a, "sample_infohashes", mapOf("target" to randomId())) { rep ->
            val n = nodes[a]
            when {
                rep == null -> fail(a)
                rep.body == null -> n?.noSample = true
                else -> {
                    parseNodes(rep.body.bytes("nodes")).forEach { (addr, id) -> addNode(addr, id) }
                    val samples = rep.body.bytes("samples")
                    if (samples == null) { n?.noSample = true; return@query }
                    val interval = (rep.body.long("interval") ?: 300L).coerceIn(60L, 21_600L)
                    n?.nextSample = System.currentTimeMillis() + interval * 1000
                    if (samples.size % 20 == 0) for (i in 0 until minOf(samples.size / 20, 200)) offer(hex(samples.copyOfRange(i * 20, i * 20 + 20)), null)
                }
            }
        }
    }

    private fun fail(a: InetSocketAddress) { val n = nodes[a] ?: return; if (++n.failures >= 3) nodes.remove(a) }

    private fun sweep(now: Long) {
        val it = pending.entries.iterator()
        while (it.hasNext()) { val e = it.next(); if (e.value.expires < now) { it.remove(); try { e.value.callback(null) } catch (_: Exception) { } } }
    }

    // ---------------------------------------------------------------- metadata

    private val busyFetchers = AtomicInteger()

    private fun fetchLoop(index: Int, gen: Int) {
        while (live(gen)) {
            try {
                if (index >= speed.fetchers) { Thread.sleep(1000); continue }
                val job = queue.pollFirst(1, TimeUnit.SECONDS) ?: continue
                stats.queued = queue.size
                if (sink.known(job.hash)) { stats.alreadyKnown.incrementAndGet(); continue }
                stats.activeFetches = busyFetchers.incrementAndGet()
                try { fetch(job, gen) } finally { stats.activeFetches = busyFetchers.decrementAndGet() }
            } catch (_: InterruptedException) { return } catch (_: Exception) { }
        }
    }

    private class Lookup { val peers = LinkedHashSet<InetSocketAddress>(); val seedBloom = ByteArray(256); var hasBloom = false }

    private fun lookup(target: ByteArray, deadline: Long, gen: Int): Lookup {
        val result = Lookup()
        class Candidate(val address: InetSocketAddress, val id: ByteArray) { var asked = false }
        val candidates = ArrayList<Candidate>()
        val known = HashSet<InetSocketAddress>()
        closest(target, 16).forEach { candidates += Candidate(it.key, it.value.id); known += it.key }
        var rounds = 0
        while (live(gen) && System.currentTimeMillis() < deadline && rounds < 6) {
            val batch = synchronized(candidates) { candidates.sortWith { x, y -> distance(x.id, y.id, target) }; candidates.take(12).filter { !it.asked }.take(4) }
            if (batch.isEmpty()) break
            val latch = CountDownLatch(batch.size)
            for (c in batch) {
                c.asked = true
                if (!acquire(deadline, gen)) { latch.countDown(); continue }
                query(c.address, "get_peers", mapOf("info_hash" to target, "scrape" to 1)) { rep ->
                    try {
                        val b = rep?.body
                        if (b != null) synchronized(result) {
                            (b["values"] as? List<*>)?.forEach { v ->
                                if (v is ByteArray && v.size == 6) {
                                    val a = InetSocketAddress(InetAddress.getByAddress(v.copyOfRange(0, 4)), ((v[4].toInt() and 255) shl 8) or (v[5].toInt() and 255))
                                    if (publicOk(a) && result.peers.size < 200) result.peers += a
                                }
                            }
                            val bf = b.bytes("BFsd")
                            if (bf != null && bf.size == 256) { result.hasBloom = true; for (i in 0 until 256) result.seedBloom[i] = (result.seedBloom[i].toInt() or bf[i].toInt()).toByte() }
                            synchronized(candidates) { parseNodes(b.bytes("nodes")).forEach { (a, id) -> addNode(a, id); if (known.add(a)) candidates += Candidate(a, id) } }
                        } else if (rep == null) fail(c.address)
                    } finally { latch.countDown() }
                }
            }
            latch.await(minOf(3000L, maxOf(1L, deadline - System.currentTimeMillis())), TimeUnit.MILLISECONDS)
            rounds++
            if (result.peers.size >= 16 && rounds >= 2) break
        }
        return result
    }

    private fun fetch(job: Job, gen: Int) {
        val target = unhex(job.hash)
        val started = System.currentTimeMillis()
        val found = lookup(target, started + 10_000, gen)
        val peers = ArrayList<InetSocketAddress>()
        job.hint?.let { peers += it }
        synchronized(found) { found.peers.forEach { if (it !in peers) peers += it } }
        if (peers.isEmpty() || !live(gen)) { stats.failed.incrementAndGet(); return }
        var meta: ByteArray? = null
        for (peer in peers.take(8)) {
            if (!live(gen) || System.currentTimeMillis() - started > 40_000) break
            meta = try { metadata(peer, target) } catch (_: Exception) { null }
            if (meta != null) break
        }
        if (!live(gen)) return
        if (meta == null) { stats.failed.incrementAndGet(); return }
        val torrent = java.io.ByteArrayOutputStream(meta.size + 8).apply { write("d4:info".toByteArray(Charsets.US_ASCII)); write(meta); write('e'.code) }.toByteArray()
        val entry = try { TorrentImport.torrent(torrent) } catch (_: Exception) { null }
        if (entry == null || entry.hash != job.hash || entry.privateTorrent) { stats.failed.incrementAndGet(); return }
        val seeds = synchronized(found) { if (found.hasBloom) AvailabilityCheck.estimateSeeds(found.seedBloom) else -1 }
        if (!live(gen)) return
        stats.fetched.incrementAndGet(); stats.lastFound = System.currentTimeMillis()
        sink.found(entry.copy(added = System.currentTimeMillis(), checked = System.currentTimeMillis(), crawled = true), peers.size, seeds)
    }

    private inner class Counting(input: InputStream) : FilterInputStream(input) {
        override fun skip(n: Long): Long {
            val count = super.skip(n)
            if (count > 0) incoming(count)
            return count
        }
        override fun read(): Int { val r = super.read(); if (r >= 0) incoming(1); return r }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val n = super.read(b, off, len); if (n > 0) incoming(n.toLong()); return n }
    }

    /** BEP 9 metadata exchange with one peer. Returns the verified info dictionary or null. */
    private fun metadata(peer: InetSocketAddress, infoHash: ByteArray, deadlineMs: Long = 12_000): ByteArray? {
        val deadline = System.currentTimeMillis() + deadlineMs
        val current = route ?: return null
        if (!publicOk(peer)) return null
        val s = current.stream()
        try {
            s.connect(peer, 4000); s.soTimeout = 5000; s.tcpNoDelay = true
            val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            val input = DataInputStream(BufferedInputStream(Counting(s.getInputStream())))
            val reserved = ByteArray(8).also { it[5] = 0x10 }
            val peerId = ByteArray(20).also(random::nextBytes)
            out.writeByte(19); out.write("BitTorrent protocol".toByteArray(Charsets.US_ASCII)); out.write(reserved); out.write(infoHash); out.write(peerId)
            fun message(id: Int, payload: ByteArray) { out.writeInt(payload.size + 1); out.writeByte(id); out.write(payload); outgoing(payload.size + 5L) }
            message(20, byteArrayOf(0) + Bencode.encode(mapOf("m" to mapOf("ut_metadata" to 1))))
            out.flush(); outgoing(68)
            val hs = ByteArray(68); input.readFully(hs)
            if (hs[0].toInt() != 19 || String(hs, 1, 19, Charsets.US_ASCII) != "BitTorrent protocol") return null
            if (hs[25].toInt() and 0x10 == 0) return null
            if (!hs.copyOfRange(28, 48).contentEquals(infoHash)) return null
            var pieces: Array<ByteArray?>? = null; var size = 0; var received = 0
            while (!current.revoked && System.currentTimeMillis() < deadline) {
                val len = input.readInt()
                if (len == 0) continue
                require(len in 1..(2 * 1024 * 1024))
                val id = input.readUnsignedByte()
                if (id != 20) { var left = len - 1L; while (left > 0) { val n = input.skip(left); if (n <= 0) { input.readByte(); left-- } else left -= n }; continue }
                require(len <= 16_384 + 4096)
                val payload = ByteArray(len - 1); input.readFully(payload)
                if (payload.isEmpty()) continue
                when (payload[0].toInt()) {
                    0 -> {
                        if (pieces != null) continue
                        val d = Bencode.decode(payload.copyOfRange(1, payload.size)) as? Map<*, *> ?: return null
                        val ut = d.dict("m")?.long("ut_metadata")?.toInt() ?: return null
                        size = d.long("metadata_size")?.toInt() ?: return null
                        if (ut !in 1..255 || size !in 1..MAX_METADATA) return null
                        pieces = arrayOfNulls((size + 16_383) / 16_384)
                        for (i in pieces.indices) message(20, byteArrayOf(ut.toByte()) + Bencode.encode(mapOf("msg_type" to 0, "piece" to i)))
                        out.flush()
                    }
                    1 -> {
                        val p = pieces ?: continue
                        val d = Bencode.decodePrefix(payload, 1, 16, 2)
                        val head = d.value as? Map<*, *> ?: return null
                        val type = head.long("msg_type")?.toInt(); val index = head.long("piece")?.toInt() ?: return null
                        if (type == 2) return null
                        if (type != 1 || index !in p.indices) continue
                        val data = payload.copyOfRange(d.end, payload.size)
                        val expected = if (index == p.lastIndex) size - index * 16_384 else 16_384
                        if (data.size != expected) return null
                        if (p[index] == null) { p[index] = data; received++ }
                        if (received == p.size) {
                            val all = java.io.ByteArrayOutputStream(size).apply { p.forEach { write(it!!) } }.toByteArray()
                            return if (MessageDigest.getInstance("SHA-1").digest(all).contentEquals(infoHash)) all else null
                        }
                    }
                }
            }
        } finally { current.release(s) }
        return null
    }
}

/** The [count] items whose IDs are nearest to [target] by XOR distance, nearest first, in one pass. */
fun <T> nearestTo(target: ByteArray, count: Int, items: Iterable<T>, id: (T) -> ByteArray): List<T> {
    fun cmp(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until 20) { val x = (a[i].toInt() xor target[i].toInt()) and 255; val y = (b[i].toInt() xor target[i].toInt()) and 255; if (x != y) return x - y }
        return 0
    }
    val best = ArrayList<T>(count + 1)
    for (e in items) {
        val eid = id(e)
        if (best.size == count && cmp(eid, id(best[count - 1])) >= 0) continue
        var i = best.size
        while (i > 0 && cmp(eid, id(best[i - 1])) < 0) i--
        best.add(i, e)
        if (best.size > count) best.removeAt(count)
    }
    return best
}

internal fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 255) }
internal fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
