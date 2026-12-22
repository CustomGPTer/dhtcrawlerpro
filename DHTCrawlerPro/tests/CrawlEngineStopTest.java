// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Stop while a synthetic peer holds the first metadata response. */
public class CrawlEngineStopTest extends CrawlEngineTest {
    static CountDownLatch waiting=new CountDownLatch(1), release=new CountDownLatch(1);
    static class Peer extends CrawlEngineTest.Peer {
        Peer(byte[] info, boolean corrupt) throws Exception { super(info, corrupt); }
        @Override void serve(Socket s) {
            try (s) {
                DataInputStream in = new DataInputStream(s.getInputStream()); DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
                byte[] hs = new byte[68]; in.readFully(hs);
                if (!Arrays.equals(Arrays.copyOfRange(hs, 28, 48), hash)) return;
                byte[] reply = hs.clone(); reply[25] |= 0x10; new Random().nextBytes(Arrays.copyOfRange(reply, 48, 68)); out.write(reply);
                message(out, 5, new byte[40]); // bitfield, which the crawler must skip
                message(out, 20, concat(new byte[]{0}, enc(map("m", map("ut_metadata", 3L), "metadata_size", (long) info.length))));
                out.flush();
                while (true) {
                    int len = in.readInt(); if (len == 0) continue; int id = in.readUnsignedByte(); byte[] p = new byte[len - 1]; in.readFully(p);
                    if (id != 20 || p[0] != 3) continue;
                    Map<?, ?> d = (Map<?, ?>) Bencode.INSTANCE.decode(Arrays.copyOfRange(p, 1, p.length), 64, 4);
                    int piece = ((Long) d.get("piece")).intValue();
                    int from = piece * 16384, to = Math.min(info.length, from + 16384);
                    if (info.length>3*16384 && piece==0) {waiting.countDown();release.await(8,TimeUnit.SECONDS);} byte[] data = Arrays.copyOfRange(info, from, to); if (corrupt) data[0] ^= 1;
                    message(out, 20, concat(new byte[]{1}, enc(map("msg_type", 1L, "piece", (long) piece, "total_size", (long) info.length)), data));
                    out.flush();
                }
            } catch (Exception ignored) { }
        }
    }

    static byte[] concat(byte[]... parts) { ByteArrayOutputStream o = new ByteArrayOutputStream(); for (byte[] p : parts) o.writeBytes(p); return o.toByteArray(); }

    /** A tiny scripted DHT node. */
    public static void main(String[] args) throws Exception {
        // Bencode basics: canonical key order and prefix decoding.
        check(new String(enc(map("b", 1L, "a", "x")), StandardCharsets.US_ASCII).equals("d1:a1:x1:bi1ee"), "keys must be sorted");
        Bencode.Decoded dp = Bencode.INSTANCE.decodePrefix("d1:ai1eeTAIL".getBytes(StandardCharsets.US_ASCII), 0, 16, 4);
        check(dp.getEnd() == 8, "prefix end");

        byte[] infoA = info("Public Domain Collection", 900);   // ~60 KB -> four metadata pieces
        byte[] infoB = info("Announced Archive", 40);
        byte[] infoKnown = info("Already Catalogued", 10);
        byte[] infoBad = info("Corrupted Seed", 30);
        Peer peerA = new Peer(infoA, false), peerB = new Peer(infoB, false), peerBad = new Peer(infoBad, true), peerKnown = new Peer(infoKnown, false);
        String hashA = hex(peerA.hash), hashB = hex(peerB.hash), hashKnown = hex(peerKnown.hash), hashBad = hex(peerBad.hash);
        check(infoA.length > 3 * 16384, "test metadata should span several pieces");

        Node bootstrap = new Node(), sampler = new Node(), store = new Node();
        byte[] nodes = concat(compactNode(sampler.id, sampler.port()), compactNode(store.id, store.port()));
        bootstrap.handlers.put("find_node", a -> map("nodes", nodes));
        sampler.handlers.put("find_node", a -> map("nodes", nodes));
        store.handlers.put("find_node", a -> map("nodes", nodes));
        sampler.handlers.put("sample_infohashes", a -> map("interval", 60L, "num", 4L, "nodes", nodes,
                "samples", concat(peerA.hash, peerKnown.hash, peerBad.hash, new byte[20])));
        java.util.function.Function<Map<?, ?>, Map<String, Object>> getPeers = a -> {
            String h = hex((byte[]) a.get("info_hash"));
            byte[] bloom = new byte[256]; bloom[7] = 3;
            if (h.equals(hashA)) return map("token", "tk".getBytes(), "values", List.of(compactPeer(peerA.port())), "BFsd", bloom, "nodes", nodes);
            if (h.equals(hashKnown)) return map("token", "tk".getBytes(), "values", List.of(compactPeer(peerKnown.port())), "nodes", nodes);
            if (h.equals(hashBad)) return map("token", "tk".getBytes(), "values", List.of(compactPeer(peerBad.port())), "nodes", nodes);
            return map("token", "tk".getBytes(), "nodes", nodes);
        };
        sampler.handlers.put("get_peers", getPeers); store.handlers.put("get_peers", getPeers);

        Map<String, Object[]> found = new ConcurrentHashMap<>();
        CrawlEngine.Sink sink = new CrawlEngine.Sink() {
            public boolean known(String hash) { return hash.equals(hashKnown) || found.containsKey(hash); }
            public void found(Entry e, int peers, int seeds) { found.put(e.getHash(), new Object[]{e, peers, seeds}); }
        };
        CrawlEngine engine = new CrawlEngine(sink, true, List.of(new kotlin.Pair<>("127.0.0.1", bootstrap.port())));
        engine.setSpeed(CrawlEngine.Companion.getFAST());
        engine.start();
        if(!waiting.await(30,TimeUnit.SECONDS))throw new AssertionError("no session");
        long start=System.nanoTime();
        engine.stop();
        System.out.println("Stop returned ms "+((System.nanoTime()-start)/1000000)+" running "+engine.getRunning()+" already received "+found.containsKey(hashA));
        release.countDown();
        for(int i=0;i<50&&!found.containsKey(hashA);i++)Thread.sleep(70);
        System.out.println("After releasing remaining valid metadata, found "+found.containsKey(hashA));
        check(!engine.getRunning() && engine.getPort() == -1, "Stop closed UDP");
        check(!found.containsKey(hashA), "No late result after Stop");
        check(engine.getStats().getActiveFetches()==0,"Workers drained");
        System.out.println("PASS: Stop during a delayed response rejected the late result.");
    }
}
