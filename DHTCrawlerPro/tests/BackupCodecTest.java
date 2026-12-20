// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class BackupCodecTest {
    public static void main(String[] args) throws Exception {
        Entry e = new Entry("1234567890123456789012345678901234567890", "Example, \"book\".pdf", 123L, "one.pdf\ntwo.pdf", "Books", 2000L, true, 3000L, 2, 1);
        BackupSnapshot snapshot = new BackupSnapshot(List.of(e), Map.of("compact", "true", "historyEnabled", "false"));
        char[] pass = "a strong test passphrase".toCharArray();
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        BackupCodec.INSTANCE.write(target, pass, snapshot);
        byte[] bytes = target.toByteArray();
        BackupSnapshot restored = BackupCodec.INSTANCE.read(new ByteArrayInputStream(bytes), pass);
        if (!snapshot.equals(restored)) throw new AssertionError("Round trip changed data");
        ByteArrayOutputStream second = new ByteArrayOutputStream();
        BackupCodec.INSTANCE.write(second, pass, snapshot);
        if (Arrays.equals(bytes,second.toByteArray())) throw new AssertionError("Nonce/salt reused");
        reject(bytes, "different passphrase".toCharArray());
        byte[] changed = bytes.clone(); changed[changed.length-1] ^= 1;
        reject(changed, pass);
        reject(Arrays.copyOf(bytes, bytes.length-1), pass);
        if (!"\"'=1+1\"".equals(ExportCodec.INSTANCE.csvCell("=1+1"))) throw new AssertionError("CSV formula protection");
        if (!"\"He said \"\"yes\"\"\"".equals(ExportCodec.INSTANCE.csvCell("He said \"yes\""))) throw new AssertionError("CSV quotation");
        System.out.println("PASS: encrypted catalogue/settings round trip, fresh encryption randomness, wrong password/tamper/truncation rejected, CSV formula and quotation handling.");
    }
    private static void reject(byte[] bytes,char[] pass) throws Exception {
        try { BackupCodec.INSTANCE.read(new ByteArrayInputStream(bytes),pass); }
        catch (IllegalArgumentException | IllegalStateException expected) { return; }
        throw new AssertionError("Invalid archive accepted");
    }
}
