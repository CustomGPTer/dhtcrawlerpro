// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class AvailabilityCheckTest {
    public static void main(String[] args) throws Exception {
        byte[] txn = "abcd".getBytes(StandardCharsets.US_ASCII);
        byte[] response = "d1:rd2:id20:abcdefghijklmnopqrst6:valuesl6:abcdefee1:t4:abcd1:y1:re".getBytes(StandardCharsets.US_ASCII);
        if (AvailabilityCheck.INSTANCE.parseResponse(response, txn) == null) throw new AssertionError("Valid response rejected");
        if (AvailabilityCheck.INSTANCE.parseResponse(response, new byte[]{1,2,3,4}) != null) throw new AssertionError("Wrong transaction accepted");
        if (AvailabilityCheck.INSTANCE.parseResponse(Arrays.copyOf(response, response.length - 1), txn) != null) throw new AssertionError("Truncated response accepted");
        if (AvailabilityCheck.INSTANCE.estimateSeeds(new byte[256]) != 0) throw new AssertionError("Empty estimate");
        byte[] one = new byte[256]; one[0] = 3;
        if (AvailabilityCheck.INSTANCE.estimateSeeds(one) != 1) throw new AssertionError("Single seed estimate");
        byte[] full = new byte[256]; Arrays.fill(full, (byte)255);
        if (AvailabilityCheck.INSTANCE.estimateSeeds(full) != -1) throw new AssertionError("Saturated estimate");
        for (String address : new String[]{"127.0.0.1", "10.1.1.1", "172.16.1.1", "192.168.1.1", "100.64.1.1", "192.0.2.1", "224.0.0.1"}) {
            if (AvailabilityCheck.INSTANCE.publicV4(InetAddress.getByName(address))) throw new AssertionError("Non-public address accepted: " + address);
        }
        System.out.println("PASS: matching response; transaction mismatch and truncation rejected; empty, one-seed and saturated estimates; non-public address rejection.");
    }
}
