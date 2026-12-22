// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import java.util.Locale

/**
 * Display-only title clean-up. Never used to change what is stored: the original name, infohash and magnet
 * link are always the real ones. Rules are deliberately narrow so a title is never cut in the middle.
 */
object CleanTitle {
    private const val TLDS = "co\\.uk|org\\.uk|com\\.br|org|com|net|to|io|cc|me|tv|ru|info|xyz|se|ws|biz|co|nz|ch|lol|site|pw|li|link|club|top|vip|onl|eu|uk|bz|cx|am|fm|la|sx|win|online|space|fun|pro|one|cloud|today|mx|is|us|in|unblockit|rs|ag|gg|ac|vc|bid|lat|nl|de|fr|pl|ws"
    private const val STRICT = "com|org|net|to|cc|ru|xyz|info|io|me"
    private const val DOMAIN = "[a-z0-9][a-z0-9-]*(?:\\.[a-z0-9-]+)*?\\.(?:$TLDS)"
    private val o = setOf(RegexOption.IGNORE_CASE)
    private val startBracket = Regex("^\\s*[\\[({]\\s*(?:www\\.)?$DOMAIN\\s*[\\])}]\\s*[-–—|:_.\\s]*", o)
    private val startWww = Regex("^\\s*www\\.$DOMAIN(?=[\\s\\-–—|:_.\\]]|$)[\\s\\-–—|:_.]*", o)
    private val startPlain = Regex("^\\s*[a-z0-9][a-z0-9-]{2,}\\.(?:$STRICT)\\s+[-–—|:]+\\s+", o)
    private val endBracket = Regex("[\\s\\-–—|_.]*[\\[({]\\s*(?:www\\.)?$DOMAIN\\s*[\\])}]\\s*$", o)
    private val endWww = Regex("[\\s\\-–—|_.]+www\\.$DOMAIN\\s*$", o)
    private val endPlain = Regex("\\s+[-–—|]+\\s+[a-z0-9][a-z0-9-]{2,}\\.(?:$STRICT)\\s*$", o)
    private val extension = Regex("\\.(mkv|mp4|avi|mov|webm|m4v|wmv|flv|mpg|mpeg|m2ts|mp3|flac|m4a|m4b|aac|wav|ogg|opus|epub|pdf|mobi|azw3|cbz|cbr|zip|rar|7z|iso|exe|msi|apk|dmg|torrent)$", o)
    private val audioCodec = Regex("\\b(DDP|DD|EAC3|AC3|AAC|DTS|TrueHD|Opus|FLAC)(\\d) (\\d)\\b")
    private val videoCodec = Regex("\\b([Hh]) (26[456])\\b")
    private val abbreviations = setOf("mr", "mrs", "ms", "dr", "st", "jr", "sr", "vs", "feat", "ft")
    private val digitEnd = Regex(".*\\d")
    private val shortNumber = Regex("\\d{1,2}(?![\\p{L}\\p{N}]).*")
    private val letter = Regex("\\p{L}")

    fun clean(raw: String): String {
        val original = raw.trim()
        var s = original
        repeat(3) {
            val before = s
            s = s.replace(startBracket, "").replace(startWww, "").replace(startPlain, "")
            extension.find(s)?.let { m -> if (m.range.first >= 3) s = s.substring(0, m.range.first) }
            s = s.replace(endBracket, "").replace(endWww, "").replace(endPlain, "")
            if (s == before) return@repeat
        }
        if (!s.any { it.isWhitespace() }) s = respace(s)
        s = s.replace(audioCodec, "$1$2.$3").replace(videoCodec, "$1.$2")
        s = s.replace(Regex("\\s+"), " ").trim().trim('-', '–', '—', '|', ':', ' ').trim()
        return if (s.length < 3) original else s
    }

