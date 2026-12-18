package org.ollide.java2smali

/** Converts the type descriptors and generic signatures of smali code into Java syntax. */
object SmaliTypes {

    private val PRIMITIVES = mapOf('V' to "void", 'Z' to "boolean", 'B' to "byte", 'S' to "short", 'C' to "char",
            'I' to "int", 'J' to "long", 'F' to "float", 'D' to "double")

    /** Splits e.g. `I[Ljava/lang/String;J` into its descriptors. */
    fun parseDescriptors(descriptors: String): List<String> {
        val result = mutableListOf<String>()
        var i = 0
        while (i < descriptors.length) {
            val start = i
            while (i < descriptors.length && descriptors[i] == '[') i++
            if (i >= descriptors.length) break
            i = if (descriptors[i] == 'L') descriptors.indexOf(';', i).let { if (it < 0) descriptors.length else it + 1 } else i + 1
            result += descriptors.substring(start, i)
        }
        return result
    }

    /** `[Ljava/lang/String;` → `String[]`, classes of java.lang without their package, nested classes with a dot. */
    fun javaName(descriptor: String): String = name(descriptor) { internal ->
        qualified(internal).let { if (it.startsWith("java.lang.") && it.count { c -> c == '.' } == 2) it.removePrefix("java.lang.") else it }
    }

    /** `Ljava/util/Map$Entry;` → `java.util.Map.Entry` */
    fun qualifiedName(descriptor: String): String = name(descriptor) { qualified(it) }

    /** Without the package: `Lcom/example/Foo$Bar;` → `Foo.Bar` */
    fun simpleName(descriptor: String): String = name(descriptor) { nested(it.substringAfterLast('/')) }

    /** Whether a value of the type is a reference: an object or an array. */
    fun isReference(descriptor: String) = descriptor.startsWith("L") || descriptor.startsWith("[")

    /** Long and double values take two registers. */
    fun isWide(descriptor: String) = descriptor == "J" || descriptor == "D"

    private inline fun name(descriptor: String, className: (String) -> String): String {
        val dimensions = descriptor.takeWhile { it == '[' }.length
        val element = descriptor.substring(dimensions)
        val name = PRIMITIVES[element.singleOrNull()] ?: className(element.removePrefix("L").removeSuffix(";"))
        return name + "[]".repeat(dimensions)
    }

    private fun qualified(internalName: String) = nested(internalName.replace('/', '.'))

    /** `Foo$Bar` → `Foo.Bar`, but generated names like `Foo$0` or `Foo$$Lambda` are kept. */
    private fun nested(name: String) = NESTED.replace(name, ".")

    private val NESTED = Regex("""\$(?=\p{L})""")

    /** A generic method signature in Java syntax. */
    class MethodSignature(val typeParameters: String, val parameters: List<String>, val returnType: String, val exceptions: List<String>)

    /** `Ljava/util/List<Ljava/lang/String;>;` → `List<String>`. Null if it can't be parsed. */
    fun typeSignature(signature: String): String? = parse(signature) { referenceType().also { expectEnd() } }

    /** `<T:Ljava/lang/Object;>(TT;)V` → `<T>`, `T`, `void`. Null if it can't be parsed. */
    fun methodSignature(signature: String): MethodSignature? = parse(signature) {
        val typeParameters = typeParameters()
        expect('(')
        val parameters = mutableListOf<String>()
        while (peek() != ')') parameters += javaType()
        expect(')')
        val returnType = javaType()
        val exceptions = mutableListOf<String>()
        while (peek() == '^') {
            expect('^')
            exceptions += referenceType()
        }
        expectEnd()
        MethodSignature(typeParameters, parameters, returnType, exceptions)
    }

    /** `<T:Ljava/lang/Object;>Ljava/lang/Object;Ljava/lang/Comparable<TT;>;` → `<T>`, `Object`, `Comparable<T>`. */
    fun classSignature(signature: String): Triple<String, String, List<String>>? = parse(signature) {
        val typeParameters = typeParameters()
        val superclass = referenceType()
        val interfaces = mutableListOf<String>()
        while (peek() != null) interfaces += referenceType()
        Triple(typeParameters, superclass, interfaces)
    }

    private fun <T> parse(signature: String, parse: SignatureParser.() -> T): T? =
            try {
                SignatureParser(signature).parse()
            } catch (_: IllegalArgumentException) {
                null
            }

    /** Parses the generic signatures of the JVM specification (4.7.9.1), with simple class names. */
    private class SignatureParser(private val s: String) {
        private var i = 0

        fun peek(): Char? = s.getOrNull(i)

        fun expect(c: Char) {
            require(peek() == c)
            i++
        }

        fun expectEnd() = require(i == s.length)

        fun typeParameters(): String {
            if (peek() != '<') return ""
            expect('<')
            val parameters = mutableListOf<String>()
            while (peek() != '>') {
                val name = identifier()
                val bounds = mutableListOf<String>()
                while (peek() == ':') {
                    expect(':')
                    // the class bound may be empty if there are interface bounds
                    if (peek() != ':') bounds += referenceType()
                }
                bounds.remove("Object")
                parameters += if (bounds.isEmpty()) name else "$name extends ${bounds.joinToString(" & ")}"
            }
            expect('>')
            return parameters.joinToString(", ", "<", ">")
        }

        fun javaType(): String {
            val c = peek() ?: throw IllegalArgumentException()
            PRIMITIVES[c]?.let {
                i++
                return it
            }
            return referenceType()
        }

        fun referenceType(): String = when (peek()) {
            'L' -> classType()
            'T' -> {
                expect('T')
                identifier().also { expect(';') }
            }
            '[' -> {
                expect('[')
                javaType() + "[]"
            }
            else -> throw IllegalArgumentException()
        }

        private fun classType(): String {
            expect('L')
            val name = StringBuilder()
            while (true) {
                name.append(identifier())
                if (peek() == '<') name.append(typeArguments())
                when (peek()) {
                    '.' -> name.append('.').also { i++ }
                    ';' -> break
                    else -> throw IllegalArgumentException()
                }
            }
            expect(';')
            return simpleName("L$name;")
        }

        private fun typeArguments(): String {
            expect('<')
            val arguments = mutableListOf<String>()
            while (peek() != '>') {
                arguments += when (peek()) {
                    '*' -> "?".also { i++ }
                    '+' -> "? extends ".also { i++ } + referenceType()
                    '-' -> "? super ".also { i++ } + referenceType()
                    else -> referenceType()
                }
            }
            expect('>')
            return arguments.joinToString(", ", "<", ">")
        }

        private fun identifier(): String {
            val start = i
            while (i < s.length && s[i] !in "<>.;:") i++
            require(i > start)
            return s.substring(start, i)
        }
    }
}
