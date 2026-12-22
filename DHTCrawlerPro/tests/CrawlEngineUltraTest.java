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

/**
 * Off-device crawler test on a simulated network: three local DHT nodes (bootstrap, a BEP 51 sampler and
 * a peer store) and local BitTorrent peers serving BEP 9 metadata. Covers sampling, get_peers lookups,
 * multi-piece metadata assembly and SHA-1 verification, announce_peer discovery, corrupted metadata
 * rejection, and skipping of infohashes already in the catalogue.
 */
public class CrawlEngineUltraTest {
    static byte[] sha1(byte[] b) throws Exception { return MessageDigest.getInstance("SHA-1").digest(b); }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x & 255)); return s.toString(); }
    static byte[] enc(Object o) { return Bencode.INSTANCE.encode(o); }
    static Map<String, Object> map(Object... kv) { Map<String, Object> m = new LinkedHashMap<>(); for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]); return m; }
    static byte[] compactNode(byte[] id, int port) { byte[] b = new byte[26]; System.arraycopy(id, 0, b, 0, 20); b[20] = 127; b[23] = 1; b[24] = (byte) (port >> 8); b[25] = (byte) port; return b; }
    static byte[] compactPeer(int port) { return new byte[]{127, 0, 0, 1, (byte) (port >> 8), (byte) port}; }

    /** Builds a multi-file info dictionary large enough to need several 16 KiB metadata pieces. */
    static byte[] info(String name, int files) throws Exception {
        List<Object> list = new ArrayList<>(); long total = 0;
        for (int i = 0; i < files; i++) { long len = 1000 + i; total += len; list.add(map("length", len, "path", List.of("Folder " + name, "file-number-" + i + "-with-a-long-descriptive-name.txt"))); }
        int pieceLength = 16384; long pieces = (total - 1) / pieceLength + 1;
        return enc(map("files", list, "name", name, "piece length", (long) pieceLength, "pieces", new byte[(int) (pieces * 20)]));
    }

    static class Peer implements Runnable {
        final ServerSocket server; final byte[] hash; final byte[] info; final boolean corrupt;
        Peer(byte[] info, boolean corrupt) throws Exception { this.info = info; this.hash = sha1(info); this.corrupt = corrupt; server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); Thread t = new Thread(this); t.setDaemon(true); t.start(); }
        int port() { return server.getLocalPort(); }
        public void run() { while (true) { try { Socket s = server.accept(); new Thread(() -> serve(s)).start(); } catch (Exception e) { return; } } }
        void message(DataOutputStream out, int id, byte[] p) throws IOException { out.writeInt(p.length + 1); out.writeByte(id); out.write(p); }
        void serve(Socket s) {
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
                    byte[] data = Arrays.copyOfRange(info, from, to); if (corrupt) data[0] ^= 1;
                    message(out, 20, concat(new byte[]{1}, enc(map("msg_type", 1L, "piece", (long) piece, "total_size", (long) info.length)), data));
                    out.flush();
                }
            } catch (Exception ignored) { }
        }
    }

    static byte[] concat(byte[]... parts) { ByteArrayOutputStream o = new ByteArrayOutputStream(); for (byte[] p : parts) o.writeBytes(p); return o.toByteArray(); }

    /** A tiny scripted DHT node. */
    static class Node implements Runnable {
        final DatagramSocket socket; final byte[] id = new byte[20]; final Map<String, java.util.function.Function<Map<?, ?>, Map<String, Object>>> handlers = new ConcurrentHashMap<>();
        final List<String> seen = new CopyOnWriteArrayList<>();
        Node() throws Exception { new Random().nextBytes(id); socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1")); Thread t = new Thread(this); t.setDaemon(true); t.start(); }
        int port() { return socket.getLocalPort(); }
        public void run() {
            byte[] buf = new byte[65536];
            while (true) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length); socket.receive(p);
                    Map<?, ?> m = (Map<?, ?>) Bencode.INSTANCE.decode(Arrays.copyOf(buf, p.getLength()), 4096, 16);
                    String q = new String((byte[]) m.get("q"), StandardCharsets.US_ASCII); seen.add(q);
                    Map<?, ?> a = (Map<?, ?>) m.get("a");
                    var h = handlers.get(q);
                    byte[] out;
                    if (h == null) out = enc(map("t", m.get("t"), "y", "e", "e", List.of(204L, "Method Unknown")));
                    else { Map<String, Object> r = new LinkedHashMap<>(h.apply(a)); r.put("id", id); out = enc(map("t", m.get("t"), "y", "r", "r", r)); }
                    socket.send(new DatagramPacket(out, out.length, p.getSocketAddress()));
                } catch (Exception e) { if (socket.isClosed()) return; }
            }
        }
    }

    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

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
        engine.setSpeed(CrawlEngine.Companion.getULTRA());
        engine.start();
        try {
            long deadline = System.currentTimeMillis() + 30_000;
            while (!found.containsKey(hashA) && System.currentTimeMillis() < deadline) Thread.sleep(100);
            check(found.containsKey(hashA), "sampled torrent was not fetched");
            Entry a = (Entry) found.get(hashA)[0];
            check(a.getTitle().equals("Public Domain Collection"), "title");
            check(a.getCrawled(), "crawled flag");
            check(a.getSize() == 900L * 1000 + (899L * 900 / 2), "total size");
            check(a.getFiles().startsWith("Folder Public Domain Collection/file-number-0"), "file list");
            check(a.getFileCount() == 900, "full file count");
            check(a.getFiles().contains("file-number-899-"), "last filename available for filters");
            check((Integer) found.get(hashA)[1] == 1, "peer count");
            check((Integer) found.get(hashA)[2] >= 1, "seed estimate from BFsd");
            check(sampler.seen.contains("sample_infohashes"), "BEP 51 sampling used");

            // announce_peer: get a token from the engine, then announce a torrent with its peer.
            DatagramSocket client = new DatagramSocket(0, InetAddress.getByName("127.0.0.1")); client.setSoTimeout(3000);
            byte[] cid = new byte[20]; new Random().nextBytes(cid);
            InetSocketAddress enginePort = new InetSocketAddress("127.0.0.1", engine.getPort());
            byte[] q = enc(map("t", "aa", "y", "q", "q", "get_peers", "a", map("id", cid, "info_hash", peerB.hash)));
            client.send(new DatagramPacket(q, q.length, enginePort));
            DatagramPacket rp = new DatagramPacket(new byte[4096], 4096); client.receive(rp);
            Map<?, ?> r = (Map<?, ?>) ((Map<?, ?>) Bencode.INSTANCE.decode(Arrays.copyOf(rp.getData(), rp.getLength()), 4096, 16)).get("r");
            byte[] token = (byte[]) r.get("token");
            check(token != null && token.length == 4, "token issued");
            byte[] ann = enc(map("t", "ab", "y", "q", "q", "announce_peer", "a", map("id", cid, "info_hash", peerB.hash, "port", (long) peerB.port(), "token", token)));
            client.send(new DatagramPacket(ann, ann.length, enginePort)); client.receive(rp);
            byte[] bad = enc(map("t", "ac", "y", "q", "q", "announce_peer", "a", map("id", cid, "info_hash", new byte[20], "port", 1L, "token", "nope".getBytes())));
            client.send(new DatagramPacket(bad, bad.length, enginePort));
            byte[] ping = enc(map("t", "ad", "y", "q", "q", "ping", "a", map("id", cid)));
            client.send(new DatagramPacket(ping, ping.length, enginePort));
            boolean pong = false; boolean badAnswered = false;
            // The engine now knows this client as a node and may query it too, so read until the replies arrive.
            for (int i = 0; i < 40 && !pong; i++) { client.receive(rp); String m = new String(rp.getData(), 0, rp.getLength(), StandardCharsets.ISO_8859_1); if (m.contains("1:t2:ac")) badAnswered = true; if (m.contains("1:t2:ad") && m.contains("1:y1:r")) pong = true; }
            check(pong, "ping answered");
            check(!badAnswered, "announce with a bad token must be ignored");
            deadline = System.currentTimeMillis() + 30_000;
            while (!found.containsKey(hashB) && System.currentTimeMillis() < deadline) Thread.sleep(100);
            check(found.containsKey(hashB), "announced torrent was not fetched from its announced peer");
            check(((Entry) found.get(hashB)[0]).getTitle().equals("Announced Archive"), "announced title");

            Thread.sleep(3000);
            check(!found.containsKey(hashBad), "corrupted metadata must be rejected");
            check(!found.containsKey(hashKnown), "known infohash must be skipped");
            check(engine.getStats().getAlreadyKnown().get() >= 1, "known counter");
            check(engine.getStats().getFailed().get() >= 1, "failure counter");
            check(engine.getStats().getBytesIn().get() > infoA.length, "traffic counted");
            check(engine.getStats().getNodes() >= 2, "routing table filled");
        } finally { engine.stop(); }
        check(!engine.getRunning() && engine.getPort() == -1, "engine stopped");
        engine.start(); check(engine.getRunning(), "engine restarts"); engine.stop();

        // Nearest-node search matches a full sort.
        Random rnd = new Random(7); List<byte[]> ids = new ArrayList<>();
        for (int i = 0; i < 5000; i++) { byte[] id = new byte[20]; rnd.nextBytes(id); ids.add(id); }
        for (int t = 0; t < 20; t++) {
            byte[] target = new byte[20]; rnd.nextBytes(target);
            java.util.Comparator<byte[]> byDistance = (x, y) -> { for (int i = 0; i < 20; i++) { int a1 = (x[i] ^ target[i]) & 255, b1 = (y[i] ^ target[i]) & 255; if (a1 != b1) return a1 - b1; } return 0; };
            List<byte[]> sorted = new ArrayList<>(ids); sorted.sort(byDistance);
            List<byte[]> got = CrawlEngineKt.nearestTo(target, 16, ids, x -> x);
            check(got.size() == 16, "sixteen nearest");
            for (int i = 0; i < 16; i++) check(Arrays.equals(got.get(i), sorted.get(i)), "nearest order " + i);
        }

        // Node-table size: the table is capped at the chosen size, and find_node returns the nearest nodes.
        CrawlEngine big = new CrawlEngine(sink, true, List.of());
        big.setMaxNodes(1_000); check(big.getMaxNodes() == 1_000, "min nodes");
        big.setMaxNodes(10); check(big.getMaxNodes() == 1_000, "nodes clamped to the minimum");
        big.setMaxNodes(999_999); check(big.getMaxNodes() == 100_000, "nodes clamped to the maximum (Pro: 100,000)");
        big.setMaxNodes(1_000);
        big.start();
        try {
            InetSocketAddress bigPort = new InetSocketAddress("127.0.0.1", big.getPort());
            byte[] wanted = null;
            for (int i = 0; i < 1_200; i++) {
                try (DatagramSocket q = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
                    byte[] id = new byte[20]; new Random(i).nextBytes(id); if (i == 700) wanted = id;
                    byte[] ping = enc(map("t", "p" + (i % 9), "y", "q", "q", "ping", "a", map("id", id)));
                    q.send(new DatagramPacket(ping, ping.length, bigPort));
                }
                if (i % 200 == 199) Thread.sleep(1100);
            }
            Thread.sleep(2500);
            check(big.getStats().getNodes() <= 1_000 && big.getStats().getNodes() >= 900, "table trimmed to the chosen size: " + big.getStats().getNodes());
            DatagramSocket c2 = new DatagramSocket(0, InetAddress.getByName("127.0.0.1")); c2.setSoTimeout(3000);
            byte[] fn = enc(map("t", "fn", "y", "q", "q", "find_node", "a", map("id", new byte[20], "target", wanted)));
            c2.send(new DatagramPacket(fn, fn.length, bigPort));
            DatagramPacket rp2 = new DatagramPacket(new byte[4096], 4096); Map<?, ?> r2 = null;
            for (int i = 0; i < 20 && r2 == null; i++) { c2.receive(rp2); Map<?, ?> m = (Map<?, ?>) Bencode.INSTANCE.decode(Arrays.copyOf(rp2.getData(), rp2.getLength()), 4096, 16); if ("fn".equals(new String((byte[]) m.get("t")))) r2 = (Map<?, ?>) m.get("r"); }
            byte[] nn = (byte[]) r2.get("nodes");
            check(nn.length == 8 * 26, "eight nearest nodes returned");
            c2.close();
        } finally { big.stop(); }

        // Public-network mode must refuse private addresses learnt from the network.
        CrawlEngine strict = new CrawlEngine(sink, false, List.of(new kotlin.Pair<>("127.0.0.1", bootstrap.port())));
        strict.start(); Thread.sleep(2500); int strictNodes = strict.getStats().getNodes(); strict.stop();
        check(strictNodes == 0, "private node addresses must not be used on the public network");
        System.out.println("PASS: node table cap and nearest-node search; bencode; BEP 51 sampling; get_peers lookup; 4-piece BEP 9 metadata fetch with SHA-1 verification; BFsd seed estimate; announce_peer token check and hinted fetch; corrupted metadata rejected; known infohash skipped; traffic counters; stop/restart; private addresses refused in public mode.");
    }
}