    /** Turns dotted or underscored names into words, keeping 5.1, H.265, v1.2.3, S.W.A.T. and Mr. intact. */
    fun respace(name: String): String {
        val underscores = name.contains('_')
        val s = name.replace('_', '.')
        val dots = s.count { it == '.' }
        if (dots == 0 || (!underscores && dots < 2)) return name
        val t = s.split('.').filter { it.isNotEmpty() }
        if (t.isEmpty()) return name
        fun single(x: String) = x.length == 1 && letter.matches(x)
        val out = StringBuilder(t[0]); var run = if (single(t[0])) 1 else 0
        for (i in 0 until t.size - 1) {
            val l = t[i]; val r = t[i + 1]; val lLetter = single(l); val rLetter = single(r)
            when {
                digitEnd.matches(l) && shortNumber.matches(r) -> { out.append('.'); run = if (rLetter) 1 else 0 }
                (l == "H" || l == "h") && r.length >= 3 && r.startsWith("26") && r[2] in "456" -> { out.append('.'); run = 0 }
                lLetter && rLetter -> { out.append('.'); run++ }
                l.lowercase(Locale.ROOT) in abbreviations -> { out.append(". "); run = if (rLetter) 1 else 0 }
                lLetter && run >= 2 -> { out.append(". "); run = 0 }
                else -> { out.append(' '); run = if (rLetter) 1 else 0 }
            }
            out.append(r)
        }
        if (run >= 2) out.append('.')
        return out.toString()
    }
}

/** Groups different copies of the same episode or film, e.g. 4K and 1080p releases of S03E05. */
object GroupKey {
    private val episode = Regex("s\\d{1,2}e\\d{1,3}")
    private val season = Regex("s\\d{1,2}")
    private val year = Regex("(19|20)\\d{2}")
    private val quality = setOf("2160p", "1080p", "1080i", "720p", "576p", "480p", "4k", "uhd", "web", "webrip", "webdl", "bluray", "bdrip", "brrip", "bdremux", "hdtv", "dvdrip", "hdrip", "x264", "x265", "h264", "h265", "hevc", "avc", "xvid", "remux", "hdr", "hdr10", "dv", "proper", "repack", "flac", "mp3", "320kbps", "amzn", "nf", "dsnp", "atvp", "hmax", "itunes", "camrip", "hdcam", "telesync")
    fun of(title: String, category: String, hash: String): String {
        val words = CleanTitle.clean(title).lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        var end = words.indexOfFirst { episode.matches(it) }.let { if (it >= 1) it + 1 else -1 }
        if (end < 0) end = words.indexOfFirst { season.matches(it) }.let { if (it >= 1) it + 1 else -1 }
        if (end < 0) end = words.indexOfFirst { year.matches(it) }.let { if (it >= 1) it + 1 else -1 }
        if (end < 0) end = words.indexOfFirst { it in quality }.let { if (it >= 1) it else -1 }
        if (end < 0) return "#$hash"
        val key = words.subList(0, end).joinToString(" ")
        if (key.length < 4 || end < 2) return "#$hash"
        return "$category|$key"
    }
}

object Categories {
    val all = listOf("Video", "Audio", "Books", "Games", "Applications", "Archive", "Images", "Other")
    fun label(c: String) = when (c) { "Books" -> "Ebooks"; "Applications" -> "Software"; else -> c }
}

object Quality {
    val tags = listOf("2160p", "1080p", "720p", "HDR / DV", "x265 / HEVC", "x264", "FLAC", "MP3")
    val resolutions = setOf("2160p", "1080p", "720p")
    /** FTS terms per tag (any one matches). */
    fun fts(tag: String): List<String> = when (tag) {
        "2160p" -> listOf("2160p", "4k", "uhd"); "1080p" -> listOf("1080p"); "720p" -> listOf("720p")
        "HDR / DV" -> listOf("hdr", "hdr10", "dv", "dovi", "\"dolby vision\""); "x265 / HEVC" -> listOf("x265", "hevc", "h265", "\"h 265\"")
        "x264" -> listOf("x264", "h264", "\"h 264\"", "avc"); "FLAC" -> listOf("flac"); "MP3" -> listOf("mp3"); else -> emptyList()
    }
    /** Substring fallback while the word index is being built. */
    fun like(tag: String): List<String> = when (tag) {
        "2160p" -> listOf("2160p", "4k", "uhd"); "1080p" -> listOf("1080p"); "720p" -> listOf("720p")
        "HDR / DV" -> listOf("hdr", ".dv.", " dv ", "dovi", "dolby vision"); "x265 / HEVC" -> listOf("x265", "hevc", "h265", "h.265", "h 265")
        "x264" -> listOf("x264", "h264", "h.264", "h 264"); "FLAC" -> listOf("flac"); "MP3" -> listOf("mp3"); else -> emptyList()
    }
}

