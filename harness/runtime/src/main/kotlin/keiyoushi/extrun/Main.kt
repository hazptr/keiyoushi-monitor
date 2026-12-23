package keiyoushi.extrun

import android.app.Application
import android.util.Log
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.api.addSingleton
import java.io.ByteArrayInputStream
import java.io.File
import java.time.Instant
import javax.imageio.ImageIO
import kotlin.system.exitProcess

private const val USAGE = """usage: ext-run [options] --class <source class> <command> [args]
commands:
  popular [page]              getPopularManga
  latest [page]               getLatestUpdates
  search <query> [page]       getSearchManga with the source's filters (defaults, or as set with --filter;
                               '' as query browses with filters, like the app's filter sheet)
  url <http-url> [page]       getSearchManga(query = url): KeiSource URL-search / deeplink path
  manga <manga-url> [title] [memo] [chapters]
                              getMangaUpdate(details + chapters); an http(s) URL is resolved via `url` first.
                               What the app's stored manga has: a title (sources that read manga.title need it
                               when the url is a path), a memo JSON object, the stored chapters as a JSON array
                               ([{"url":..,"name":..}, ...]; default none). Each is told apart by its shape.
  details <manga-url> [..]    getMangaUpdate(fetchDetails only): the library update with "update metadata" on
  chapters <manga-url> [..]   getMangaUpdate(fetchChapters only): library update, deep link, migration
  pages <chapter-url> [memo]  getPageList; a full URL on baseUrl is reduced to its path; memo = the chapter's memo JSON.
                               --name NAME: the chapter's name, for a source that reads it
                               --images N | A-B: then load the first N images, or the page indexes A to B, as the
                               reader does; --parallel N: N at a time (the app's downloader: 5) (as smoke's pages step;
                               written to EXT_RUN_SAVE_IMAGES when set, which alone loads 2)
                               --music N (--app preview): fetch the first N distinct Page.musicKey tracks as the app
                               does (HttpSource.musicRequest, then source.client), the first one twice
  filters [--fetch]           print getFilterList() (after any --filter); --fetch waits for fetchFilterData first
  related <manga-url> [title] [memo]
                              fetchRelatedMangaList (Komikku related manga) on the stored manga (title, memo as for manga)
  covers <popular|latest|search q|url u|manga url> [--images N]
                              the listing (or manga) as usual, then its first N (default 3) thumbnail_url loaded the
                               way the app's cover loader does (the source's client and headers, Cache-Control: no-store)
  sync <manga-url> [state | read|unread <chapter-url>... | favorite|unfavorite]
                              SyncableSource (proposed API): getSyncState, setChaptersRead, setFavorite
  sources                     list the sources the class provides
  browse [url]                open url (default baseUrl) in a WebView and hold it for `ext-run cdp <token> ...` until
                               `ext-run resume <token>`: log in / pass checks; cookies kept with --cookies FILE
  smoke [manga-url]           every user-facing op, each with its own pass/fail/skip: browse, latest,
                               search, details, chapters, read (page list), pages (2 images through
                               source.client); always prints one JSON object, exit 0 = no op failed (see README)
options:
  Every run goes through the ported Mihon network stack (the app's UA, cookie jar, cache,
  CloudflareInterceptor + WebView, the source's interceptors). Fixtures sit under it, at the socket.
  --fixtures DIR   replay what DIR has; record misses into DIR (what the app put on the wire, raw response)
  --offline        no network at all: a request without a fixture fails, naming the expected file
  --fill-misses    with --fixtures: replay as --offline does, but fetch and record what DIR lacks (compare's base)
  --refresh        with --fixtures: re-fetch and overwrite existing fixtures
  --map URL=FILE[:STATUS]  serve one URL from a file: a body (a fixture's .meta is honoured) or a raw HTTP
                   response (status line, headers, blank line, body bytes); :STATUS sets the status
  --fixture-ignore-param NAME  leave query parameter NAME out of fixture names (repeatable); timestamp-valued
                   cache busters (retry=, t=, _=, ts= ...) are always left out
  --direct, --app  accepted, no effect (the app's stack is the only mode)
  --pref K=V       seed SharedPreferences (all files)
  --source NAME    pick a source from a SourceFactory (name, lang or id)
  --filter SPEC    set a filter for search/filters, as in the app's sheet (repeatable; names and options match
                   case-insensitively, exact first, else a unique substring):
                     Name=Option        Select, Sort (Option:asc for ascending), Text (Name=text)
                     Name               CheckBox on / TriState include      !Name  CheckBox off / TriState exclude
                     Group=Child, Group/Child[=include|exclude|true|false]  an item inside a Group
                     Child              an item inside a Group, when the name is unique; Select also takes #index
  --pages A-B      popular, latest, search, url: these pages in order on one source instance, as scrolling does
                   (for a source that keeps the previous page's cursor)
  --genre 'A, B'   the stored manga's genres (manga, details, chapters, related, covers manga)
  --user-agent UA  the app's default User-Agent setting; a held WebView (browse) sends it too, and stored
                   Cloudflare clearances, which need the solving browser's own, aren't used. "app" = Mihon's default
  --page N         the page for popular, latest, search and url (default 1; same as their [page] argument)
  --fetch-filters  wait for fetched filter data (KeiSource fetchFilterData) before building the filters; a
                   --filter that the initial list lacks waits for them by itself on a source that fetches filters
  --json           JSON output (default: readable text)
  --all            text mode: print every item, not just the first/last few
  --limit N        text mode list limit (default 40)
  -v               verbose source logs (android.util.Log d/i/v)"""

private class Opts {
    var cls: String? = null
    var sourceSel: String? = null
    var json = false
    var all = false
    var limit = 40
    val rest = mutableListOf<String>()
    val filterSpecs = mutableListOf<String>()
    var fetchFilters = false
    var page: Int? = null
    var pages: IntRange? = null
    var images: IntRange? = null
    var parallel = 1
    var name: String? = null
    var genre: String? = null
    var music: Int? = null
}

fun main(args: Array<String>) {
    val o = Opts()
    var i = 0
    fun next(): String = args.getOrNull(++i) ?: die("missing value for ${args[i - 1]}")
    while (i < args.size) {
        when (val a = args[i]) {
            "--class" -> o.cls = next()
            "--fixtures" -> Harness.fixturesDir = File(next())
            "--offline" -> Harness.offline = true
            "--fill-misses" -> Harness.fillMisses = true
            "--refresh" -> Harness.refresh = true
            "--direct", "--app" -> Unit // the app's stack is the only mode
            "--live", "--keep-ua" -> die("ext-run: $a is gone: ext-run always runs the app's network stack; look at a site with browser TLS via site-fetch", 2)
            "--map" -> next().let { spec ->
                if ('=' !in spec) die("--map takes URL=FILE[:STATUS]")
                var file = spec.substringAfterLast('=')
                // FILE:STATUS, unless the whole thing names a file.
                val code = Regex(":([1-5][0-9][0-9])$").find(file)?.takeIf { !File(file).exists() }?.let { m ->
                    file = file.removeSuffix(m.value)
                    m.groupValues[1].toInt()
                }
                Harness.urlMap[Transport.mapKey(spec.substringBeforeLast('='))] = MapEntry(File(file), code)
            }
            "--fixture-ignore-param" -> Harness.ignoreParams += next()
            "--images" -> next().let { v ->
                o.images = v.toIntOrNull()?.takeIf { it >= 1 }?.let { 0 until it } ?: range(v)
                    ?: die("--images takes a count from 1, or the page indexes A-B")
            }
            "--parallel" -> o.parallel = next().toIntOrNull()?.takeIf { it >= 1 } ?: die("--parallel takes a count from 1")
            "--name" -> o.name = next()
            "--genre" -> o.genre = next()
            "--user-agent" -> Harness.setUserAgent(next())
            "--music" -> o.music = next().toIntOrNull()?.takeIf { it >= 1 } ?: die("--music takes a count from 1")
            "--fetch" -> o.fetchFilters = true // `filters --fetch`
            "--pref" -> next().let { Harness.prefOverrides[it.substringBefore('=')] = it.substringAfter('=') }
            "--source" -> o.sourceSel = next()
            "--filter" -> o.filterSpecs += next()
            "--fetch-filters" -> o.fetchFilters = true
            "--pages" -> o.pages = next().let { v -> range(v)?.takeIf { it.first >= 1 } ?: die("--pages takes a range of page numbers, e.g. 1-3") }
            "--page" -> o.page = next().toIntOrNull()?.takeIf { it >= 1 } ?: die("--page takes a page number from 1")
            "--json" -> o.json = true
            "--all" -> o.all = true
            "--limit" -> o.limit = next().toInt()
            // Only "chrome" (nodriver), which direct callers of the runtime may still pass.
            "--browser" -> next().let { if (it != Harness.BROWSER) die("ext-run: --browser $it is gone: the WebView is always nodriver (real Chrome)", 2) }
            "-v" -> Harness.verbose = true
            "-h", "--help" -> die(USAGE, 0)
            "--" -> { o.rest += args.drop(i + 1); i = args.size }
            // A mistyped or unsupported option would otherwise become an argument (a search query, a URL).
            else -> if (a.startsWith("--")) die("ext-run: unknown option $a (use -- before an argument that starts with --)\n$USAGE") else o.rest += a
        }
        i++
    }
    Log.quiet = !Harness.verbose
    val cls = o.cls ?: die(USAGE)
    if (o.rest.isEmpty()) die(USAGE)
    if (Harness.refresh && (Harness.offline || Harness.fixturesDir == null)) die("ext-run: --refresh needs --fixtures and the network (not --offline)", 2)
    if (Harness.fillMisses && (Harness.offline || Harness.refresh || Harness.fixturesDir == null)) die("ext-run: --fill-misses needs --fixtures, without --offline or --refresh", 2)

    // What Android's runtime sets up before any app code runs.
    // http.agent: Dalvik's default ("Dalvik/2.1.0 (Linux; U; Android <release>; <model> Build/<id>)"), from the Build shim.
    System.setProperty(
        "http.agent",
        "Dalvik/2.1.0 (Linux; U; Android ${android.os.Build.VERSION.RELEASE}; ${android.os.Build.MODEL} Build/${android.os.Build.ID})",
    )
    // Android's providers (Conscrypt, BC) know cipher names the JDK doesn't (AES/CBC/PKCS7Padding).
    java.security.Security.addProvider(org.bouncycastle.jce.provider.BouncyCastleProvider())

    // What the app registers in Injekt that core/ and extensions pull out.
    val app = HarnessApplication()
    Injekt.addSingleton<Application>(app)
    Injekt.addSingleton<android.content.Context>(app)
    Injekt.addSingleton(Json { ignoreUnknownKeys = true; explicitNulls = false })
    Injekt.addSingleton<ProtoBuf>(ProtoBuf)
    Injekt.addSingleton(NetworkHelper(app))
    // The app is open on a screen: one resumed Activity, for code that shows UI over the foreground Activity. With
    // EXT_RUN_TICK=0 nobody is looking, as for a background job: no Activity, so UI that needs the user fails fast.
    if (Harness.tick) {
        MainThread.executor.submit { android.app.ActivityThread.currentActivityThread().launchActivity(app, app.getBaseContext()!!) }.get()
    }
    CfClearances.load()
    HarnessCookieJar.load()
    WebStorage.load()

    val t0 = System.nanoTime()
    val code = try {
        val sources = loadSources(cls)
        val source = pickSource(sources, o.sourceSel)
        runBlocking { run(source, sources, o) }
    } catch (e: Throwable) {
        System.err.println("\nERROR: ${e::class.qualifiedName}: ${e.message}")
        e.printStackTrace()
        missingAndroidClass(e)?.let { cls ->
            System.err.println(
                "\next-run: the source uses an Android class the harness doesn't shim ($cls). Add a shim under " +
                    "runtime/src/main/kotlin/${cls.substringBeforeLast('/')}/ or test on the device (kx).",
            )
        }
        1
    }
    val ms = (System.nanoTime() - t0) / 1_000_000
    val byKey = Transport.requestKeys.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        .joinToString { (k, v) -> "$k x$v" }
    val wvKeys = Transport.webviewKeys.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        .take(6).joinToString { (k, v) -> "$k x$v" }
    val webview = Transport.webviewCount.get().takeIf { it > 0 }?.let { " + $it webview request(s) [$wvKeys${if (Transport.webviewKeys.toSet().size > 6) ", ..." else ""}]" }.orEmpty()
    System.err.println("-- ${Transport.requestCount.get()} request(s)${if (byKey.isEmpty()) "" else " [$byKey]"}$webview, ${ms}ms in source code + transport")
    if (FixtureServer.started) System.err.println(FixtureServer.summary())
    WebViewBridge.pullCookies()
    HarnessCookieJar.save()
    WebViewBridge.pullStorage()
    WebStorage.save()
    WebViewBridge.shutdown()
    System.out.flush()
    exitProcess(code)
}

