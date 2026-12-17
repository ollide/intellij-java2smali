package org.ollide.java2smali

/** Short explanations of the Dalvik instructions, written for people who know Java but not smali. */
object SmaliInstructions {

    class Instruction(val syntax: String, val description: String)

    fun find(name: String): Instruction? = INSTRUCTIONS[name] ?: if (isOptimized(name)) OPTIMIZED else null

    /** Instructions of optimized dex files (odex), they don't occur in dex files created by D8. */
    private fun isOptimized(name: String) = name.endsWith("-quick") || name.startsWith("execute-inline") ||
            name.contains("-volatile") || name in setOf("invoke-object-init/range", "return-void-barrier",
            "return-void-no-barrier", "throw-verification-error")

    private val OPTIMIZED = Instruction("", "Optimized instruction of an odex file. It doesn't occur in dex files created by D8.")

    private val INSTRUCTIONS: Map<String, Instruction> = LinkedHashMap<String, Instruction>().apply {
        fun add(name: String, operands: String, description: String) {
            put(name, Instruction("$name $operands".trim(), description))
        }

        add("nop", "", "Does nothing. Also used to align data tables like .packed-switch.")

        // moves and returns
        val kinds = listOf(
                "" to "a value of a single register (int, float, boolean, …)",
                "-wide" to "a long or double, which uses a register pair",
                "-object" to "an object reference")
        for ((suffix, kind) in kinds) {
            add("move$suffix", "vA, vB", "Copies $kind from vB to vA.")
            add("move$suffix/from16", "vAA, vBBBB", "Copies $kind from vB to vA. Allows a source register up to v65535.")
            add("move$suffix/16", "vAAAA, vBBBB", "Copies $kind from vB to vA. Allows registers up to v65535.")
            add("move-result$suffix", "vAA", "Stores the result of the preceding invoke-* in vA. The result is $kind." +
                    if (suffix == "-object") " Also used after filled-new-array." else "")
            add("return$suffix", "vAA", "Returns $kind from vA.")
        }
        add("move-exception", "vAA", "Stores the exception that has just been caught in vA. Is the first instruction of a catch handler.")
        add("return-void", "", "Returns from a method without a return value.")

        // constants
        add("const/4", "vA, #+B", "Loads a 4-bit constant (-8 to 7) into vA.")
        add("const/16", "vAA, #+BBBB", "Loads a 16-bit constant into vA.")
        add("const", "vAA, #+BBBBBBBB", "Loads a 32-bit constant into vA.")
        add("const/high16", "vAA, #+BBBB0000", "Loads a 32-bit constant whose lower 16 bits are zero into vA, e.g. many float values.")
        add("const-wide/16", "vAA, #+BBBB", "Loads a 16-bit constant as long into the register pair vA, vA+1.")
        add("const-wide/32", "vAA, #+BBBBBBBB", "Loads a 32-bit constant as long into the register pair vA, vA+1.")
        add("const-wide", "vAA, #+BBBBBBBBBBBBBBBB", "Loads a 64-bit constant into the register pair vA, vA+1.")
        add("const-wide/high16", "vAA, #+BBBB000000000000", "Loads a 64-bit constant whose lower 48 bits are zero into vA, vA+1, e.g. many double values.")
        add("const-string", "vAA, string", "Loads a reference to a string constant into vA.")
        add("const-string/jumbo", "vAA, string", "Loads a reference to a string constant into vA. Used if the dex file has more than 65535 strings.")
        add("const-class", "vAA, type", "Loads the Class object of a type into vA, like Foo.class in Java.")
        add("const-method-handle", "vAA, method_handle", "Loads a method handle into vA.")
        add("const-method-type", "vAA, proto", "Loads a method type (MethodType) into vA.")

        // objects
        add("monitor-enter", "vAA", "Acquires the lock of the object in vA, the start of a synchronized block.")
        add("monitor-exit", "vAA", "Releases the lock of the object in vA, the end of a synchronized block.")
        add("check-cast", "vAA, type", "Checks that vA can be cast to the type, like (Type) x in Java. Throws a ClassCastException otherwise.")
        add("instance-of", "vA, vB, type", "Stores 1 in vA if vB is an instance of the type, otherwise 0. Like instanceof in Java.")
        add("new-instance", "vAA, type", "Creates an object of the type, without calling its constructor. An invoke-direct of <init> follows.")
        add("throw", "vAA", "Throws the exception in vA.")

        // arrays
        add("array-length", "vA, vB", "Stores the length of the array in vB in vA.")
        add("new-array", "vA, vB, type", "Creates an array of the type with vB elements and stores it in vA.")
        add("filled-new-array", "{vC, vD, …}, type", "Creates an array with the values of the registers. move-result-object gets the array.")
        add("filled-new-array/range", "{vCCCC .. vNNNN}, type", "Creates an array with the values of a range of registers. move-result-object gets the array.")
        add("fill-array-data", "vAA, :label", "Fills the array in vA with the values of the .array-data at the label.")

        // jumps
        add("goto", ":label", "Jumps to the label.")
        add("goto/16", ":label", "Jumps to the label, which may be further away than for goto.")
        add("goto/32", ":label", "Jumps to the label, which may be further away than for goto/16.")
        add("packed-switch", "vAA, :label", "Jumps to a case depending on vA, using a table of consecutive values (.packed-switch). Continues with the next instruction if no case matches.")
        add("sparse-switch", "vAA, :label", "Jumps to a case depending on vA, using a table of values with gaps (.sparse-switch). Continues with the next instruction if no case matches.")

        // comparisons
        val compareResult = "Stores 0 in vA if vB == vC, 1 if vB > vC and -1 if vB < vC."
        add("cmpl-float", "vAA, vBB, vCC", "Compares two floats. $compareResult If one is NaN, the result is -1.")
        add("cmpg-float", "vAA, vBB, vCC", "Compares two floats. $compareResult If one is NaN, the result is 1.")
        add("cmpl-double", "vAA, vBB, vCC", "Compares two doubles. $compareResult If one is NaN, the result is -1.")
        add("cmpg-double", "vAA, vBB, vCC", "Compares two doubles. $compareResult If one is NaN, the result is 1.")
        add("cmp-long", "vAA, vBB, vCC", "Compares two longs. $compareResult")
        val tests = listOf("eq" to "==", "ne" to "!=", "lt" to "<", "ge" to ">=", "gt" to ">", "le" to "<=")
        for ((test, operator) in tests) {
            add("if-$test", "vA, vB, :label", "Jumps to the label if vA $operator vB.")
            val zero = if (test == "eq" || test == "ne") "0 (or null for objects)" else "0"
            add("if-${test}z", "vAA, :label", "Jumps to the label if vA $operator $zero.")
        }

        // array elements and fields
        val types = listOf(
                "" to "int or float", "-wide" to "long or double", "-object" to "object", "-boolean" to "boolean",
                "-byte" to "byte", "-char" to "char", "-short" to "short")
        for ((suffix, type) in types) {
            add("aget$suffix", "vAA, vBB, vCC", "Reads the $type element at index vC of the array vB into vA.")
            add("aput$suffix", "vAA, vBB, vCC", "Writes the $type in vA to index vC of the array vB.")
            add("iget$suffix", "vA, vB, field", "Reads the $type field of the object in vB into vA.")
            add("iput$suffix", "vA, vB, field", "Writes the $type in vA to the field of the object in vB.")
            add("sget$suffix", "vAA, field", "Reads the static $type field into vA.")
            add("sput$suffix", "vAA, field", "Writes the $type in vA to the static field.")
        }

        // method calls
        val result = "move-result-* directly after it gets the return value."
        val invokes = listOf(
                "virtual" to "Calls a method that can be overridden. The first register is the object (this), the others are the arguments. $result",
                "super" to "Calls the superclass implementation of a method, like super.foo() in Java. The first register is this. $result",
                "direct" to "Calls a method that can't be overridden: a constructor (<init>) or a private method. The first register is the object. $result",
                "static" to "Calls a static method, all registers are arguments. $result",
                "interface" to "Calls a method of an interface. The first register is the object, the others are the arguments. $result",
                "polymorphic" to "Calls a signature-polymorphic method like MethodHandle.invoke. $result",
                "custom" to "Calls a call site which is created by a bootstrap method, like invokedynamic in Java bytecode. $result")
        for ((kind, description) in invokes) {
            val target = when (kind) {
                "polymorphic" -> "method, proto"
                "custom" -> "call_site"
                else -> "method"
            }
            add("invoke-$kind", "{vC, vD, …}, $target", description)
            add("invoke-$kind/range", "{vCCCC .. vNNNN}, $target", "$description The registers are given as a range, e.g. if there are more than five.")
        }

        // unary operations
        for (type in listOf("int", "long", "float", "double")) {
            add("neg-$type", "vA, vB", "Negates the $type in vB and stores it in vA: vA = -vB.")
        }
        for (type in listOf("int", "long")) {
            add("not-$type", "vA, vB", "Inverts the bits of the $type in vB and stores it in vA: vA = ~vB.")
        }
        val conversions = listOf("int" to "long", "int" to "float", "int" to "double", "long" to "int", "long" to "float",
                "long" to "double", "float" to "int", "float" to "long", "float" to "double", "double" to "int",
                "double" to "long", "double" to "float", "int" to "byte", "int" to "char", "int" to "short")
        for ((from, to) in conversions) {
            add("$from-to-$to", "vA, vB", "Converts the $from in vB to $to and stores it in vA, like ($to) x in Java.")
        }

        // binary operations
        val operations = listOf(
                Triple("add", "+", ""), Triple("sub", "-", ""), Triple("mul", "*", ""),
                Triple("div", "/", " Throws an ArithmeticException if an int or long is divided by zero."),
                Triple("rem", "%", " The remainder of a division. Throws an ArithmeticException if an int or long is divided by zero."),
                Triple("and", "&", ""), Triple("or", "|", ""), Triple("xor", "^", ""),
                Triple("shl", "<<", " Shifts the bits to the left."),
                Triple("shr", ">>", " Shifts the bits to the right and keeps the sign."),
                Triple("ushr", ">>>", " Shifts the bits to the right and fills with zeros."))
        val bitwise = setOf("and", "or", "xor", "shl", "shr", "ushr")
        for ((operation, operator, note) in operations) {
            for (type in listOf("int", "long", "float", "double")) {
                if (operation in bitwise && (type == "float" || type == "double")) continue
                add("$operation-$type", "vAA, vBB, vCC", "Calculates with ${type}s: vA = vB $operator vC.$note")
                add("$operation-$type/2addr", "vA, vB", "Calculates with ${type}s: vA = vA $operator vB.$note")
            }
            if (operation !in setOf("sub", "shl", "shr", "ushr")) {
                add("$operation-int/lit16", "vA, vB, #+CCCC", "Calculates with a 16-bit constant: vA = vB $operator constant.$note")
            }
            if (operation != "sub") {
                add("$operation-int/lit8", "vAA, vBB, #+CC", "Calculates with an 8-bit constant: vA = vB $operator constant.$note")
            }
        }
        add("rsub-int", "vA, vB, #+CCCC", "Subtracts from a 16-bit constant: vA = constant - vB.")
        add("rsub-int/lit8", "vAA, vBB, #+CC", "Subtracts from an 8-bit constant: vA = constant - vB.")
    }

