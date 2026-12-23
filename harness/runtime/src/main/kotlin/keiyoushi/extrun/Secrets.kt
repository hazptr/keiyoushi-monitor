package keiyoushi.extrun

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * What fixtures never hold in clear: session cookies, auth headers, tokens a source echoes into its own
 * headers (KuroMangas' X-Request-Ctx carries a cookie's value), and those same values wherever else they
 * show up (a login response body, a URL in the .meta).
 *
 * A secret is replaced by a placeholder derived from it (`extrunRedacted` + 16 hex of its SHA-256), the
 * same one everywhere and on every run. So a recording stays consistent with itself: an --offline replay
 * of a login sets the placeholder as the cookie's value, the source sends that placeholder back in its
 * Cookie and token headers, and the recorded request (redacted the same way) still matches.
 *
 * Secrets are learnt as a run sees them (run-wide), and every file recorded in the run is scrubbed again
 * at exit with all of them, so a token that a login body returned and a later header used is gone from
 * the login fixture too. Placeholders are never sent to a site: a run with the network drops replayed
 * headers that carry one (see [Transport.replay]).
 *
 * File names follow: a fixture whose URL or body holds a secret is renamed at exit to the name with the placeholder.
 *
 * Fixtures from before 2026-11-17 hold the old fixed "<redacted>" instead; they still replay as before.
 */
object Secrets {
    const val LEGACY = "<redacted>"
    private const val PREFIX = "extrunRedacted"

    /** Fills a placeholder up to the secret's length in a binary body, whose framing counts bytes (protobuf). */
    private const val PAD = '~'
    private val placeholderRe = Regex("($PREFIX[0-9a-f]{16})$PAD*")

    /**
     * Shortest value treated as a secret; below [LONG] it must also hold a digit (a session id does, "undefined"
     * or "loggedin" don't), so replacing it wherever it shows up never hits ordinary words.
     */
    private const val MIN = 8
    private const val LONG = 16

    /** Headers whose whole value is a credential (Authorization keeps its scheme). */
    private val secretHeaders = setOf("authorization", "proxy-authorization", "x-auth-token", "x-api-key", "apikey", "x-access-token")

    /** Header names that carry a token: X-Request-Ctx, X-XSRF-Token, X-Session-Id, X-Integrity-Token ... */
    private val secretHeaderName = Regex("""(^|[-_])(token|auth|session|sess|sid|jwt|secret|ctx|csrf|xsrf|signature)([-_]|$)|token$""", RegexOption.IGNORE_CASE)

    /** Cookie names that are session/auth state even when the value is short. */
    private val secretCookieName = Regex("""sess|sid|token|auth|login|jwt|secret|remember|clearance|csrf|xsrf|__cf_bm|_vx|_kn""", RegexOption.IGNORE_CASE)

    /** session/token-like `name=value` pairs inside any other value (site-snapshot's rule). */
    private val secretPair = Regex("""(cf_clearance|__cf_bm|ory_kratos_session|PHPSESSID|session|token)=([^;\s"&]{8,})""", RegexOption.IGNORE_CASE)

    /** Token fields of a JSON body, by name alone; a plain `token` or `jwt` only when it holds a JWT (it's also a page's own hash). */
    private val tokenField = Regex(
        """\\?"(?:(?:access|refresh|id|auth|session)_?token\\?"\s*:\s*\\?"([^"\\]{16,})|(?:token|jwt)\\?"\s*:\s*\\?"(eyJ[\w-]+\.[\w-]+\.[\w-]*))""",
        RegexOption.IGNORE_CASE,
    )

    /** secret -> placeholder, longest first when scrubbing. */
    private val known = ConcurrentHashMap<String, String>()

    /**
     * EXT_RUN_SECRETS=<file> (compare): the new side writes placeholder -> secret there at exit, and the base, which
     * replays its redacted recording, puts the values back into what it sends to the site ([restore]). compare deletes it.
     */
    private val mapFile = System.getenv("EXT_RUN_SECRETS")?.takeIf { it.isNotEmpty() }?.let(::File)
    private val secrets: Map<String, String> = mapFile?.takeIf { it.length() > 0 }?.let { f ->
        kotlinx.serialization.json.Json.parseToJsonElement(f.readText()).jsonObject.mapValues { it.value.jsonPrimitive.content }
    }.orEmpty().also { m -> m.forEach { (ph, secret) -> known[secret] = ph } }

