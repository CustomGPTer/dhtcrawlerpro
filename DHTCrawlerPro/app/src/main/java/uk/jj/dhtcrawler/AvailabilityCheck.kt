// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ln
import kotlin.math.roundToInt

/** A one-item, foreground-only lookup. No announcements, peer connections, or persistent addresses. */
object AvailabilityCheck {
    data class Result(val replies: Int, val peers: Int, val seeds: Int)
    private data class Node(val address: InetSocketAddress, val id: ByteArray?)
    private val busy = AtomicBoolean(false)
    private val random = SecureRandom()
    private var lastStarted = 0L
    private const val maxRequests = 8

    @Synchronized private fun begin(): Boolean {
        val now = System.nanoTime() / 1_000_000L
        if (busy.get() || (lastStarted != 0L && now - lastStarted < 20_000L)) return false
        busy.set(true); lastStarted = now
        return true
    }

    fun lookup(hash: String, cancelled: AtomicBoolean): Result {
        require(hash.matches(Regex("[0-9a-fA-F]{40}"))) { "Invalid BitTorrent v1 infohash." }
        check(begin()) { "Please wait before starting another availability check." }
        try {
            val target = ByteArray(20) { hash.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            val id = ByteArray(20).also(random::nextBytes)
            val pending = ArrayList<Node>()
            for (host in listOf("router.bittorrent.com", "dht.transmissionbt.com")) {
                if (cancelled.get()) break
                try { InetAddress.getAllByName(host).filter { publicV4(it) }.take(1).forEach { pending.add(Node(InetSocketAddress(it,6881),null)) } } catch (_: Exception) { }
            }
            val visited = HashSet<InetSocketAddress>()
            val bloom = ByteArray(256)
            var hasBloom = false; var peers = -1; var replies = 0
            val deadline = System.nanoTime() + 18_000_000_000L
            DatagramSocket().use { socket ->
                socket.soTimeout = 1100
                repeat(maxRequests) {
                    if (cancelled.get() || System.nanoTime() > deadline || pending.isEmpty()) return@use
                    pending.sortWith { a,b -> compareDistance(a.id,b.id,target) }
                    val node = pending.removeAt(0)
                    if (!visited.add(node.address)) return@repeat
                    val txn = ByteArray(4).also(random::nextBytes)
                    try {
                        socket.connect(node.address)
                        val query = request(id,target,txn)
                        socket.send(DatagramPacket(query,query.size))
                        val packet = DatagramPacket(ByteArray(4096),4096)
                        socket.receive(packet)
                        val reply = parseResponse(packet.data.copyOf(packet.length),txn) ?: return@repeat
                        replies++
                        val values = reply["values"] as? List<*>
                        if (values != null) peers = maxOf(peers, values.count { it is ByteArray && (it.size == 6 || it.size == 18) })
                        val seedFilter = reply["BFsd"] as? ByteArray
                        if (seedFilter != null && seedFilter.size == 256) { hasBloom = true; for(i in bloom.indices) bloom[i]=(bloom[i].toInt() or seedFilter[i].toInt()).toByte() }
                        val compact = reply["nodes"] as? ByteArray
                        if(compact!=null && compact.size % 26 == 0) {
                            for (i in 0 until minOf(compact.size / 26, 8)) {
                                val off=i*26
                                val address=InetAddress.getByAddress(compact.copyOfRange(off+20,off+24))
                                val port=((compact[off+24].toInt() and 255) shl 8) or (compact[off+25].toInt() and 255)
                                if(!publicV4(address)||port==0) continue
                                val endpoint=InetSocketAddress(address,port)
                                if(endpoint !in visited && pending.none { it.address==endpoint }) pending.add(Node(endpoint,compact.copyOfRange(off,off+20)))
                            }
                        }
                        pending.sortWith { a,b -> compareDistance(a.id,b.id,target) }
                        while(pending.size>16) pending.removeAt(pending.lastIndex)
                    } catch (_: Exception) { /* Unknown is a valid outcome. */ }
                    finally { socket.disconnect(); if (!cancelled.get()) Thread.sleep(500) }
                }
            }
            return Result(replies,peers,if(hasBloom) estimateSeeds(bloom) else -1)
        } finally { busy.set(false) }
    }

    private fun compareDistance(a:ByteArray?, b:ByteArray?, target:ByteArray):Int {
        if(a==null)return if(b==null)0 else -1
        if(b==null)return 1
        for(i in target.indices){val x=(a[i].toInt() xor target[i].toInt()) and 255;val y=(b[i].toInt() xor target[i].toInt()) and 255;if(x!=y)return x-y}
        return 0
    }

    /** Reject local, non-routable, multicast and documentation ranges. */
    fun publicV4(address:InetAddress):Boolean {
        if(address !is Inet4Address || address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress)return false
        val a=address.address.map { it.toInt() and 255 }; val x=a[0]; val y=a[1];val z=a[2]
        return x in 1..223 && !(x==100 && y in 64..127) && !(x==192 && y==0 && z in listOf(0,2)) && !(x==192 && y==88 && z==99) && !(x==198 && (y in 18..19 || (y==51&&z==100))) && !(x==203 && y==0 && z==113)
    }

    private fun request(id:ByteArray, hash:ByteArray, txn:ByteArray):ByteArray {
        val out=ByteArrayOutputStream()
        fun ascii(s:String){out.write(s.toByteArray(Charsets.US_ASCII))}
        fun bytes(v:ByteArray){ascii("${v.size}:");out.write(v)}
        ascii("d1:ad2:id");bytes(id);ascii("9:info_hash");bytes(hash);ascii("6:scrapei1ee1:q9:get_peers1:t");bytes(txn);ascii("1:y1:qe")
        return out.toByteArray()
    }

    fun estimateSeeds(filter:ByteArray):Int {
        if(filter.size!=256) return -1
        val ones=filter.sumOf { Integer.bitCount(it.toInt() and 255) }
        if(ones>=2047)return -1
        return (ln(1.0-ones/2048.0)/ (2.0*ln(1.0-1.0/2048.0))).roundToInt().coerceAtLeast(0)
    }

    fun parseResponse(data:ByteArray, txn:ByteArray):Map<*,*>? {
        return try {
            require(data.size in 1..4096)
            val parser=WireParser(data); val root=parser.read(0) as? Map<*,*> ?: return null
            if(parser.pos!=data.size || !(root["t"] as? ByteArray)?.contentEquals(txn).orFalse() || (root["y"] as? ByteArray)?.toString(Charsets.US_ASCII)!="r")return null
            val reply=root["r"] as? Map<*,*> ?: return null
            if((reply["id"] as? ByteArray)?.size!=20)return null
            reply
        } catch (_:Exception){null}
    }
    private fun Boolean?.orFalse()=this==true
    private class WireParser(private val data:ByteArray){
        var pos=0;private var items=0
        fun read(depth:Int):Any {
            require(depth<=10 && ++items<=512 && pos<data.size)
            return when(peek()) {
                'd'->{pos++;val m=LinkedHashMap<String,Any>();while(peek()!='e'){val k=bytes().toString(Charsets.US_ASCII);require(k !in m);m[k]=read(depth+1)};pos++;m}
                'l'->{pos++;val list=ArrayList<Any>();while(peek()!='e')list.add(read(depth+1));pos++;list}
                'i'->{pos++;val start=pos;while(peek()!='e'){pos++;require(pos-start<=20)};val n=data.copyOfRange(start,pos).toString(Charsets.US_ASCII).toLong();pos++;n}
                in '0'..'9'->bytes()
                else->error("Invalid bencode")
            }
        }
        private fun peek():Char{require(pos<data.size);return data[pos].toInt().toChar()}
        private fun bytes():ByteArray{val start=pos;while(peek()!=':'){require(peek() in '0'..'9'&&pos-start<5);pos++};val n=data.copyOfRange(start,pos).toString(Charsets.US_ASCII).toInt();pos++;require(n>=0&&n<=data.size-pos);val b=data.copyOfRange(pos,pos+n);pos+=n;return b}
    }
}
