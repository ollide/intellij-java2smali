package org.ollide.java2smali

/**
 * Explanations of the Dalvik instructions and smali directives, written for people who know Java but not smali.
 * The docs show what a line does as Java, so the descriptions explain what that doesn't show: types, variants, exceptions.
 * Code is written in backticks.
 */
object SmaliInstructions {

    /** Which registers an instruction writes: none, its first register or the register pair starting there. */
    enum class Writes { NONE, SINGLE, WIDE }

    /** @param syntax the format of the official reference, each letter stands for 4 bits */
    class Instruction(val syntax: String, val description: String, val writes: Writes)

    fun find(name: String): Instruction? = INSTRUCTIONS[name] ?: if (isOptimized(name)) OPTIMIZED else null

    /** Instructions of optimized dex files (odex), they don't occur in dex files created by D8. */
    fun isOptimized(name: String) = name.endsWith("-quick") || name.startsWith("execute-inline") ||
            name.contains("-volatile") || name in setOf("invoke-object-init/range", "return-void-barrier",
            "return-void-no-barrier", "throw-verification-error")

    /** Whether an instruction may throw an exception, which continues at a handler of its try block. */
    fun canThrow(name: String): Boolean {
        val op = name.substringBefore('/')
        return op in THROWING || THROWING_PREFIXES.any { op.startsWith(it) }
    }

    private val THROWING = setOf("new-instance", "new-array", "filled-new-array", "fill-array-data", "check-cast", "instance-of", "throw",
            "monitor-enter", "monitor-exit", "array-length", "const-class", "const-method-handle", "const-method-type",
            "div-int", "rem-int", "div-long", "rem-long")
    private val THROWING_PREFIXES = listOf("invoke-", "aget", "aput", "iget", "iput", "sget", "sput")

    /** Whether the first register is read, not only written. */
    fun readsFirst(name: String): Boolean = find(name)?.writes == Writes.NONE || name.endsWith("/2addr")

    /** The positions of the registers which are read as a `long` or `double`, which includes the next register. */
    fun wideOperands(name: String): Set<Int> {
        val arithmetic = ARITHMETIC.matchEntire(name)
        return when {
            name.startsWith("move-wide") -> setOf(1)
            name in setOf("return-wide", "aput-wide", "iput-wide", "sput-wide") -> setOf(0)
            name in setOf("cmp-long", "cmpl-double", "cmpg-double") -> setOf(1, 2)
            arithmetic != null -> {
                val isShift = arithmetic.groupValues[1] in setOf("shl", "shr", "ushr")
                val operands = if (arithmetic.groupValues[3].isNotEmpty()) listOf(0, 1) else listOf(1, 2)
                // the distance of a shift is an int
                (if (isShift) operands.dropLast(1) else operands).toSet()
            }
            UNARY_WIDE.matches(name) -> setOf(1)
            else -> emptySet()
        }
    }

    private val ARITHMETIC = Regex("""(add|sub|mul|div|rem|and|or|xor|shl|shr|ushr)-(long|double)(/2addr)?""")
    private val UNARY_WIDE = Regex("""(?:neg|not)-(?:long|double)|(?:long|double)-to-\w+""")

    private val OPTIMIZED = Instruction("", "Optimized instruction of an odex file. It doesn't occur in dex files created by D8.", Writes.NONE)