    /** [v] with the placeholders this run knows the secret of replaced by it. */
    fun restore(v: String): String = if (secrets.isEmpty() || PREFIX !in v) v else placeholderRe.replace(v) { m -> secrets[m.groupValues[1]] ?: m.value }

    /** Padded placeholders without their padding: one spelling for names and comparisons. */
    private fun unpad(v: String): String = if (PREFIX !in v) v else placeholderRe.replace(v) { it.groupValues[1] }

    fun placeholder(secret: String): String =
        PREFIX + MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    fun isPlaceholder(v: String) = placeholderRe.matches(v)

    /** Does [v] carry a redaction (a placeholder or the legacy marker), so it must not go to a site. */
    fun carriesRedaction(v: String) = LEGACY in v || placeholderRe.containsMatchIn(v)

    private fun learn(value: String) {
        val v = value.trim().removeSurrounding("\"")
        if (isPlaceholder(v) || v == LEGACY || '"' in v || '\\' in v) return
        if (v.length >= LONG || (v.length >= MIN && v.any(Char::isDigit))) known.computeIfAbsent(v, ::placeholder)
    }

    // Long cookie values are secrets whatever their name; shorter ones under a session-like name.
    private fun cookieSecret(name: String, value: String): Boolean = value.length >= LONG || secretCookieName.containsMatchIn(name)

    /** Learns the secrets a header holds (before [redact] or a body scrub uses them). */
    fun learnHeader(name: String, value: String) {
        val n = name.lowercase()
        when {
            n == "cookie" -> value.split(';').forEach { pair ->
                val i = pair.indexOf('=')
                if (i > 0) {
                    val v = pair.substring(i + 1).trim()
                    if (cookieSecret(pair.substring(0, i).trim(), v)) learn(v)
                }
            }
            n == "set-cookie" -> {
                val pair = value.substringBefore(';')
                val i = pair.indexOf('=')
                if (i > 0) {
                    val v = pair.substring(i + 1).trim()
                    if (cookieSecret(pair.substring(0, i).trim(), v)) learn(v)
                }
            }
            n in secretHeaders || secretHeaderName.containsMatchIn(n) -> learn(authValue(value))
        }
        secretPair.findAll(value).forEach { learn(it.groupValues[2]) }
    }

    /** Learns the tokens a response body hands out, whether or not a recorded request ever carries them. */
    fun learnBody(body: ByteArray) {
        tokenField.findAll(String(body, Charsets.ISO_8859_1)).forEach { m -> learn(m.groupValues[1].ifEmpty { m.groupValues[2] }) }
    }

    /** "Bearer xyz" -> "xyz"; a value without a scheme as it is. */
    private fun authValue(v: String): String {
        val parts = v.trim().split(' ', limit = 2)
        return if (parts.size == 2 && parts[0].matches(Regex("[A-Za-z][A-Za-z0-9-]*"))) parts[1].trim() else v.trim()
    }

    /** A header value as fixtures keep it. */
    fun redact(name: String, value: String): String {
        learnHeader(name, value)
        return scrub(unpad(value))
    }

    /** [text] with every known secret replaced by its placeholder. */
    fun scrub(text: String): String {
        if (known.isEmpty()) return text
        var out = text
        for ((secret, ph) in known.entries.sortedByDescending { it.key.length }) out = out.replace(secret, ph)
        return out
    }

    /** A body with known secrets replaced, or null when it holds none (bytes as ISO-8859-1, so binary passes unchanged). */
    fun scrubBody(body: ByteArray): ByteArray? {
        if (known.isEmpty() || body.isEmpty()) return null
        val s = String(body, Charsets.ISO_8859_1)
        var out = s
        val binary = body.any { it in 0..8 || it in 14..31 }
        for ((secret, ph) in known.entries.sortedByDescending { it.key.length }) {
            out = out.replace(String(secret.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1), if (binary) fit(ph, secret.length) else ph)
        }
        return if (out == s) null else out.toByteArray(Charsets.ISO_8859_1)
    }

