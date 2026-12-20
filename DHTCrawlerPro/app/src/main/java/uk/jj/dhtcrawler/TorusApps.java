// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Links to TorusApps.com and the signed update check. */
public final class TorusApps {
    public static final String SLUG = "dhtcrawlerpro";
    public static final String HOME = "https://torusapps.com/";
    public static final String PAGE = HOME + SLUG + "/";
    public static final String PRIVACY = HOME + "privacy/";
    public static final String EMAIL = "hello@torusapps.com";
    public static final String DEVELOPER = "Developed by Jonathan Jackson";

    private static final String CATALOGUE = HOME + "catalogue.json";
    private static final String PUBLIC_KEY = "w0UBOBm/Y9AEHf0UmYVuuedWubQzc2T6RRHzhpZuSYM=";
    private static final String PREFS = "torusapps_update";
    private static final long DAY = 24L * 60 * 60 * 1000;

    private TorusApps() {}

    /** Called with the newer version name, or null when this copy is up to date or the check could not run. */
    public interface Callback { void onResult(String newerVersion); }

    public static void open(Context c, String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(c, url, Toast.LENGTH_LONG).show();
        }
    }

    public static void openMoreApps(Context c) { open(c, HOME); }
    public static void openUpdate(Context c) { open(c, PAGE); }
    public static void openWebsite(Context c) { open(c, PAGE); }
    public static void openPrivacy(Context c) { open(c, PRIVACY); }

    public static void openEmail(Context c) {
        try {
            Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + EMAIL));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(c, EMAIL, Toast.LENGTH_LONG).show();
        }
    }

    @SuppressWarnings("deprecation")
    public static long installedVersionCode(Context c) {
        try {
            PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    public static String installedVersionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /** Newer version found by the last check, or null. No network. */
    public static String knownUpdate(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long code = p.getLong("code", 0);
        return code > installedVersionCode(c) ? p.getString("name", null) : null;
    }

    /** Checks the signed catalogue on TorusApps.com at most once a day (or now, when force is true). Nothing is downloaded but the catalogue. */
    public static void checkForUpdate(Context context, boolean force, Callback cb) {
        final Context c = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        final SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!force && System.currentTimeMillis() - p.getLong("checked", 0) < DAY) {
            if (cb != null) { final String k = knownUpdate(c); main.post(() -> cb.onResult(k)); }
            return;
        }
        new Thread(() -> {
            String result = null;
            try {
                byte[] body = fetch(CATALOGUE);
                byte[] sig = Base64.decode(new String(fetch(CATALOGUE + ".sig"), StandardCharsets.US_ASCII).trim(), Base64.DEFAULT);
                if (Ed25519Verify.verify(Base64.decode(PUBLIC_KEY, Base64.DEFAULT), body, sig)) {
                    JSONArray apps = new JSONObject(new String(body, StandardCharsets.UTF_8)).getJSONArray("apps");
                    String me = c.getPackageName();
                    for (int i = 0; i < apps.length(); i++) {
                        JSONObject a = apps.getJSONObject(i);
                        if (SLUG.equals(a.optString("id")) || me.equals(a.optString("package"))) {
                            long code = a.optLong("version_code", 0);
                            p.edit().putLong("checked", System.currentTimeMillis()).putLong("code", code)
                                .putString("name", a.optString("version")).apply();
                            if (code > installedVersionCode(c)) result = a.optString("version");
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
                // No connection or a bad file: say nothing, try again next time.
            }
            final String r = result;
            if (cb != null) main.post(() -> cb.onResult(r));
        }, "torus-update").start();
    }

    private static byte[] fetch(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(15000);
        h.setRequestProperty("Cache-Control", "no-cache");
        try (InputStream in = h.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 8_000_000) throw new IllegalStateException("too big");
            }
            return out.toByteArray();
        } finally {
            h.disconnect();
        }
    }
}
