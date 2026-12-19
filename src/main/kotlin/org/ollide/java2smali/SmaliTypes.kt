package org.ollide.java2smali

/** Converts the type descriptors and generic signatures of smali code into Java or Kotlin syntax. */
object SmaliTypes {

    private val KOTLIN_PRIMITIVES = mapOf('V' to "Unit", 'Z' to "Boolean", 'B' to "Byte", 'S' to "Short", 'C' to "Char",
            'I' to "Int", 'J' to "Long", 'F' to "Float", 'D' to "Double")

    /** Classes of Java which Kotlin sees as its own classes, the boxed primitives as the primitive types. */
    private val KOTLIN_CLASSES: Map<String, String> = buildMap {
        listOf("Object" to "Any", "String" to "String", "CharSequence" to "CharSequence", "Throwable" to "Throwable",
                "Cloneable" to "Cloneable", "Number" to "Number", "Comparable" to "Comparable", "Enum" to "Enum",
                "Integer" to "Int", "Long" to "Long", "Short" to "Short", "Byte" to "Byte", "Float" to "Float", "Double" to "Double",
                "Boolean" to "Boolean", "Character" to "Char").forEach { (java, kotlin) -> put("java/lang/$java", "kotlin.$kotlin") }
        put("java/lang/annotation/Annotation", "kotlin.Annotation")
        put("java/lang/Iterable", "kotlin.collections.Iterable")
        listOf("Iterator", "Collection", "List", "Set", "Map", "ListIterator").forEach { put("java/util/$it", "kotlin.collections.$it") }
        put("java/util/Map\$Entry", "kotlin.collections.Map.Entry")
    }

    /** `[I` → `IntArray`, `[Ljava/lang/String;` → `Array<String>`, `Ljava/lang/Object;` → `Any`, other classes without their package. */
    fun kotlinName(descriptor: String): String = kotlin(descriptor) { internal ->
        KOTLIN_CLASSES[internal]?.removePrefix("kotlin.collections.")?.removePrefix("kotlin.") ?: nested(internal.substringAfterLast('/'))
    }

    /** `Ljava/util/List;` → `kotlin.collections.List`, `Ljava/util/Locale;` → `java.util.Locale` */
    fun kotlinQualifiedName(descriptor: String): String = kotlin(descriptor) { KOTLIN_CLASSES[it] ?: qualified(it) }

    private inline fun kotlin(descriptor: String, className: (String) -> String): String {
        val dimensions = descriptor.takeWhile { it == '[' }.length
        val element = descriptor.substring(dimensions)
        val primitive = KOTLIN_PRIMITIVES[element.singleOrNull()]
        // an array of primitives has a class of its own: IntArray
        var name = if (primitive != null && dimensions > 0) "${primitive}Array" else primitive ?: className(element.removePrefix("L").removeSuffix(";"))
        repeat(if (primitive != null && dimensions > 0) dimensions - 1 else dimensions) { name = "Array<$name>" }
        return name
    }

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
    fun typeSignature(signature: String, kotlin: Boolean = false): String? = parse(signature, kotlin) { referenceType().also { expectEnd() } }

    /** `<T:Ljava/lang/Object;>(TT;)V` → `<T>`, `T`, `void`. Null if it can't be parsed. */
    fun methodSignature(signature: String, kotlin: Boolean = false): MethodSignature? = parse(signature, kotlin) {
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
    fun classSignature(signature: String, kotlin: Boolean = false): Triple<String, String, List<String>>? = parse(signature, kotlin) {
        val typeParameters = typeParameters()
        val superclass = referenceType()
        val interfaces = mutableListOf<String>()
        while (peek() != null) interfaces += referenceType()
        Triple(typeParameters, superclass, interfaces)
    }

    private fun <T> parse(signature: String, kotlin: Boolean, parse: SignatureParser.() -> T): T? =
            try {
                SignatureParser(signature, kotlin).parse()
            } catch (_: IllegalArgumentException) {
                null
            }

    /** Parses the generic signatures of the JVM specification (4.7.9.1), with simple class names, in Java or Kotlin syntax. */
    private class SignatureParser(private val s: String, private val kotlin: Boolean) {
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
                bounds.remove(if (kotlin) "Any" else "Object")
                parameters += when {
                    bounds.isEmpty() -> name
                    // Kotlin declares further bounds in a where clause, the first one is enough to know the type
                    kotlin -> "$name : ${bounds.first()}"
                    else -> "$name extends ${bounds.joinToString(" & ")}"
                }
            }
            expect('>')
            return parameters.joinToString(", ", "<", ">")
        }

        fun javaType(): String {
            val c = peek() ?: throw IllegalArgumentException()
            (if (kotlin) KOTLIN_PRIMITIVES else PRIMITIVES)[c]?.let {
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
                val primitive = KOTLIN_PRIMITIVES[peek()]
                when {
                    !kotlin -> javaType() + "[]"
                    primitive != null -> "${primitive}Array".also { i++ }
                    else -> "Array<${referenceType()}>"
                }
            }
            else -> throw IllegalArgumentException()
        }

        /** `Outer<T>.Inner<U>`: the first class with its package, which is left out, the inner classes by their names. */
        private fun classType(): String {
            expect('L')
            val result = StringBuilder()
            var isFirst = true
            while (true) {
                val name = identifier()
                result.append(if (isFirst) (if (kotlin) kotlinName("L$name;") else simpleName("L$name;")) else name)
                isFirst = false
                if (peek() == '<') result.append(typeArguments())
                when (peek()) {
                    '.' -> result.append('.').also { i++ }
                    ';' -> break
                    else -> throw IllegalArgumentException()
                }
            }
            expect(';')
            return result.toString()
        }

        private fun typeArguments(): String {
            expect('<')
            val arguments = mutableListOf<String>()
            while (peek() != '>') {
                arguments += when (peek()) {
                    '*' -> (if (kotlin) "*" else "?").also { i++ }
                    '+' -> (if (kotlin) "out " else "? extends ").also { i++ } + referenceType()
                    '-' -> (if (kotlin) "in " else "? super ").also { i++ } + referenceType()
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
