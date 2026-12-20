// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

public class TitleScriptTest {
    static void eq(String a, String b) { if (!a.equals(b)) throw new AssertionError("expected [" + b + "] got [" + a + "]"); }
    public static void main(String[] args) {
        TitleScript t = TitleScript.INSTANCE;
        eq(t.detect("Гарри Поттер и философский камень (2001) BDRip 1080p"), "ru");
        eq(t.detect("千と千尋の神隠し 2001 BD 1080p"), "ja");
        eq(t.detect("鬼滅の刃 第1話"), "ja");
        eq(t.detect("流浪地球 2019 1080p WEB-DL"), "zh");
        eq(t.detect("三体 第一季"), "zh");
        eq(t.detect("Ubuntu 24.04 LTS desktop amd64.iso"), "");
        eq(t.detect("기생충 Parasite 2019"), "");
        eq(t.detect("Mr. Робот"), "ru");
        eq(t.detect("Мы"), "");
        eq(t.prepare("Гарри.Поттер.и.философский.камень.2001.BDRip.1080p.mkv"), "Гарри Поттер и философский камень 2001 BDRip 1080p mkv");
        eq(t.prepare("Already spaced title.with dots 1.5"), "Already spaced title.with dots 1.5");
        eq(t.prepare("Some_name__here"), "Some name here");
        eq(t.accept("Гарри Поттер", "Harry Potter"), "Harry Potter");
        eq(t.accept("Гарри Поттер", "Гарри Поттер"), "");
        eq(t.accept("流浪地球", "   "), "");
        eq(t.accept("流浪地球", "流浪地球 The Wandering Earth"), "");
        System.out.println("PASS: language detection (Russian, Japanese, Chinese, Korean and Latin left alone), dot/underscore clean-up, translation acceptance");
    }
}
