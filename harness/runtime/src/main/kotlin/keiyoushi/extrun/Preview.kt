package keiyoushi.extrun

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Request
import java.lang.reflect.Method

/**
 * The preview API members (keiyoushi extensions-lib `@PreviewApi`) in the output. Read by reflection: this compiles
 * against mihon's classes, which lack them, and finds them only when `--app preview` puts runtime/mihon-preview's
 * copies first. On the stock app (the default) every list here is empty and the output is what it always was.
 */
internal object PreviewView {
    /** `--app` (ext-run.sh passes it as EXT_RUN_APP). */
    private val mode = System.getenv("EXT_RUN_APP") ?: "stock"

    private fun getters(type: Class<*>, vararg names: String): List<Pair<String, Method>> = names.mapNotNull { n ->
        runCatching { type.getMethod("get" + n.replaceFirstChar(Char::uppercase)) }.getOrNull()?.let { n to it }
    }

    // Not the stock app's getGenres() helper, which has no setter
    private val hasGenres = SManga::class.java.methods.any { it.name == "setGenres" }

    private val manga = getters(SManga::class.java, "altTitles", "banner", "language", "originalLanguage", "contentRating", "rating", "stats", "genres", "readingMode", "trackers", "externalLinks", "extraInfo").filter { it.first != "genres" || hasGenres }
    private val chapter = getters(SChapter::class.java, "number", "volume", "scanlators", "language", "contentAccess", "note", "stats", "thumbnail", "hasMusic")
    private val page = getters(Page::class.java, "musicKey")
    private val musicKey = page.firstOrNull { it.first == "musicKey" }?.second
    private val musicRequest = runCatching { HttpSource::class.java.getMethod("harnessMusicRequest", Page::class.java, kotlin.coroutines.Continuation::class.java) }.getOrNull()
    // tachiyomix 1.7's callbacks; the getters of the same name return the values, as before 1.7
    private val callbacks = listOf("getManga", "getChapters").mapNotNull { n ->
        SMangaUpdate::class.java.methods.find { it.name == n && it.returnType == Function1::class.java }
    }
    private val related = getters(SMangaUpdate::class.java, "related").firstOrNull()?.second

    /** SManga status constants the app knows beyond the 1.6 ones (DROPPED, UPCOMING on the preview app). */
    val statusNames: Map<Int, String> = listOf("DROPPED", "UPCOMING").mapNotNull { n ->
        runCatching { SManga::class.java.getField(n).getInt(null) to n }.getOrNull()
    }.toMap()

    fun manga(m: SManga): List<Pair<String, JsonElement>> = manga.map { (n, g) -> n to json(g.invoke(m)) }
    fun chapter(c: SChapter): List<Pair<String, JsonElement>> = chapter.map { (n, g) -> n to json(g.invoke(c)) }
    fun page(p: Page): List<Pair<String, JsonElement>> = page.map { (n, g) -> n to json(g.invoke(p)) }

    /** Page.musicKey where the app has it (tachiyomix 1.7), else null. */
    fun musicKey(p: Page): String? = musicKey?.invoke(p) as String?

    /** Whether the app has page music (Page.musicKey and HttpSource.musicRequest): `--app preview`. */
    val hasMusicApi get() = musicKey != null && musicRequest != null

    /** HttpSource.musicRequest(page), as the app calls it right before it plays or downloads the track. */
    suspend fun musicRequest(source: HttpSource, p: Page): Request {
        val m = musicRequest ?: throw UnsupportedOperationException("the app has no HttpSource.musicRequest (use --app preview)")
        return kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Request> { cont ->
            try {
                m.invoke(source, p, cont)
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw e.targetException
            }
        }
    }

    /** The update's manga and chapters; on an app with the 1.7 callbacks, both run at once, as Mihon runs them. */
    @Suppress("UNCHECKED_CAST")
    suspend fun values(update: SMangaUpdate): Pair<SManga, List<SChapter>> {
        if (callbacks.isEmpty()) return update.manga to update.chapters
        val (manga, chapters) = callbacks.map { it.invoke(update) }
        return coroutineScope {
            val list = async { (chapters as suspend () -> List<SChapter>)() }
            (manga as suspend () -> SManga)() to list.await()
        }
    }

