// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

import java.sql.*;
import java.util.*;

/** Clean titles, version groups, query parsing and the search SQL, run against real SQLite (FTS4). */
public class SearchTest {
    static int checks = 0;
    static void eq(Object got, Object want) { checks++; if (!Objects.equals(got, want)) throw new AssertionError("expected [" + want + "] got [" + got + "]"); }
    static void ok(boolean b, String what) { checks++; if (!b) throw new AssertionError(what); }
    static String clean(String s) { return CleanTitle.INSTANCE.clean(s); }

    static SearchFilter f(String q) { return filter(q, Set.of(), -1, -1, 0, Set.of(), true, "Best match"); }
    static SearchFilter filter(String q, Set<String> types, long min, long max, int seeds, Set<String> quality, boolean hideJunk, String sort) {
        return new SearchFilter(q, types, min, max, seeds, false, 0L, quality, false, false, hideJunk, sort, false);
    }

    public static void main(String[] a) throws Exception {
        // ---- clean titles (display only)
        eq(clean("www.UIndex.org    -    Star Trek Strange New Worlds S03E05 Through the Lense of Time 2160p ATV WEB-DL DDP5 1 DV HDR H 265-Kitsune"),
           "Star Trek Strange New Worlds S03E05 Through the Lense of Time 2160p ATV WEB-DL DDP5.1 DV HDR H.265-Kitsune");
        eq(clean("Between.Steps.S01E01.1080p.WEB.h264-EDITH[EZTVx.to].mkv"), "Between Steps S01E01 1080p WEB h264-EDITH");
        eq(clean("Movie.Name.2006.1080p.BluRay.x264.DTS-HD.MA.5.1-GROUP"), "Movie Name 2006 1080p BluRay x264 DTS-HD MA 5.1-GROUP");
        eq(clean("S.W.A.T.2017.S08E01.720p.HDTV.x264"), "S.W.A.T. 2017 S08E01 720p HDTV x264");
        eq(clean("Marvels.Agents.of.S.H.I.E.L.D.S01E01.1080p"), "Marvels Agents of S.H.I.E.L.D. S01E01 1080p");
        eq(clean("Mr.Robot.S01E01.1080p"), "Mr. Robot S01E01 1080p");
        eq(clean("Ubuntu-24.04.1-desktop-amd64.iso"), "Ubuntu-24.04.1-desktop-amd64");
        eq(clean("Some_name__here"), "Some name here");
        eq(clean("This.Is.Us.S01E01.720p"), "This Is Us S01E01 720p");
        eq(clean("Cars.2006.1080p"), "Cars 2006 1080p");
        eq(clean("[ www.Torrenting.com ] - Movie.2020.1080p.WEB"), "Movie 2020 1080p WEB");
        eq(clean("Torrent911.com - Le Film 2020"), "Le Film 2020");
        eq(clean("Show.S01E01.DDP5.1.H.265-GRP"), "Show S01E01 DDP5.1 H.265-GRP");
        eq(clean("App v1.2.3 (x64)"), "App v1.2.3 (x64)");
        eq(clean("Album (2001) [FLAC]"), "Album (2001) [FLAC]");
        eq(clean("Ocean's Eleven - Extended"), "Ocean's Eleven - Extended");
        eq(clean("www.site.org"), "www.site.org");
        eq(clean("ab"), "ab");
        eq(clean("Гарри.Поттер.и.философский.камень.2001.BDRip.1080p.mkv"), "Гарри Поттер и философский камень 2001 BDRip 1080p");
        eq(clean("千と千尋の神隠し 2001 BD 1080p"), "千と千尋の神隠し 2001 BD 1080p");
        eq(clean("Film - www.YTS.mx"), "Film");
        eq(clean("Band - Song.mp3"), "Band - Song");

        // ---- version groups
        String k1 = GroupKey.INSTANCE.of("www.UIndex.org    -    Star Trek Strange New Worlds S03E05 Through the Lense of Time 2160p ATV WEB-DL", "Video", "aa");
        String k2 = GroupKey.INSTANCE.of("Star.Trek.Strange.New.Worlds.S03E05.1080p.WEB.H264-SuccessfulCrab[EZTVx.to].mkv", "Video", "bb");
        eq(k1, "Video|star trek strange new worlds s03e05"); eq(k2, k1);
        ok(!GroupKey.INSTANCE.of("Star.Trek.Strange.New.Worlds.S03E06.1080p.WEB", "Video", "cc").equals(k1), "different episode, different group");
        eq(GroupKey.INSTANCE.of("Blade.Runner.2049.2017.1080p", "Video", "x"), GroupKey.INSTANCE.of("Blade Runner 2049 (2017) 2160p UHD", "Video", "y"));
        eq(GroupKey.INSTANCE.of("random_file.zip", "Archive", "hh"), "#hh");
        ok(!GroupKey.INSTANCE.of("Movie 2020 1080p", "Video", "a").equals(GroupKey.INSTANCE.of("Movie 2020 1080p", "Other", "b")), "category is part of the group");

        // ---- query parsing and highlights
        List<Term> t = QueryText.INSTANCE.parse("test \"exact phrase\" -cam h.265 star* 千と千尋 -");
        eq(t.size(), 6);
        eq(t.get(0).getFts(), "\"test\""); eq(t.get(1).getFts(), "\"exact phrase\""); ok(t.get(2).getNegative(), "negative");
        eq(t.get(3).getFts(), "\"h 265\""); eq(t.get(4).getFts(), "\"star*\""); ok(t.get(5).getCjk(), "cjk");
        List<kotlin.ranges.IntRange> h = QueryText.INSTANCE.highlights("The Test, Testament and Contest test", QueryText.INSTANCE.parse("test"));
        eq(h.size(), 4); // Pro 1.0.3: part-word matches (Testament, Contest) are highlighted too, overlaps merged
        eq(QueryText.INSTANCE.highlights("Rambo2 and (Rambo)", QueryText.INSTANCE.parse("rambo")).size(), 2);
        eq(QueryText.INSTANCE.highlights("The Test, Testament", QueryText.INSTANCE.parse("\"test\"")).size(), 1);

        // ---- category additions
        eq(TorrentImport.INSTANCE.category("Some.Game-FitGirl.Repack setup.exe"), "Games");
        eq(TorrentImport.INSTANCE.category("Backup set part1.rar part2.rar"), "Archive");
        eq(TorrentImport.INSTANCE.category("Show S01E01 REPACK 1080p show.mkv"), "Video");

        sql();
        System.out.println("PASS: " + checks + " checks — clean titles, version groups, query parsing, categories, whole-word index (upgrade back-fill, triggers, integrity), filters, sorting and counts");
    }

