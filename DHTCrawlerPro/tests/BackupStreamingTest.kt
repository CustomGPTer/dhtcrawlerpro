// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
// Synthetic standalone test. Compile against the app code and run BackupStreamingTestKt.
package uk.jj.dhtcrawler
import java.io.*
import java.util.concurrent.atomic.AtomicBoolean

fun main() {
    val pass = "test passphrase for offline records".toCharArray()
    val cancel = AtomicBoolean()
    val prefs = mapOf("crawlVpnOnly" to "true", "trackers" to "false", "crawlNodes" to "10000", "crawlNetwork" to "wifi_charging", "blocked" to "Журнал\n試験", "presets" to "[]", "historyEnabled" to "false")
    fun entry(i: Int):Entry {
        return Entry(i.toString(16).padStart(40,'0'), "Archive $i", i.toLong(), "song.flac\ntext.abc", Categories.all[i%8], 100L, i%2==0, 90L, 4, 12, i%3==0, "Name", i%4==0, i%5==0, "Archive|X", i%3==1, 2, 13000L+i)
    }
    val old = BackupSnapshot(listOf(Entry("a".repeat(40),"old file",100L,"example.txt","Books",1234L)),mapOf("compact" to "true"))
    // Synthetic fixture written with the original 1.0.5 DHTCBK01 writer and the test phrase above.
    val oldBytes = java.util.Base64.getDecoder().decode("REhUQ0JLMDGaF7yJplhEsunj3pp+ePpsJKs7U/hMzc3Rl+3jO9PRyPJN+SN/0kdOiDI4uzFSmOlDnuS9PoA0aArxh8q7pNR06i+egVLo7h2Ifph+2suSc1HmULKngLjlop+hYSVRWmUSWOdf0yEXdqYAuXb+LXi0BO4OrAMUXTLY6FtrLW3dxM3P16JyO7p5RPVVGKi4Oza/qkYOmDeSBPOL6koB69Qo5MCizmzBkYIq2NpNWJlrA0MQXeafdMRu")
    check(BackupCodec.read(oldBytes.inputStream(),pass)==old.copy(entries=old.entries.map { it.copy(privateTorrent = true) }))
    println("Prior codec backup read OK")
    val sample = BackupSnapshot((0..7).map { entry(it) } + entry(10).copy(files="龍".repeat(500000)),prefs)
    fun encode()=ByteArrayOutputStream().also{BackupCodec.write(it,pass,sample)}.toByteArray()
    val bytes=encode()
    check(BackupCodec.read(bytes.inputStream(),pass)==sample)
    val preview=BackupCodec.readStream(bytes.inputStream(),pass,cancel)
    check(preview.count==9&&preview.version==2&&preview.preferences==prefs)
    check(BackupCodec.readStream(bytes.inputStream(),pass,cancel,preview)==preview)
    fun reject(label:String,a:ByteArray, expected:BackupInfo?=null) {
        check(runCatching{BackupCodec.readStream(a.inputStream(),pass,cancel,expected)}.isFailure){label}
        println("Rejected: $label")
    }
    println("All categories, metadata, private flag, file counts, VPN and tracker settings, UTF8 and multi-block restore OK")
    reject("document changed between passes",encode(),preview)
    reject("early EOF",bytes.copyOf(bytes.size-20))
    reject("trailing fragment",bytes+byteArrayOf(0))
    reject("damaged chunk",bytes.clone().also{it[170000]=(it[170000].toInt() xor 1).toByte()})
    cancel.set(true)
    reject("cancel between passes",bytes,preview)
    cancel.set(false)
    val tmp=File.createTempFile("dht-backup-test-", ".enc")
    try {
        val n=1_000_000
        tmp.outputStream().use { out -> check(BackupCodec.writeStream(out, pass, prefs, cancel) { emit -> repeat(n){emit(entry(it))} }==n) }
        println("Wrote $n synthetic records · ${tmp.length()} bytes")
        var seen=0
        val info=tmp.inputStream().use { BackupCodec.readStream(it,pass,cancel){e -> check(e==entry(seen++))} }
        check(info.count==n && seen==n && info.preferences==prefs)
        println("1000000 matching records read back, no dropped or corrupted metadata, max JVM heap ${Runtime.getRuntime().maxMemory()}")
    } finally { tmp.delete() }
}