    private val INSTRUCTIONS: Map<String, Instruction> = LinkedHashMap<String, Instruction>().apply {
        fun add(name: String, operands: String, description: String, writes: Writes = Writes.NONE) {
            put(name, Instruction("$name $operands".trim(), description, writes))
        }

        fun writes(wide: Boolean) = if (wide) Writes.WIDE else Writes.SINGLE

        val wide = "A `long` or `double` takes two registers, e.g. `v0` and `v1`, smali only names the first."
        val from16 = "The `/from16` variant can read registers up to `v65535`."
        val sixteen = "The `/16` variant can use registers up to `v65535` for both."

        add("nop", "", "Does nothing. It pads data tables like `.packed-switch` to a 4-byte boundary, " +
                "or stands for a line of the source without code of its own, so that a debugger can stop there.")

        // moves and returns
        val kinds = listOf(
                Triple("", "a value of a single register: `int`, `float`, `boolean`, `byte`, `char` or `short`", ""),
                Triple("-wide", "a `long` or `double`", " $wide"),
                Triple("-object", "an object reference", ""))
        for ((suffix, kind, note) in kinds) {
            val isWide = suffix == "-wide"
            add("move$suffix", "vA, vB", "Copies $kind.$note", writes(isWide))
            add("move$suffix/from16", "vAA, vBBBB", "Copies $kind.$note $from16", writes(isWide))
            add("move$suffix/16", "vAAAA, vBBBB", "Copies $kind.$note $sixteen", writes(isWide))
            add("move-result$suffix", "vAA", "Stores the result of the method call right before it, which is $kind. " +
                    "Without a `move-result`, the result is discarded." +
                    if (suffix == "-object") " Also gets the array of a `filled-new-array`." else "", writes(isWide))
            add("return$suffix", "vAA", "Returns from the method with $kind.$note")
        }
        add("move-exception", "vAA", "Stores the exception that has been caught, like the variable of a `catch` block. " +
                "It is the first instruction of an exception handler, see `.catch`.", Writes.SINGLE)
        add("return-void", "", "Returns from a method without a return value. Constructors and static initializers end with it too.")

        // constants
        val hex = "Smali writes numbers in hex, hover a number to see its decimal value."
        add("const/4", "vA, #+B", "Loads a constant from -8 to 7, the shortest form. $hex", Writes.SINGLE)
        add("const/16", "vAA, #+BBBB", "Loads a constant from -32768 to 32767. $hex", Writes.SINGLE)
        add("const", "vAA, #+BBBBBBBB", "Loads any 32-bit constant, an `int` or the bits of a `float`. $hex", Writes.SINGLE)
        add("const/high16", "vAA, #+BBBB0000", "Loads a 32-bit constant whose lower 16 bits are zero, which takes less space. " +
                "Many `float` values are like that, e.g. `1.0f` is `0x3f800000`.", Writes.SINGLE)
        add("const-wide/16", "vAA, #+BBBB", "Loads a constant from -32768 to 32767 as `long`. $wide", Writes.WIDE)
        add("const-wide/32", "vAA, #+BBBBBBBB", "Loads a 32-bit constant as `long`. $wide", Writes.WIDE)
        add("const-wide", "vAA, #+BBBBBBBBBBBBBBBB", "Loads any 64-bit constant, a `long` or the bits of a `double`. $wide", Writes.WIDE)
        add("const-wide/high16", "vAA, #+BBBB000000000000", "Loads a 64-bit constant whose lower 48 bits are zero, which takes less space. " +
                "Many `double` values are like that, e.g. `1.0` is `0x3ff0000000000000L`. $wide", Writes.WIDE)
        add("const-string", "vAA, string", "Loads a string constant. Constants are interned: equal constants are the same object.", Writes.SINGLE)
        add("const-string/jumbo", "vAA, string", "Loads a string constant. The `/jumbo` variant is needed if the dex file has more than 65535 strings.", Writes.SINGLE)
        add("const-class", "vAA, type", "Loads the `Class` object of a type, like `Foo.class`. Loads the class if necessary.", Writes.SINGLE)
        add("const-method-handle", "vAA, method_handle", "Loads a `MethodHandle` constant. Requires API level 28.", Writes.SINGLE)
        add("const-method-type", "vAA, proto", "Loads a `MethodType` constant. Requires API level 28.", Writes.SINGLE)

        // objects
        add("monitor-enter", "vAA", "Acquires the lock of the object and waits while another thread holds it: the start of a `synchronized` block. " +
                "`declared-synchronized` methods use it as well, unlike in Java bytecode.")
        add("monitor-exit", "vAA", "Releases the lock of the object: the end of a `synchronized` block. " +
                "A `.catchall` handler releases it as well if an exception is thrown.")
        add("check-cast", "vAA, type", "Casts the object, like `(Type) x`. Throws a `ClassCastException` if it isn't an instance of the type, `null` passes.")
        add("instance-of", "vA, vB, type", "Stores 1 if the object is an instance of the type, otherwise 0, like `x instanceof Type`. It is 0 for `null`.", Writes.SINGLE)
        add("new-instance", "vAA, type", "Creates an object without calling a constructor. The `invoke-direct` of the constructor `<init>` follows, " +
                "together they are `new Type(…)`.", Writes.SINGLE)
        add("throw", "vAA", "Throws the exception.")

        // arrays
        add("array-length", "vA, vB", "Gets the length of an array. Throws a `NullPointerException` for `null`.", Writes.SINGLE)
        add("new-array", "vA, vB, type", "Creates an array of the given length, filled with 0, `false` or `null`.", Writes.SINGLE)
        val filled = "Creates an array with the values of the registers, e.g. for varargs or an array initializer. A `move-result-object` gets the array."
        add("filled-new-array", "{vC, vD, …}, type", filled)
        add("filled-new-array/range", "{vCCCC .. vNNNN}, type", "$filled The `/range` variant takes consecutive registers.")
        add("fill-array-data", "vAA, :label", "Copies the constants of the `.array-data` table at the label into an existing array, " +
                "e.g. for an array initializer like `{1, 2, 3}`.")

        // jumps
        add("goto", ":label", "Jumps to the label, e.g. over the else branch or back to the start of a loop.")
        add("goto/16", ":label", "Jumps to the label. The `/16` variant jumps further than `goto`.")
        add("goto/32", ":label", "Jumps to the label. The `/32` variant jumps further than `goto/16`.")
        val switch = "Continues with the next instruction, the default, if no case matches."
        add("packed-switch", "vAA, :label", "A `switch` whose cases are consecutive values, with the jump table `.packed-switch` at the label. $switch")
        add("sparse-switch", "vAA, :label", "A `switch` whose values have gaps, with the jump table `.sparse-switch` at the label. $switch " +
                "A `switch` on strings becomes a `sparse-switch` on their `hashCode()`, followed by `equals` checks.")

        // comparisons
        val compareResult = "The result is 0 if they are equal, 1 if the first is greater and -1 if it is smaller."
        add("cmpl-float", "vAA, vBB, vCC", "Compares two `float`s. $compareResult If one is NaN, the result is -1 (l for less), as needed for `>` and `>=`.", Writes.SINGLE)
        add("cmpg-float", "vAA, vBB, vCC", "Compares two `float`s. $compareResult If one is NaN, the result is 1 (g for greater), as needed for `<` and `<=`.", Writes.SINGLE)
        add("cmpl-double", "vAA, vBB, vCC", "Compares two `double`s. $compareResult If one is NaN, the result is -1 (l for less), as needed for `>` and `>=`.", Writes.SINGLE)
        add("cmpg-double", "vAA, vBB, vCC", "Compares two `double`s. $compareResult If one is NaN, the result is 1 (g for greater), as needed for `<` and `<=`.", Writes.SINGLE)
        add("cmp-long", "vAA, vBB, vCC", "Compares two `long`s. $compareResult An `if-*z` instruction usually checks the result.", Writes.SINGLE)
        val condition = "Otherwise it continues with the next instruction. The condition is often the opposite of the source: " +
                "`if (x > 0) { … }` jumps over the block if `x <= 0`."
        for (test in listOf("eq", "ne", "lt", "ge", "gt", "le")) {
            add("if-$test", "vA, vB, :label", "Jumps to the label if the comparison of two `int`s or references is true. $condition")
            val zero = if (test == "eq" || test == "ne") "0, `false` or `null`" else "0"
            add("if-${test}z", "vAA, :label", "Jumps to the label if the comparison with $zero is true. $condition")
        }

        // array elements and fields
        val types = listOf(
                "" to "an `int` or `float`", "-wide" to "a `long` or `double`", "-object" to "an object reference", "-boolean" to "a `boolean`",
                "-byte" to "a `byte`", "-char" to "a `char`", "-short" to "a `short`")
        val nullPointer = "Throws a `NullPointerException` if the object is `null`."
        for ((suffix, type) in types) {
            val isWide = suffix == "-wide"
            val note = if (isWide) " $wide" else ""
            add("aget$suffix", "vAA, vBB, vCC", "Reads an element of an array, which is $type.$note " +
                    "Throws a `NullPointerException` or an `ArrayIndexOutOfBoundsException`.", writes(isWide))
            add("aput$suffix", "vAA, vBB, vCC", "Writes an element of an array, which is $type.$note " +
                    "Throws a `NullPointerException` or an `ArrayIndexOutOfBoundsException`" +
                    (if (suffix == "-object") ", or an `ArrayStoreException` if the array can't hold the object." else "."))
            add("iget$suffix", "vA, vB, field", "Reads a field of an object, which is $type.$note $nullPointer", writes(isWide))
            add("iput$suffix", "vA, vB, field", "Writes a field of an object, which is $type.$note $nullPointer")
            add("sget$suffix", "vAA, field", "Reads a static field, which is $type. Initializes its class first if necessary.$note", writes(isWide))
            add("sput$suffix", "vAA, field", "Writes a static field, which is $type. Initializes its class first if necessary.$note")
        }

        // method calls
        val arguments = "The first register is the object, the others are the arguments, a `long` or `double` takes two."
        val result = "A `move-result` right after it gets the return value."
        val invokes = listOf(
                "virtual" to "Calls a method that may be overridden: the runtime picks the implementation of the object's class. $arguments $result",
                "super" to "Calls the implementation of the superclass, like `super.foo()`. $arguments $result",
                "direct" to "Calls a method without looking for overrides: a constructor `<init>` or a private method. $arguments $result",
                "static" to "Calls a static method, all registers are arguments, a `long` or `double` takes two. " +
                        "Initializes the class first if necessary. $result",
                "interface" to "Calls a method of an interface: the runtime finds the implementation of the object's class. $arguments $result",
                "polymorphic" to "Calls a signature-polymorphic method like `MethodHandle.invoke`, with the types of the call in the proto. " +
                        "Requires API level 26. $result",
                "custom" to "Calls a call site that a bootstrap method creates, like `invokedynamic` in Java bytecode. " +
                        "D8 replaces most of them, e.g. for lambdas. $result")
        for ((kind, description) in invokes) {
            val target = when (kind) {
                "polymorphic" -> "method, proto"
                "custom" -> "call_site"
                else -> "method"
            }
            add("invoke-$kind", "{vC, vD, …}, $target", "$description Up to five registers.")
            add("invoke-$kind/range", "{vCCCC .. vNNNN}, $target", "$description The `/range` variant takes any number of consecutive registers.")
        }

        // unary operations
        for (type in listOf("int", "long", "float", "double")) {
            add("neg-$type", "vA, vB", "Negates a `$type`.", writes(type == "long" || type == "double"))
        }
        for (type in listOf("int", "long")) {
            add("not-$type", "vA, vB", "Inverts all bits of a `$type`, like `~x`.", writes(type == "long"))
        }
        val conversions = listOf("int" to "long", "int" to "float", "int" to "double", "long" to "int", "long" to "float",
                "long" to "double", "float" to "int", "float" to "long", "float" to "double", "double" to "int",
                "double" to "long", "double" to "float", "int" to "byte", "int" to "char", "int" to "short")
        for ((from, to) in conversions) {
            val note = when {
                (from == "float" || from == "double") && (to == "int" || to == "long") ->
                    " Rounds toward zero, NaN becomes 0 and values out of range become the smallest or largest `$to`."
                from == "long" && to == "int" -> " Keeps the lower 32 bits."
                to == "byte" || to == "short" -> " Keeps the lower bits and extends the sign."
                to == "char" -> " Keeps the lower 16 bits."
                else -> ""
            }
            add("$from-to-$to", "vA, vB", "Converts from `$from` to `$to`, like `($to) x`.$note", writes(to == "long" || to == "double"))
        }

        // binary operations
        val division = " Throws an `ArithmeticException` if an `int` or `long` is divided by zero."
        val shift = " Only the lower 5 bits of the distance count, 6 for a `long`."
        val operations = listOf(
                "add" to "Adds", "sub" to "Subtracts", "mul" to "Multiplies", "div" to "Divides",
                "rem" to "Calculates the remainder of a division of", "and" to "Calculates the bitwise and of",
                "or" to "Calculates the bitwise or of", "xor" to "Calculates the bitwise exclusive or of",
                "shl" to "Shifts the bits to the left in", "shr" to "Shifts the bits to the right and keeps the sign in",
                "ushr" to "Shifts the bits to the right and fills with zeros in")
        val notes = mapOf("div" to division, "rem" to " The result has the sign of the dividend.$division",
                "shl" to shift, "shr" to shift, "ushr" to shift)
        val bitwise = setOf("and", "or", "xor", "shl", "shr", "ushr")
        val twoAddress = " The `/2addr` variant stores the result in the first operand, which saves space."
        for ((operation, verb) in operations) {
            val note = notes[operation] ?: ""
            for (type in listOf("int", "long", "float", "double")) {
                if (operation in bitwise && (type == "float" || type == "double")) continue
                val isWide = type == "long" || type == "double"
                // the distance of a shift is an int
                val wideNote = if (isWide) " A `$type` takes two registers." else ""
                add("$operation-$type", "vAA, vBB, vCC", "$verb `$type`s.$note$wideNote", writes(isWide))
                add("$operation-$type/2addr", "vA, vB", "$verb `$type`s.$note$twoAddress", writes(isWide))
            }
            if (operation !in setOf("sub", "shl", "shr", "ushr")) {
                add("$operation-int/lit16", "vA, vB, #+CCCC", "$verb `int`s, the second is a 16-bit constant.$note", Writes.SINGLE)
            }
            if (operation != "sub") {
                add("$operation-int/lit8", "vAA, vBB, #+CC", "$verb `int`s, the second is an 8-bit constant.$note", Writes.SINGLE)
            }
        }
        val rsub = "Subtracts a register from a constant (reverse subtract). Subtracting a constant is an `add-int/lit*` with a negative constant."
        add("rsub-int", "vA, vB, #+CCCC", "$rsub The constant has 16 bits.", Writes.SINGLE)
        add("rsub-int/lit8", "vAA, vBB, #+CC", "$rsub The constant has 8 bits.", Writes.SINGLE)
    }

