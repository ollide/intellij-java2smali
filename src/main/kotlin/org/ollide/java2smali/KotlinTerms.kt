package org.ollide.java2smali

/** Explanations for Kotlin code: Kotlin's words for the Java terms of the instruction texts, and the names the compiler generates. */
object KotlinTerms {

    /** A text with code in backticks, written for Java, with its code in Kotlin, e.g. `x instanceof Type` → `x is Type`. */
    fun text(javaText: String): String = PHRASES.entries.fold(javaText) { text, (java, kotlin) -> text.replace(java, kotlin) }
            .replace(CODE) { "`${code(it.groupValues[1])}`" }

    private fun code(java: String): String {
        PRIMITIVES[java]?.let { return it }
        SNIPPETS[java]?.let { return it }
        // a conversion of primitives, `(int) x`
        CONVERSION.matchEntire(java)?.takeIf { it.groupValues[1] in PRIMITIVES }?.let { return "x.to${PRIMITIVES[it.groupValues[1]]}()" }
        return java
    }

    /** What a local variable with a name the Kotlin compiler generates is for, null for other names. */
    fun localNote(name: String): String? {
        // inlined code inside inlined code adds a suffix per level
        val levels = name.windowed(INLINED.length).count { it == INLINED }
        val base = name.replace(INLINED, "")
        val depth = if (levels > 1) " It was inlined $levels levels deep: by an inline function which was inlined itself." else ""
        INLINED_FUNCTION.matchEntire(base)?.let {
            return "Kotlin marks the code of the inline function `${it.groupValues[1]}` with this variable: its body was copied here. " +
                    "It holds no value of the source, the debugger uses it to show the inlined function.$depth"
        }
        INLINED_LAMBDA.matchEntire(base)?.let {
            return "Kotlin marks the code of a lambda passed to the inline function `${it.groupValues[1]}` with this variable: " +
                    "the lambda's body was copied here instead of creating an object for it.$depth"
        }
        val receiver = RECEIVER.matchEntire(base)?.groupValues?.get(1)
        if (levels > 0) {
            val what = receiver?.let { "the receiver of `$it`, the object it is called on" } ?: "the variable `$base`"
            return "Holds $what, in code of an inline function which was copied here. " +
                    "Kotlin adds `$INLINED` to the names of the variables of inlined code.$depth"
        }
        if (receiver != null) return "The receiver of `$receiver`: the object it is called on, `this` inside the function or lambda."
        return when (name) {
            "${D}completion" -> "The continuation of the call: where this suspend function returns its result when it resumes after suspending. " +
                    "The compiler adds it as the last parameter."
            "${D}continuation" -> "The state of this suspend function while it is suspended: its variables and the point where it continues."
            "${D}result" -> "The result of the suspend function this one waited for, or its exception, when it resumes."
            else -> null
        }
    }

    private const val D = "$"
    private const val INLINED = "${D}iv"
    private val CODE = Regex("`([^`]+)`")
    private val CONVERSION = Regex("""\((\w+)\) x""")
    private val INLINED_FUNCTION = Regex(Regex.escape("${D}i${D}f$D") + "([^$D]+)")
    private val INLINED_LAMBDA = Regex(Regex.escape("${D}i${D}a$D-") + "([^-]+)-.*")
    private val RECEIVER = Regex(Regex.escape("${D}this$D") + "([^$D]+)")

    private val PRIMITIVES = mapOf("int" to "Int", "long" to "Long", "short" to "Short", "byte" to "Byte", "char" to "Char",
            "float" to "Float", "double" to "Double", "boolean" to "Boolean", "void" to "Unit")

    private val SNIPPETS = mapOf(
            "x instanceof Type" to "x is Type",
            "new Type(…)" to "Type(…)",
            "Foo.class" to "Foo::class.java",
            "~x" to "x.inv()",
            "(Type) x" to "x as Type",
            "switch" to "when",
            "{1, 2, 3}" to "intArrayOf(1, 2, 3)",
            "javac -parameters" to "-java-parameters",
    )

    /** Phrases whose Kotlin version needs more than the code changed. */
    private val PHRASES = mapOf(
            "Declared as `synchronized`" to "Annotated with `@Synchronized`",
            "the `throws` clause of the method" to "the `@Throws` annotation of the method",
            "an array initializer like" to "an array like",
    )
}