/** One search term: a word, "an exact phrase", -excluded, or prefix* . */
data class Term(val raw: String, val pieces: List<String>, val negative: Boolean, val prefix: Boolean, val cjk: Boolean, val phrase: Boolean = false) {
    /** Pro 1.0.3: plain words and word* also match inside longer words (Rambo finds Rambo2, RamboIII, FirstBloodRambo). */
    val partWord get() = !negative && !phrase && !cjk && raw.length >= 3
    val hexish get() = !negative && raw.matches(Regex("[0-9a-fA-F]{6,40}"))
    /** FTS4 MATCH expression for this term (a quoted phrase, so keywords like OR are taken literally). */
    val fts get() = "\"" + pieces.joinToString(" ") + (if (prefix) "*" else "") + "\""
}

object QueryText {
    private val cjk = Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}]")
    fun parse(query: String): List<Term> = Regex("-?\"[^\"]+\"|\\S+").findAll(query.trim()).take(12).mapNotNull { m ->
        var w = m.value; val negative = w.startsWith("-") && w.length > 1; if (negative) w = w.drop(1)
        val phrase = w.startsWith("\"") && w.endsWith("\"") && w.length >= 2; w = w.trim('"').take(200)
        val prefix = !phrase && w.endsWith("*") && w.length > 1; if (prefix) w = w.trimEnd('*')
        val pieces = w.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (pieces.isEmpty()) null else Term(w, pieces, negative, prefix, cjk.containsMatchIn(w), phrase)
    }.toList()

    /** Character ranges in [text] to highlight for the positive terms. */
    fun highlights(text: String, terms: List<Term>): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (t in terms) { if (t.negative) continue
            if (t.cjk) { var i = text.indexOf(t.raw, ignoreCase = true); while (i >= 0 && out.size < 40) { out += i until i + t.raw.length; i = text.indexOf(t.raw, i + t.raw.length, true) }; continue }
            t.pieces.forEachIndexed { n, p -> val open = t.prefix && n == t.pieces.lastIndex
                Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(p) + (if (open) "" else "(?![\\p{L}\\p{N}])"), RegexOption.IGNORE_CASE).findAll(text).take(20).forEach { out += it.range } }
            if (t.partWord && t.raw.length >= 2) { var i = text.indexOf(t.raw, ignoreCase = true); var n = 0; while (i >= 0 && n++ < 20) { out += i until i + t.raw.length; i = text.indexOf(t.raw, i + t.raw.length, true) } }
        }
        val merged = ArrayList<IntRange>()
        for (r in out.sortedBy { it.first }) { val last = merged.lastOrNull(); if (last != null && r.first <= last.last + 1) merged[merged.lastIndex] = last.first..maxOf(last.last, r.last) else merged += r }
        return merged
    }
}

data class SearchFilter(
    val query: String = "", val types: Set<String> = emptySet(), val minBytes: Long = -1, val maxBytes: Long = -1,
    val minSeeds: Int = 0, val fresh: Boolean = false, val seenWithin: Long = 0, val quality: Set<String> = emptySet(),
    val hideDead: Boolean = false, val hideOpened: Boolean = false, val hideJunk: Boolean = true,
    val sort: String = "Best match", val favourites: Boolean = false
) {
    val active get() = types.isNotEmpty() || minBytes >= 0 || maxBytes >= 0 || minSeeds > 0 || fresh || seenWithin > 0 || quality.isNotEmpty() || hideDead || hideOpened || !hideJunk
    companion object {
        val sorts = listOf("Best match", "Newest", "Most seeds", "Most peer reports", "Largest", "Smallest", "Recently checked", "A–Z")
    }
}

