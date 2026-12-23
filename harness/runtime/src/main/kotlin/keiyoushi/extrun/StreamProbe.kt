package keiyoushi.extrun

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Stream checks from inside a run: the JVM asks the host (ext-run.sh's probe watcher) to run `stream-probe` on a url
 * with the player's headers, in the run's network namespace, while the JVM stays up, so a StreamInterceptor's proxy
 * (core's SelfProxy on 127.0.0.1 in this JVM) answers the probe. Requests and results are files in EXT_RUN_PROBE_DIR:
 * `req-N.json` {url, headers: [[name, value]...], seek} -> `res-N.json` {rc, out, err}.
 */
object StreamProbe {
    private val dir = System.getenv("EXT_RUN_PROBE_DIR")?.takeIf { it.isNotEmpty() }?.let(::File)
    private val seq = AtomicInteger()

    /** Null when the host can't probe: no watcher (EXT_RUN_PROBE_DIR unset), or `stream-probe` isn't installed. */
    val unavailable: String?
        get() = when {
            dir == null -> "no stream-probe watcher (run through ext-run.sh)"
            File(dir, "unavailable").exists() -> File(dir, "unavailable").readText().trim()
            else -> null
        }

    class Result(val rc: Int, val out: String, val err: String) {
        val playable get() = rc == 0
    }

    /** Blocks until the host has probed [url] (up to [timeoutS]). */
    fun probe(url: String, headers: List<Pair<String, String>>, seek: Int, timeoutS: Long = 240): Result {
        val d = dir ?: return Result(-1, "", unavailable ?: "unavailable")
        val n = seq.incrementAndGet()
        val req = buildJsonObject {
            put("url", url)
            put("headers", buildJsonArray { headers.forEach { (k, v) -> add(buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(k)); add(kotlinx.serialization.json.JsonPrimitive(v)) }) } })
            put("seek", seek)
        }
        val tmp = File(d, ".req-$n.json.tmp")
        tmp.writeText(req.toString())
        tmp.renameTo(File(d, "req-$n.json"))
        val res = File(d, "res-$n.json")
        val deadline = System.currentTimeMillis() + timeoutS * 1000
        while (!res.exists()) {
            if (System.currentTimeMillis() > deadline) return Result(-1, "", "stream-probe gave no result within ${timeoutS}s")
            Thread.sleep(250)
        }
        val o = Json.parseToJsonElement(res.readText()) as JsonObject
        res.delete()
        return Result(o["rc"]!!.jsonPrimitive.int, o["out"]?.jsonPrimitive?.content.orEmpty(), o["err"]?.jsonPrimitive?.content.orEmpty())
    }
}
