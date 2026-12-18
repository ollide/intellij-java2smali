package org.ollide.java2smali

import org.ollide.java2smali.SmaliMethod.Instruction
import org.ollide.java2smali.SmaliInstructions.Writes

/**
 * What an instruction does, written as Java. Registers are replaced by the names of the variables they hold, if known.
 * It isn't valid Java, e.g. jumps are written as `goto :label`.
 */
class SmaliPseudoCode(private val method: SmaliMethod) {

    fun of(instruction: Instruction): String? {
        val op = instruction.name
        if (op == "nop" || SmaliInstructions.isOptimized(op)) return null
        val writes = SmaliInstructions.find(op)?.writes != Writes.NONE
        // the register which is written keeps its name, the ones which are read may show their constant
        val r = instruction.registers.mapIndexed { index, register ->
            if (index == 0 && (writes || op == "check-cast")) name(register, instruction) else operand(register, instruction)
        }
        fun reg(index: Int) = r.getOrElse(index) { "?" }
        val ref = instruction.reference ?: ""

        if (op == "move-exception") return "catch (${caughtTypes(instruction)} ${reg(0)})"
        if (writes) {
            val value = value(instruction) ?: return null
            val operator = OPERATORS[op.substringBefore('-')]
            return when {
                op.endsWith("/2addr") && operator != null -> "${reg(0)} $operator= ${reg(1)}"
                op == "new-instance" -> "${reg(0)} = $value  // without calling a constructor"
                op.startsWith("const") && !op.startsWith("const-string") && op != "const-class" -> "${reg(0)} = $value" + constantComment(op, ref, instruction.comment)
                else -> "${reg(0)} = $value"
            }
        }
        return when {
            op == "return-void" -> "return"
            op.startsWith("return") -> "return ${typed(reg(0), method.descriptor.substringAfter(')'))}"
            op == "monitor-enter" -> "synchronized (${reg(0)}) {"
            op == "monitor-exit" -> "}  // end of synchronized (${reg(0)})"
            op == "check-cast" -> "${reg(0)} = (${SmaliTypes.simpleName(ref)}) ${reg(0)}"
            op == "throw" -> "throw ${reg(0)}"
            op.startsWith("filled-new-array") -> call(instruction)
            op == "fill-array-data" -> method.arrayData(ref)?.let { values ->
                val shown = values.take(MAX_VALUES).joinToString() + if (values.size > MAX_VALUES) ", …" else ""
                "${reg(0)} = {$shown}  // copied into the existing array"
            }
            op.startsWith("goto") -> "goto $ref"
            op.endsWith("-switch") -> "switch (${reg(0)})"
            op.startsWith("if-") -> {
                val test = op.removePrefix("if-")
                val zero = zero(instruction)
                when {
                    zero == "false" && test == "eqz" -> "if (!${reg(0)}) goto $ref"
                    zero == "false" && test == "nez" -> "if (${reg(0)}) goto $ref"
                    test.endsWith("z") -> "if (${reg(0)} ${COMPARISONS[test.dropLast(1)]} $zero) goto $ref"
                    else -> {
                        "if (${reg(0)} ${COMPARISONS[test]} ${reg(1)}) goto $ref"
                    }
                }
            }
            op.startsWith("aput") -> "${reg(1)}[${reg(2)}] = ${if (op == "aput-object") typed(reg(0), "Ljava/lang/Object;") else reg(0)}"
            op.startsWith("iput") -> "${reg(1)}.${field(ref)} = ${typed(reg(0), fieldType(ref))}"
            op.startsWith("sput") -> "${owner(ref)}.${field(ref)} = ${typed(reg(0), fieldType(ref))}"
            op.startsWith("invoke-") -> call(instruction)
            else -> null
        }
    }