/**
 * The line mapping of the `SourceDebugExtension` (JSR 45), which Kotlin writes for inline functions: their code gets
 * line numbers after the end of the file, the mapping tells their file and line.
 */
class Smap private constructor(private val files: Map<Int, File>, private val lines: List<Range>, private val callSites: List<Range>) {

    /** @param path the class of the file, e.g. `kotlin/collections/CollectionsKt___CollectionsKt` */
    class File(val name: String, val path: String?)

    /** The files of the code, the source file and the files of inline functions. */
    val inlinedFiles: List<File> get() = files.filterKeys { it > 0 }.values.filter { it.path != FAKE_FILE }

    /** Where [line] of the bytecode comes from, null if the mapping doesn't contain it. */
    fun source(line: Int): Pair<File, Int>? = map(lines, line)

    /** The line of the source file which calls the inline function [line] belongs to. */
    fun callSite(line: Int): Int? = map(callSites, line)?.second

    private fun map(ranges: List<Range>, line: Int): Pair<File, Int>? {
        val range = ranges.firstOrNull { line >= it.outputStart && line < it.outputStart + it.repeat * it.increment } ?: return null
        val file = files[range.file] ?: return null
        return file to range.inputStart + (line - range.outputStart) / range.increment
    }

    private class Range(val inputStart: Int, val file: Int, val repeat: Int, val outputStart: Int, val increment: Int)

    companion object {
        /** Kotlin maps the code of inlined lambdas to this file, which doesn't exist. */
        private const val FAKE_FILE = "kotlin/jvm/internal/FakeKt"

        /** Parses the strata `Kotlin` and `KotlinDebug`, null if [text] isn't a mapping. */
        fun parse(text: String): Smap? {
            val lines = text.lines()
            if (lines.firstOrNull() != "SMAP") return null
            val strata = mutableMapOf<String, Pair<Map<Int, File>, List<Range>>>()
            var index = 0
            while (index < lines.size) {
                if (!lines[index].startsWith("*S ")) {
                    index++
                    continue
                }
                val name = lines[index].removePrefix("*S ").trim()
                val files = mutableMapOf<Int, File>()
                val ranges = mutableListOf<Range>()
                index++
                var section = ""
                var lastFile = 1
                while (index < lines.size && !lines[index].startsWith("*S ") && lines[index] != "*E") {
                    val line = lines[index]
                    when {
                        line.startsWith("*") -> section = line
                        section == "*F" && line.startsWith("+ ") -> {
                            val id = line.removePrefix("+ ").substringBefore(' ').toIntOrNull()
                            val path = lines.getOrNull(index + 1)?.takeIf { !it.startsWith("*") && !it.startsWith("+") }
                            if (id != null) files[id] = File(line.removePrefix("+ ").substringAfter(' '), path)
                            if (path != null) index++
                        }
                        section == "*F" -> line.split(' ', limit = 2).takeIf { it.size == 2 }?.let { (id, file) ->
                            id.toIntOrNull()?.let { files[it] = File(file, null) }
                        }
                        section == "*L" -> RANGE.matchEntire(line)?.destructured?.let { (input, file, repeat, output, increment) ->
                            if (file.isNotEmpty()) lastFile = file.toInt()
                            ranges += Range(input.toInt(), lastFile, repeat.ifEmpty { "1" }.toInt(), output.toInt(), increment.ifEmpty { "1" }.toInt())
                        }
                    }
                    index++
                }
                strata[name] = files to ranges
            }
            val kotlin = strata["Kotlin"] ?: return null
            val debug = strata["KotlinDebug"]
            // the call sites refer to the files of their own stratum, which are files of the source
            val callSites = debug?.second.orEmpty()
            return Smap(kotlin.first + debug?.first.orEmpty().mapKeys { -it.key }, kotlin.second,
                    callSites.map { Range(it.inputStart, -it.file, it.repeat, it.outputStart, it.increment) })
        }

        private val RANGE = Regex("""(\d+)(?:#(\d+))?(?:,(\d+))?:(\d+)(?:,(\d+))?""")
    }
}
