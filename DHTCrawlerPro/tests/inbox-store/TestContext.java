// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;
import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.util.*;
public class TestContext extends Context {
    final File root; final Map<String, Prefs> prefs = new HashMap<>();
    TestContext(File root) { this.root = root; new File(root, "files").mkdirs(); new File(root, "databases").mkdirs(); }
    public File getFilesDir() { return new File(root, "files"); }
    public File getDatabasePath(String name) { return new File(new File(root, "databases"), name); }
    public SharedPreferences getSharedPreferences(String name, int mode) { return prefs.computeIfAbsent(name, k -> new Prefs()); }
    static class Prefs implements SharedPreferences {
        final Map<String, Object> m = new HashMap<>();
        public Map<String, ?> getAll() { return m; }
        public String getString(String k, String d) { Object v = m.get(k); return v == null ? d : (String) v; }
        @SuppressWarnings("unchecked") public Set<String> getStringSet(String k, Set<String> d) { Object v = m.get(k); return v == null ? d : (Set<String>) v; }
        public int getInt(String k, int d) { Object v = m.get(k); return v == null ? d : (Integer) v; }
        public long getLong(String k, long d) { Object v = m.get(k); return v == null ? d : (Long) v; }
        public float getFloat(String k, float d) { Object v = m.get(k); return v == null ? d : (Float) v; }
        public boolean getBoolean(String k, boolean d) { Object v = m.get(k); return v == null ? d : (Boolean) v; }
        public boolean contains(String k) { return m.containsKey(k); }
        public Editor edit() {
            Map<String, Object> pending = new HashMap<>(); Set<String> removed = new HashSet<>(); boolean[] clear = {false};
            return new Editor() {
                public Editor putString(String k, String v) { pending.put(k, v); return this; }
                public Editor putStringSet(String k, Set<String> v) { pending.put(k, v); return this; }
                public Editor putInt(String k, int v) { pending.put(k, v); return this; }
                public Editor putLong(String k, long v) { pending.put(k, v); return this; }
                public Editor putFloat(String k, float v) { pending.put(k, v); return this; }
                public Editor putBoolean(String k, boolean v) { pending.put(k, v); return this; }
                public Editor remove(String k) { removed.add(k); return this; }
                public Editor clear() { clear[0] = true; return this; }
                public boolean commit() { if (clear[0]) m.clear(); removed.forEach(m::remove); pending.forEach((k, v) -> { if (v == null) m.remove(k); else m.put(k, v); }); return true; }
                public void apply() { commit(); }
            };
        }
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
    }
}
