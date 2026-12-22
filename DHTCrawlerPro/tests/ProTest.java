// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

import java.io.File;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.sql.*;
import java.util.*;

/**
 * Pro checks: Argon2id (RFC 9106 vector), the catalogue key's password wrapping, the wrong-password
 * limits, Ultra speed, and the 500,000-entry clear-out order run against real SQLite.
 */
public class ProTest {
    static int checks = 0;
    static void eq(Object got, Object want) { checks++; if (!Objects.equals(got, want)) throw new AssertionError("expected [" + want + "] got [" + got + "]"); }
    static void ok(boolean b, String what) { checks++; if (!b) throw new AssertionError(what); }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }
    static byte[] fill(int n, int v) { byte[] b = new byte[n]; Arrays.fill(b, (byte) v); return b; }
    static boolean fails(Runnable r) { try { r.run(); return false; } catch (Throwable t) { return true; } }

    public static void main(String[] a) throws Exception {
        // ---- Argon2id, RFC 9106 section 5.3 test vector
        byte[] tag = Argon2.INSTANCE.hash(fill(32, 1), fill(16, 2), new Argon2.Params(32, 3, 4), 32, fill(8, 3), fill(12, 4));
        eq(hex(tag), "0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659");

        // ---- password wrapping: round trip, wrong password, tampering, both strength settings
        SecureRandom rnd = new SecureRandom();
        byte[] key = new byte[32]; rnd.nextBytes(key);
        List<Argon2.Params> light = List.of(new Argon2.Params(8192, 1, 1));
        byte[] blob = KeyWrap.INSTANCE.wrap(key, "correct horse battery".toCharArray(), light, rnd);
        eq(blob.length, KeyWrap.HEADER + 12 + 48);
        ok(Arrays.equals(KeyWrap.INSTANCE.unwrap(blob, "correct horse battery".toCharArray()), key), "right password opens the key");
        ok(fails(() -> KeyWrap.INSTANCE.unwrap(blob, "correct horse batterY".toCharArray())), "wrong password refused");
        ok(fails(() -> KeyWrap.INSTANCE.unwrap(blob, "".toCharArray())), "empty password refused");
        for (int i : new int[]{0, 17, KeyWrap.HEADER, KeyWrap.HEADER + 20, blob.length - 1}) {
            byte[] bad = blob.clone(); bad[i] ^= 1;
            ok(fails(() -> KeyWrap.INSTANCE.unwrap(bad, "correct horse battery".toCharArray())), "tampered byte " + i + " refused");
        }
        byte[] blob2 = KeyWrap.INSTANCE.wrap(key, "correct horse battery".toCharArray(), light, rnd);
        ok(!Arrays.equals(blob, blob2), "fresh salt and IV each time");
        byte[] weak = blob.clone(); weak[16] = 0; weak[17] = 0; weak[18] = 0; weak[19] = 1; // memory 1 KB
        ok(fails(() -> KeyWrap.INSTANCE.unwrap(weak, "correct horse battery".toCharArray())), "weakened settings refused");
        // the real settings used on phones (64 MB, 3 passes) round-trip too
        long t0 = System.nanoTime();
        byte[] real = KeyWrap.INSTANCE.wrap(key, "a long passphrase".toCharArray(), List.of(new Argon2.Params(65536, 3, 1)), rnd);
        ok(Arrays.equals(KeyWrap.INSTANCE.unwrap(real, "a long passphrase".toCharArray()), key), "64 MB / 3 passes round trip");
        System.out.printf(Locale.UK, "Argon2id 64 MB x3: wrap+unwrap %.1f s on this machine%n", (System.nanoTime() - t0) / 1e9);
        eq(CatalogueKey.INSTANCE.getKdfChoices().get(0).getMemoryKb(), 65536);
        eq(CatalogueKey.INSTANCE.getKdfChoices().get(0).getIterations(), 3);

        // ---- wrong-password limits (same table as the vault), monotonic clock, boot counter
        File dir = Files.createTempDirectory("dhtpro").toFile();
        long[] clock = {1_000_000}; long[] boot = {5};
        CatalogueGuard g = new CatalogueGuard(new File(dir, "guard"), () -> clock[0], () -> boot[0]);
        eq(g.remaining(), 0L);
        for (int i = 1; i <= 3; i++) { ok(!g.failed(), "no erase while off"); eq(g.remaining(), 0L); }
        g.failed(); eq(g.remaining(), 30_000L);
        clock[0] += 10_000; eq(g.remaining(), 20_000L);
        ok(fails(g::check), "locked out during wait");
        boot[0] = 6; eq(g.remaining(), 30_000L); // a restart starts the wait again in full
        clock[0] += 30_000; eq(g.remaining(), 0L);
        g.failed(); eq(g.remaining(), 60_000L);
        eq(CatalogueGuard.Companion.waitFor(6), 300_000L); eq(CatalogueGuard.Companion.waitFor(9), 3_600_000L); eq(CatalogueGuard.Companion.waitFor(12), 10_800_000L);
        g.succeeded(); eq(g.getFailures(), 0); eq(g.remaining(), 0L);
        ok(!g.getEraseEnabled(), "erase off by default");
        g.setErase(true); ok(g.getEraseEnabled(), "erase can be turned on");
        boolean erase = false; for (int i = 1; i <= 10; i++) { erase = g.failed(); if (i < 10) ok(!erase, "no erase before 10"); }
        ok(erase, "erase on the 10th wrong password");
        g.resetAfterErase(); eq(g.getFailures(), 0); ok(g.getEraseEnabled(), "setting kept after erase");
        Files.writeString(new File(dir, "guard").toPath(), "garbage");
        ok(g.remaining() > 0, "a damaged record never relaxes the limits");
        eq(CatalogueGuard.Companion.describe(90_000), "2 minutes");

        // ---- Ultra speed and storage defaults
        eq(CrawlEngine.Companion.getULTRA().getQueriesPerSecond(), 600);
        eq(CrawlEngine.Companion.getULTRA().getFetchers(), 96);
        eq(CrawlEngine.MAX_NODES, 100_000);
        CrawlEngine e = new CrawlEngine(new CrawlEngine.Sink() { public boolean known(String h) { return false; } public void found(Entry en, int p, int s) { } }, false, List.of());
        e.setMaxNodes(250_000); eq(e.getMaxNodes(), 100_000);

        // ---- clear-out order on real SQLite: confirmed zero reports first, oldest first; never favourites or imports
        try (Connection c = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            Statement st = c.createStatement();
            st.execute("CREATE TABLE entries (hash TEXT PRIMARY KEY, title TEXT NOT NULL, size INTEGER NOT NULL, files TEXT NOT NULL, category TEXT NOT NULL, added INTEGER NOT NULL, favourite INTEGER NOT NULL DEFAULT 0, checked INTEGER NOT NULL DEFAULT 0, peers INTEGER NOT NULL DEFAULT -1, seeds INTEGER NOT NULL DEFAULT -1, source INTEGER NOT NULL DEFAULT 0)");
            st.execute("CREATE INDEX entries_source ON entries(source, added)");
            st.execute("CREATE INDEX IF NOT EXISTS entries_evict ON entries(source, favourite, (CASE WHEN seeds=0 AND peers=0 THEN 0 WHEN seeds<=0 AND peers<=0 THEN 1 ELSE 2 END), added)");
            PreparedStatement ins = c.prepareStatement("INSERT INTO entries(hash,title,size,files,category,added,favourite,seeds,source) VALUES (?,?,0,'','Other',?,?,?,?)");
            Object[][] rows = { // hash, added, favourite, seeds, source
                {"alive-old", 1, 0, 40, 1}, {"dead-new", 9, 0, 0, 1}, {"unknown-mid", 5, 0, -1, 1}, {"dead-old", 2, 0, 0, 1},
                {"fav-dead-oldest", 0, 1, 0, 1}, {"import-dead", 0, 0, 0, 0}, {"alive-new", 8, 0, 3, 1} };
            for (Object[] r : rows) { ins.setString(1, (String) r[0]); ins.setString(2, (String) r[0]); ins.setLong(3, ((Integer) r[1]).longValue()); ins.setInt(4, (Integer) r[2]); ins.setInt(5, (Integer) r[3]); ins.setInt(6, (Integer) r[4]); ins.execute(); }
            st.execute("UPDATE entries SET peers=0 WHERE seeds=0");
            String order = "SELECT hash FROM entries WHERE source=1 AND favourite=0 ORDER BY (CASE WHEN seeds=0 AND peers=0 THEN 0 WHEN seeds<=0 AND peers<=0 THEN 1 ELSE 2 END), added LIMIT ? OFFSET ?";
            PreparedStatement q = c.prepareStatement(order); q.setInt(1, 10); q.setInt(2, 0);
            List<String> got = new ArrayList<>(); try (ResultSet rs = q.executeQuery()) { while (rs.next()) got.add(rs.getString(1)); }
            eq(got, List.of("dead-old", "dead-new", "unknown-mid", "alive-old", "alive-new"));
            // the order comes straight from the index, so it stays fast at 500,000 entries
            StringBuilder plan = new StringBuilder();
            try (ResultSet rs = st.executeQuery("EXPLAIN QUERY PLAN " + order.replace("?", "10"))) { while (rs.next()) plan.append(rs.getString(4)).append('\n'); }
            ok(plan.toString().contains("entries_evict") && !plan.toString().contains("TEMP B-TREE"), "clear-out uses its index without sorting: " + plan);
            // 500,000 crawled rows: picking the next 100 to remove stays quick
            st.execute("BEGIN");
            PreparedStatement many = c.prepareStatement("INSERT INTO entries(hash,title,size,files,category,added,seeds,source) VALUES (?,?,0,'','Other',?,?,1)");
            Random r = new Random(3);
            for (int i = 0; i < 500_000; i++) { many.setString(1, "h" + i); many.setString(2, "t" + i); many.setLong(3, 100 + r.nextInt(1_000_000)); many.setInt(4, r.nextInt(4) == 0 ? 0 : 1 + r.nextInt(50)); many.addBatch(); if (i % 10_000 == 0) many.executeBatch(); }
            many.executeBatch(); st.execute("COMMIT");
            long t1 = System.nanoTime(); q.setInt(1, 150); q.setInt(2, 0); int n = 0; try (ResultSet rs = q.executeQuery()) { while (rs.next()) n++; }
            double ms = (System.nanoTime() - t1) / 1e6; eq(n, 150);
            ok(ms < 50, "picking entries to remove at 500,000 took " + ms + " ms");
            System.out.printf(Locale.UK, "Clear-out pick at 500,000 entries: %.2f ms%n", ms);
        }
        System.out.println("ProTest: " + checks + " checks passed");
    }
}