    static Connection c;
    static long base, upto;
    static void exec(String s, Object... args) throws Exception { try (PreparedStatement p = c.prepareStatement(s)) { for (int i = 0; i < args.length; i++) p.setObject(i + 1, args[i]); p.execute(); } }
    static List<String> titles(SearchFilter f, boolean ready) throws Exception {
        SearchSql.Built b = SearchSql.INSTANCE.build(f, ready, System.currentTimeMillis(), List.of(), List.of(), 0L, null);
        List<String> args = new ArrayList<>(b.getArgs()); args.addAll(b.getOrderArgs());
        List<String> out = new ArrayList<>();
        try (PreparedStatement p = c.prepareStatement("SELECT title FROM entries WHERE " + b.getWhere() + " ORDER BY " + b.getOrder())) {
            for (int i = 0; i < args.size(); i++) p.setString(i + 1, args.get(i));
            try (ResultSet r = p.executeQuery()) { while (r.next()) out.add(r.getString(1)); }
        }
        return out;
    }
    static int n = 0;
    static String sha1(String s) throws Exception { StringBuilder b = new StringBuilder(); for (byte x : java.security.MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"))) b.append(String.format("%02x", x)); return b.toString(); }
    static void add(String title, String files, String cat, long size, int seeds) throws Exception {
        n++; exec("INSERT INTO entries(hash,title,size,files,category,added,checked,peers,seeds,source) VALUES(?,?,?,?,?,?,?,?,?,1)",
            sha1(title), title, size, files, cat, 1_000_000L + n, System.currentTimeMillis(), seeds, seeds);
    }
    static void integrity() throws Exception { exec("INSERT INTO entries_fts(entries_fts) VALUES('integrity-check')"); checks++; }
    static boolean step(int batch) throws Exception { // mirrors Catalogue.indexStep
        c.setAutoCommit(false);
        long last = upto; int count = 0;
        try (PreparedStatement p = c.prepareStatement("SELECT rowid,hash,title FROM entries WHERE rowid>? AND rowid<=? ORDER BY rowid LIMIT ?")) {
            p.setLong(1, upto); p.setLong(2, base); p.setInt(3, batch);
            try (ResultSet r = p.executeQuery()) { while (r.next()) { count++; last = r.getLong(1); exec("UPDATE entries SET gkey=? WHERE rowid=?", GroupKey.INSTANCE.of(r.getString(3), "Video", r.getString(2)), last); } }
        }
        if (count < batch) last = base;
        exec(SearchSchema.BACKFILL, upto, last); exec("UPDATE search_meta SET v=? WHERE k='upto'", last); upto = last;
        c.commit(); c.setAutoCommit(true);
        return upto < base;
    }

    static void sql() throws Exception {
        c = DriverManager.getConnection("jdbc:sqlite::memory:");
        // 1.0.7 schema (version 4)
        exec("CREATE TABLE entries (hash TEXT PRIMARY KEY, title TEXT NOT NULL, size INTEGER NOT NULL, files TEXT NOT NULL, category TEXT NOT NULL, added INTEGER NOT NULL, favourite INTEGER NOT NULL DEFAULT 0, checked INTEGER NOT NULL DEFAULT 0, peers INTEGER NOT NULL DEFAULT -1, seeds INTEGER NOT NULL DEFAULT -1, source INTEGER NOT NULL DEFAULT 0, lang TEXT, title_en TEXT)");
        add("Test Pilot 1080p", "Test.Pilot.1080p.mkv", "Video", 2_000_000_000L, 30);
        add("Contest Winners 2020", "contest.mkv", "Video", 500_000_000L, 5);
        add("Testament.2023.1080p.WEB.x265", "Testament.2023.1080p.WEB.x265.mkv", "Video", 6_000_000_000L, 80);
        add("The.Test.S01E01.720p", "The.Test.S01E01.720p.mkv", "Video", 900_000_000L, 0);
        add("test album", "01 test.flac", "Audio", 300_000_000L, 12);
        add("千と千尋の神隠し 2001 BD 1080p", "movie.mkv", "Video", 4_000_000_000L, 3);
        add("Holiday clips", "folder/My test video.mp4", "Video", 100_000_000L, 2);
        // upgrade to version 5
        for (String s : SearchSchema.INSTANCE.getColumns()) exec(s);
        try (ResultSet r = c.createStatement().executeQuery("SELECT MAX(rowid) FROM entries")) { r.next(); base = r.getLong(1); }
        exec("INSERT INTO search_meta VALUES ('base',?),('upto',0)", base);
        exec(SearchSchema.INSTANCE.fts(true));
        for (String s : SearchSchema.INSTANCE.getTriggers()) exec(s);

        // Before the index is built: substring fallback (old behaviour)
        eq(titles(filter("test", Set.of("Video"), -1, -1, 0, Set.of(), true, "Newest"), false).size(), 5);
        // Changes during the build: a not-yet-indexed row is edited and another deleted; a new row arrives
        exec("UPDATE entries SET title='Brand new name' WHERE title='Contest Winners 2020'");
        exec("DELETE FROM entries WHERE title='Holiday clips'");
        add("Fresh test 2160p HDR", "fresh.test.mkv", "Video", 8_000_000_000L, 200);
        ok(step(2), "more to index");
        exec("UPDATE entries SET title_en='Spirited Away' WHERE title LIKE '千%'");
        exec("UPDATE entries SET seeds=7 WHERE title LIKE 'Test Pilot%'");
        while (step(2)) { }
        integrity();

        // Whole words with the index, plus part-word title matches (Pro 1.0.3)
        eq(new TreeSet<>(titles(filter("test", Set.of("Video"), -1, -1, 0, Set.of(), true, "Newest"), true)), new TreeSet<>(List.of("Test Pilot 1080p", "The.Test.S01E01.720p", "Fresh test 2160p HDR", "Testament.2023.1080p.WEB.x265")));
        // ...listed after the whole-word matches whatever the sort
        List<String> newest = titles(filter("test", Set.of("Video"), -1, -1, 0, Set.of(), true, "Newest"), true);
        eq(newest.get(newest.size() - 1), "Testament.2023.1080p.WEB.x265");
        eq(titles(filter("test", Set.of("Video"), -1, -1, 0, Set.of(), true, "Most seeds"), true).get(3), "Testament.2023.1080p.WEB.x265");
        // quoted phrases and short words stay whole-word
        eq(new TreeSet<>(titles(filter("\"test\"", Set.of("Video"), -1, -1, 0, Set.of(), true, "Newest"), true)), new TreeSet<>(List.of("Test Pilot 1080p", "The.Test.S01E01.720p", "Fresh test 2160p HDR")));
        eq(new TreeSet<>(titles(filter("test*", Set.of("Video"), -1, -1, 0, Set.of(), true, "Newest"), true)), new TreeSet<>(List.of("Test Pilot 1080p", "The.Test.S01E01.720p", "Fresh test 2160p HDR", "Testament.2023.1080p.WEB.x265")));
        eq(titles(f("contest"), true), List.of("Brand new name")); eq(titles(f("winners"), true), List.of());
        eq(titles(f("brand new"), true), List.of("Brand new name"));
        eq(titles(f("holiday"), true), List.of());
        eq(titles(f("spirited"), true), List.of("千と千尋の神隠し 2001 BD 1080p"));
        eq(titles(f("千と千尋"), true), List.of("千と千尋の神隠し 2001 BD 1080p"));
        eq(titles(f("\"test pilot\""), true), List.of("Test Pilot 1080p"));
        eq(titles(f("test -pilot -album"), true).size(), 3);
        eq(titles(f("flac"), true), List.of("test album"));
        eq(titles(f(sha1("Testament.2023.1080p.WEB.x265").substring(0, 12)), true), List.of("Testament.2023.1080p.WEB.x265"));
        eq(titles(f("OR"), true), List.of());
        // Filters
        eq(titles(filter("", Set.of(), -1, -1, 0, Set.of("1080p"), true, "Newest"), true).size(), 3);
        eq(titles(filter("", Set.of(), -1, -1, 0, Set.of("1080p", "720p"), true, "Newest"), true).size(), 4);
        eq(titles(filter("", Set.of(), -1, -1, 0, Set.of("x265 / HEVC"), true, "Newest"), true), List.of("Testament.2023.1080p.WEB.x265"));
        eq(titles(filter("", Set.of(), -1, -1, 0, Set.of("2160p", "HDR / DV"), true, "Newest"), true), List.of("Fresh test 2160p HDR"));
        eq(titles(filter("", Set.of(), 1_000_000_000L, 5_000_000_000L, 0, Set.of(), true, "Smallest"), true), List.of("Test Pilot 1080p", "千と千尋の神隠し 2001 BD 1080p"));
        eq(titles(filter("", Set.of(), -1, -1, 50, Set.of(), true, "Most seeds"), true), List.of("Fresh test 2160p HDR", "Testament.2023.1080p.WEB.x265"));
        exec("UPDATE entries SET junk=1 WHERE title='test album'");
        eq(titles(f("album"), true), List.of());
        eq(titles(filter("album", Set.of(), -1, -1, 0, Set.of(), false, "Best match"), true), List.of("test album"));
        // Best match: whole-word title hits, then whole-word file-only hits, then part-word hits
        exec("UPDATE entries SET junk=0");
        add("Unrelated name", "a test inside.mkv", "Video", 1L, 999);
        List<String> best = titles(f("test"), true);
        eq(best.get(best.size() - 1), "Testament.2023.1080p.WEB.x265");
        eq(best.get(best.size() - 2), "Unrelated name");
        eq(best.get(0), "Fresh test 2160p HDR");
        // Counts with version groups
        exec("UPDATE entries SET gkey='Video|test' WHERE title IN ('Test Pilot 1080p','Fresh test 2160p HDR')");
        SearchSql.Built b = SearchSql.INSTANCE.build(f("test"), true, System.currentTimeMillis(), List.of(), List.of(), 0L, null);
        try (PreparedStatement p = c.prepareStatement("SELECT COUNT(*),COUNT(DISTINCT IFNULL(gkey,'#'||hash)) FROM entries WHERE " + b.getWhere())) {
            for (int i = 0; i < b.getArgs().size(); i++) p.setString(i + 1, b.getArgs().get(i));
            try (ResultSet r = p.executeQuery()) { r.next(); eq(r.getInt(1), 6); eq(r.getInt(2), 5); }
        }
        // Pro 1.0.3: Rambo is found inside joined words, whole words first
        for (String r : List.of("(Rambo) 1080p", "Rambo2 2008", "RamboIII", "FirstBloodRambo", "第一滴血Rambo", "Rambo.Last.Blood.2019", "Rambling Man"))
            add(r, "x.mkv", "Video", 1L, 1);
        List<String> rambo = titles(f("rambo"), true);
        eq(new TreeSet<>(rambo), new TreeSet<>(List.of("(Rambo) 1080p", "Rambo2 2008", "RamboIII", "FirstBloodRambo", "第一滴血Rambo", "Rambo.Last.Blood.2019")));
        eq(new TreeSet<>(rambo.subList(0, 2)), new TreeSet<>(List.of("(Rambo) 1080p", "Rambo.Last.Blood.2019")));
        eq(titles(f("rambo -blood"), true).size(), 5); // exclusions stay whole-word: FirstBloodRambo is kept
        eq(titles(f("rambo2"), true), List.of("Rambo2 2008"));
        exec("DELETE FROM entries WHERE files='x.mkv'");
        integrity();
        // Long file lists are indexed in full; deletes remove them cleanly
        StringBuilder big = new StringBuilder(); for (int i = 0; i < 2000; i++) big.append("file").append(i).append(".bin\n");
        add("Big pack", big.toString() + "needle.txt", "Other", 5L, 1);
        eq(titles(f("file10"), true), List.of("Big pack"));
        eq(titles(f("needle"), true), List.of("Big pack"));
        integrity();
        exec("UPDATE entries SET files='other.txt' WHERE title='Big pack'");
        eq(titles(f("needle"), true), List.of()); eq(titles(f("other"), true), List.of("Big pack"));
        exec("DELETE FROM entries WHERE title='Big pack'");
        eq(titles(f("file10"), true), List.of());
        integrity();
        c.close();
    }
}