    val DIRECTIVES: Map<String, String> = mapOf(
            ".class" to "Declares the class: its modifiers and its name.",
            ".super" to "The superclass.",
            ".implements" to "An interface the class implements.",
            ".source" to "The source file the class was compiled from. D8 uses \"D8\$\$SyntheticClass\" for classes it generates.",
            ".field" to "Declares a field: modifiers, name and type, optionally with an initial value.",
            ".end field" to "End of a field with annotations.",
            ".method" to "Declares a method: modifiers, name, parameter types in parentheses and the return type.",
            ".end method" to "End of the method.",
            ".registers" to "The number of registers of the method, including the parameter registers p0, p1, …",
            ".locals" to "The number of local registers v0, v1, …, not counting the parameter registers.",
            ".param" to "Debug info: the name of a parameter.",
            ".end param" to "End of a parameter with annotations.",
            ".local" to "Debug info: from here on, the register holds the named local variable.",
            ".end local" to "Debug info: from here on, the register no longer holds the local variable.",
            ".restart local" to "Debug info: from here on, the register holds the local variable again.",
            ".line" to "Debug info: the following instructions were compiled from this line of the source file.",
            ".prologue" to "Debug info: the end of the method's setup, a debugger stops after it.",
            ".epilogue" to "Debug info: the start of the method's cleanup.",
            ".annotation" to "An annotation. Its visibility is build, runtime or system (used by the Android runtime itself).",
            ".end annotation" to "End of the annotation.",
            ".subannotation" to "An annotation used as value of another annotation.",
            ".end subannotation" to "End of the annotation.",
            ".enum" to "An enum constant used as value of an annotation.",
            ".catch" to "Exceptions of the type thrown between the first two labels are handled at the third label.",
            ".catchall" to "Any exception thrown between the first two labels is handled at the third label, e.g. a finally block.",
            ".array-data" to "The values for fill-array-data. The number is the size of one element in bytes.",
            ".end array-data" to "End of the array data.",
            ".packed-switch" to "The jump table of a packed-switch: the first value, then one label per value.",
            ".end packed-switch" to "End of the jump table.",
            ".sparse-switch" to "The jump table of a sparse-switch: one value and label per case.",
            ".end sparse-switch" to "End of the jump table.",
    )

    val MODIFIERS: Map<String, String> = mapOf(
            "synthetic" to "Generated by the compiler, it doesn't exist in the source code.",
            "bridge" to "Generated by the compiler to forward a call, e.g. for generics or covariant return types.",
            "constructor" to "A constructor (<init>) or static initializer (<clinit>).",
            "declared-synchronized" to "Declared as synchronized. Unlike synchronized, the runtime doesn't lock automatically, the code uses monitor-enter.",
            "varargs" to "The last parameter is a variable number of arguments (…).",
            "system" to "Annotation used by the Android runtime itself, e.g. for inner classes, generics or thrown exceptions.",
            "runtime" to "Annotation which is visible at runtime via reflection.",
            "build" to "Annotation which is only visible at build time.",
    )
}