/** The missing class name (e.g. "android/webkit/WebView") if [e] or a cause is a NoClassDefFoundError for an Android class. */
private fun missingAndroidClass(e: Throwable): String? = generateSequence(e) { it.cause }
    .filterIsInstance<NoClassDefFoundError>()
    .mapNotNull { it.message?.replace('.', '/') }
    .firstOrNull { it.startsWith("android/") || it.startsWith("androidx/") }

private fun die(msg: String, code: Int = 2): Nothing {
    System.err.println(msg)
    exitProcess(code)
}

/** "A-B" as a range, or null. */
private fun range(v: String): IntRange? = Regex("""(\d{1,6})-(\d{1,6})""").matchEntire(v)?.destructured
    ?.let { (a, b) -> a.toInt()..b.toInt() }?.takeIf { !it.isEmpty() }

private fun loadSources(cls: String): List<Source> {
    val c = Class.forName(cls)
    val inst = c.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
    return when (inst) {
        is SourceFactory -> inst.createSources()
        is Source -> listOf(inst)
        else -> die("$cls is neither a Source nor a SourceFactory")
    }
}

private fun pickSource(sources: List<Source>, sel: String?): Source {
    if (sel == null) {
        val pick = sources.firstOrNull { (it as? CatalogueSource)?.lang == "en" } ?: sources.first()
        if (sources.size > 1) System.err.println("(${sources.size} sources; using ${pick.name} (${(pick as? CatalogueSource)?.lang}). Pick with --source <name|lang|id>, list with `sources`)")
        return pick
    }
    return sources.firstOrNull { it.name.equals(sel, true) || it.id.toString() == sel || (it as? CatalogueSource)?.lang == sel }
        ?: die("no source matches '$sel': " + sources.joinToString { "${it.name}/${(it as? CatalogueSource)?.lang}/${it.id}" })
}

private fun Source.base() = (this as? HttpSource)?.baseUrl

private suspend fun run(source: Source, all: List<Source>, o: Opts): Int {
    val args = o.rest
    val cmd = args[0]
    fun arg(n: Int) = args.getOrNull(n) ?: die("$cmd: missing argument #$n\n$USAGE")
    fun page(n: Int) = o.page ?: args.getOrNull(n)?.toInt() ?: 1
    System.err.println("source: ${source.name} (${(source as? CatalogueSource)?.lang}) id=${source.id} ${source.base().orEmpty()}")
    appView = PreviewView.app(source)

    when (cmd) {
        "sources" -> emit(o, buildJsonArray {
            all.forEach { add(buildJsonObject { put("name", it.name); put("lang", (it as? CatalogueSource)?.lang); put("id", it.id); put("baseUrl", it.base()) }) }
        }) { all.joinToString("\n") { "${it.name}\t${(it as? CatalogueSource)?.lang}\t${it.id}\t${it.base()}" } }
        "popular" -> listing(o, { page(1) }) { source.getPopularManga(it) }
        "latest" -> listing(o, { page(1) }) { source.getLatestUpdates(it) }
        "search" -> buildFilters(source, o).let { filters -> listing(o, { page(2) }) { source.getSearchManga(it, arg(1), filters) } }
        "url" -> listing(o, { page(2) }) { source.getSearchManga(it, arg(1), source.getFilterList()) }
        "manga", "details", "chapters" -> {
            val stored = storedManga(cmd, args.drop(2), o.genre)
            val manga = stored.applyTo(resolveManga(source, arg(1), stored.title))
            // The app passes the description it stored: one that comes back with text added grows on every refresh
            if (cmd != "chapters") manga.description = STORED_DESCRIPTION
            val update = source.getMangaUpdate(manga, stored.chapters, cmd != "chapters", cmd != "details")
            val (details, chapters) = PreviewView.values(update)
            val repeats = details.description?.let { STORED_DESCRIPTION in it && it.trim() != STORED_DESCRIPTION } == true
            details.description = details.description?.replace(STORED_DESCRIPTION, "")?.trim()?.ifEmpty { null }
            if (repeats) System.err.println("ext-run: WARN description: text was added to the stored description, so every refresh adds it again; set description from the site (null when it has none)")
            printManga(o, details, chapters.takeIf { cmd != "details" }, PreviewView.related(update))
        }
        "pages" -> {
            val chapter = SChapter.create().apply {
                url = stripBase(source, arg(1))
                name = o.name ?: "ext-run"
                args.getOrNull(2)?.let { memo = Json.parseToJsonElement(it) as JsonObject }
            }
            if (o.music != null && !PreviewView.hasMusicApi) die("pages --music: the app has no page music (Page.musicKey, HttpSource.musicRequest); use --app preview")
            val pages = source.getPageList(chapter)
            val n = o.images ?: (0..1).takeIf { !System.getenv("EXT_RUN_SAVE_IMAGES").isNullOrEmpty() }
            // Images as the reader loads them; a bad one is reported with the page list and fails the run.
            val check = n?.let {
                val warnings = mutableListOf<String>()
                val loaded = runCatching { loadPageImages(source, pages, warnings, n, o.parallel) }
                ImageCheck(loaded.getOrNull(), loaded.exceptionOrNull()?.let { "${it::class.simpleName}: ${it.message}" }, warnings)
            }
            val music = o.music?.let { m ->
                val loaded = runCatching { loadMusic(source, pages, m) }
                MusicCheck(loaded.getOrNull(), loaded.exceptionOrNull()?.let { "${it::class.simpleName}: ${it.message}" })
            }
            printPages(o, source, pages, check, music)
            if (check?.error != null || music?.error != null || music?.tracks?.any { (it as JsonObject)["error"] != null } == true) return 1
        }
        "filters" -> {
            printFilters(o, buildFilters(source, o))
        }
        "related" -> {
            val stored = storedManga(cmd, args.drop(2), o.genre)
            val manga = stored.applyTo(resolveManga(source, arg(1), stored.title))
            printPage(o, MangasPage((source as CatalogueSource).fetchRelatedMangaList(manga), false))
        }
        "covers" -> return covers(source, o, args.drop(1))
        "sync" -> return sync(source, o, args.drop(1))
        "smoke" -> return runSmoke(source, args.getOrNull(1))
        "browse" -> return browse(source, args.getOrNull(1))
        else -> die("unknown command '$cmd'\n$USAGE")
    }
    return 0
}

// ---------- browse: a WebView held open to log in or pass a check, its cookies kept for later runs ----------

/**
 * Opens [urlArg] (default: the source's baseUrl) in a WebView of the sidecar, as the user opens the source's site in
 * the app's WebView screen, and holds it until `ext-run resume`. Its cookies go into the jar (kept in `--cookies FILE`),
 * and a cf_clearance it earned is kept with the browser's UA like a solved challenge (CfClearances).
 */
private fun browse(source: Source, urlArg: String?): Int {
    val url = urlArg ?: source.base() ?: die("browse: give a url (the source has no baseUrl)")
    val app = Injekt.get<android.app.Application>()
    val view = MainThread.executor.submit<android.webkit.WebView> {
        // A site that turns away other languages (a redirect, a block) gets the source's, on every request of the page.
        (source as? HttpSource)?.headers?.get("Accept-Language")?.let { WebViewGlue.originHeaders += WebViewGlue.OriginHeader("Accept-Language", it, listOf("*")) }
        android.webkit.WebView(app).apply {
            harnessOwned = true // never served from or recorded into fixtures
            if (Harness.userAgentGiven) getSettings().userAgentString = Harness.userAgent
            getSettings().javaScriptEnabled = true
            getSettings().domStorageEnabled = true
            loadUrl(url)
        }
    }.get()
    if (System.getenv("EXT_RUN_COOKIES").isNullOrEmpty()) {
        System.err.println("  ! browse without --cookies FILE: only cf_clearance is kept after this run, a login (cookies, localStorage) is lost")
    }
    val hold = Hold.announce(view, "browse: log in or pass the site's checks, then resume")
    Hold.await(hold)
    val last = view.getUrl()
    WebViewBridge.cookiesOf(view)
    MainThread.executor.submit { view.destroy() }.get()
    listOfNotNull(url, last).mapNotNull { it.toHttpUrlOrNull() }.distinctBy { it.host }.forEach(CfClearances::solved)
    val kept = HarnessCookieJar.all().filter { it.expiresAt > System.currentTimeMillis() }
    kept.groupBy { it.domain }.toSortedMap().forEach { (domain, cs) ->
        System.err.println("cookies: $domain: ${cs.map { it.name }.distinct().sorted().joinToString(", ")}")
    }
    WebStorage.snapshot().toSortedMap().forEach { (origin, items) ->
        if ((items as JsonObject).isNotEmpty()) System.err.println("localStorage: $origin: ${items.keys.sorted().joinToString(", ")}")
    }
    System.err.println(
        if (System.getenv("EXT_RUN_COOKIES").isNullOrEmpty()) {
            "browse: done; cf_clearance (if any) is kept for this exit, other cookies and localStorage are dropped"
        } else {
            "browse: done; ${kept.size} cookie(s) and localStorage kept: run with the same --cookies FILE to use them"
        },
    )
    return 0
}

// ---------- --filter: set filters the way a user does in the filter sheet ----------

// KeiSource fetches filter data in the background and caches it; waiting for that cache lets the fetched
// lists (genres, ...) be checked and used here instead of on a device.
private fun waitForFilterData(source: Source) {
    source.getFilterList() // starts the fetch
    val cache = Harness.dataDir.resolve("cache/source_${source.id}/filters.json.zst")
    val deadline = System.currentTimeMillis() + 60_000
    while (!cache.exists() && System.currentTimeMillis() < deadline && !filterFetchFailed(source)) Thread.sleep(250)
    if (!cache.exists()) System.err.println("filters: no fetched filter data (fetchFilterData failed or took over 60 s, or the source doesn't fetch filters)")
}

