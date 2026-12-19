package org.ollide.java2smali

/**
 * A method of the smali code with its registers, parameters, labels and debug info.
 * Offsets refer to the whole smali text.
 *
 * @param owner descriptor of the class, e.g. `Lcom/example/Foo;`
 */
class SmaliMethod private constructor(
        private val text: String,
        val start: Int,
        val end: Int,
        val owner: String,
) {
    /** The `.method` line, e.g. `.method public static greet(Ljava/lang/String;)Ljava/lang/String;` */
    val declaration: String = text.substring(start, text.indexOf('\n', start).let { if (it < 0 || it > end) end else it })

    private val signature = declaration.substringAfterLast(' ')
    val name: String = signature.substringBefore('(')
    val descriptor: String = signature.substring(name.length)
    val modifiers: List<String> = declaration.removePrefix(".method ").split(' ').dropLast(1)
    val isStatic = "static" in modifiers
    val isConstructor = name == "<init>"

    /** All lines of the method, without indentation. */
    val lines: List<Line> = buildList {
        var lineStart = start
        var inTable = false
        for (line in text.substring(start, end).split('\n')) {
            val indent = line.length - line.trimStart().length
            val code = line.trim()
            if (code.substringBefore(' ') in TABLES) inTable = true
            add(Line(lineStart + indent, code, inTable))
            if (code.startsWith(".end ") && ".${code.removePrefix(".end ")}" in TABLES) inTable = false
            lineStart += line.length + 1
        }
    }

    /** The parameters in the order of their registers, a long or double takes two. */
    val parameters: List<Parameter> = buildList {
        val names = lines.mapNotNull { PARAM.matchEntire(it.code) }.associate { it.groupValues[1] to unescape(it.groupValues[2]) }
        if (!isStatic) add(Parameter(0, "this", owner, isThis = true))
        SmaliTypes.parseDescriptors(descriptor.substringAfter('(').substringBefore(')')).forEachIndexed { index, type ->
            val parameter = Parameter(index + 1, names["p$size"], type)
            add(parameter)
            if (SmaliTypes.isWide(type)) add(Parameter(index + 1, parameter.name, type, isSecondHalf = true))
        }
    }

    val registerCount: Int = lines.firstNotNullOfOrNull { REGISTERS.matchEntire(it.code) }?.groupValues?.get(1)?.toIntOrNull()
            ?: ((lines.firstNotNullOfOrNull { LOCALS.matchEntire(it.code) }?.groupValues?.get(1)?.toIntOrNull() ?: 0) + parameters.size)

    /** The v register which is also called p0. */
    val firstParameter = registerCount - parameters.size

    /**
     * A line of the method, [start] is the offset of [code], which is the line without indentation.
     * @param inTable whether it belongs to a data table like `.packed-switch`, whose entries look like labels
     */
    class Line(val start: Int, val code: String, val inTable: Boolean = false) {
        val isInstruction get() = !inTable && code.isNotEmpty() && code[0] !in ".:#"
    }

    /**
     * @param index 0 for `this`, 1 for the first parameter of the declaration
     * @param name from the debug info
     */
    class Parameter(val index: Int, val name: String?, val type: String, val isThis: Boolean = false, val isSecondHalf: Boolean = false) {
        val javaType get() = SmaliTypes.javaName(type)
    }

    /** A variable of the source code, [name] is null if the debug info doesn't contain it. */
    class Variable(val name: String?, val type: String, val signature: String? = null, val isParameter: Boolean = false) {
        val javaType: String get() = signature?.let { SmaliTypes.typeSignature(it) } ?: SmaliTypes.javaName(type)
        val declaration get() = "$javaType ${name ?: ""}".trim()
    }

    /** An instruction with its operands. [registers] are expanded from a range like `{v0 .. v3}`. */
    class Instruction(val line: Line, val name: String, val registers: List<String>, val reference: String?, val comment: String?) {
        val usesRegisterList get() = line.code.substringAfter(' ').startsWith("{")
    }

    /** A `.catch` or `.catchall` (with null [type]) directive. */
    class Catch(val line: Line, val type: String?, val tryStart: String, val tryEnd: String, val handler: String)

    /** The number of the v register, for p registers too. */
    fun number(register: String): Int? {
        val number = register.substring(1).toIntOrNull() ?: return null
        return when (register[0]) {
            'v' -> number
            'p' -> firstParameter + number
            else -> null
        }
    }

    /** The other name of a register: `p1` ↔ `v3`. Null for local registers. */
    fun alias(register: String): String? {
        val number = number(register) ?: return null
        return when {
            register[0] == 'p' -> "v$number"
            number >= firstParameter -> "p${number - firstParameter}"
            else -> null
        }
    }

    /** The parameter which is passed in [register], null for local registers. */
    fun parameter(register: String): Parameter? = number(register)?.let { parameters.getOrNull(it - firstParameter) }

    /** e.g. `pick` has 15 registers: `v0` to `v9` are local, `p0` to `p4` (also `v10` to `v14`) hold the parameters. */
    fun registerSummary(): String {
        val count = if (registerCount == 1) "1 register" else "$registerCount registers"
        val locals = when (firstParameter) {
            0 -> null
            1 -> "`v0` is local"
            else -> "${range("v", 0, firstParameter - 1)} are local"
        }
        val last = parameters.size - 1
        val parameters = when (last) {
            -1 -> null
            0 -> "`p0` (also `v$firstParameter`) holds the parameter"
            else -> "${range("p", 0, last)} (also ${range("v", firstParameter, firstParameter + last)}) hold the parameters"
        }
        val registers = listOfNotNull(locals, parameters).joinToString(", ")
        return "`$name` has $count" + if (registers.isEmpty()) "." else ": $registers."
    }

    private fun range(prefix: String, first: Int, last: Int) =
            if (last == first + 1) "`$prefix$first` and `$prefix$last`" else "`$prefix$first` to `$prefix$last`"

    fun lineAt(offset: Int): Line? = lines.lastOrNull { it.start <= offset }

    fun instruction(line: Line): Instruction? {
        if (!line.isInstruction) return null
        val commentStart = SmaliLexer.tokens(text, line.start, line.start + line.code.length)
                .firstOrNull { it.type == SmaliTokenType.COMMENT }?.start?.minus(line.start)
        val code = (if (commentStart != null) line.code.substring(0, commentStart) else line.code).trimEnd()
        val comment = commentStart?.let { line.code.substring(it + 1).trim() }
        val name = code.substringBefore(' ')
        var rest = code.substringAfter(' ', "")
        val registers = mutableListOf<String>()
        if (rest.startsWith("{")) {
            val list = rest.substring(1, rest.indexOf('}').let { if (it < 0) rest.length else it }).trim()
            val range = RANGE.matchEntire(list)
            if (range != null) {
                val prefix = range.groupValues[1]
                (range.groupValues[2].toInt()..range.groupValues[4].toInt()).forEach { registers += "$prefix$it" }
            } else if (list.isNotEmpty()) {
                registers += list.split(", ")
            }
            rest = rest.substringAfter("}").removePrefix(", ")
        } else {
            while (true) {
                val register = REGISTER.find(rest) ?: break
                registers += register.groupValues[1]
                rest = rest.substring(register.value.length)
            }
        }
        return Instruction(line, name, registers, rest.ifEmpty { null }, comment)
    }

    /** The nearest instruction before [line], e.g. the invoke-* of a move-result. */
    fun instructionBefore(line: Line): Instruction? =
            lines.subList(0, lines.indexOf(line).coerceAtLeast(0)).lastOrNull { it.isInstruction }?.let { instruction(it) }

    /**
     * The variable which [register] holds at the start of [line], as a debugger shows it: debug info applies in the order of the code.
     * Where debug info doesn't name the variable, e.g. parameters of generated code, it ends when an instruction overwrites it.
     * D8 often ends `this` before it's used for the last time, so `this` only ends when it's overwritten.
     */
    fun variable(register: String, line: Line): Variable? {
        val target = number(register) ?: return null
        val variables = HashMap<Int, Variable>()
        val ended = HashMap<Int, Variable>()
        parameters.forEachIndexed { index, it ->
            if (!it.isSecondHalf) variables[firstParameter + index] = Variable(it.name, it.type, isParameter = true)
        }
        for (current in lines) {
            if (current.start >= line.start) break
            val code = current.code
            val local = LOCAL.matchEntire(code)
            when {
                local != null -> {
                    val number = number(local.groupValues[2]) ?: continue
                    val directive = local.groupValues[1]
                    val variable = local.groupValues[3].takeIf { it.isNotEmpty() || local.groupValues[4].isNotEmpty() }
                            ?.let { Variable(unescape(it), local.groupValues[4], local.groupValues[5].takeIf { s -> s.isNotEmpty() }?.let(::unescape)) }
                    when (directive) {
                        ".local" -> if (variable != null) variables[number] = variable else variables.remove(number)
                        ".end local" -> variables[number]?.let { if (it.name == "this") return@let; ended[number] = it; variables.remove(number) }
                        // the comment of baksmali names the variable, which may also have been ended in another branch
                        else -> (variable ?: ended[number])?.let { variables[number] = it }
                    }
                }
                current.isInstruction -> instruction(current)?.let { instruction ->
                    val info = SmaliInstructions.find(instruction.name) ?: return@let
                    val first = instruction.registers.firstOrNull()?.let(::number) ?: return@let
                    // only debug info ends a named variable: assigning a new value to it is no reason for new debug info
                    fun overwrite(number: Int) {
                        val variable = variables[number] ?: return
                        if (variable.name == null || variable.name == "this") variables.remove(number)
                    }
                    if (info.writes != SmaliInstructions.Writes.NONE) {
                        overwrite(first)
                        if (variables[first - 1]?.type?.let(SmaliTypes::isWide) == true) overwrite(first - 1)
                    }
                    if (info.writes == SmaliInstructions.Writes.WIDE) overwrite(first + 1)
                }
            }
        }
        return variables[target]
    }

    /** The line which defines [label]. Entries of switch tables look the same, but aren't definitions. */
    fun labelDefinition(label: String): Line? = lines.firstOrNull { !it.inTable && it.code == label }

    /** Lines which refer to [label], including the entries of switch tables. */
    fun labelReferences(label: String): List<Line> {
        val definition = labelDefinition(label)
        val pattern = Regex("""(?<![\w:])${Regex.escape(label)}(?![\w$])""")
        return lines.filter { it !== definition && pattern.containsMatchIn(it.code.substringBefore(" #")) }
    }

    val catches: List<Catch> by lazy {
        lines.mapNotNull { line ->
            CATCH.matchEntire(line.code)?.let {
                Catch(line, it.groupValues[1].ifEmpty { null }, it.groupValues[2], it.groupValues[3], it.groupValues[4])
            }
        }
    }

    /** The cases of the `.packed-switch` or `.sparse-switch` table at [label]: the value and the label of each case. */
    fun switchTable(label: String): List<Pair<Long, String>>? {
        val tableLines = tableAt(label) ?: return null
        val header = tableLines.first().code
        return when {
            header.startsWith(".packed-switch") -> {
                val first = parseNumber(header.substringAfter(' ')) ?: return null
                tableLines.drop(1).mapIndexed { index, line -> first + index to line.code }
            }
            header.startsWith(".sparse-switch") -> tableLines.drop(1).mapNotNull { line ->
                val (value, target) = line.code.split(" -> ").takeIf { it.size == 2 } ?: return@mapNotNull null
                parseNumber(value)?.let { it to target }
            }
            else -> null
        }
    }

    /** The values of the `.array-data` table at [label]. */
    fun arrayData(label: String): List<Long>? {
        val tableLines = tableAt(label)?.takeIf { it.first().code.startsWith(".array-data") } ?: return null
        return tableLines.drop(1).mapNotNull { parseNumber(it.code) }
    }

    /** The lines of the table at [label] from the header (e.g. `.packed-switch 0x1`) until before its end. */
    private fun tableAt(label: String): List<Line>? {
        val definition = labelDefinition(label) ?: return null
        val index = lines.indexOf(definition)
        val header = lines.drop(index + 1).firstOrNull { it.code.isNotEmpty() && !it.code.startsWith("#") } ?: return null
        if (header.code.substringBefore(' ') !in TABLES) return null
        val headerIndex = lines.indexOf(header)
        val endIndex = (headerIndex until lines.size).firstOrNull { lines[it].code.startsWith(".end ") } ?: return null
        return lines.subList(headerIndex, endIndex).filter { it.code.isNotEmpty() }
    }

    // the flow of values between the instructions

    /** The instructions in the order of the code. */
    val instructions: List<Instruction> by lazy { lines.filter { it.isInstruction }.mapNotNull { instruction(it) } }

    private val indexByLine: Map<Int, Int> by lazy { instructions.withIndex().associate { it.value.line.start to it.index } }

    /** The instruction on [line], or the next one after it, as directives don't change registers. The size if there is none. */
    private fun indexAtOrAfter(line: Line): Int =
            instructions.indexOfFirst { it.line.start >= line.start }.let { if (it < 0) instructions.size else it }

    private fun labelTarget(label: String): Int? = labelDefinition(label)?.let { indexAtOrAfter(it) }?.takeIf { it < instructions.size }

    /** The instructions which may run after each instruction, without exceptions. */
    private val successors: List<List<Int>> by lazy {
        instructions.mapIndexed { index, instruction ->
            val op = instruction.name
            val next = listOf(index + 1).filter { it < instructions.size }
            val reference = instruction.reference ?: ""
            when {
                op.startsWith("goto") -> listOfNotNull(labelTarget(reference))
                op.startsWith("return") || op == "throw" -> emptyList()
                op.startsWith("if-") -> next + listOfNotNull(labelTarget(reference))
                op.endsWith("-switch") -> next + (switchTable(reference)?.mapNotNull { labelTarget(it.second) } ?: emptyList())
                else -> next
            }.distinct()
        }
    }

    /** The exception handlers each instruction may continue at, with the registers as they were before it. */
    private val handlers: List<List<Int>> by lazy {
        val ranges = catches.mapNotNull { catch ->
            val start = labelDefinition(catch.tryStart)?.start ?: return@mapNotNull null
            val end = labelDefinition(catch.tryEnd)?.start ?: return@mapNotNull null
            Triple(start, end, labelTarget(catch.handler) ?: return@mapNotNull null)
        }
        instructions.map { instruction ->
            if (!SmaliInstructions.canThrow(instruction.name)) return@map emptyList()
            ranges.filter { (start, end) -> instruction.line.start in start..end }.map { it.third }.distinct()
        }
    }

    private fun fallsThrough(instruction: Instruction): Boolean =
            instruction.name.let { !it.startsWith("return") && it != "throw" && !it.startsWith("goto") }

    private val predecessors: List<List<Int>> by lazy { invert(successors) }
    private val throwingPredecessors: List<List<Int>> by lazy { invert(handlers) }

    private fun invert(edges: List<List<Int>>): List<List<Int>> {
        val result = List(instructions.size) { mutableListOf<Int>() }
        edges.forEachIndexed { from, targets -> targets.forEach { result[it] += from } }
        return result
    }

    /** The v registers which [instruction] writes, two for a `long` or `double`. */
    fun writtenRegisters(instruction: Instruction): List<Int> {
        val writes = SmaliInstructions.find(instruction.name)?.writes ?: return emptyList()
        val first = instruction.registers.firstOrNull()?.let(::number) ?: return emptyList()
        return when (writes) {
            SmaliInstructions.Writes.NONE -> emptyList()
            SmaliInstructions.Writes.SINGLE -> listOf(first)
            SmaliInstructions.Writes.WIDE -> listOf(first, first + 1)
        }
    }

    /** The v registers which [instruction] reads, both of a `long` or `double`. */
    fun readRegisters(instruction: Instruction): Set<Int> {
        val numbers = instruction.registers.map { number(it) ?: return emptySet() }
        if (instruction.usesRegisterList) return numbers.toSet()
        val wide = SmaliInstructions.wideOperands(instruction.name)
        val first = if (SmaliInstructions.readsFirst(instruction.name)) 0 else 1
        return numbers.withIndex().drop(first).flatMap { (index, number) -> if (index in wide) listOf(number, number + 1) else listOf(number) }.toSet()
    }

    /**
     * Where the value of a register comes from: an instruction which writes it, or the call of the method for a parameter.
     * @param isSecondHalf whether the instruction writes a `long` or `double` whose second register it is
     */
    class Origin(val instruction: Instruction?, val isSecondHalf: Boolean = false)

    /**
     * The origins of the value which [register] has at [line], before its instruction: on each path to it, the last instruction
     * which writes the register. These are all places where the value can come from, though not every path may occur at runtime.
     */
    fun origins(register: String, line: Line): List<Origin> {
        val target = number(register) ?: return emptyList()
        val parameter = parameter(register)
        val found = sortedMapOf<Int, Origin>()
        val visitedBefore = HashSet<Int>()
        val visitedAfter = HashSet<Int>()
        // the state before or after an instruction
        val stack = ArrayDeque<Pair<Int, Boolean>>()
        val index = indexByLine[line.start]
        if (index != null) {
            stack += index to true
        } else {
            // a directive: without a label since the previous instruction, only that instruction leads here
            val next = indexAtOrAfter(line)
            val previous = next - 1
            val from = if (previous >= 0) instructions[previous].line.start else start
            val hasLabel = lines.any { !it.inTable && it.code.startsWith(":") && it.start > from && it.start < line.start }
            when {
                hasLabel -> if (next < instructions.size) stack += next to true
                previous < 0 -> if (parameter != null) found[-1] = Origin(null, parameter.isSecondHalf)
                fallsThrough(instructions[previous]) -> stack += previous to false
                // otherwise the line can't be reached, e.g. debug info after a return
            }
        }
        while (stack.isNotEmpty()) {
            val (index, isBefore) = stack.removeLast()
            if (isBefore) {
                if (!visitedBefore.add(index)) continue
                if (index == 0 && parameter != null) found[-1] = Origin(null, parameter.isSecondHalf)
                predecessors[index].forEach { stack += it to false }
                throwingPredecessors[index].forEach { stack += it to true }
            } else {
                if (!visitedAfter.add(index)) continue
                val written = writtenRegisters(instructions[index])
                when (target) {
                    written.getOrNull(0) -> found[index] = Origin(instructions[index])
                    written.getOrNull(1) -> found[index] = Origin(instructions[index], isSecondHalf = true)
                    else -> stack += index to true
                }
            }
        }
        return found.values.toList()
    }

    /**
     * The instructions which read the value that [register] has after [line]: after its instruction,
     * or before the next one if it is a directive. Each path ends where the register is overwritten.
     */
    fun uses(register: String, line: Line): List<Instruction> {
        val target = number(register) ?: return emptyList()
        val stack = ArrayDeque<Int>()
        val index = indexByLine[line.start]
        if (index != null) stack += successors[index] else indexAtOrAfter(line).takeIf { it < instructions.size }?.let { stack += it }
        val visited = HashSet<Int>()
        val found = sortedSetOf<Int>()
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (!visited.add(current)) continue
            val instruction = instructions[current]
            if (target in readRegisters(instruction)) found += current
            // a handler gets the registers as they were before the instruction which threw
            stack += handlers[current]
            if (target !in writtenRegisters(instruction)) stack += successors[current]
        }
        return found.map { instructions[it] }
    }

    /** The types caught by the handler which starts with [instruction], null for any exception. */
    fun caughtTypes(instruction: Instruction): List<String?> {
        val index = lines.indexOf(instruction.line)
        val labels = lines.subList(0, index).takeLastWhile { !it.isInstruction }.map { it.code }.filter { it.startsWith(":") }
        return catches.filter { it.handler in labels }.map { it.type }.distinct()
    }

    companion object {
        /** The method which contains [offset], null outside of methods. */
        fun at(model: SmaliModel, offset: Int): SmaliMethod? {
            val member = model.memberAt(offset)?.takeIf { it.kind == SmaliModel.MemberKind.METHOD } ?: return null
            val owner = model.classAt(offset)?.descriptor ?: return null
            return SmaliMethod(model.text, member.start, member.end, owner)
        }

        /** `0x1f` → 31, `-0x1` → -1, also with a type suffix like `0x1L`. */
        fun parseNumber(token: String): Long? {
            val match = NUMBER.matchEntire(token.trim()) ?: return null
            val value = match.groupValues[2].toULongOrNull(16)?.toLong() ?: return null
            return if (match.groupValues[1] == "-") -value else value
        }

        /** The text of a string literal of smali, which escapes like Java. */
        fun unescape(literal: String): String = literal.replace(ESCAPE) {
            when (val c = it.value[1]) {
                'n' -> "\n"
                't' -> "\t"
                'r' -> "\r"
                'b' -> "\b"
                'f' -> "\u000c"
                'u' -> it.value.substring(2).toInt(16).toChar().toString()
                else -> c.toString()
            }
        }

        private val TABLES = setOf(".packed-switch", ".sparse-switch", ".array-data")
        private val NUMBER = Regex("""(-?)0x([0-9a-fA-F]+)[LlSsTt]?""")
        private val ESCAPE = Regex("""\\u[0-9a-fA-F]{4}|\\.""")
        private val PARAM = Regex("""\.param (p\d+), "((?:[^"\\]|\\.)*)".*""")
        private val REGISTERS = Regex("""\.registers (\d+)""")
        private val LOCALS = Regex("""\.locals (\d+)""")
        private val REGISTER = Regex("""^([vp]\d+)(?:, |$)""")
        private val RANGE = Regex("""([vp])(\d+) \.\. ([vp])(\d+)""")
        private val CATCH = Regex("""\.catch(?:all)?(?: (\S+;))? \{(:\w+) \.\. (:\w+)} (:\w+).*""")

        /** `.local v0, "name":Ljava/util/List;, "Ljava/util/List<Ljava/lang/String;>;"`, also as comment of `.end local` */
        private val LOCAL = Regex("""(\.local|\.end local|\.restart local) ([vp]\d+)(?:,? *(?:# )?"((?:[^"\\]|\\.)*)":(\S+?)(?:, "((?:[^"\\]|\\.)*)")?)?\s*""")
    }
}
