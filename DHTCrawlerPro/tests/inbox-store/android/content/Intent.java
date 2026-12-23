// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package android.content;
import java.util.HashMap;
public class Intent {
    private final HashMap<String, String> extras = new HashMap<>();
    public Intent() {}
    public Intent putExtra(String k, String v) { extras.put(k, v); return this; }
    public String getStringExtra(String k) { return extras.get(k); }
}