    /** The value which an instruction writes to its first register, as Java, e.g. `name.hashCode()` of a move-result. */
    fun value(instruction: Instruction): String? {
        val op = instruction.name
        if (SmaliInstructions.find(op)?.writes == Writes.NONE) return null
        // all registers are read here, also the first one of a /2addr
        val r = instruction.registers.map { operand(it, instruction) }
        fun reg(index: Int) = r.getOrElse(index) { "?" }
        val ref = instruction.reference ?: ""
        return when {
            SmaliInstructions.isOptimized(op) -> null
            op.startsWith("move-result") -> method.instructionBefore(instruction.line)?.let { call(it) }
            op == "move-exception" -> null
            op.startsWith("move") -> reg(1)
            op.startsWith("const-string") -> ref
            op == "const-class" -> "${SmaliTypes.simpleName(ref)}.class"
            op.startsWith("const-method") -> null
            op.startsWith("const") -> constant(op, ref)
            op == "instance-of" -> "${reg(1)} instanceof ${SmaliTypes.simpleName(ref)}"
            op == "new-instance" -> "new ${SmaliTypes.simpleName(ref)}"
            op == "array-length" -> "${reg(1)}.length"
            op == "new-array" -> {
                // int[][] → new int[length][]
                val dimensions = ref.takeWhile { it == '[' }.length
                "new ${SmaliTypes.simpleName(ref).substringBefore("[]")}[${reg(1)}]" + "[]".repeat((dimensions - 1).coerceAtLeast(0))
            }
            op == "cmp-long" -> "Long.compare(${reg(1)}, ${reg(2)})"
            op.startsWith("cmpl-") -> "${reg(1)} > ${reg(2)} ? 1 : ${reg(1)} == ${reg(2)} ? 0 : -1"
            op.startsWith("cmpg-") -> "${reg(1)} < ${reg(2)} ? -1 : ${reg(1)} == ${reg(2)} ? 0 : 1"
            op.startsWith("aget") -> "${reg(1)}[${reg(2)}]"
            op.startsWith("iget") -> "${reg(1)}.${field(ref)}"
            op.startsWith("sget") -> "${owner(ref)}.${field(ref)}"
            op.startsWith("neg-") -> "-${reg(1)}"
            op.startsWith("not-") -> "~${reg(1)}"
            "-to-" in op -> "(${op.substringAfter("-to-")}) ${reg(1)}"
            op.startsWith("rsub-int") -> "${literal(ref)} - ${reg(1)}"
            else -> {
                val operator = OPERATORS[op.substringBefore('-')] ?: return null
                when {
                    op.endsWith("/2addr") -> "${reg(0)} $operator ${reg(1)}"
                    "/lit" in op -> "${reg(1)} $operator ${literal(ref)}"
                    else -> "${reg(1)} $operator ${reg(2)}"
                }
            }
        }
    }

    /** The type descriptor of the value which an instruction writes, null if it depends on how the value is used, e.g. of a constant. */
    fun type(instruction: Instruction): String? {
        val op = instruction.name
        val ref = instruction.reference ?: ""
        return when {
            op.startsWith("move-result") -> method.instructionBefore(instruction.line)?.let { call ->
                if (call.name.startsWith("filled-new-array")) call.reference else call.reference?.let { METHOD.matchEntire(it) }?.groupValues?.get(4)
            }
            op == "move-exception" -> caught(instruction)
            op.startsWith("const-string") -> "Ljava/lang/String;"
            op == "const-class" -> "Ljava/lang/Class;"
            op == "instance-of" -> "Z"
            op == "array-length" || op.startsWith("cmp") || op.startsWith("rsub-int") -> "I"
            op == "new-instance" || op == "new-array" -> ref
            op.startsWith("iget") || op.startsWith("sget") -> fieldType(ref)
            op.startsWith("aget-") -> ARRAY_ELEMENTS[op.removePrefix("aget-")]
            "-to-" in op -> DESCRIPTORS[op.substringAfter("-to-")]
            op.startsWith("neg-") || op.startsWith("not-") || OPERATORS.containsKey(op.substringBefore('-')) ->
                DESCRIPTORS[op.substringAfter('-').substringBefore('/')]
            else -> null
        }
    }

    /** The name of the variable in [register] at [instruction], or the register itself. */
    fun name(register: String, instruction: Instruction): String = method.variable(register, instruction.line)?.name ?: register

    /** A register which [instruction] reads: the name of its variable, or the constant if it can only hold one, or the register. */
    fun operand(register: String, instruction: Instruction): String =
            method.variable(register, instruction.line)?.name ?: constant(register, instruction)?.first ?: register

    /** The constant which [register] holds at [instruction] on all paths, with the instruction which loads it. */
    fun constant(register: String, instruction: Instruction): Pair<String, Instruction>? {
        val origin = method.origins(register, instruction.line).singleOrNull()?.takeIf { !it.isSecondHalf }?.instruction ?: return null
        val op = origin.name
        val ref = origin.reference ?: return null
        val value = when {
            op.startsWith("const-string") -> ref
            op == "const-class" -> "${SmaliTypes.simpleName(ref)}.class"
            op.startsWith("const-method") -> return null
            op.startsWith("const") -> constant(op, ref)
            else -> return null
        }
        return value to origin
    }

    /** A constant 0 or 1 where an object or a boolean is expected is `null`, `false` or `true`. */
    private fun typed(value: String, type: String?): String = when {
        type == null -> value
        SmaliTypes.isReference(type) && value == "0" -> "null"
        type == "Z" && value == "0" -> "false"
        type == "Z" && value == "1" -> "true"
        else -> value
    }