    val DIRECTIVES: Map<String, String> = mapOf(
            ".class" to "Declares the class: its modifiers and its name.",
            ".super" to "The superclass of the class.",
            ".implements" to "An interface the class implements.",
            ".source" to "The source file the class was compiled from. D8 uses `D8\$\$SyntheticClass` for classes it generates.",
            ".field" to "Declares a field: its modifiers, name and type, and optionally the initial value of a static field.",
            ".end field" to "The end of a field with annotations.",
            ".method" to "Declares a method: its modifiers, name, the parameter types in parentheses and the return type.",
            ".end method" to "The end of the method.",
            ".registers" to "The number of registers of the method, including the parameter registers.",
            ".locals" to "The number of local registers of the method, not counting the parameter registers.",
            ".param" to "Debug info: the name of a parameter.",
            ".end param" to "The end of a parameter with annotations.",
            ".local" to "Debug info: from here on, the register holds a local variable of the source.",
            ".end local" to "Debug info: from here on, the register no longer holds the local variable, " +
                    "e.g. because its scope ends or the register is reused.",
            ".restart local" to "Debug info: from here on, the register holds the local variable again, e.g. in another branch.",
            ".line" to "Debug info: the following instructions were compiled from this line of the source file.",
            ".prologue" to "Debug info: the end of the method's setup, a debugger stops after it.",
            ".epilogue" to "Debug info: the start of the method's cleanup.",
            ".annotation" to "An annotation. Its visibility is `build` (only in the source), `runtime` (via reflection) " +
                    "or `system` (used by the Android runtime itself).",
            ".end annotation" to "The end of the annotation.",
            ".subannotation" to "An annotation used as value of another annotation.",
            ".end subannotation" to "The end of the annotation.",
            ".enum" to "An enum constant used as value of an annotation.",
            ".catch" to "Exceptions of the type thrown between the first two labels are handled at the third label.",
            ".catchall" to "Any exception thrown between the first two labels is handled at the third label, " +
                    "e.g. for a `finally` block or to release the lock of a `synchronized` block.",
            ".array-data" to "The constants for a `fill-array-data`. The number is the size of an element in bytes.",
            ".end array-data" to "The end of the array data.",
            ".packed-switch" to "The jump table of a `packed-switch`: the value of the first case, then one label per value.",
            ".end packed-switch" to "The end of the jump table.",
            ".sparse-switch" to "The jump table of a `sparse-switch`: the value and the label of each case.",
            ".end sparse-switch" to "The end of the jump table.",
    )

