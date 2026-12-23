package uk.jj.dhtcrawler;

import android.content.Intent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import kotlin.Triple;

/** Holding store on disk with the real key code: lock, write while locked, unlock, merge, damage, clear and erase. */
public class InboxStoreTest {
    static int checks = 0;
    static void eq(Object got, Object want) { checks++; if (!Objects.equals(got, want)) throw new AssertionError("expected [" + want + "] got [" + got + "]"); }
    static void ok(boolean b, String what) { checks++; if (!b) throw new AssertionError(what); }
    interface Body { void run() throws Exception; }
    static void fails(Body r, String what) { checks++; try { r.run(); } catch (Throwable t) { return; } throw new AssertionError("should have failed: " + what); }
    static boolean contains(byte[] hay, byte[] needle) {
        outer: for (int i = 0; i + needle.length <= hay.length; i++) { for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer; return true; }
        return false;
    }
    static Triple<Entry, Integer, Integer> item(int n, String title) {
        return new Triple<>(new Entry(String.format("%040x", n), title, 10L, "inner/" + title + ".bin", "Other", 1_766_000_000_000L, false, 0L, -1, -1, true, "", false, false, "", false, -1, 0L), 1, 2);
    }
    /** Every byte under the app's storage, to look for leaked plain text. */
    static List<byte[]> everything(File root) throws Exception {
        List<byte[]> all = new ArrayList<>();
        try (var s = Files.walk(root.toPath())) { for (Path p : (Iterable<Path>) s::iterator) if (Files.isRegularFile(p)) all.add(Files.readAllBytes(p)); }
        return all;
    }
    static void noLeak(File root, String... markers) throws Exception {
        for (byte[] b : everything(root)) for (String m : markers) ok(!contains(b, m.getBytes(StandardCharsets.UTF_8)), "plain text on storage: " + m);
    }