/** Builds the SQL for a search. Kept free of Android so it can be tested against SQLite off the phone. */
object SearchSql {
    class Built(val where: String, val args: List<String>, val order: String, val orderArgs: List<String>)
    private fun esc(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    private fun like(word: String, args: MutableList<String>): String { val q = esc(word); repeat(4) { args += "%$q%" }; return "(title LIKE ? ESCAPE '\\' OR IFNULL(title_en,'') LIKE ? ESCAPE '\\' OR files LIKE ? ESCAPE '\\' OR hash LIKE ? ESCAPE '\\')" }
    private fun fts(expr: String, args: MutableList<String>): String { args += expr; return "rowid IN (SELECT docid FROM entries_fts WHERE entries_fts MATCH ?)" }
    /** Part-word match inside the title or English title (file lists stay whole-word, to keep big catalogues quick). */
    private fun part(word: String, args: MutableList<String>): String { val q = "%" + esc(word) + "%"; args += q; args += q; return "(title LIKE ? ESCAPE '\\' OR IFNULL(title_en,'') LIKE ? ESCAPE '\\')" }

    fun build(f: SearchFilter, ftsReady: Boolean, now: Long, blocked: List<String> = emptyList(), allowed: List<String> = emptyList(), addedAfter: Long = 0, gkey: String? = null): Built {
        val c = ArrayList<String>(); val a = ArrayList<String>()
        val terms = QueryText.parse(f.query)
        for (t in terms) {
            val clause = if (t.cjk || !ftsReady) like(t.raw, a) else {
                val m = fts(t.fts, a)
                val any = ArrayList<String>(); any += m
                if (t.hexish) { a += esc(t.raw.lowercase(Locale.ROOT)) + "%"; any += "hash LIKE ? ESCAPE '\\'" }
                if (t.partWord) any += part(t.raw, a)
                if (any.size == 1) m else "(" + any.joinToString(" OR ") + ")"
            }
            c += if (t.negative) "NOT $clause" else clause
        }
        if (f.favourites) c += "favourite=1"
        if (f.types.isNotEmpty()) { c += "category IN (" + f.types.joinToString(",") { "?" } + ")"; a += f.types }
        if (f.minBytes >= 0) { c += "size>=?"; a += f.minBytes.toString() }
        if (f.maxBytes >= 0) { c += "size>=0 AND size<?"; a += f.maxBytes.toString() }
        if (f.minSeeds > 0) { c += "seeds>=?"; a += f.minSeeds.toString() }
        if (f.fresh) { c += "checked>=? AND (peers>0 OR seeds>0)"; a += (now - 86_400_000L).toString() }
        if (f.seenWithin > 0) { c += "added>=?"; a += (now - f.seenWithin).toString() }
        if (addedAfter > 0) { c += "added>?"; a += addedAfter.toString() }
        val res = f.quality.filter { it in Quality.resolutions }; val other = f.quality.filter { it !in Quality.resolutions }
        fun qualityClause(tags: List<String>) = if (ftsReady) fts(tags.flatMap { Quality.fts(it) }.joinToString(" OR "), a)
            else "(" + tags.flatMap { Quality.like(it) }.joinToString(" OR ") { a += "%" + esc(it) + "%"; "title LIKE ? ESCAPE '\\'" } + ")"
        if (res.isNotEmpty()) c += qualityClause(res)
        other.forEach { c += qualityClause(listOf(it)) }
        if (f.hideDead) c += "NOT (checked>0 AND seeds=0 AND peers=0)"
        if (f.hideOpened) c += "opened=0"
        if (f.hideJunk) c += "junk=0"
        blocked.filter { it.isNotBlank() }.take(30).forEach { c += "NOT " + like(it, a) }
        val allow = allowed.filter { it.isNotBlank() }.take(30); if (allow.isNotEmpty()) c += "(" + allow.joinToString(" OR ") { like(it, a) } + ")"
        if (gkey != null) { c += "gkey=?"; a += gkey }
        val oa = ArrayList<String>()
        val positive = terms.filter { !it.negative }
        // Pro 1.0.3: whole-word matches are always listed first, part-word matches underneath, each in the chosen sort.
        val whole = if (ftsReady) positive.filter { !it.cjk } else emptyList()
        val first = if (whole.isEmpty()) "" else { oa += whole.joinToString(" ") { it.fts }; "(CASE WHEN rowid IN (SELECT docid FROM entries_fts WHERE entries_fts MATCH ?) THEN 0 ELSE 1 END)," }
        val order = first + when (f.sort) {
            "Newest" -> "added DESC"
            "Most seeds" -> "seeds DESC,peers DESC,added DESC"
            "Most peer reports" -> "peers DESC,seeds DESC,added DESC"
            "Largest" -> "size DESC"
            "Smallest" -> "CASE WHEN size<0 THEN 1 ELSE 0 END,size ASC"
            "Recently checked" -> "checked DESC,added DESC"
            "A–Z", "Name" -> "title COLLATE NOCASE ASC"
            else -> if (positive.isEmpty()) "added DESC" else "(" + positive.joinToString("+") { t -> oa += "%" + esc(if (t.cjk) t.raw else t.pieces.joinToString("%")) + "%"; "(CASE WHEN (title || ' ' || IFNULL(title_en,'')) LIKE ? ESCAPE '\\' THEN 1 ELSE 0 END)" } + ") DESC,seeds DESC,added DESC"
        }
        return Built(c.joinToString(" AND ").ifEmpty { "1" }, a, order, oa)
    }
}

/** SQL for the 1.0.8 search columns and word index; shared by the app and the off-phone tests. */
object SearchSchema {
    val columns = listOf("ALTER TABLE entries ADD COLUMN opened INTEGER NOT NULL DEFAULT 0", "ALTER TABLE entries ADD COLUMN junk INTEGER NOT NULL DEFAULT 0", "ALTER TABLE entries ADD COLUMN gkey TEXT", "CREATE INDEX entries_gkey ON entries(gkey)", "CREATE TABLE search_meta (k TEXT PRIMARY KEY, v INTEGER NOT NULL)")
    fun fts(unicode: Boolean) = "CREATE VIRTUAL TABLE entries_fts USING fts4(content=\"entries\", title, title_en, files" + (if (unicode) ", tokenize=unicode61)" else ")")
    private fun covered(r: String) = "$r.rowid<=(SELECT v FROM search_meta WHERE k='upto') OR $r.rowid>(SELECT v FROM search_meta WHERE k='base')"
    private fun values(r: String) = "$r.rowid,$r.title,IFNULL($r.title_en,''),$r.files"
    /** FTS4 external content: a delete reads the row's current text from entries, so deletes run BEFORE the change. */
    val triggers = listOf(
        "CREATE TRIGGER entries_fts_ai AFTER INSERT ON entries WHEN ${covered("new")} BEGIN INSERT INTO entries_fts(docid,title,title_en,files) VALUES(${values("new")}); END",
        "CREATE TRIGGER entries_fts_bu BEFORE UPDATE OF title,title_en,files ON entries WHEN ${covered("old")} BEGIN DELETE FROM entries_fts WHERE docid=old.rowid; END",
        "CREATE TRIGGER entries_fts_au AFTER UPDATE OF title,title_en,files ON entries WHEN ${covered("new")} BEGIN INSERT INTO entries_fts(docid,title,title_en,files) VALUES(${values("new")}); END",
        "CREATE TRIGGER entries_fts_bd BEFORE DELETE ON entries WHEN ${covered("old")} BEGIN DELETE FROM entries_fts WHERE docid=old.rowid; END")
    const val BACKFILL = "INSERT INTO entries_fts(docid,title,title_en,files) SELECT rowid,title,IFNULL(title_en,''),files FROM entries WHERE rowid>? AND rowid<=?"
}