    private fun fieldType(ref: String) = ref.substringAfter("->").substringAfter(':')

    /** A method call or a `filled-new-array`, null for other instructions. */
    private fun call(instruction: Instruction): String? {
        val op = instruction.name
        val names = instruction.registers.map { operand(it, instruction) }
        val ref = instruction.reference ?: return null
        if (op.startsWith("filled-new-array")) return "new ${SmaliTypes.simpleName(ref)} {${names.joinToString()}}"
        if (!op.startsWith("invoke-")) return null

        val match = METHOD.matchEntire(ref) ?: return null
        val (owner, name, parameters) = match.destructured
        val kind = op.removePrefix("invoke-").substringBefore('/')
        if (kind == "custom") return null
        var index = if (kind == "static") 0 else 1
        val arguments = SmaliTypes.parseDescriptors(parameters).joinToString { type ->
            typed(names.getOrElse(index) { "?" }, type).also { index += if (SmaliTypes.isWide(type)) 2 else 1 }
        }
        val receiver = names.firstOrNull() ?: "?"
        val ownerName = SmaliTypes.simpleName(owner)
        return when {
            kind == "static" -> "$ownerName.$name($arguments)"
            name == "<init>" && method.isConstructor && receiver == "this" -> if (owner == method.owner) "this($arguments)" else "super($arguments)"
            name == "<init>" -> "$receiver = new $ownerName($arguments)"
            kind == "super" -> "super.$name($arguments)"
            else -> "$receiver.$name($arguments)"
        }
    }

    /** The type of the exception which a handler catches, `Throwable` if it catches several. */
    private fun caught(instruction: Instruction): String = method.caughtTypes(instruction).singleOrNull() ?: "Ljava/lang/Throwable;"

    /** The types of the `.catch` directives which point to the label before [instruction]. */
    private fun caughtTypes(instruction: Instruction): String {
        val types = method.caughtTypes(instruction)
        if (types.isEmpty() || types.any { it == null }) return "Throwable"
        return types.filterNotNull().joinToString(" | ") { SmaliTypes.simpleName(it) }
    }

    /** What `if-eqz` and the like compare with, depending on the type of the variable. */
    private fun zero(instruction: Instruction): String {
        val register = instruction.registers.firstOrNull() ?: return "0"
        val type = method.variable(register, instruction.line)?.type
                ?: method.origins(register, instruction.line).mapNotNull { it.instruction?.let(::type) }.distinct().singleOrNull()
                ?: return "0"
        return when {
            SmaliTypes.isReference(type) -> "null"
            type == "Z" -> "false"
            else -> "0"
        }
    }

    /** The value of a constant in decimal. Constants with zeros in their lower bits are likely a float or double. */
    private fun constant(op: String, literal: String): String {
        val value = SmaliMethod.parseNumber(literal) ?: return literal
        return when (op) {
            "const/high16" -> "${Float.fromBits(value.toInt())}f"
            "const-wide/high16" -> Double.fromBits(value).toString()
            else -> if (op.startsWith("const-wide")) "${value}L" else value.toInt().toString()
        }
    }

    /** The other meaning of a constant, e.g. the int of a float constant or the float of baksmali's comment. */
    private fun constantComment(op: String, literal: String, comment: String?): String {
        val value = SmaliMethod.parseNumber(literal) ?: return ""
        return when {
            op == "const/high16" -> "  // or the int ${value.toInt()}"
            op == "const-wide/high16" -> "  // or the long ${value}L"
            comment != null -> "  // or $comment"
            else -> ""
        }
    }

    private fun literal(token: String) = SmaliMethod.parseNumber(token)?.toString() ?: token

    private fun field(ref: String) = ref.substringAfter("->").substringBefore(':')

    private fun owner(ref: String) = SmaliTypes.simpleName(ref.substringBefore("->"))

    private companion object {
        const val MAX_VALUES = 16
        val METHOD = Regex("""(\[*L[^;]+;|\[+[^L])->([^(]+)\(([^)]*)\)(\S+)""")
        val COMPARISONS = mapOf("eq" to "==", "ne" to "!=", "lt" to "<", "ge" to ">=", "gt" to ">", "le" to "<=")
        val OPERATORS = mapOf("add" to "+", "sub" to "-", "mul" to "*", "div" to "/", "rem" to "%", "and" to "&", "or" to "|",
                "xor" to "^", "shl" to "<<", "shr" to ">>", "ushr" to ">>>")
        val DESCRIPTORS = mapOf("int" to "I", "long" to "J", "float" to "F", "double" to "D", "byte" to "B", "char" to "C", "short" to "S")
        val ARRAY_ELEMENTS = mapOf("boolean" to "Z", "byte" to "B", "char" to "C", "short" to "S")
    }
}