    /** SMangaUpdate.related, called as the app calls it: null (not given), or the list. Absent on the stock app. */
    suspend fun related(update: SMangaUpdate): Pair<Boolean, List<SManga>?> {
        val get = related ?: return false to null
        @Suppress("UNCHECKED_CAST")
        val lambda = get.invoke(update) as (suspend () -> List<SManga>)? ?: return true to null
        return true to lambda()
    }

    /**
     * What the app sees of the source: its class (a `$Preview` subclass the generated factory made only when the
     * app has every interface it adds) and Source.language where the app has it.
     * Null on the stock app when the extension has no preview API code (no output change on such branches).
     */
    fun app(source: Source): JsonObject? {
        val rewritten = runCatching { Class.forName("keiyoushi.preview.PreviewSupport", false, source.javaClass.classLoader) }.isSuccess
        if (mode == "stock" && !rewritten) return null
        return buildJsonObject {
            put("mode", JsonPrimitive(mode))
            put("sourceClass", JsonPrimitive(source.javaClass.name))
            put("previewSubclass", JsonPrimitive(source.javaClass.name.endsWith("\$Preview")))
            getters(Source::class.java, "language").firstOrNull()?.let { (_, g) -> put("language", json(runCatching { g.invoke(source) }.getOrElse { "<${it.cause ?: it}>" })) }
        }
    }

    fun json(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is JsonElement -> v
        is Boolean -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is String -> JsonPrimitive(v)
        is Enum<*> -> JsonPrimitive(v.name)
        is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to json(x) })
        is Iterable<*> -> JsonArray(v.map(::json))
        is kotlin.time.Instant -> JsonPrimitive(v.toString())
        else -> {
            // Data classes: their properties, in declaration order. A case of a sealed type
            // (nested in an interface it implements, SChapter.ContentAccess): an object by its name, a class with
            // its name as "type" first.
            val fields = v.javaClass.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }.associate { f ->
                f.name to json(runCatching { v.javaClass.getMethod("get" + f.name.replaceFirstChar(Char::uppercase)).invoke(v) }.getOrNull())
            }
            val case = v.javaClass.enclosingClass?.let { it.isInterface && it.isAssignableFrom(v.javaClass) } == true
            when {
                case && fields.isEmpty() -> JsonPrimitive(v.javaClass.simpleName)
                case -> JsonObject(mapOf("type" to JsonPrimitive(v.javaClass.simpleName)) + fields)
                else -> JsonObject(fields)
            }
        }
    }

    /** A value for the readable summary: strings bare, the rest as compact JSON. */
    fun text(v: JsonElement): String = if (v is JsonPrimitive && v.isString) v.content else withoutNulls(v).toString()

    private fun withoutNulls(v: JsonElement): JsonElement = when (v) {
        is JsonObject -> JsonObject(v.filterValues { it !is JsonNull }.mapValues { withoutNulls(it.value) })
        is JsonArray -> JsonArray(v.map(::withoutNulls))
        else -> v
    }

    /** The members that say something, for one-line summaries (chapters, pages): not empty, not contentAccess Open, not a "nan" number. */
    fun brief(fields: List<Pair<String, JsonElement>>): String = fields
        .map { (n, v) -> n to withoutNulls(v) }
        .filter { (n, v) -> !(n == "contentAccess" && v == JsonPrimitive("Open")) && !(n in setOf("number", "volume") && v == JsonPrimitive("nan")) }
        .filter { (_, v) -> v !is JsonNull && v != JsonPrimitive(false) && !(v is JsonArray && v.isEmpty()) && !(v is JsonObject && v.isEmpty()) }
        .joinToString(" ") { (n, v) -> "$n=${text(v)}" }
}
