// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

public class TorrentImportTest {
    public static void main(String[] args) throws Exception {
        String info = "d6:lengthi5e4:name8:demo.txt12:piece lengthi16384e6:pieces20:abcdefghijklmnopqrst e".replace("st e", "ste");
        byte[] encoded = ("d4:info" + info + "e").getBytes(StandardCharsets.UTF_8);
        Entry e = TorrentImport.INSTANCE.torrent(encoded);
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(info.getBytes(StandardCharsets.UTF_8)));
        if (!expected.equals(e.getHash()) || !"demo.txt".equals(e.getTitle()) || e.getSize() != 5 || !"Books".equals(e.getCategory())) throw new AssertionError("Metadata mismatch");
        String restricted = info.substring(0,info.length()-1)+"7:privatei1ee";
        Entry r=TorrentImport.INSTANCE.torrent(("d4:info"+restricted+"e").getBytes(StandardCharsets.UTF_8));
        if (!r.getPrivateTorrent() || !Magnets.INSTANCE.link(r,true).isEmpty() || e.getPrivateTorrent() || r.getFileCount()!=1)
            throw new AssertionError("Private torrent restrictions or counts lost");
        reject("d4:infoi7ee");
        reject("d4:info" + info + "ex");
        reject("d4:info");
        reject("d4:info" + info.replace("i16384e", "i0e") + "e");
        reject("d4:info" + info.replace("i5e", "i100000e") + "e");
        System.out.println("PASS: exact infohash, single-file metadata, category, malformed data, trailing data and truncated input");
    }
    private static void reject(String value) {
        try { TorrentImport.INSTANCE.torrent(value.getBytes(StandardCharsets.UTF_8)); }
        catch (IllegalArgumentException | IllegalStateException expected) { return; }
        throw new AssertionError("Bad encoding accepted");
    }
}
