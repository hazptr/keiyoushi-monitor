package app.cash.quickjs

import org.graalvm.polyglot.Context
import org.graalvm.polyglot.PolyglotException
import org.graalvm.polyglot.Source
import org.graalvm.polyglot.Value
import java.io.Closeable

// JVM stand-in for zhanghai/quickjs-java's QuickJs (the app ships the Android build), backed by
// GraalJS. Values convert as QuickJS-java does: string, Integer/Double, Boolean, null, Object[].
// A script that throws or doesn't parse throws QuickJsException, as on the device. The globals are
// plain ECMAScript as in QuickJS: GraalJS's console/print/load/Graal extras are switched off.
// `compile` checks the syntax and returns the source as "bytecode"; `set`/`get` (interface proxies)
// are not supported.
class QuickJs private constructor() : Closeable {
    private val context: Context = Context.newBuilder("js")
        .option("engine.WarnInterpreterOnly", "false")
        .option("js.console", "false")
        .option("js.print", "false")
        .option("js.load", "false")
        .option("js.graal-builtin", "false")
        .build()

    @JvmOverloads
    fun evaluate(script: String, fileName: String = "?"): Any? = js {
        convert(context.eval(Source.newBuilder("js", script, fileName).buildLiteral()))
    }

    fun compile(sourceCode: String, fileName: String): ByteArray = js {
        context.parse(Source.newBuilder("js", sourceCode, fileName).buildLiteral())
        sourceCode.toByteArray()
    }

    fun execute(bytecode: ByteArray): Any? = evaluate(String(bytecode))

    fun <T> set(name: String, type: Class<T>, obj: T): Unit =
        throw UnsupportedOperationException("ext-run QuickJs: set() is not supported")

    fun <T> get(name: String, type: Class<T>): T =
        throw UnsupportedOperationException("ext-run QuickJs: get() is not supported")

    override fun close() = context.close()

    private inline fun <R> js(block: () -> R): R = try {
        block()
    } catch (e: PolyglotException) {
        if (e.isHostException) throw e.asHostException()
        if (e.isInternalError || e.isCancelled) throw e
        val stack = e.polyglotStackTrace.filter { it.isGuestFrame }.joinToString("\n") { "    at $it" }
        throw QuickJsException(e.message ?: "Error", stack)
    }

    private fun convert(value: Value): Any? = when {
        value.isNull -> null
        value.isString -> value.asString()
        value.isBoolean -> value.asBoolean()
        value.isNumber -> if (value.fitsInInt()) value.asInt() else value.asDouble()
        value.hasArrayElements() -> Array(value.arraySize.toInt()) { convert(value.getArrayElement(it.toLong())) }
        else -> null
    }

    companion object {
        init {
            // The fat-jar classpath has no Truffle attach library; the interpreter is enough here.
            System.setProperty("polyglotimpl.AttachLibraryFailureAction", "ignore")
        }

        @JvmStatic
        fun create(): QuickJs = QuickJs()
    }
}