/** KeiSource's protected `supportsFilterFetching`: does the source build its filters from fetched data. */
private fun supportsFilterFetching(source: Source): Boolean = keiSourceMember(source) { c ->
    c.getDeclaredMethod("getSupportsFilterFetching").apply { isAccessible = true }.invoke(source) as Boolean
} ?: false

/** KeiSource counts failed background fetches; the first failure ends the wait (the app would show the hint). */
private fun filterFetchFailed(source: Source): Boolean = keiSourceMember(source) { c ->
    (c.getDeclaredField("filterFetchAttemptCount").apply { isAccessible = true }.get(source) as java.util.concurrent.atomic.AtomicInteger).get() > 0
} ?: false

private fun <T> keiSourceMember(source: Source, get: (Class<*>) -> T): T? =
    generateSequence<Class<*>>(source.javaClass) { it.superclass }.firstOrNull { it.name == "keiyoushi.source.KeiSource" }
        ?.let { runCatching { get(it) }.getOrNull() }

private class FilterSpecMiss(message: String) : Exception(message)

/**
 * The filter list with every --filter applied. A spec that names something the list doesn't have, on a
 * source that fetches its filters, waits for the fetched filters and applies all specs to those: the
 * app's sheet shows them once the background fetch is done (or after Reset).
 */
private fun buildFilters(source: Source, o: Opts): FilterList {
    if (o.fetchFilters) waitForFilterData(source)
    var list = source.getFilterList()
    val set = try {
        o.filterSpecs.map { applyFilter(list, it) }
    } catch (e: FilterSpecMiss) {
        if (o.fetchFilters || !supportsFilterFetching(source)) die(e.message!!)
        System.err.println("filters: not in the initial list, waiting for the source's fetched filters (${e.message})")
        o.fetchFilters = true
        waitForFilterData(source)
        list = source.getFilterList()
        try {
            o.filterSpecs.map { applyFilter(list, it) }
        } catch (e: FilterSpecMiss) {
            die(e.message!!)
        }
    }
    if (set.isNotEmpty()) System.err.println("filters set: " + set.joinToString(" · "))
    return list
}

private fun Filter<*>.kind() = generateSequence<Class<*>>(this::class.java) { it.superclass }
    .firstOrNull { it.enclosingClass == Filter::class.java }?.simpleName ?: "?"

private fun <T> pick(what: String, items: List<T>, name: (T) -> String, want: String): T {
    items.filter { name(it).trim().equals(want, true) }.singleOrNull()?.let { return it }
    val hits = items.filter { name(it).contains(want, true) }
    return hits.singleOrNull() ?: throw FilterSpecMiss(
        "--filter: ${if (hits.isEmpty()) "no" else "${hits.size} matching"} $what '$want'; " +
            (if (hits.isEmpty()) items else hits).joinToString(limit = 40) { "\"${name(it).trim()}\"" },
    )
}

private fun Filter.Group<*>.items() = state.filterIsInstance<Filter<*>>()

/** Applies one --filter spec to [list] and returns what it set, e.g. `Status=Ongoing (Select #2)`. */
private fun applyFilter(list: List<Filter<*>>, spec: String): String {
    val neg = spec.startsWith("!")
    val body = spec.removePrefix("!")
    val name = body.substringBefore('=').trim()
    var value: String? = if ('=' in body) body.substringAfter('=').trim() else null
    val settable = list.filter { it !is Filter.Header && it !is Filter.Separator }
    val named = (settable + settable.filterIsInstance<Filter.Group<*>>().flatMap { it.items() }).any { it.name.trim().equals(name, true) }
    val target: Filter<*> = if ('/' in name && !named) {
        val group = pick("group", settable.filterIsInstance<Filter.Group<*>>(), { it.name }, name.substringBefore('/').trim())
        pick("item in \"${group.name}\"", group.items(), { it.name }, name.substringAfter('/').trim())
    } else {
        val top = settable.filter { it.name.trim().equals(name, true) }.singleOrNull()
            ?: settable.filter { it.name.contains(name, true) }.singleOrNull()
        when {
            top is Filter.Group<*> && value != null ->
                pick("item in \"${top.name}\"", top.items(), { it.name }, value).also { value = null }
            top != null -> top
            else -> pick("filter or group item", settable.filterIsInstance<Filter.Group<*>>().flatMap { it.items() } + settable, { it.name }, name)
        }
    }
    @Suppress("UNCHECKED_CAST")
    val f = target as Filter<Any?>
    fun need() = value ?: die("--filter $spec: ${target.kind()} \"${target.name}\" needs =<value>")
    when (target) {
        is Filter.Select<*> -> {
            val v = need()
            f.state = if (v.startsWith("#")) v.drop(1).toInt() else target.values.indexOf(pick("option of \"${target.name}\"", target.values.toList(), { it.toString() }, v))
        }
        is Filter.Sort -> {
            val v = need()
            val asc = v.endsWith(":asc", true)
            val opt = v.substringBeforeLast(':').takeIf { v.endsWith(":asc", true) || v.endsWith(":desc", true) } ?: v
            f.state = Filter.Sort.Selection(target.values.indexOf(pick("option of \"${target.name}\"", target.values.toList(), { it }, opt)), asc)
        }
        is Filter.Text -> f.state = need()
        is Filter.CheckBox -> f.state = when (value?.lowercase()) {
            null -> !neg
            "true", "on", "yes", "1", "include" -> true
            "false", "off", "no", "0", "exclude" -> false
            else -> die("--filter $spec: CheckBox takes true/false")
        }
        is Filter.TriState -> f.state = when (value?.lowercase()) {
            null -> if (neg) Filter.TriState.STATE_EXCLUDE else Filter.TriState.STATE_INCLUDE
            "include", "true", "on", "1" -> Filter.TriState.STATE_INCLUDE
            "exclude", "false", "off", "2" -> Filter.TriState.STATE_EXCLUDE
            "ignore", "0" -> Filter.TriState.STATE_IGNORE
            else -> die("--filter $spec: TriState takes include/exclude/ignore")
        }
        is Filter.Group<*> -> die("--filter $spec: \"${target.name}\" is a Group; use Group=Item or Group/Item")
        else -> die("--filter $spec: can't set a ${target.kind()}")
    }
    val shown = when (target) {
        is Filter.Select<*> -> "${target.values.getOrNull(target.state)} #${target.state}"
        is Filter.Sort -> target.state?.let { "${target.values[it.index]} ${if (it.ascending) "asc" else "desc"}" }
        is Filter.TriState -> when (target.state) { 1 -> "include"; 2 -> "exclude"; else -> "ignore" }
        else -> target.state.toString()
    }
    return "${target.name.trim()}=$shown (${target.kind()})"
}

private fun stripBase(source: Source, u: String): String {
    val base = source.base() ?: return u
    // Only on a boundary: https://site.com must not eat the start of https://site.com.cdn/...
    val rest = u.removePrefix(base).takeIf { it != u } ?: return u
    return if (rest.isEmpty() || rest[0] in "/?#") rest.ifEmpty { "/" } else u
}

private const val STORED_DESCRIPTION = "(ext-run: stored description)"

/** What the app has stored for a manga besides its url: `manga <url> [title] [memo] [chapters]`, told apart by shape. */
private class StoredManga(val title: String?, val memo: JsonObject?, val chapters: List<SChapter>, val genre: String?) {
    fun applyTo(m: SManga): SManga = m.apply {
        this@StoredManga.genre?.let { genre = it }
        this@StoredManga.title?.let { title = it }
        this@StoredManga.memo?.let { memo = it }
    }
}