    /** [ph] in exactly [n] characters; one that doesn't fit gives way to filler, which only keeps the framing. */
    private fun fit(ph: String, n: Int) = if (n >= ph.length) ph.padEnd(n, PAD) else "x".repeat(n)

    /** [request] as a replay of this recording sends it, with placeholders in its URL and body; null when that's the same request. */
    fun scrubRequest(request: Request): Request? {
        request.headers.forEach { (k, v) -> learnHeader(k, v) }
        val url = request.url.toString().let { u -> scrub(unpad(u)).takeIf { it != u } }
        val body = request.body?.let { b ->
            val s = okio.Buffer().also(b::writeTo).readString(Charsets.ISO_8859_1)
            val clean = unpad(s).toByteArray(Charsets.ISO_8859_1).let { scrubBody(it) ?: it }
            clean.takeIf { String(it, Charsets.ISO_8859_1) != s }?.toRequestBody(b.contentType())
        }
        if (url == null && body == null) return null
        return request.newBuilder().apply {
            url?.let { url(it) }
            body?.let { method(request.method, it) }
        }.build()
    }

    /** A .meta's JSON with its string values scrubbed (the structure untouched). */
    private fun scrubJson(e: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement = when (e) {
        is kotlinx.serialization.json.JsonObject -> kotlinx.serialization.json.JsonObject(e.mapValues { scrubJson(it.value) })
        is kotlinx.serialization.json.JsonArray -> kotlinx.serialization.json.JsonArray(e.map(::scrubJson))
        is kotlinx.serialization.json.JsonPrimitive -> if (e.isString) kotlinx.serialization.json.JsonPrimitive(scrub(e.content)) else e
        else -> e
    }

    // ---- files recorded in this run, scrubbed again with every secret at exit ----

    private val recorded = ConcurrentHashMap<File, Request>()
    private val hook by lazy { Runtime.getRuntime().addShutdownHook(Thread(::scrubRecorded, "ext-run-scrub")) }

    /** From now on the run ends with [scrubRecorded]. */
    fun atExit() {
        hook
    }

    fun recorded(fixture: File, request: Request) {
        hook
        recorded[fixture] = request
    }

    /**
     * A fixture named by a URL or body that holds a secret gets the name a replay asks for, with the placeholder: the
     * secret was often learnt only after the request (DDoS-Guard's check id, a cookie by the time it's answered).
     */
    private fun rename(f: File, request: Request) {
        val dir = Harness.fixturesDir ?: return
        val nth = Regex("#\\d+$").find(f.path)?.value.orEmpty()
        val clean = scrubRequest(request) ?: return
        if (f.path != Transport.fixtureFile(dir, request).path + nth) return // already the scrubbed name, or an old literal one
        val to = File(Transport.fixtureFile(dir, clean).path + nth)
        for (ext in listOf("", ".meta", ".raw")) {
            val from = File(f.path + ext)
            if (from.exists()) from.toPath().let { java.nio.file.Files.move(it, File(to.path + ext).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        }
    }

    /** Scrubs the run's recordings with everything learnt since they were written. */
    fun scrubRecorded() {
        FixtureServer.finishStreams()
        mapFile?.let { f ->
            runCatching { f.writeText(JsonObject((known.entries.associate { it.value to it.key } + secrets).mapValues { JsonPrimitive(it.value) }).toString()) }
                .onFailure { System.err.println("ext-run: couldn't write $f: $it") }
        }
        recorded.forEach { (f, request) ->
            try {
                val meta = File(f.path + ".meta")
                if (meta.exists()) {
                    val t = kotlinx.serialization.json.Json.parseToJsonElement(meta.readText())
                    val s = scrubJson(t)
                    if (s != t) meta.writeText(s.toString())
                }
                if (f.exists()) scrubBody(f.readBytes())?.let { b -> Transport.bodyScrubbed(f, b) }
                rename(f, request)
            } catch (e: Exception) {
                System.err.println("ext-run: couldn't scrub $f: ${e::class.simpleName}")
            }
        }
    }
}
