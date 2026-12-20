// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** Builds the two viewer pages the way Exporter does (data page from a catalogue, and the backup viewer) for browser tests. */
public class ViewerHarness {
    public static void main(String[] a) throws Exception {
        String page = new String(Files.readAllBytes(Paths.get("app/src/main/assets/viewer.html")), "UTF-8");
        String meta = "{\"title\":" + Exporter.INSTANCE.js("Whole catalogue") + ",\"mode\":\"data\",\"app\":\"DHT Crawler 1.0.8\",\"exported\":" + System.currentTimeMillis() + ",\"trackers\":[\"udp://tracker.opentrackr.org:1337/announce\"]}";
        StringBuilder data = new StringBuilder("[");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + a[0]); ResultSet r = c.createStatement().executeQuery("SELECT hash,title,size,files,category,added,favourite,checked,peers,seeds,source,IFNULL(title_en,'') FROM entries")) {
            boolean first = true;
            while (r.next()) { if (!first) data.append(','); first = false; String title = r.getString(2);
                data.append('[').append(Exporter.INSTANCE.js(CleanTitle.INSTANCE.clean(title))).append(',').append(Exporter.INSTANCE.js(title)).append(',').append(Exporter.INSTANCE.js(r.getString(1))).append(',').append(r.getLong(3)).append(',')
                    .append(Exporter.INSTANCE.js(TorrentImport.INSTANCE.category(title + " " + r.getString(4).replace('\n', ' ')))).append(',').append(Exporter.INSTANCE.js(r.getString(4).length() > 2000 ? r.getString(4).substring(0, 2000) : r.getString(4))).append(',')
                    .append(r.getInt(10)).append(',').append(r.getInt(9)).append(',').append(r.getLong(6)).append(',').append(r.getLong(8)).append(',').append(r.getInt(7) != 0).append(',').append(r.getInt(11) == 1).append(',').append(Exporter.INSTANCE.js(r.getString(12))).append(']'); }
        }
        data.append("]");
        Files.write(Paths.get(a[1], "data.html"), page.replace("__META__", meta).replace("__DATA__", data.toString()).getBytes("UTF-8"));
        String code = new String(Files.readAllBytes(Paths.get("app/src/main/assets/sqljs/sql-wasm.js")), "UTF-8");
        String wasm = Base64.getEncoder().encodeToString(Files.readAllBytes(Paths.get("app/src/main/assets/sqljs/sql-wasm.wasm")));
        String dbmeta = "{\"title\":\"DHT Crawler backup\",\"mode\":\"db\",\"app\":\"DHT Crawler 1.0.8\",\"exported\":1,\"trackers\":[]}";
        Files.write(Paths.get(a[1], "viewer.html"), page.replace("__META__", dbmeta).replace("/*__SQLJS__*/", code.replace("</", "<\\/") + "\nwindow.SQLJS_WASM=\"" + wasm + "\";").replace("__DATA__", "[]").getBytes("UTF-8"));
        System.out.println("pages written");
    }
}