    val MODIFIERS: Map<String, String> = mapOf(
            "synthetic" to "Generated by the compiler, it doesn't exist in the source code.",
            "bridge" to "Generated by the compiler to forward a call, e.g. for generics or covariant return types.",
            "constructor" to "A constructor `<init>` or the static initializer `<clinit>`.",
            "declared-synchronized" to "Declared as `synchronized`. Unlike in Java bytecode, the method locks itself with `monitor-enter`.",
            "varargs" to "The last parameter takes a variable number of arguments (`…`).",
            "system" to "An annotation used by the Android runtime itself, e.g. for nested classes, generics or thrown exceptions.",
            "runtime" to "An annotation which is visible at runtime via reflection.",
            "build" to "An annotation which is only visible at build time.",
    )

    /** Annotations which the compilers add, with what they mean. */
    val ANNOTATIONS: Map<String, String> = mapOf(
            "Ldalvik/annotation/Signature;" to "The generic signature, as the descriptors of the code only contain the erased types. " +
                    "The strings form the signature when they are joined.",
            "Ldalvik/annotation/Throws;" to "The exceptions of the `throws` clause of the method.",
            "Ldalvik/annotation/InnerClass;" to "Marks a nested class with its simple name and its modifiers in the source. " +
                    "The name is `null` for anonymous classes.",
            "Ldalvik/annotation/EnclosingClass;" to "The class this nested class is declared in.",
            "Ldalvik/annotation/EnclosingMethod;" to "The method this local or anonymous class is declared in.",
            "Ldalvik/annotation/MemberClasses;" to "The nested classes declared in this class.",
            "Ldalvik/annotation/MethodParameters;" to "The names and modifiers of the parameters, e.g. from `javac -parameters`.",
            "Ldalvik/annotation/AnnotationDefault;" to "The default values of the elements of an annotation type.",
            "Ldalvik/annotation/SourceDebugExtension;" to "Additional debug info, e.g. Kotlin's mapping of the lines of inlined functions.",
            "Ldalvik/annotation/NestHost;" to "The class whose nest this class belongs to. Classes of a nest may access each other's private members.",
            "Ldalvik/annotation/NestMembers;" to "The classes of the nest of this class. Classes of a nest may access each other's private members.",
            "Ldalvik/annotation/Record;" to "The components of a record: their names and types.",
            "Ldalvik/annotation/PermittedSubclasses;" to "The permitted subclasses of a sealed class.",
            "Lkotlin/Metadata;" to "Kotlin's description of the class, e.g. properties, nullability and default arguments, " +
                    "which Java bytecode can't express. It is folded, as it isn't human-readable.",
            "Lkotlin/jvm/internal/SourceDebugExtension;" to "Kotlin's mapping of the lines of inlined functions to their source.",
            "Lcom/android/tools/r8/annotations/LambdaMethod;" to "Added by D8: the method which contains the code of this lambda.",
            "Lorg/jetbrains/annotations/NotNull;" to "The value is never `null`. Kotlin adds it for non-nullable types.",
            "Lorg/jetbrains/annotations/Nullable;" to "The value may be `null`. Kotlin adds it for nullable types.",
    )
}
