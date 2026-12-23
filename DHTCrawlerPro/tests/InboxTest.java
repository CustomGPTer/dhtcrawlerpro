// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.util.*;
import kotlin.Triple;

/**
 * Locked crawling: the sealed holding store. Round trips, padding, tampering, wrong keys, the private
 * key's binding to the catalogue key, strict decoding, and that no plain text reaches a batch file.
 */
public class InboxTest {
    static int checks = 0;
    static void eq(Object got, Object want) { checks++; if (!Objects.equals(got, want)) throw new AssertionError("expected [" + want + "] got [" + got + "]"); }
    static void ok(boolean b, String what) { checks++; if (!b) throw new AssertionError(what); }
    interface Body { void run() throws Exception; }
    static void fails(Body r, String what) { checks++; try { r.run(); } catch (Throwable t) { return; } throw new AssertionError("should have failed: " + what); }
    static boolean contains(byte[] hay, byte[] needle) {
        outer: for (int i = 0; i + needle.length <= hay.length; i++) { for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer; return true; }
        return false;
    }
    static String hash(int n) { return String.format("%040x", n); }
    static Triple<Entry, Integer, Integer> item(int n, String title, String files) {
        return new Triple<>(new Entry(hash(n), title, 1234L + n, files, "Video", 1_766_000_000_000L + n, false, 0L, -1, -1, true, "", false, false, "", false, -1, 0L), 3, 7);
    }

    public static void main(String[] a) throws Exception {
        SecureRandom rnd = new SecureRandom();
        InboxCrypto c = InboxCrypto.INSTANCE;
        KeyPair pair = c.newKeyPair(rnd);
        byte[] pub = pair.getPublic().getEncoded();
        byte[] id = c.keyId(pub);
        eq(id.length, 16);
        eq(((java.security.interfaces.RSAKey) pair.getPublic()).getModulus().bitLength(), 3072);

        // ---- round trip, including long file lists and non-Latin titles
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 20000; i++) many.append("folder/episode ").append(i).append(".mkv\n");
        String files = many.substring(0, many.length() - 1);
        List<Triple<Entry, Integer, Integer>> batch = new ArrayList<>();
        batch.add(item(1, "Секретный заголовок 秘密 タイトル", "a.txt\nb.txt"));
        batch.add(item(2, "SecretMarkerTitle", files));
        batch.add(item(3, "", ""));
        byte[] plain = c.encode(batch);
        byte[] blob = c.seal(pair.getPublic(), id, plain, rnd);
        List<Triple<Entry, Integer, Integer>> back = c.decode(c.open(pair.getPrivate(), id, blob));
        eq(back.size(), 3);
        for (int i = 0; i < 3; i++) {
            Entry x = batch.get(i).getFirst(), y = back.get(i).getFirst();
            eq(y.getHash(), x.getHash()); eq(y.getTitle(), x.getTitle()); eq(y.getFiles(), x.getFiles()); eq(y.getSize(), x.getSize());
            eq(y.getCategory(), x.getCategory()); eq(y.getAdded(), x.getAdded()); eq(y.getTotalFiles(), x.getTotalFiles());
            eq(y.getPrivateTorrent(), false); eq(back.get(i).getSecond(), 3); eq(back.get(i).getThird(), 7);
        }

        // ---- no plain text in the file: titles, file names and hashes are all absent
        ok(!contains(blob, "SecretMarkerTitle".getBytes(StandardCharsets.UTF_8)), "title visible in batch");
        ok(!contains(blob, "episode 19999".getBytes(StandardCharsets.UTF_8)), "file name visible in batch");
        ok(!contains(blob, hash(2).getBytes(StandardCharsets.US_ASCII)), "hash visible in batch");
        ok(!contains(blob, "Секретный".getBytes(StandardCharsets.UTF_8)), "Cyrillic title visible in batch");

        // ---- each batch has fresh keys: the same input never gives the same file
        byte[] again = c.seal(pair.getPublic(), id, plain, rnd);
        ok(!Arrays.equals(blob, again), "two seals of the same batch match");