    static class TestSeal implements DeviceSeal {
        final byte[] k = new byte[32]; final SecureRandom r = new SecureRandom();
        TestSeal() { r.nextBytes(k); }
        public byte[] seal(byte[] d) { try { byte[] iv = new byte[12]; r.nextBytes(iv); Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k, "AES"), new GCMParameterSpec(128, iv)); byte[] o = c.doFinal(d); byte[] out = new byte[12 + o.length]; System.arraycopy(iv, 0, out, 0, 12); System.arraycopy(o, 0, out, 12, o.length); return out; } catch (Exception e) { throw new RuntimeException(e); } }
        public byte[] open(byte[] s) { try { Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k, "AES"), new GCMParameterSpec(128, Arrays.copyOf(s, 12))); return c.doFinal(s, 12, s.length - 12); } catch (Exception e) { throw new RuntimeException(e); } }
        public void forget() {}
    }

    public static void main(String[] a) throws Exception {
        File root = Files.createTempDirectory("inbox").toFile();
        TestContext ctx = new TestContext(root);
        CatalogueKey key = CatalogueKey.INSTANCE;
        CrawlInbox inbox = CrawlInbox.INSTANCE;
        TestSeal seal = new TestSeal();
        key.setSeal(seal);
        key.setGuardFactory(c -> new CatalogueGuard(new File(ctx.getFilesDir(), "catalogue-guard"), () -> 0L, () -> 1L));
        key.setKdfChoices(List.of(new Argon2.Params(8192, 1, 1)));

        // A new catalogue: phone-only key, then switch the stored key to password mode (as Settings does).
        byte[] dek = key.ensure(ctx);
        char[] pw = "correct horse battery".toCharArray();
        byte[] portable = KeyWrap.INSTANCE.wrap(dek, pw.clone(), key.getKdfChoices(), new SecureRandom());
        byte[] head = "DHTPKEY1".getBytes(StandardCharsets.US_ASCII);
        byte[] sealed = seal.seal(portable);
        byte[] file = new byte[head.length + 1 + sealed.length];
        System.arraycopy(head, 0, file, 0, head.length); file[head.length] = 1; System.arraycopy(sealed, 0, file, head.length + 1, sealed.length);
        Files.write(new File(ctx.getFilesDir(), "catalogue.key").toPath(), file);
        ok(key.passwordOn(ctx), "password mode");

        // No keys yet: the crawler cannot hold anything and falls back to waiting.
        ok(!inbox.ready(ctx), "not ready before keys");
        ok(!inbox.write(ctx, List.of(item(1, "early"))), "write refused without keys");

        // Keys are made while unlocked. The private key is not stored in plain form.
        inbox.ensureKeys(ctx);
        ok(inbox.ready(ctx), "ready after keys");
        File pub = new File(ctx.getFilesDir(), "crawl-inbox.pub"), priv = new File(ctx.getFilesDir(), "crawl-inbox.priv");
        ok(pub.isFile() && priv.isFile(), "key files");
        byte[] pubBefore = Files.readAllBytes(pub.toPath());
        inbox.ensureKeys(ctx); // idempotent
        ok(Arrays.equals(Files.readAllBytes(pub.toPath()), pubBefore), "existing keys kept");

        // Lock: the catalogue key leaves memory.
        key.lock(ctx, false);
        ok(!key.isOpen(), "session closed on lock");
        fails(() -> key.keyForWrapping(), "catalogue key while locked");
        ok(inbox.ready(ctx), "still ready while locked");

        // Crawl while locked: batches are written and cannot be read back.
        ok(inbox.write(ctx, List.of(item(1, "LockedFindAlpha"), item(2, "LockedFindBeta"))), "write while locked");
        ok(inbox.write(ctx, List.of(item(3, "LockedFindGamma"))), "second write while locked");
        eq(inbox.pending(ctx), 2);
        fails(() -> inbox.drain(ctx, 100, b -> b.size()), "merge while locked");
        eq(inbox.pending(ctx), 2);
        noLeak(root, "LockedFindAlpha", "LockedFindBeta", "LockedFindGamma", String.format("%040x", 1), "inner/LockedFind");

        // Unlock with the password, then merge in order.
        String req = key.beginUnlock();
        Intent ticket = key.unlock(ctx, pw.clone(), req);
        ok(key.consumeUnlock(ticket), "unlock accepted");
        List<String> merged = new ArrayList<>();
        CrawlInbox.Result r = inbox.drain(ctx, 100, b -> { for (var t : b) merged.add(t.getFirst().getTitle()); return b.size(); });
        eq(merged, List.of("LockedFindAlpha", "LockedFindBeta", "LockedFindGamma"));
        eq(r.getAdded(), 3); eq(r.getFiles(), 2); eq(r.getDamaged(), 0);
        eq(inbox.pending(ctx), 0);

        // A failed save keeps the batch for a retry.
        ok(inbox.write(ctx, List.of(item(4, "RetryMe"))), "write");
        fails(() -> inbox.drain(ctx, 100, b -> { throw new IllegalStateException("disk full"); }), "save failure surfaces");
        eq(inbox.pending(ctx), 1);
        eq(inbox.drain(ctx, 100, b -> b.size()).getAdded(), 1);

        // Altered batches are rejected and removed; good ones still merge.
        ok(inbox.write(ctx, List.of(item(5, "Tampered"))), "write");
        ok(inbox.write(ctx, List.of(item(6, "Intact"))), "write");
        File[] boxes = inbox.dir(ctx).listFiles((d, n) -> n.endsWith(".box")); Arrays.sort(boxes);
        byte[] t = Files.readAllBytes(boxes[0].toPath()); t[t.length - 5] ^= 1; Files.write(boxes[0].toPath(), t);
        List<String> got = new ArrayList<>();
        r = inbox.drain(ctx, 100, b -> { for (var x : b) got.add(x.getFirst().getTitle()); return b.size(); });
        eq(got, List.of("Intact")); eq(r.getDamaged(), 1); eq(inbox.pending(ctx), 0);

        // A planted file that is not a batch is removed without being trusted.
        Files.write(new File(inbox.dir(ctx), "0000000000000-planted.box").toPath(), "{\"title\":\"evil\"}".getBytes());
        r = inbox.drain(ctx, 100, b -> { throw new AssertionError("planted data reached the catalogue"); });
        eq(r.getDamaged(), 1);

        // Batches sealed to a key that has been replaced can never be read: they are removed.
        ok(inbox.write(ctx, List.of(item(7, "OldKey"))), "write");
        Files.delete(priv.toPath());
        CrawlInbox.class.getDeclaredField("pub").setAccessible(true);
        inbox.ensureKeys(ctx); // makes a new pair
        ok(!Arrays.equals(Files.readAllBytes(pub.toPath()), pubBefore), "new key pair");
        r = inbox.drain(ctx, 100, b -> { throw new AssertionError("old batch opened"); });
        eq(r.getDamaged(), 1);

        // Clear removes waiting batches but keeps the keys; erase removes both.
        ok(inbox.write(ctx, List.of(item(8, "ClearMe"))), "write");
        ok(inbox.discard(ctx), "discard");
        eq(inbox.pending(ctx), 0); ok(inbox.ready(ctx), "keys kept after clear");
        ok(inbox.write(ctx, List.of(item(9, "EraseMe"))), "write");
        ok(inbox.erase(ctx), "erase");
        ok(!pub.exists() && !priv.exists() && !inbox.dir(ctx).exists(), "nothing left after erase");
        ok(!inbox.ready(ctx), "not ready after erase");

        // Switched off in Settings: not ready, even with keys.
        inbox.ensureKeys(ctx);
        ok(inbox.ready(ctx), "ready again");
        ctx.getSharedPreferences("settings", 0).edit().putBoolean("crawlWhileLocked", false).commit();
        ok(!inbox.ready(ctx), "off in settings");
        ctx.getSharedPreferences("settings", 0).edit().putBoolean("crawlWhileLocked", true).commit();

        // The store stops at its file limit.
        int n = 0;
        while (inbox.write(ctx, List.of(item(10_000 + n, "f")))) n++;
        eq(n, CrawlInbox.MAX_FILES);
        ok(inbox.full(ctx), "full at limit");
        ok(inbox.discard(ctx), "discard after full");
        ok(!inbox.full(ctx), "empty again");

        System.out.println("InboxStoreTest: " + checks + " checks passed");
    }
}