private fun storedManga(cmd: String, extra: List<String>, genre: String?): StoredManga {
    var title: String? = null
    var memo: JsonObject? = null
    var chapters: List<SChapter> = emptyList()
    for (a in extra) {
        val json = a.trimStart().takeIf { it.startsWith("{") || it.startsWith("[") }?.let {
            runCatching { Json.parseToJsonElement(a) }.getOrElse { die("$cmd: '$a' isn't valid JSON (a memo object or a chapter array)") }
        }
        when (json) {
            is JsonObject -> memo = json
            is JsonArray -> chapters = json.mapIndexed { i, e ->
                val c = e as? JsonObject ?: die("$cmd: chapter #${i + 1} isn't an object")
                fun str(k: String) = (c[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
                SChapter.create().apply {
                    url = str("url") ?: die("$cmd: chapter #${i + 1} has no url")
                    name = str("name") ?: url
                    (c["chapter_number"] as? JsonPrimitive)?.content?.toFloatOrNull()?.let { chapter_number = it }
                    scanlator = str("scanlator")
                    (c["date_upload"] as? JsonPrimitive)?.content?.toLongOrNull()?.let { date_upload = it }
                    (c["memo"] as? JsonObject)?.let { this.memo = it }
                }
            }
            else -> if (title == null) title = a else die("$cmd: two titles given ('$title', '$a')")
        }
    }
    return StoredManga(title, memo, chapters, genre)
}

/**
 * A manga known only by its url. The app's stored manga always has a title, and core's KeiSource reads it, so the
 * last path segment stands in for it; a source that looks the series up by title needs the real one passed.
 */
private fun bareManga(url: String, title: String? = null): SManga = SManga.create().apply {
    this.url = url
    this.title = title ?: url.substringBefore('?').substringBefore('#').split('/').lastOrNull { it.isNotEmpty() } ?: url
    if (title == null) System.err.println("ext-run: no title for $url, using '${this.title}'; pass `<url> 'The Title'` if the source reads it")
}

// An http(s) URL goes through URL search and keeps the SManga it returns (memo included), as the app does.
private suspend fun resolveManga(source: Source, arg: String, title: String? = null): SManga {
    if (!arg.startsWith("http://") && !arg.startsWith("https://")) return bareManga(arg, title)
    val found = source.getSearchManga(1, arg, source.getFilterList()).mangas.firstOrNull()
    if (found != null) {
        System.err.println("resolved $arg -> manga.url=${found.url}")
        return found
    }
    val path = stripBase(source, arg).also { System.err.println("URL search found nothing; using path $it") }
    return bareManga(path, title)
}

// ---------- output ----------

private inline fun <T> safe(block: () -> T): T? = try {
    block()
} catch (_: UninitializedPropertyAccessException) {
    null
}

private val statusNames = mapOf(0 to "UNKNOWN", 1 to "ONGOING", 2 to "COMPLETED", 3 to "LICENSED", 4 to "PUBLISHING_FINISHED", 5 to "CANCELLED", 6 to "ON_HIATUS") +
    PreviewView.statusNames

private fun SManga.toJson() = buildJsonObject {
    put("url", safe { url })
    put("title", safe { title })
    put("thumbnail_url", thumbnail_url)
    put("author", author)
    put("artist", artist)
    put("status", statusNames[status] ?: status.toString())
    put("genre", genre)
    put("description", description)
    put("update_strategy", update_strategy.name)
    put("initialized", initialized)
    PreviewView.manga(this@toJson).forEach { (k, v) -> put(k, v) }
    if (memo.isNotEmpty()) put("memo", memo)
}

private fun SChapter.toJson() = buildJsonObject {
    put("url", safe { url })
    put("name", safe { name })
    put("chapter_number", chapter_number)
    put("scanlator", scanlator)
    put("date_upload", date_upload)
    if (date_upload > 0) put("date", Instant.ofEpochMilli(date_upload).toString())
    PreviewView.chapter(this@toJson).forEach { (k, v) -> put(k, v) }
    if (memo.isNotEmpty()) put("memo", memo)
}

private val pretty = Json { prettyPrint = true }

/** What the app shows of the source (`--app`, preview API branches; PreviewView.app), else null. */
private var appView: JsonObject? = null

private fun emit(o: Opts, json: JsonElement, text: () -> String) {
    val app = appView
    if (app == null) {
        println(if (o.json) pretty.encodeToString(JsonElement.serializer(), json) else text())
        return
    }
    if (o.json) {
        println(pretty.encodeToString(JsonElement.serializer(), if (json is JsonObject) JsonObject(mapOf("app" to app) + json) else json))
    } else {
        println("app:         " + app.entries.joinToString(" ") { (k, v) -> "$k=${PreviewView.text(v)}" } + "\n" + text())
    }
}

private fun <T> window(list: List<T>, o: Opts, head: Int = o.limit, tail: Int = 0): List<Pair<Int, T>?> {
    val indexed = list.mapIndexed { i, t -> i to t }
    if (o.all || list.size <= head + tail) return indexed
    return indexed.take(head) + listOf(null) + indexed.takeLast(tail)
}

/** Loads and prints a listing: one page, or with --pages A-B those in order on this source instance until one is the last, as scrolling does. */
private suspend fun listing(o: Opts, page: () -> Int, load: suspend (Int) -> MangasPage) {
    val range = o.pages ?: return printPage(o, load(page()))
    val loaded = mutableListOf<Pair<Int, MangasPage>>()
    for (n in range) {
        System.err.println("page $n:")
        loaded += n to load(n)
        if (!loaded.last().second.hasNextPage) break
    }
    printPage(o, MangasPage(loaded.flatMap { it.second.mangas }, loaded.last().second.hasNextPage), loaded)
}

private fun printPage(o: Opts, page: MangasPage, parts: List<Pair<Int, MangasPage>> = emptyList()) {
    val warn = mutableListOf<String>()
    page.mangas.count { safe { it.title }.isNullOrBlank() }.takeIf { it > 0 }?.let { warn += "$it without title" }
    page.mangas.count { safe { it.url }.isNullOrBlank() }.takeIf { it > 0 }?.let { warn += "$it without url" }
    page.mangas.count { it.thumbnail_url.isNullOrBlank() }.takeIf { it > 0 }?.let { warn += "$it without thumbnail" }
    page.mangas.groupingBy { safe { it.url } }.eachCount().filter { it.value > 1 }.size.takeIf { it > 0 }?.let { warn += "$it duplicate urls" }
    emit(
        o,
        buildJsonObject {
            put("count", page.mangas.size)
            put("hasNextPage", page.hasNextPage)
            put("warnings", JsonArray(warn.map(::JsonPrimitive)))
            if (parts.isNotEmpty()) put("perPage", JsonArray(parts.map { (n, p) -> buildJsonObject { put("page", n); put("count", p.mangas.size); put("hasNextPage", p.hasNextPage) } }))
            put("mangas", JsonArray(page.mangas.map { it.toJson() }))
        },
    ) {
        buildString {
            appendLine("${page.mangas.size} manga, hasNextPage=${page.hasNextPage}")
            parts.forEach { (n, p) -> appendLine("  page $n: ${p.mangas.size} manga, hasNextPage=${p.hasNextPage}") }
            if (warn.isNotEmpty()) appendLine("WARN: ${warn.joinToString()}")
            window(page.mangas, o).forEach { e ->
                if (e == null) appendLine("  ... (${page.mangas.size - o.limit} more, --all)") else {
                    val (i, m) = e
                    appendLine("%3d. %s\n     url=%s\n     thumb=%s".format(i + 1, safe { m.title }, safe { m.url }, m.thumbnail_url))
                }
            }
        }.trimEnd()
    }
}

private fun printManga(o: Opts, m: SManga, chapters: List<SChapter>?, related: Pair<Boolean, List<SManga>?> = false to null) {
    val warn = mutableListOf<String>()
    if (chapters != null) {
        chapters.count { it.chapter_number < 0 }.takeIf { it > 0 }?.let { warn += "$it chapters with chapter_number=-1" }
        chapters.count { it.date_upload == 0L }.takeIf { it > 0 }?.let { warn += "$it chapters with date_upload=0" }
        chapters.count { safe { it.name }.isNullOrBlank() }.takeIf { it > 0 }?.let { warn += "$it chapters without name" }
        chapters.groupingBy { safe { it.url } }.eachCount().filter { it.value > 1 }.size.takeIf { it > 0 }?.let { warn += "$it duplicate chapter urls" }
    }
    val scanlators = chapters?.groupingBy { it.scanlator ?: "<none>" }?.eachCount()
    emit(
        o,
        buildJsonObject {
            put("manga", m.toJson())
            if (chapters != null) {
                put("chapterCount", chapters.size)
                put("scanlators", buildJsonObject { scanlators!!.forEach { (k, v) -> put(k, v) } })
                put("warnings", JsonArray(warn.map(::JsonPrimitive)))
                put("chapters", JsonArray(chapters.map { it.toJson() }))
            }
            if (related.first) put("related", related.second?.let { l -> JsonArray(l.map { it.toJson() }) } ?: kotlinx.serialization.json.JsonNull)
        },
    ) {
        buildString {
            appendLine("title:       ${safe { m.title }}")
            appendLine("url:         ${safe { m.url }}")
            appendLine("thumbnail:   ${m.thumbnail_url}")
            appendLine("author:      ${m.author}")
            appendLine("artist:      ${m.artist}")
            appendLine("status:      ${statusNames[m.status] ?: m.status}")
            appendLine("genre:       ${m.genre}")
            PreviewView.manga(m).forEach { (k, v) -> appendLine("$k:".padEnd(12) + " " + PreviewView.text(v)) }
            if (related.first) appendLine("related:     " + (related.second?.let { l -> "${l.size}" + l.take(5).joinToString(", ", " (", if (l.size > 5) ", ...)" else ")") { safe { it.title }.toString() }.takeIf { l.isNotEmpty() }.orEmpty() } ?: "null"))
            appendLine("initialized: ${m.initialized}")
            appendLine("description:\n" + (m.description ?: "null").prependIndent("  "))
            if (chapters != null) {
                appendLine("chapters:    ${chapters.size}")
                appendLine("scanlators:  " + scanlators!!.entries.joinToString { "${it.key}=${it.value}" })
                if (warn.isNotEmpty()) appendLine("WARN: ${warn.joinToString()}")
                window(chapters, o, head = minOf(o.limit, 8), tail = 5).forEach { e ->
                    if (e == null) appendLine("  ...") else {
                        val (i, c) = e
                        val date = if (c.date_upload > 0) Instant.ofEpochMilli(c.date_upload).toString().take(10) else "-"
                        appendLine("%4d. [%s] #%s %s | %s | %s".format(i + 1, date, c.chapter_number, safe { c.name }, c.scanlator, safe { c.url }) +
                            PreviewView.brief(PreviewView.chapter(c)).let { if (it.isEmpty()) "" else " | $it" })
                    }
                }
            }
        }.trimEnd()
    }
}

/** `pages --images N`: what loading the first N images gave. */
private class ImageCheck(val images: JsonArray?, val error: String?, val warnings: List<String>)

/** `pages --music N`: what fetching the first N tracks gave. */
private class MusicCheck(val tracks: JsonArray?, val error: String?)

private fun printPages(o: Opts, source: Source, pages: List<Page>, check: ImageCheck? = null, music: MusicCheck? = null) {
    val noUrl = pages.count { it.imageUrl.isNullOrBlank() && it.url.isBlank() }
    // HttpUrl, not URI: a fragment the source appends (data for its interceptor, "#<url>|false|0") isn't URI-legal.
    val hosts = pages.mapNotNull { (it.imageUrl ?: it.url).takeIf(String::isNotBlank)?.let { u -> u.toHttpUrlOrNull()?.host ?: runCatching { java.net.URI(u).host }.getOrNull() } }
        .groupingBy { it }.eachCount()
    val headers = (source as? HttpSource)?.let { s ->
        pages.firstOrNull { !it.imageUrl.isNullOrBlank() }?.let { p -> runCatching { s.harnessImageRequest(p).headers }.getOrNull() }
    }
    val tracks = musicRuns(pages)
    emit(
        o,
        buildJsonObject {
            put("count", pages.size)
            put("hosts", buildJsonObject { hosts.forEach { (k, v) -> put(k, v) } })
            headers?.let { h -> put("imageRequestHeaders", buildJsonObject { h.forEach { (k, v) -> put(k, v) } }) }
            put(
                "pages",
                buildJsonArray {
                    pages.forEach { p -> add(buildJsonObject { put("index", p.index); put("url", p.url); put("imageUrl", p.imageUrl); PreviewView.page(p).forEach { (k, v) -> put(k, v) } }) }
                },
            )
            check?.images?.let { put("images", it) }
            check?.error?.let { put("imageError", it) }
            check?.warnings?.takeIf { it.isNotEmpty() }?.let { w -> put("imageWarnings", JsonArray(w.map(::JsonPrimitive))) }
            music?.tracks?.let { put("music", it) }
            music?.error?.let { put("musicError", it) }
        },
    ) {
        buildString {
            appendLine("${pages.size} pages; hosts: " + hosts.entries.joinToString { "${it.key}=${it.value}" })
            if (noUrl > 0) appendLine("WARN: $noUrl pages with neither imageUrl nor url")
            if (pages.any { it.imageUrl == null && it.url.isNotBlank() }) appendLine("note: pages with url but no imageUrl need getImageUrl() (not called here)")
            headers?.let { appendLine("imageRequest headers: " + it.joinToString { (k, v) -> "$k: $v" }) }
            if (tracks.any { it.first != null }) appendLine("music: " + tracks.joinToString { (k, r) -> "${r.first}-${r.last}=${k ?: "none"}" })
            window(pages, o, head = minOf(o.limit, 5), tail = 3).forEach { e ->
                if (e == null) appendLine("  ...") else appendLine("%4d. %s".format(e.second.index, e.second.imageUrl ?: "url=" + e.second.url) +
                    PreviewView.brief(PreviewView.page(e.second)).let { if (it.isEmpty()) "" else "  $it" })
            }
            check?.images?.forEach { appendLine("image: $it") }
            check?.error?.let { appendLine("IMAGE FAILED: $it") }
            check?.warnings?.forEach { appendLine("WARN: $it") }
            music?.tracks?.forEach { t ->
                t as JsonObject
                fun f(k: String) = t[k]?.let(PreviewView::text)
                appendLine(
                    "music: key=${f("musicKey")} pages ${f("pages")}" + (if (t["repeat"] != null) " (repeat)" else "") +
                        " musicRequest ${f("musicRequestMs")}ms" + (t["error"]?.let { " FAILED: ${PreviewView.text(it)}" } ?: ""),
                )
                t["request"]?.let { appendLine("  -> ${f("method")} ${f("url")} (on the wire)"); (it as JsonObject).forEach { (k, v) -> appendLine("     $k: ${PreviewView.text(v)}") } }
                t["status"]?.let { appendLine("  <- ${f("status")} ${f("contentType")} length=${f("contentLength")} read=${f("bytesRead")} magic=${f("magic")} ${f("fetchMs")}ms" + (t["contentRange"]?.let { " range=${PreviewView.text(it)}" } ?: "")) }
            }
            music?.error?.let { appendLine("MUSIC FAILED: $it") }
        }.trimEnd()
    }
}

/** The filter's state when it isn't the default-looking one, for the readable `filters` listing. */
private fun stateText(f: Filter<*>): String = when (f) {
    is Filter.Select<*> -> " selected=\"${f.values.getOrNull(f.state)}\""
    is Filter.Sort -> f.state?.let { " sort=\"${f.values.getOrNull(it.index)}\" ${if (it.ascending) "asc" else "desc"}" } ?: ""
    is Filter.Text -> if (f.state.isNotEmpty()) " text=\"${f.state}\"" else ""
    is Filter.CheckBox -> if (f.state) " on" else ""
    is Filter.TriState -> when (f.state) { 1 -> " include"; 2 -> " exclude"; else -> "" }
    is Filter.Group<*> -> f.items().filter { stateText(it).isNotEmpty() }.takeIf { it.isNotEmpty() }
        ?.let { set -> " set=[" + set.joinToString { it.name.trim() + stateText(it) } + "]" } ?: ""
    else -> ""
}

private fun printFilters(o: Opts, filters: List<Filter<*>>) {
    fun desc(f: Filter<*>): JsonObject = buildJsonObject {
        put("type", generateSequence<Class<*>>(f::class.java) { it.superclass }.firstOrNull { it.enclosingClass == Filter::class.java }?.simpleName ?: "?")
        put("class", f::class.java.simpleName)
        put("name", f.name)
        when (f) {
            is Filter.Select<*> -> put("values", JsonArray(f.values.map { JsonPrimitive(it.toString()) }))
            is Filter.Sort -> put("values", JsonArray(f.values.map(::JsonPrimitive)))
            is Filter.Group<*> -> put("items", JsonArray(f.state.filterIsInstance<Filter<*>>().map { desc(it) }))
            else -> {}
        }
        if (f !is Filter.Group<*>) put("state", f.state.toString())
    }
    val arr = JsonArray(filters.map { desc(it) })
    emit(o, arr) {
        filters.joinToString("\n") { f ->
            val d = desc(f)
            "- ${d["type"]!!.toString().trim('"')} ${f::class.java.simpleName} \"${f.name}\"" +
                ((d["values"] as? JsonArray)?.let { v ->
                    " values=${v.size} [" + v.take(6).joinToString { it.toString().trim('"') } + (if (v.size > 6) ", ..." else "") + "]"
                } ?: "") +
                ((d["items"] as? JsonArray)?.let { " items=${it.size}" } ?: "") + stateText(f)
        }
    }
}

// ---------- smoke: the whole reader path once, for an unattended monitor ----------

/** One user-facing operation of a smoke run. `ok` mirrors [status] for older readers: pass = true, fail = false, skip = null. */
private class SmokeStep(val name: String) {
    var status = "fail"
    var ms = 0L
    var detail: JsonObject = JsonObject(emptyMap())
    var reason: String? = null
    var error: String? = null
    var errorFrames: List<String> = emptyList()

    fun toJson() = buildJsonObject {
        put("step", name)
        put("status", status)
        put("ok", when (status) { "pass" -> true; "fail" -> false; else -> null })
        put("ms", ms)
        reason?.let { put("reason", it) }
        if (detail.isNotEmpty()) put("detail", detail)
        error?.let { put("error", it) }
        if (errorFrames.isNotEmpty()) put("errorFrames", JsonArray(errorFrames.map(::JsonPrimitive)))
    }
}

/** Thrown inside an op to record it as skipped (e.g. the source has no latest list), not failed. */
private class SkipOp(val reason: String) : Exception(reason)

/** The op smoke is in, for its time limit. */
@Volatile private var runningStep = "browse"

/** Runs [block] as one op: pass with its result, fail on an exception (null), skip on [SkipOp] (null). */
private suspend fun <T> smokeStep(source: Source, name: String, steps: MutableList<SmokeStep>, block: suspend (SmokeStep) -> T): T? {
    val s = SmokeStep(name)
    runningStep = name
    val t0 = System.nanoTime()
    val result = try {
        block(s).also { s.status = "pass" }
    } catch (e: SkipOp) {
        s.status = "skip"
        s.reason = e.reason
        null
    } catch (e: Throwable) {
        s.error = "${e::class.qualifiedName}: ${e.message}"
        s.errorFrames = extensionFrames(source, e)
        null
    }
    s.ms = (System.nanoTime() - t0) / 1_000_000
    steps += s
    return result
}

/** Records [name] as skipped without running anything: a dependency it needs isn't available. */
private fun skipStep(name: String, steps: MutableList<SmokeStep>, reason: String) {
    steps += SmokeStep(name).apply { status = "skip"; this.reason = reason }
}

/** Up to 3 stack frames in extension code (the source's package, lib-multisrc, lib modules, core), from [e] and its causes. */
private fun extensionFrames(source: Source, e: Throwable): List<String> {
    val prefixes = listOf(source::class.java.packageName + ".", "eu.kanade.tachiyomi.multisrc.", "eu.kanade.tachiyomi.lib.", "keiyoushi.")
    return generateSequence(e) { it.cause }.take(5)
        .flatMap { it.stackTrace.asSequence() }
        .filter { f -> prefixes.any { f.className.startsWith(it) } && !f.className.startsWith("keiyoushi.extrun.") }
        .map { it.toString() }
        .distinct()
        .take(3)
        .toList()
}

private fun collectMangaWarnings(mangas: List<SManga>, warnings: MutableList<String>) {
    mangas.groupingBy { safe { it.url } }.eachCount().filter { it.value > 1 }.size.takeIf { it > 0 }?.let { warnings += "$it duplicate manga urls" }
}

private fun collectChapterWarnings(chapters: List<SChapter>, warnings: MutableList<String>) {
    chapters.count { it.chapter_number < 0 }.takeIf { it > 0 }?.let { warnings += "$it chapters with chapter_number=-1" }
    chapters.count { it.date_upload == 0L }.takeIf { it > 0 }?.let { warnings += "$it chapters with date_upload=0" }
    chapters.groupingBy { safe { it.url } }.eachCount().filter { it.value > 1 }.size.takeIf { it > 0 }?.let { warnings += "$it duplicate chapter urls" }
}

/** sha256 of image responses known to be a host's placeholder instead of the requested image. */
private val KNOWN_PLACEHOLDERS = mapOf<String, String>(
    // images*.imgbox.com, 8091-byte JPEG "Thumbnail Temporarily Unavailable" (2026-10-10, ahottie/doujinshell)
    "c0ff95f9ec7fea007b8236e8efddfcc6c0dfdd56f8e4c38c8ffed8fde655d8a7" to "imgbox's \"Thumbnail Temporarily Unavailable\" placeholder",
    // From Vetle's ext-stats (vetleledaal/keiyoushi-status, wip/ext), used with permission.
    "7b62dcb9f9de701c6721fffbf0f9836f9b76730442e6a4e376b4871b17d69b17" to "imgbox's \"Thumbnail Temporarily Unavailable\" placeholder",
    "dda713ac5393d52bfe89cc0b417c7a195a7603a8a8954ead1ec45f370124ce38" to "Lunar's placeholder for scrapers",
)

/** Smallest width or height a real page has; anything under is an icon or a tracking pixel. */
private const val MIN_PAGE_SIDE = 32

/** A webtoon strip's slices are at least this wide. */
private const val SLICE_WIDTH = 600

/** Spread of every RGB channel over a grid of samples; 8 or less is one flat colour (a blank or placeholder image). */
private fun isSingleColour(img: java.awt.image.BufferedImage): Boolean {
    val lo = intArrayOf(255, 255, 255)
    val hi = intArrayOf(0, 0, 0)
    val steps = 48
    for (yi in 0 until steps) for (xi in 0 until steps) {
        val rgb = img.getRGB(xi * (img.width - 1) / (steps - 1), yi * (img.height - 1) / (steps - 1))
        val c = intArrayOf((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
        for (i in 0..2) { lo[i] = minOf(lo[i], c[i]); hi[i] = maxOf(hi[i], c[i]) }
    }
    return (0..2).all { hi[it] - lo[it] <= 8 }
}

private fun sha256(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

/** Width and height from a RIFF/WEBP header (VP8, VP8L or VP8X chunk), or null if it isn't a well-formed one. */
private fun webpSize(b: ByteArray): Pair<Int, Int>? {
    if (b.size < 30) return null
    fun str(at: Int, n: Int) = String(b, at, n, Charsets.ISO_8859_1)
    fun u8(at: Int) = b[at].toInt() and 0xFF
    fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
    fun u24(at: Int) = u16(at) or (u8(at + 2) shl 16)
    if (str(0, 4) != "RIFF" || str(8, 4) != "WEBP") return null
    return when (str(12, 4)) {
        "VP8 " -> if (u8(23) == 0x9d && u8(24) == 0x01 && u8(25) == 0x2a) (u16(26) and 0x3fff) to (u16(28) and 0x3fff) else null
        "VP8L" -> if (u8(20) == 0x2f) {
            val bits = u8(21) or (u8(22) shl 8) or (u8(23) shl 16) or (u8(24) shl 24)
            ((bits and 0x3fff) + 1) to (((bits shr 14) and 0x3fff) + 1)
        } else null
        "VP8X" -> (u24(24) + 1) to (u24(27) + 1)
        else -> null
    }
}

private val KNOWN_COMICS = listOf(
    "One Piece", "Naruto", "Berserk", "Solo Leveling", "Tower of God", "Chainsaw Man", "Jujutsu Kaisen",
    "Spy x Family", "Attack on Titan", "Vagabond", "Omniscient Reader", "The Beginning After the End",
    "Vinland Saga", "Dragon Ball", "Bleach", "Hunter x Hunter", "One Punch Man", "Demon Slayer", "Tokyo Ghoul",
    "Death Note", "Lookism", "Blue Lock", "Kingdom", "Haikyuu", "My Hero Academia", "Frieren", "Dandadan",
    "Oshi no Ko", "Nano Machine", "The Greatest Estate Developer",
)

/** smoke's picks (search query, titles to open): EXT_RUN_SEED makes them repeatable (compare sets one seed for both sides). */
private val smokeRandom: kotlin.random.Random =
    System.getenv("EXT_RUN_SEED")?.toLongOrNull()?.let { kotlin.random.Random(it) } ?: kotlin.random.Random

/** First two to three words of a title, enough to search with and loose enough to survive punctuation. */
private fun searchWords(title: String): String =
    title.split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotBlank() }.take(3).joinToString(" ").ifBlank { title }

/**
 * Scrolling past the first page, as the app does when page 1 says there's more: null if page 2 is fine,
 * else what's wrong with it. Like Vetle's ext-stats pagination check.
 */
private suspend fun page2Problem(page1: MangasPage, load: suspend () -> MangasPage): String? {
    if (!page1.hasNextPage) return null
    val page2 = try { load() } catch (e: Exception) { return "Page 2 doesn't load: ${e::class.simpleName}: ${e.message}" }
    if (page2.mangas.isEmpty()) return "Page 2 is empty, though page 1 says there's more"
    val urls1 = page1.mangas.mapNotNull { safe { it.url } }.toSet()
    val urls2 = page2.mangas.mapNotNull { safe { it.url } }.toSet()
    return if (urls2.isNotEmpty() && urls1 == urls2) "Page 2 repeats page 1" else null
}

/** A listing whose page 1 works but page 2 doesn't still gives a title to open, so the step fails without losing it. */
private fun markPage2(steps: MutableList<SmokeStep>, loaded: List<SManga>?, problem: String?) {
    if (loaded == null || problem == null) return
    steps.last().apply { status = "fail"; error = problem }
}

/** What a listing op loaded: the entries, for picking a title to open. */
private fun checkListing(page: MangasPage, op: String, warnings: MutableList<String>, s: SmokeStep): List<SManga> {
    check(page.mangas.isNotEmpty()) { "0 manga returned" }
    // The app can't store an entry whose url or title was never set (lateinit), so that fails. A
    // blank one it accepts (single-entry sources often use url ""), so that's a warning, unless
    // every title is blank (an empty-looking list).
    val unset = page.mangas.count { safe { it.title } == null || safe { it.url } == null }
    check(unset == 0) { "$unset of ${page.mangas.size} entries with url or title never set" }
    val blankTitle = page.mangas.count { safe { it.title }!!.isBlank() }
    check(blankTitle < page.mangas.size) { "all ${page.mangas.size} titles are blank" }
    if (blankTitle > 0) warnings += "$blankTitle of ${page.mangas.size} $op entries with a blank title"
    page.mangas.count { safe { it.url }!!.isBlank() }.takeIf { it > 0 }?.let { warnings += "$it of ${page.mangas.size} $op entries with a blank url" }
    collectMangaWarnings(page.mangas, warnings)
    s.detail = buildJsonObject { put("count", page.mangas.size); put("hasNextPage", page.hasNextPage) }
    return page.mangas
}

/**
 * Every user-facing operation once, each with its own status: browse, latest, search, details,
 * chapters, read (page list), pages (2 images through source.client). An op that fails doesn't stop
 * the others; one whose input is missing (no title, no chapter) is skipped. One JSON object, always;
 * exit 0 if no op failed, else 1.
 */
private suspend fun runSmoke(source: Source, mangaArg: String?): Int {
    val steps = mutableListOf<SmokeStep>()
    val warnings = mutableListOf<String>()
    var mangaUrl: String? = null
    var chapterUrl: String? = null
    var untestable: String? = null

    fun finish(): Int {
        val ok = steps.isNotEmpty() && steps.none { it.status == "fail" }
        val json = buildJsonObject {
            put("ok", ok)
            put("source", source.name)
            put("lang", (source as? CatalogueSource)?.lang)
            put("manga", mangaUrl)
            put("chapter", chapterUrl)
            untestable?.let { put("untestable", it) }
            put("steps", JsonArray(steps.map { it.toJson() }))
            Harness.turnstileTicks.get().takeIf { it > 0 }?.let { warnings += "cloudflare checkbox clicked" }
            if (warnings.isNotEmpty()) put("warnings", JsonArray(warnings.map(::JsonPrimitive)))
        }
        println(pretty.encodeToString(JsonElement.serializer(), json))
        return if (ok || (untestable != null && steps.isEmpty())) 0 else 1
    }

    // EXT_RUN_SMOKE_MAX_S: a run still going after this long is reported as it stands, with the op it is in failed. A
    // thread, not withTimeout: extension code blocks (OkHttp execute, Thread.sleep) and wouldn't be cancelled.
    System.getenv("EXT_RUN_SMOKE_MAX_S")?.toLongOrNull()?.let { max ->
        kotlin.concurrent.thread(isDaemon = true, name = "smoke-limit") {
            Thread.sleep(max * 1000)
            steps += SmokeStep(runningStep).apply { error = "java.io.IOException: timeout, still running after ${max / 60} min"; ms = max * 1000 }
            finish()
            System.out.flush()
            Runtime.getRuntime().halt(1)
        }
    }

    // Self-hosted: the baseUrl is the user's own server (blank or loopback until set); no request goes out.
    val base = runCatching { source.base() }.getOrNull()
    val host = base?.toHttpUrlOrNull()?.host
    if (base?.isBlank() == true || host != null && (host == "localhost" || host.startsWith("127.") || host == "::1")) {
        untestable = "Self-hosted, needs your own server to test"
        return finish()
    }

    // 1. browse: the Browse tab (getPopularManga).
    var popularUnsupported = false
    var browsePage2: String? = null
    var latestPage2: String? = null
    val browseMangas = smokeStep(source, "browse", steps) { s ->
        val page = try {
            source.getPopularManga(1)
        } catch (e: UnsupportedOperationException) {
            popularUnsupported = true
            throw e
        }
        checkListing(page, "browse", warnings, s).also { browsePage2 = page2Problem(page) { source.getPopularManga(2) } }
    }
    markPage2(steps, browseMangas, browsePage2)

    // 2. latest: hidden in the app when the source doesn't support it, so a skip then.
    var latestUnsupported = false
    val latestMangas = smokeStep(source, "latest", steps) { s ->
        if (!source.supportsLatest) {
            latestUnsupported = true
            throw SkipOp("source has no latest list")
        }
        val page = try {
            source.getLatestUpdates(1)
        } catch (e: UnsupportedOperationException) {
            latestUnsupported = true
            throw SkipOp("source has no latest list (getLatestUpdates throws UnsupportedOperationException)")
        }
        checkListing(page, "latest", warnings, s).also { latestPage2 = page2Problem(page) { source.getLatestUpdates(2) } }
    }
    markPage2(steps, latestMangas, latestPage2)
    if (popularUnsupported) {
        if (latestUnsupported) {
            untestable = "Search-only source, no popular or latest list"
        } else {
            // A latest-only source: nothing on the Browse tab to break, the user uses Latest.
            steps.first { it.name == "browse" }.apply {
                status = "skip"; reason = "source has no popular list (latest is used instead)"; error = null; errorFrames = emptyList()
            }
        }
    }

    // 3. search: a well-known comic must not error (no results is fine, the source may not have it), and a
    // title from the source's own list should find something (a warning, not a failure).
    val searchMangas = mutableListOf<SManga>()
    smokeStep(source, "search", steps) { s ->
        val known = KNOWN_COMICS.random(smokeRandom)
        val knownHits = try {
            source.getSearchManga(1, known, source.getFilterList()).mangas
        } catch (e: UnsupportedOperationException) {
            // A source without search (e.g. a single-comic site): nothing for a user to break.
            warnings += "no search (getSearchManga throws UnsupportedOperationException)"
            throw SkipOp("source has no search (getSearchManga throws UnsupportedOperationException)")
        }
        val bad = knownHits.count { safe { it.url }.isNullOrBlank() || safe { it.title }.isNullOrBlank() }
        check(bad == 0) { "$bad of ${knownHits.size} results for '$known' without title or url" }
        searchMangas += knownHits
        val own = (browseMangas ?: latestMangas).orEmpty().mapNotNull { safe { it.title } }.firstOrNull { it.isNotBlank() }
        var ownQuery = own?.let { searchWords(it) }
        var ownHits = ownQuery?.let { source.getSearchManga(1, it, source.getFilterList()).mangas }
        if (own != null && ownHits?.isEmpty() == true && own != ownQuery) { // a site that matches phrases finds only the title as it's written
            source.getSearchManga(1, own, source.getFilterList()).mangas.takeIf { it.isNotEmpty() }?.let { ownQuery = own; ownHits = it }
        }
        ownHits?.let { searchMangas += it }
        if (ownQuery != null && ownHits!!.isEmpty()) warnings += "search for '$ownQuery' (from its own ${if (browseMangas != null) "browse" else "latest"} list) found nothing"
        s.detail = buildJsonObject {
            put("known", known); put("knownHits", knownHits.size)
            ownQuery?.let { put("own", it); put("ownHits", ownHits!!.size) }
        }
    }

    // The title to open: from whichever list loaded (browse, else latest, else search results), or the argument.
    val listing = browseMangas ?: latestMangas ?: searchMangas.takeIf { it.isNotEmpty() }
    val listingName = when (listing) { null -> null; browseMangas -> "browse"; latestMangas -> "latest"; else -> "search" }
    val candidates: List<SManga> = when {
        mangaArg != null -> {
            // Keep the listing's title when the given series is in it (the app always has it).
            val resolved = try { resolveManga(source, mangaArg) } catch (e: Exception) { bareManga(stripBase(source, mangaArg)) }
            listOf(listing?.firstOrNull { safe { it.url } == resolved.url } ?: resolved)
        }
        // A different series each run, so repeated runs cover more of the source.
        listing != null -> listing.filter { safe { it.url } != null }.distinctBy { it.url }.shuffled(smokeRandom).take(3)
        else -> emptyList()
    }
    val noTitle = "no title to open: browse, latest and search all failed or returned nothing"

    // 4. details: getMangaUpdate(details only), passing the listing's SManga as the app does.
    var opened: SManga? = null
    if (candidates.isEmpty()) {
        skipStep("details", steps, noTitle)
    } else {
        smokeStep(source, "details", steps) { s ->
            var tried = 0
            var lastError: Exception? = null
            for (listed in candidates) {
                tried++
                try {
                    val (details, _) = PreviewView.values(source.getMangaUpdate(listed, emptyList(), true, false))
                    val title = safe { details.title }?.takeIf { it.isNotBlank() } ?: safe { listed.title }
                    if (!title.isNullOrBlank()) {
                        opened = listed
                        s.detail = buildJsonObject {
                            put("url", listed.url)
                            put("title", title)
                            put("from", if (mangaArg != null) "argument" else listingName)
                            put("triedCandidates", tried)
                        }
                        return@smokeStep
                    }
                } catch (e: Exception) {
                    lastError = e
                }
            }
            throw lastError ?: IllegalStateException("no title among $tried candidate(s) (details returned a blank title)")
        }
    }

    // 5. chapters: the chapter list for that title (the app fetches it separately, so this runs even
    // when details failed). The title details opened goes first; others are tried if it has none.
    var chapters: List<SChapter> = emptyList()
    if (candidates.isEmpty()) {
        skipStep("chapters", steps, noTitle)
    } else {
        smokeStep(source, "chapters", steps) { s ->
            var tried = 0
            var lastError: Exception? = null
            val first = (listOfNotNull(opened) + candidates).distinct()
            // A popular list can hold titles the site itself has no chapters for (Comick's 7-day top).
            // When every one came back empty without an error, titles from Latest get a turn: they're
            // listed there because a chapter just came out.
            val fromLatest = if (mangaArg == null && listingName != "latest") {
                latestMangas.orEmpty().filter { safe { it.url } != null }.distinctBy { it.url }
                    .filter { l -> first.none { safe { it.url } == l.url } }.shuffled(smokeRandom).take(3)
            } else {
                emptyList()
            }
            for (listed in first + fromLatest) {
                if (lastError != null && listed in fromLatest) break
                tried++
                try {
                    val (_, list) = PreviewView.values(source.getMangaUpdate(listed, emptyList(), false, true))
                    if (list.isNotEmpty()) {
                        mangaUrl = listed.url
                        chapters = list
                        collectChapterWarnings(chapters, warnings)
                        if (listed in fromLatest) warnings += "${first.size} title(s) from its $listingName list had no chapters"
                        s.detail = buildJsonObject {
                            put("url", listed.url)
                            safe { listed.title }?.let { put("title", it) }
                            if (listed in fromLatest) put("from", "latest")
                            put("chapterCount", list.size)
                            put("triedCandidates", tried)
                        }
                        return@smokeStep
                    }
                } catch (e: Exception) {
                    lastError = e
                }
            }
            throw lastError ?: IllegalStateException("0 chapters among $tried title(s) tried")
        }
    }

    // 6. read: open a chapter (getPageList). 7. pages: load 2 page images the way the reader does.
    // One title's chapters can be paid, removed or on a dead image host while the rest of the source
    // reads fine, so a failure on the opened title gives the other candidates a turn before it counts.
    val noChapter = if (candidates.isEmpty()) noTitle else "no chapter to open: chapters failed"
    var pages: List<Page> = emptyList()
    if (chapters.isEmpty()) {
        skipStep("read", steps, noChapter)
        skipStep("pages", steps, noChapter)
    } else {
        val firstTitle = mangaUrl
        val others = candidates.filter { safe { it.url } != mangaUrl }.toMutableList()
        var titleChapters = chapters
        var kept: List<SmokeStep>? = null
        val titleErrors = mutableListOf<String>()
        while (true) {
            val tried = mutableListOf<SmokeStep>()
            pages = emptyList()
            smokeStep(source, "read", tried) { s ->
                var n = 0
                var lastError: Exception? = null
                val failed = mutableListOf<String>()
                // Newest first, then the oldest: locked/paid chapters are usually the newest ones.
                for (chapter in (titleChapters.take(2) + titleChapters.takeLast(2)).distinct()) {
                    n++
                    try {
                        val p = source.getPageList(chapter)
                        if (p.isNotEmpty()) {
                            pages = p
                            chapterUrl = chapter.url
                            s.detail = buildJsonObject {
                                put("chapterUrl", chapter.url); put("count", p.size); put("triedChapters", n)
                                if (failed.isNotEmpty()) put("failedChapters", JsonArray(failed.map(::JsonPrimitive)))
                            }
                            if (failed.isNotEmpty()) warnings += "read passed on a fallback chapter; failed before it: ${failed.joinToString("; ")}"
                            return@smokeStep
                        }
                        failed += "${chapter.url}: 0 pages"
                    } catch (e: Exception) {
                        lastError = e
                        failed += "${chapter.url}: ${e::class.simpleName}: ${e.message}"
                    }
                }
                throw lastError ?: IllegalStateException("0 pages among $n chapter(s) tried (locked/paid chapters are common)")
            }
            if (pages.isEmpty()) {
                skipStep("pages", tried, "no page list: read failed")
            } else {
                smokeStep(source, "pages", tried) { s -> s.detail = buildJsonObject { put("images", loadPageImages(source, pages, warnings)) } }
            }
            val failed = tried.firstOrNull { it.status == "fail" }
            if (kept == null) kept = tried // the first title's result stands if no other title reads either
            if (failed == null) {
                if (titleErrors.isNotEmpty()) {
                    kept = tried
                    tried.forEach { it.detail = JsonObject(it.detail + ("triedTitles" to JsonPrimitive(titleErrors.size + 1))) }
                    warnings += "${titleErrors.size} of ${titleErrors.size + 1} titles tried didn't read (${titleErrors.first()}), another title did"
                }
                break
            }
            titleErrors += "${failed.name}: ${failed.error}"
            // The next candidate that has chapters.
            var next: List<SChapter>? = null
            while (next == null && others.isNotEmpty()) {
                val listed = others.removeAt(0)
                next = try {
                    PreviewView.values(source.getMangaUpdate(listed, emptyList(), false, true)).second.takeIf { it.isNotEmpty() }
                } catch (e: Exception) {
                    null
                }
                if (next != null) mangaUrl = listed.url
            }
            if (next == null) {
                mangaUrl = firstTitle
                if (titleErrors.size > 1) kept!!.first { it.status == "fail" }.detail = buildJsonObject { put("triedTitles", titleErrors.size) }
                break
            }
            titleChapters = next
        }
        steps += kept!!
    }

    return finish()
}

// ---------- covers: thumbnails as the app's cover loader fetches them ----------

/**
 * `covers <listing command> [args]`: the entries a listing (or `manga <url>` after details) gives, then the first
 * N thumbnail_url values loaded as Mihon's MangaCoverFetcher does: GET with the source's headers on the source's
 * client (its interceptors), a non-2xx response failing the cover. Exit 1 if any cover failed.
 */
private suspend fun covers(source: Source, o: Opts, args: List<String>): Int {
    val inner = args.firstOrNull() ?: die("covers: give a listing: covers popular|latest|search <q>|url <u>|manga <url>")
    fun arg(n: Int) = args.getOrNull(n) ?: die("covers $inner: missing argument #$n")
    fun page(n: Int) = o.page ?: args.getOrNull(n)?.toInt() ?: 1
    val mangas: List<SManga> = when (inner) {
        "popular" -> source.getPopularManga(page(1)).mangas
        "latest" -> source.getLatestUpdates(page(1)).mangas
        "search" -> source.getSearchManga(page(2), arg(1), buildFilters(source, o)).mangas
        "url" -> source.getSearchManga(page(2), arg(1), source.getFilterList()).mangas
        "manga", "details" -> {
            val stored = storedManga("covers", args.drop(2), o.genre)
            val manga = stored.applyTo(resolveManga(source, arg(1), stored.title))
            listOf(PreviewView.values(source.getMangaUpdate(manga, stored.chapters, true, false)).first)
        }
        else -> die("covers: '$inner' isn't a listing (popular, latest, search, url, manga)")
    }
    val http = source as? HttpSource
    val client = http?.client ?: Injekt.get<NetworkHelper>().client
    var failed = 0
    val range = o.images ?: 0..2
    val picked = mangas.filter { !it.thumbnail_url.isNullOrBlank() }.drop(range.first).take(range.count())
    val results = picked.map { m ->
        val url = m.thumbnail_url!!
        buildJsonObject {
            put("title", safe { m.title })
            put("thumbnail_url", url)
            try {
                val request = okhttp3.Request.Builder().url(url).apply { http?.headers?.let { headers(it) } }
                    .cacheControl(okhttp3.CacheControl.Builder().noStore().build()).build()
                client.newCall(request).await().use { r ->
                    put("status", r.code)
                    if (r.request.url.toString() != url) put("finalUrl", r.request.url.toString())
                    if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
                    val bytes = r.body.bytes()
                    put("bytes", bytes.size)
                    put("contentType", r.body.contentType()?.toString())
                    describeImage(bytes).forEach { (k, v) -> put(k, v) }
                }
            } catch (e: Exception) {
                failed++
                put("error", "${e::class.simpleName}: ${e.message}")
            }
        }
    }
    emit(o, buildJsonObject {
        put("entries", mangas.size)
        put("withThumbnail", mangas.count { !it.thumbnail_url.isNullOrBlank() })
        put("failed", failed)
        put("covers", JsonArray(results))
    }) {
        buildString {
            appendLine("${mangas.size} entries, ${mangas.count { !it.thumbnail_url.isNullOrBlank() }} with a thumbnail; loaded ${results.size}, $failed failed")
            results.forEach { c ->
                fun f(k: String) = (c[k] as? JsonPrimitive)?.content
                appendLine("  ${f("title")}\n     ${f("thumbnail_url")}")
                appendLine("     " + (f("error")?.let { "FAILED: $it" } ?: "${f("status")} ${f("bytes")} bytes ${f("format")} ${f("width")}x${f("height")}"))
            }
        }.trimEnd()
    }
    if (picked.isEmpty()) System.err.println("covers: no entry has a thumbnail_url")
    return if (failed > 0 || picked.isEmpty()) 1 else 0
}

/** Format and size of image [bytes], as far as the JVM can decode them (AVIF/HEIF and odd WebP by header only). */
private fun describeImage(bytes: ByteArray): Map<String, JsonPrimitive> {
    if (bytes.size >= 12) {
        val brand = bytes.copyOfRange(4, 12).toString(Charsets.ISO_8859_1)
        if (brand.startsWith("ftyp") && brand.substring(4) in setOf("avif", "avis", "heic", "heix", "mif1")) {
            return mapOf("format" to JsonPrimitive("${brand.substring(4)} (signature only, not decoded)"))
        }
    }
    val iis = ImageIO.createImageInputStream(ByteArrayInputStream(bytes))
    val reader = ImageIO.getImageReaders(iis).asSequence().firstOrNull()
    return try {
        reader?.let { it.input = iis; it.read(0).let { img -> mapOf("format" to JsonPrimitive(it.formatName), "width" to JsonPrimitive(img.width), "height" to JsonPrimitive(img.height)) } }
            ?: throw IllegalStateException("${bytes.size} bytes don't decode as an image")
    } catch (e: Exception) {
        webpSize(bytes)?.let { (w, h) -> mapOf("format" to JsonPrimitive("webp (header only)"), "width" to JsonPrimitive(w), "height" to JsonPrimitive(h)) }
            ?: throw e
    } finally {
        reader?.dispose()
    }
}

// ---------- sync: the proposed SyncableSource API (hazptr/extensions-lib), called by name ----------

/** Calls the suspend method [name] of [target] with [args] (the continuation appended), by reflection. */
private suspend fun callSuspend(target: Any, name: String, vararg args: Any?): Any? {
    val m = target.javaClass.methods.firstOrNull { it.name == name && it.parameterCount == args.size + 1 }
        ?: die("sync: ${target.javaClass.simpleName} has no $name (not a SyncableSource, or the API changed)")
    return kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn { cont ->
        try {
            m.invoke(target, *args, cont)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException
        }
    }
}

/** The getters of a result object (a SyncState), as JSON. */
private fun gettersJson(v: Any?): JsonElement = when (v) {
    null -> kotlinx.serialization.json.JsonNull
    is Boolean -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is String -> JsonPrimitive(v)
    is Iterable<*> -> JsonArray(v.map(::gettersJson))
    else -> buildJsonObject {
        v.javaClass.methods.filter { it.parameterCount == 0 && it.name.startsWith("get") && it.name != "getClass" && it.declaringClass != Any::class.java }
            .sortedBy { it.name }
            .forEach { put(it.name.removePrefix("get").replaceFirstChar(Char::lowercase), gettersJson(it.invoke(v))) }
    }
}

private suspend fun sync(source: Source, o: Opts, args: List<String>): Int {
    val mangaUrl = args.firstOrNull() ?: die("sync: give a manga url")
    val manga = resolveManga(source, mangaUrl)
    when (val action = args.getOrNull(1) ?: "state") {
        "state" -> Unit
        "read", "unread" -> {
            val urls = args.drop(2).ifEmpty { die("sync $action: give the chapter url(s)") }
            val chapters = urls.map { u -> SChapter.create().apply { url = stripBase(source, u); name = url } }
            callSuspend(source, "setChaptersRead", manga, chapters, action == "read")
            System.err.println("sync: setChaptersRead(${chapters.size} chapter(s), read=${action == "read"}) returned")
        }
        "favorite", "unfavorite" -> {
            callSuspend(source, "setFavorite", manga, action == "favorite")
            System.err.println("sync: setFavorite(${action == "favorite"}) returned")
        }
        else -> die("sync: unknown action '$action' (state, read, unread, favorite, unfavorite)")
    }
    val state = callSuspend(source, "getSyncState", manga)
    val json = gettersJson(state)
    emit(o, json) { "sync state: " + pretty.encodeToString(JsonElement.serializer(), json) }
    return 0
}

/** A page image as the source's client delivered it. */
private class LoadedImage(val url: okhttp3.HttpUrl, val headers: okhttp3.Headers, val bytes: ByteArray)

/**
 * The images at [range] through source.client, as the reader (HttpPageLoader) loads them; throws on a bad one.
 * [parallel] at a time (the downloader loads 5), so an interceptor that needs a second connection to the same host shows.
 */
private suspend fun loadPageImages(source: Source, pages: List<Page>, warnings: MutableList<String>, range: IntRange = 0..1, parallel: Int = 1): JsonArray {
    val http = source as? HttpSource ?: throw IllegalStateException("source is not an HttpSource; can't exercise imageRequest/interceptors")
    val scrambleHeaderNames = listOf("x-scramble-grid", "x-scramble-seed", "x-scramble-algo", "x-enc-seed", "x-enc-algo")
    val digests = mutableListOf<String>()
    var singleColour = 0
    // As the reader (HttpPageLoader): fresh Page objects from the list, getImageUrl() only when
    // imageUrl is null or empty, then HttpSource.getImage() (cacheless client + awaitSuccess).
    suspend fun load(page: Page): LoadedImage {
        if (page.imageUrl.isNullOrEmpty()) page.imageUrl = http.getImageUrl(page)
        return http.getImage(page).use { response ->
            val bytes = response.body.bytes()
            // EXT_RUN_SAVE_IMAGES (ext-run.sh --save-images DIR): keep what the reader would get, after the source's interceptors.
            System.getenv("EXT_RUN_SAVE_IMAGES")?.takeIf { it.isNotEmpty() }?.let { dir ->
                val ext = response.body.contentType()?.subtype?.substringBefore('+')?.takeIf { it.matches(Regex("[a-z0-9]{2,5}")) } ?: "bin"
                java.io.File(dir).resolve("page${page.index}.$ext").writeBytes(bytes)
            }
            LoadedImage(response.request.url, response.headers, bytes)
        }
    }
    val wanted = pages.drop(range.first).take(range.count()).map { Page(it.index, it.url, it.imageUrl) }
    check(wanted.isNotEmpty() || pages.isEmpty()) { "no page at index ${range.first}, the chapter has ${pages.size}" }
    val gate = Semaphore(parallel)
    val images = coroutineScope {
        val ahead = if (parallel == 1) null else wanted.map { p -> async(Dispatchers.IO) { gate.withPermit { load(p) } } }
        val loaded = wanted.indices.map { i -> suspend { ahead?.get(i)?.await() ?: load(wanted[i]) } }
        buildJsonArray {
            loaded.forEach { next ->
                val image = next()
                val url = image.url
                val bytes = image.bytes
                check(bytes.size >= 12) { "body only ${bytes.size} bytes for $url" }
                digests += sha256(bytes)
                KNOWN_PLACEHOLDERS[digests.last()]?.let { throw IllegalStateException("$url is $it, not a page") }
                // AVIF/HEIF: no ImageIO reader on the JVM; the app decodes them, so check the ftyp brand instead.
                val brand = bytes.copyOfRange(4, 12).toString(Charsets.ISO_8859_1)
                if (bytes.size >= 1024 && brand.startsWith("ftyp") && brand.substring(4) in setOf("avif", "avis", "heic", "heix", "mif1")) {
                    add(
                        buildJsonObject {
                            put("url", url.toString())
                            put("bytes", bytes.size)
                            put("format", "${brand.substring(4)} (signature only, not decoded)")
                        },
                    )
                    return@forEach
                }
                val scrambleHeaders = scrambleHeaderNames.filter { image.headers[it] != null }
                val iis = ImageIO.createImageInputStream(ByteArrayInputStream(bytes))
                val reader = ImageIO.getImageReaders(iis).asSequence().firstOrNull()
                val decoded = try {
                    reader?.let { it.input = iis; it.formatName to it.read(0) }
                } catch (e: Exception) {
                    // TwelveMonkeys' WebP reader fails on some valid VP8 files that Android decodes
                    // ("Coordinate out of bounds"): accept a well-formed WebP header instead.
                    webpSize(bytes)?.takeIf { bytes.size >= 1024 }?.let { (w, h) ->
                        add(
                            buildJsonObject {
                                put("url", url.toString())
                                put("bytes", bytes.size)
                                put("format", "webp (header only; ImageIO: ${e.message})")
                                put("width", w)
                                put("height", h)
                                if (scrambleHeaders.isNotEmpty()) put("scrambleHeaders", JsonArray(scrambleHeaders.map(::JsonPrimitive)))
                            },
                        )
                        return@forEach
                    }
                    throw e
                } finally {
                    reader?.dispose()
                } ?: throw IllegalStateException("${bytes.size} bytes from $url don't decode as an image")
                val (format, img) = decoded
                // A body this small is a placeholder, unless it's as wide as a page: a blank separator slice.
                check(bytes.size >= 1024 || img.width >= SLICE_WIDTH) { "body only ${bytes.size} bytes (${img.width}x${img.height}) for $url" }
                check(img.width >= MIN_PAGE_SIDE && img.height >= MIN_PAGE_SIDE) { "$url is ${img.width}x${img.height}, too small to be a page" }
                if (isSingleColour(img)) singleColour++
                add(
                    buildJsonObject {
                        put("url", url.toString())
                        put("bytes", bytes.size)
                        put("format", format)
                        put("width", img.width)
                        put("height", img.height)
                        if (scrambleHeaders.isNotEmpty()) put("scrambleHeaders", JsonArray(scrambleHeaders.map(::JsonPrimitive)))
                    },
                )
            }
        }
    }
    // Byte-identical images on two pages can be a host placeholder or a chapter that repeats a panel
    // (NovelCool Cherry Blossoms After Winter Ch.150); known placeholders fail above by sha256.
    if (digests.size >= 2 && digests.distinct().size == 1) {
        warnings += "pages ${wanted[0].index} and ${wanted[1].index} returned the same image (sha256 ${digests[0].take(16)})"
    }
    check(images.size >= wanted.size) { "only ${images.size}/${wanted.size} page images downloaded" }
    // One blank page happens (chapter separators); every page we loaded being one flat colour is a placeholder.
    if (singleColour > 0 && singleColour == images.size) throw IllegalStateException("page images are a single flat colour, a placeholder rather than pages")
    if (singleColour > 0) warnings += "$singleColour of ${images.size} page images is a single flat colour"
    return images
}

/** Runs of consecutive pages with the same Page.musicKey (null where the app has none or the page has no music). */
private fun musicRuns(pages: List<Page>): List<Pair<String?, IntRange>> {
    val runs = mutableListOf<Pair<String?, IntRange>>()
    pages.forEach { p ->
        val key = PreviewView.musicKey(p)
        val last = runs.lastOrNull()
        if (last != null && last.first == key && last.second.last + 1 == p.index) {
            runs[runs.size - 1] = key to (last.second.first..p.index)
        } else {
            runs += key to (p.index..p.index)
        }
    }
    return runs
}

/** What the first bytes of a body are: an ISO BMFF brand (`ftyp M4A`), a known audio signature, else hex. */
private fun magic(b: ByteArray): String = when {
    b.size >= 12 && b.copyOfRange(4, 8).toString(Charsets.ISO_8859_1) == "ftyp" -> "ftyp " + b.copyOfRange(8, 12).toString(Charsets.ISO_8859_1).trim()
    b.size >= 3 && b.copyOfRange(0, 3).toString(Charsets.ISO_8859_1) == "ID3" -> "ID3 (mp3)"
    b.size >= 4 && b.copyOfRange(0, 4).toString(Charsets.ISO_8859_1) in setOf("OggS", "RIFF", "fLaC") -> b.copyOfRange(0, 4).toString(Charsets.ISO_8859_1)
    b.size >= 2 && b[0] == 0xFF.toByte() && (b[1].toInt() and 0xF6) == 0xF0 -> "ADTS (aac)"
    b.size >= 2 && b[0] == 0xFF.toByte() && (b[1].toInt() and 0xE0) == 0xE0 -> "MPEG audio frame (mp3)"
    else -> b.take(12).joinToString("") { "%02x".format(it) }.ifEmpty { "<empty>" }
}

private const val MUSIC_READ_CAP = 64 * 1024L

/**
 * `pages --music N`: the first [count] distinct Page.musicKey tracks, fetched as the app fetches one right before it
 * plays or downloads it: HttpSource.musicRequest(page), then the request on source.client. The first track is asked
 * for once more at the end, so what the source keeps between calls (a cached signed url) shows in the timing and the
 * request log. Reads at most [MUSIC_READ_CAP] bytes of each body.
 */
private suspend fun loadMusic(source: Source, pages: List<Page>, count: Int): JsonArray {
    val http = source as? HttpSource ?: throw IllegalStateException("source is not an HttpSource; can't call musicRequest")
    val runs = musicRuns(pages).filter { it.first != null }
    val keys = runs.map { it.first!! }.distinct().take(count)
    check(keys.isNotEmpty()) { "no page has a musicKey" }
    val calls = keys.map { it to false } + (keys.first() to true)
    return buildJsonArray {
        calls.forEach { (key, repeat) ->
            val page = pages.first { PreviewView.musicKey(it) == key }
            add(
                buildJsonObject {
                    put("musicKey", key)
                    put("pages", runs.filter { it.first == key }.joinToString(",") { "${it.second.first}-${it.second.last}" })
                    if (repeat) put("repeat", true)
                    val t0 = System.nanoTime()
                    val request = runCatching { PreviewView.musicRequest(http, page) }
                    put("musicRequestMs", (System.nanoTime() - t0) / 1_000_000)
                    val req = request.getOrElse {
                        put("error", "musicRequest: ${it::class.simpleName}: ${it.message}")
                        return@buildJsonObject
                    }
                    // The request as it goes on the wire: seen by a network interceptor after the source's own (core's
                    // browser headers, Range ...) and BridgeInterceptor. response.request can't show it: an interceptor
                    // may hand back a response carrying the request as the source built it.
                    val wire = java.util.concurrent.atomic.AtomicReference<okhttp3.Request>()
                    val client = http.client.newBuilder().addNetworkInterceptor { chain -> wire.set(chain.request()); chain.proceed(chain.request()) }.build()
                    val t1 = System.nanoTime()
                    runCatching {
                        client.newCall(req).await().use { response ->
                            val sent = wire.get() ?: throw IllegalStateException("no request reached the network (served from the cache?)")
                            put("method", sent.method)
                            put("url", "${sent.url.scheme}://${sent.url.host}${sent.url.encodedPath}" + (sent.url.queryParameterNames.takeIf { it.isNotEmpty() }?.joinToString("&", "?") { "$it=…" } ?: ""))
                            put("request", buildJsonObject { sent.headers.forEach { (k, v) -> put(k, v) } })
                            put("status", response.code)
                            put("contentType", response.header("Content-Type"))
                            put("contentLength", response.header("Content-Length"))
                            response.header("Content-Range")?.let { put("contentRange", it) }
                            val buf = okio.Buffer()
                            val src = response.body.source()
                            while (buf.size < MUSIC_READ_CAP && src.read(buf, MUSIC_READ_CAP - buf.size) != -1L) Unit
                            val bytes = buf.readByteArray()
                            put("fetchMs", (System.nanoTime() - t1) / 1_000_000)
                            put("bytesRead", bytes.size)
                            put("magic", magic(bytes))
                            if (!response.isSuccessful) put("error", "HTTP ${response.code}")
                        }
                    }.onFailure { put("error", "${it::class.simpleName}: ${it.message}") }
                },
            )
        }
    }
}