        // ---- padding: small batches of different sizes give the same file size
        byte[] small1 = c.seal(pair.getPublic(), id, c.encode(List.of(item(9, "a", ""))), rnd);
        byte[] small2 = c.seal(pair.getPublic(), id, c.encode(List.of(item(9, "a much longer title with more words in it", "x\ny\nz"), item(10, "b", ""))), rnd);
        eq(small1.length, small2.length);
        int overhead = 8 + 16 + 2 + 384 + 12 + 16;
        eq((small1.length - overhead) % InboxCrypto.PAD, 0);

        // ---- tampering anywhere is detected
        for (int pos : new int[]{0, 10, 25, 30, 400, 420, blob.length / 2, blob.length - 1}) {
            byte[] t = blob.clone(); t[pos] ^= 1;
            fails(() -> c.decode(c.open(pair.getPrivate(), id, t)), "tampered byte " + pos);
        }
        fails(() -> c.open(pair.getPrivate(), id, Arrays.copyOf(blob, blob.length - 1)), "truncated batch");
        fails(() -> c.open(pair.getPrivate(), id, new byte[10]), "tiny batch");

        // ---- another key cannot open it
        KeyPair other = c.newKeyPair(rnd);
        byte[] otherId = c.keyId(other.getPublic().getEncoded());
        fails(() -> c.open(other.getPrivate(), otherId, blob), "other key id");
        fails(() -> c.open(other.getPrivate(), id, blob), "other private key, same id");
        eq(Arrays.equals(c.keyIdOf(blob), id), true);
        ok(c.keyIdOf(new byte[40]) == null, "non-batch has no key id");

        // ---- private key is bound to the catalogue key and its own public key
        byte[] dek = new byte[32]; rnd.nextBytes(dek);
        byte[] privEncoded = pair.getPrivate().getEncoded();
        byte[] protectedKey = c.protectPrivate(privEncoded.clone(), id, dek, rnd);
        ok(!contains(protectedKey, Arrays.copyOfRange(privEncoded, 40, 72)), "private key visible");
        PrivateKey opened = c.openPrivate(protectedKey, id, dek);
        eq(c.decode(c.open(opened, id, blob)).size(), 3);
        byte[] wrongDek = dek.clone(); wrongDek[0] ^= 1;
        fails(() -> c.openPrivate(protectedKey, id, wrongDek), "wrong catalogue key");
        fails(() -> c.openPrivate(protectedKey, otherId, dek), "private key moved to another public key");
        byte[] tp = protectedKey.clone(); tp[100] ^= 1;
        fails(() -> c.openPrivate(tp, id, dek), "tampered private key");

        // ---- strict decoding
        fails(() -> c.decode(new byte[]{2, 0, 0, 0, 0}), "unknown version");
        fails(() -> c.decode(new byte[]{1, 0x7f, 0, 0, 0}), "huge count");
        byte[] good = c.encode(List.of(item(5, "t", "")));
        byte[] trailing = Arrays.copyOf(good, good.length + 1);
        fails(() -> c.decode(trailing), "trailing bytes");
        fails(() -> c.decode(Arrays.copyOf(good, good.length - 1)), "short record");
        List<Triple<Entry, Integer, Integer>> badHash = List.of(new Triple<>(new Entry("NOTAHASH", "t", 1L, "", "Video", 1L, false, 0L, -1, -1, true, "", false, false, "", false, -1, 0L), 1, 1));
        fails(() -> c.decode(c.encode(badHash)), "bad hash");
        eq(c.decode(c.encode(List.of())).size(), 0);

        // ---- the largest batch the crawler buffers (5,000 entries) round-trips
        List<Triple<Entry, Integer, Integer>> big = new ArrayList<>();
        for (int i = 0; i < InboxCrypto.MAX_ENTRIES; i++) big.add(item(100 + i, "Title " + i, "file " + i + ".bin"));
        byte[] bigBlob = c.seal(pair.getPublic(), id, c.encode(big), rnd);
        eq(c.decode(c.open(pair.getPrivate(), id, bigBlob)).size(), InboxCrypto.MAX_ENTRIES);
        List<Triple<Entry, Integer, Integer>> tooBig = new ArrayList<>(big); tooBig.add(item(1, "x", ""));
        fails(() -> c.encode(tooBig), "more than the batch limit");

        System.out.println("InboxTest: " + checks + " checks passed");
    }
}
