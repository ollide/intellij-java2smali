package org.ollide.java2smali

import org.ollide.java2smali.SmaliMethod.Instruction
import org.ollide.java2smali.SmaliInstructions.Writes

/**
 * What an instruction does, written as Java, or as Kotlin if [kotlin] is given. Registers are replaced by the names
 * of the variables they hold, if known. It isn't valid code, e.g. jumps are written as `goto :label`.
 *
 * In Kotlin, calls are shown as the source writes them, using Kotlin's metadata of the classes: properties instead of
 * getters, extension functions with their receiver, arguments with default values left out, and the like.
 *
 * @param resources names Android resource IDs which the compiler inlined, e.g. `android.R.id.content`
 */
class SmaliPseudoCode(private val method: SmaliMethod, private val kotlin: KotlinClasses? = null, private val resources: AndroidResources? = null) {

    private val isKotlin get() = kotlin != null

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

        if (op == "move-exception") {
            return if (isKotlin) "catch (${reg(0)}: ${caughtTypes(instruction)})" else "catch (${caughtTypes(instruction)} ${reg(0)})"
        }
        if (op == "new-instance" && isKotlin) return "// ${reg(0)}: a new ${typeName(ref)}, before its constructor runs"
        if (writes) {
            val value = value(instruction) ?: return null
            val operator = operator(op)
            if (op.startsWith("move-result") && isSuspendCall(instruction)) return "${reg(0)} = $value  // or COROUTINE_SUSPENDED, if it suspended"
            return when {
                op.endsWith("/2addr") && operator != null && operator.length > 1 && isKotlin -> "${reg(0)} = $value"
                op.endsWith("/2addr") && operator != null -> "${reg(0)} $operator= ${reg(1)}"
                op == "new-instance" -> "${reg(0)} = $value  // without calling a constructor"
                op.startsWith("const") && !op.startsWith("const-string") && op != "const-class" -> "${reg(0)} = $value" + constantComment(op, ref, instruction.comment)
                else -> "${reg(0)} = $value"
            }
        }
        return when {
            op == "return-void" -> "return"
            op.startsWith("return") -> "return ${typed(reg(0), method.descriptor.substringAfter(')'))}"
            op == "monitor-enter" -> if (isKotlin) "synchronized(${reg(0)}) {" else "synchronized (${reg(0)}) {"
            op == "monitor-exit" -> if (isKotlin) "}  // end of synchronized(${reg(0)})" else "}  // end of synchronized (${reg(0)})"
            op == "check-cast" -> if (isKotlin) "${reg(0)} = ${reg(0)} as ${typeName(ref)}" else "${reg(0)} = (${typeName(ref)}) ${reg(0)}"
            op == "throw" -> "throw ${reg(0)}"
            op.startsWith("filled-new-array") -> call(instruction)
            op == "fill-array-data" -> method.arrayData(ref)?.let { values ->
                val shown = values.take(MAX_VALUES).joinToString() + if (values.size > MAX_VALUES) ", …" else ""
                if (isKotlin) "// copies $shown into the array ${reg(0)}" else "${reg(0)} = {$shown}  // copied into the existing array"
            }
            op.startsWith("goto") -> "goto $ref"
            op.endsWith("-switch") -> if (isKotlin) "when (${reg(0)})" else "switch (${reg(0)})"
            op.startsWith("if-") -> {
                val test = op.removePrefix("if-")
                val zero = zero(instruction)
                when {
                    zero == "false" && test == "eqz" -> "if (!${reg(0)}) goto $ref"
                    zero == "false" && test == "nez" -> "if (${reg(0)}) goto $ref"
                    test.endsWith("z") -> "if (${reg(0)} ${COMPARISONS[test.dropLast(1)]} $zero) goto $ref"
                    else -> "if (${reg(0)} ${COMPARISONS[test]} ${reg(1)}) goto $ref"
                }
            }
            op.startsWith("aput") -> "${reg(1)}[${reg(2)}] = ${if (op == "aput-object") typed(reg(0), "Ljava/lang/Object;") else reg(0)}"
            op.startsWith("iput") -> "${member(reg(1), field(ref))} = ${typed(reg(0), fieldType(ref))}"
            op.startsWith("sput") -> "${owner(ref)}.${field(ref)} = ${typed(reg(0), fieldType(ref))}"
            op.startsWith("invoke-") -> call(instruction)
            else -> null
        }
    }

    /** The value which an instruction writes to its first register, e.g. `name.hashCode()` of a move-result. */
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
            op.startsWith("const-string") -> stringLiteral(ref)
            op == "const-class" -> classLiteral(ref)
            op.startsWith("const-method") -> null
            op.startsWith("const") -> constant(op, ref)
            op == "instance-of" -> if (isKotlin) "${reg(1)} is ${typeName(ref)}" else "${reg(1)} instanceof ${typeName(ref)}"
            op == "new-instance" -> if (isKotlin) null else "new ${typeName(ref)}"
            op == "array-length" -> if (isKotlin) "${reg(1)}.size" else "${reg(1)}.length"
            op == "new-array" -> newArray(ref, reg(1))
            op == "cmp-long" -> if (isKotlin) "${reg(1)}.compareTo(${reg(2)})" else "Long.compare(${reg(1)}, ${reg(2)})"
            op.startsWith("cmpl-") -> if (isKotlin) "${reg(1)}.compareTo(${reg(2)})" else "${reg(1)} > ${reg(2)} ? 1 : ${reg(1)} == ${reg(2)} ? 0 : -1"
            op.startsWith("cmpg-") -> if (isKotlin) "${reg(1)}.compareTo(${reg(2)})" else "${reg(1)} < ${reg(2)} ? -1 : ${reg(1)} == ${reg(2)} ? 0 : 1"
            op.startsWith("aget") -> "${reg(1)}[${reg(2)}]"
            op.startsWith("iget") -> member(reg(1), field(ref))
            op.startsWith("sget") -> staticField(ref)
            op.startsWith("neg-") -> "-${reg(1)}"
            op.startsWith("not-") -> if (isKotlin) "${reg(1)}.inv()" else "~${reg(1)}"
            "-to-" in op -> if (isKotlin) "${reg(1)}.to${op.substringAfter("-to-").replaceFirstChar { it.uppercase() }}()" else "(${op.substringAfter("-to-")}) ${reg(1)}"
            op.startsWith("rsub-int") -> "${literal(ref)} - ${reg(1)}"
            else -> {
                val operator = operator(op) ?: return null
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
            op.startsWith("neg-") || op.startsWith("not-") || JAVA_OPERATORS.containsKey(op.substringBefore('-')) ->
                DESCRIPTORS[op.substringAfter('-').substringBefore('/')]
            else -> null
        }
    }

    /**
     * The Kotlin type of the value a call returns, with its nullability, e.g. `String?`. Null for Java, for a type which
     * depends on a type parameter and for calls without Kotlin metadata.
     */
    fun kotlinType(instruction: Instruction): String? {
        val kotlin = kotlin ?: return null
        val call = if (instruction.name.startsWith("move-result")) method.instructionBefore(instruction.line) ?: return null else instruction
        val (owner, name, parameters, returnType) = call.reference?.let { METHOD.matchEntire(it) }?.destructured ?: return null
        val type = when (val member = kotlin.method(owner, name, "($parameters)$returnType")) {
            // the method returns the result or the marker that it suspended
            is KotlinMember.Function -> if (member.function.isSuspend) return "Any?" else member.function.returnType
            is KotlinMember.Getter -> member.property.returnType
            else -> return null
        }
        return KotlinSyntax.type(type).takeUnless { hasTypeParameter(type) }
    }

    /** Whether the call before the move-result [instruction] calls a suspend function. */
    private fun isSuspendCall(instruction: Instruction): Boolean {
        val call = method.instructionBefore(instruction.line) ?: return false
        val (owner, name, parameters, returnType) = call.reference?.let { METHOD.matchEntire(it) }?.destructured ?: return false
        return (kotlin?.method(owner, name, "($parameters)$returnType") as? KotlinMember.Function)?.function?.isSuspend == true
    }

    private fun hasTypeParameter(type: KotlinType): Boolean = type.typeParameter != null || type.typeParameterName != null ||
            type.arguments.any { argument -> argument.type?.let { hasTypeParameter(it) } == true }

    /** The name of the variable in [register] at [instruction], or the register itself. */
    fun name(register: String, instruction: Instruction): String = method.variable(register, instruction.line)?.name ?: register

    /**
     * A register which [instruction] reads: the name of its variable, or the constant if it can only hold one,
     * or for a copy what it copies, or the register.
     */
    fun operand(register: String, instruction: Instruction): String = operand(register, instruction, 0)

    private fun operand(register: String, instruction: Instruction, depth: Int): String {
        method.variable(register, instruction.line)?.name?.let { return it }
        constant(register, instruction)?.let { return it.first }
        val origin = method.origins(register, instruction.line).singleOrNull()?.takeIf { !it.isSecondHalf }?.instruction
        val source = origin?.takeIf { isMove(it.name) && depth < MAX_MOVES }?.registers?.getOrNull(1)
        return source?.let { operand(it, origin, depth + 1) } ?: register
    }

    private fun isMove(op: String) = op.startsWith("move") && !op.startsWith("move-result") && op != "move-exception"

    /**
     * The constant which [register] holds at [instruction] on all paths, with the instruction which loads it.
     * In Kotlin also an `object` or a companion object, which are single instances.
     */
    fun constant(register: String, instruction: Instruction): Pair<String, Instruction>? {
        val origin = method.origins(register, instruction.line).singleOrNull()?.takeIf { !it.isSecondHalf }?.instruction ?: return null
        val op = origin.name
        val ref = origin.reference ?: return null
        val value = when {
            op.startsWith("const-string") -> stringLiteral(ref)
            op == "const-class" -> classLiteral(ref)
            op.startsWith("const-method") -> return null
            op.startsWith("const") -> constant(op, ref)
            op == "sget-object" && singleton(ref) != null -> singleton(ref)!!
            else -> return null
        }
        return value to origin
    }

    /** The constant of [register] as [instruction] uses it, e.g. `null` or `true` instead of `0` or `1` for a parameter. */
    fun typedConstant(register: String, instruction: Instruction): Pair<String, Instruction>? {
        val (value, origin) = constant(register, instruction) ?: return null
        return typed(value, operandType(register, instruction)) to origin
    }

    /** The type descriptor [instruction] uses [register] as: a parameter of a call, the value of a field or of a return. */
    private fun operandType(register: String, instruction: Instruction): String? {
        val op = instruction.name
        val ref = instruction.reference ?: ""
        val registers = instruction.registers
        return when {
            op.startsWith("return") -> method.descriptor.substringAfter(')')
            (op.startsWith("iput") || op.startsWith("sput")) && registers.firstOrNull() == register -> fieldType(ref)
            op.startsWith("invoke-") && !op.startsWith("invoke-custom") -> {
                val (owner, _, parameters) = METHOD.matchEntire(ref)?.destructured ?: return null
                val types = (if (op.startsWith("invoke-static")) emptyList() else listOf(owner)) + SmaliTypes.parseDescriptors(parameters)
                // a long or double takes two registers
                val perRegister = types.flatMap { if (SmaliTypes.isWide(it)) listOf(it, it) else listOf(it) }
                perRegister.getOrNull(registers.indexOf(register))
            }
            else -> null
        }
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

    /** `receiver.name`, in Kotlin without `this.`, like the source writes it. */
    private fun member(receiver: String?, name: String) = if (receiver == null || (isKotlin && receiver == "this")) name else "$receiver.$name"

    private fun typeName(descriptor: String) = if (isKotlin) SmaliTypes.kotlinName(descriptor) else SmaliTypes.simpleName(descriptor)

    private fun classLiteral(descriptor: String) = if (isKotlin) "${typeName(descriptor)}::class.java" else "${typeName(descriptor)}.class"

    /** Kotlin needs a backslash before a dollar sign. */
    private fun stringLiteral(literal: String) = if (isKotlin) literal.replace("$", "\\$") else literal

    private fun newArray(descriptor: String, length: String): String {
        val dimensions = descriptor.takeWhile { it == '[' }.length
        if (!isKotlin) {
            // int[][] → new int[length][]
            return "new ${typeName(descriptor).substringBefore("[]")}[$length]" + "[]".repeat((dimensions - 1).coerceAtLeast(0))
        }
        val element = descriptor.substring(1)
        return if (descriptor.length == 2) "${typeName(descriptor)}($length)" else "arrayOfNulls<${typeName(element)}>($length)"
    }

    /** `Owner.FIELD`, in Kotlin an `object` by its name and a companion object as `Owner.Companion`. */
    private fun staticField(ref: String): String = singleton(ref) ?: "${owner(ref)}.${field(ref)}"

    /** The instance of a Kotlin `object` or companion object which the static field [ref] holds, null for other fields. */
    private fun singleton(ref: String): String? {
        val kotlin = kotlin ?: return null
        val owner = ref.substringBefore("->")
        val name = field(ref)
        val type = fieldType(ref)
        val ownerClass = kotlin.container(owner) as? KotlinClass
        return when {
            name == "INSTANCE" && type == owner && ownerClass?.isObject == true -> typeName(owner)
            ownerClass?.companion == name && type == owner.removeSuffix(";") + "\$$name;" -> "${typeName(owner)}.$name"
            else -> null
        }
    }

    /** A method call or a `filled-new-array`, null for other instructions. */
    private fun call(instruction: Instruction): String? {
        val op = instruction.name
        val names = instruction.registers.map { operand(it, instruction) }
        val ref = instruction.reference ?: return null
        if (op.startsWith("filled-new-array")) {
            if (!isKotlin) return "new ${typeName(ref)} {${names.joinToString()}}"
            val element = ref.substring(1)
            val function = if (element.length == 1) "${SmaliTypes.kotlinName(element).replaceFirstChar { it.lowercase() }}ArrayOf" else "arrayOf"
            return "$function(${names.joinToString()})"
        }
        if (!op.startsWith("invoke-")) return null

        val match = METHOD.matchEntire(ref) ?: return null
        val (owner, name, parameters, returnType) = match.destructured
        val kind = op.removePrefix("invoke-").substringBefore('/')
        if (kind == "custom") return null
        var index = if (kind == "static") 0 else 1
        val types = SmaliTypes.parseDescriptors(parameters)
        val arguments = types.map { type ->
            typed(names.getOrElse(index) { "?" }, type).also { index += if (SmaliTypes.isWide(type)) 2 else 1 }
        }
        val receiver = names.firstOrNull() ?: "?"
        if (kotlin != null) return kotlinCall(kotlin, instruction, owner, name, "($parameters)$returnType", kind, receiver, arguments)
        val ownerName = typeName(owner)
        val list = arguments.joinToString()
        return when {
            kind == "static" -> "$ownerName.$name($list)"
            name == "<init>" && method.isConstructor && receiver == "this" -> if (owner == method.owner) "this($list)" else "super($list)"
            name == "<init>" -> "$receiver = new $ownerName($list)"
            kind == "super" -> "super.$name($list)"
            else -> "$receiver.$name($list)"
        }
    }

    /** A call as the Kotlin source writes it. */
    private fun kotlinCall(kotlin: KotlinClasses, instruction: Instruction, owner: String, name: String, descriptor: String, kind: String,
                           receiver: String, arguments: List<String>): String {
        val isStatic = kind == "static"
        val list = arguments.joinToString()
        if (owner == INTRINSICS) intrinsic(name, arguments)?.let { return it }
        // boxing is invisible in Kotlin, e.g. for the result of a suspend function
        if (owner == BOXING && arguments.size == 1) return arguments[0]
        val member = kotlin.method(owner, name, descriptor)
        if (name == "<init>") {
            val shown = (member as? KotlinMember.Constructor)?.let { constructor ->
                if (constructor.isDefaults) withDefaults(constructor.constructor.parameters, arguments.dropLast(1)) else list
            } ?: list
            return when {
                method.isConstructor && receiver == "this" -> if (owner == method.owner) "this($shown)" else "super($shown)"
                else -> "$receiver = ${typeName(owner)}($shown)"
            }
        }
        val dispatch = if (isStatic) null else dispatchReceiver(kotlin, owner, receiver)
        when (member) {
            is KotlinMember.Function -> return functionCall(member, if (kind == "super") "super" else dispatch, arguments)
            is KotlinMember.Getter -> {
                val property = member.property
                return member(if (property.receiver != null) arguments.firstOrNull() else dispatch, property.name)
            }
            is KotlinMember.Setter -> {
                val property = member.property
                return member(if (property.receiver != null) arguments.firstOrNull() else dispatch, property.name) + " = ${arguments.lastOrNull() ?: "?"}"
            }
            else -> Unit
        }
        javaMember(kotlin, owner, name, descriptor, if (kind == "super") "super" else dispatch, arguments)?.let { return it }
        return if (isStatic) "${staticOwner(owner)}.$name($list)" else member(if (kind == "super") "super" else dispatch, "$name($list)")
    }

    /** The receiver of a call: an `object` or companion object by the name the source uses. */
    private fun dispatchReceiver(kotlin: KotlinClasses, owner: String, receiver: String): String {
        val companion = kotlin.container(owner) as? KotlinClass
        if (companion?.kind == KotlinClass.COMPANION_OBJECT) {
            // Outer.Companion.create() is written Outer.create()
            val name = companion.name.substringAfterLast('.')
            if (receiver.endsWith(".$name")) return receiver.removeSuffix(".$name")
        }
        return receiver
    }

    private fun functionCall(member: KotlinMember.Function, dispatch: String?, arguments: List<String>): String {
        val function = member.function
        var values = arguments
        var target = dispatch
        if (member.isDefaults) {
            // a static method: the object for a member, the arguments, the bit masks of the left out ones, a marker
            if (member.container is KotlinClass) {
                target = values.firstOrNull()
                values = values.drop(1)
            }
            values = values.dropLast(1)
        }
        val extension = if (function.receiver != null) values.firstOrNull() else null
        if (function.receiver != null) values = values.drop(1)
        // the continuation of a suspend function is passed by the compiler
        val parameterCount = function.parameters.size
        val shown = if (member.isDefaults) {
            withDefaults(function.parameters, values.take(parameterCount) + values.drop(parameterCount + if (function.isSuspend) 1 else 0))
        } else {
            values.take(parameterCount).joinToString()
        }
        val callee = extension ?: target?.takeIf { member.container is KotlinClass }
        if (function.isOperator && !member.isDefaults) operatorCall(function.name, callee, values.take(parameterCount))?.let { return it }
        return member(callee, "${function.name}($shown)")
    }

    /** `a[i]`, `a + b`, `f(x)` for operator functions. */
    private fun operatorCall(name: String, target: String?, arguments: List<String>): String? {
        target ?: return null
        val binary = mapOf("plus" to "+", "minus" to "-", "times" to "*", "div" to "/", "rem" to "%", "rangeTo" to "..", "rangeUntil" to "..<")
        return when {
            name == "get" && arguments.isNotEmpty() -> "$target[${arguments.joinToString()}]"
            name == "set" && arguments.size >= 2 -> "$target[${arguments.dropLast(1).joinToString()}] = ${arguments.last()}"
            name == "invoke" -> "$target(${arguments.joinToString()})"
            name in binary && arguments.size == 1 -> "$target ${binary[name]} ${arguments[0]}"
            name == "unaryMinus" && arguments.isEmpty() -> "-$target"
            name == "not" && arguments.isEmpty() -> "!$target"
            else -> null
        }
    }

    /**
     * The arguments of a call which leaves out arguments with default values: [arguments] are followed by the bit masks,
     * bit `i` set means that parameter `i` is left out. Arguments after a left out one are passed by name.
     */
    private fun withDefaults(parameters: List<KotlinParameter>, arguments: List<String>): String {
        val masks = arguments.drop(parameters.size).map { it.toLongOrNull() ?: return arguments.take(parameters.size).joinToString() }
        var named = false
        return parameters.withIndex().mapNotNull { (index, parameter) ->
            val isLeftOut = (masks.getOrNull(index / 32) ?: 0L) and (1L shl (index % 32)) != 0L
            when {
                isLeftOut -> null.also { named = true }
                named -> "${parameter.name} = ${arguments[index]}"
                else -> arguments[index]
            }
        }.joinToString()
    }

    /** Calls of Kotlin's intrinsics, which the compiler generates for operators and checks of the source. */
    private fun intrinsic(name: String, arguments: List<String>): String? {
        val first = arguments.firstOrNull() ?: "?"
        return when (name) {
            "checkNotNull" -> "$first!!"
            "areEqual" -> "$first == ${arguments.getOrElse(1) { "?" }}"
            "stringPlus" -> "$first + ${arguments.getOrElse(1) { "?" }}"
            "compare" -> "$first.compareTo(${arguments.getOrElse(1) { "?" }})"
            // the name of the parameter is passed as a string
            "checkNotNullParameter", "checkParameterIsNotNull" ->
                "// checks that the parameter ${arguments.getOrNull(1)?.takeIf { it.startsWith('"') }?.removeSurrounding("\"") ?: first} isn't null"
            "checkNotNullExpressionValue", "checkExpressionValueIsNotNull" ->
                "// checks that ${arguments.getOrNull(1)?.removeSurrounding("\"") ?: "the value"} didn't return null"
            "throwUninitializedPropertyAccessException" -> "throw UninitializedPropertyAccessException(\"lateinit property ${first.removeSurrounding("\"")} has not been initialized\")"
            "throwNpe", "throwJavaNpe" -> "throw NullPointerException()"
            else -> null
        }
    }

    /** A member of a Java class as Kotlin sees it: getters as properties, and the classes Kotlin maps to its own. */
    private fun javaMember(kotlin: KotlinClasses, owner: String, name: String, descriptor: String, receiver: String?, arguments: List<String>): String? {
        if (!kotlin.isJava(owner)) return null
        val internal = owner.removePrefix("L").removeSuffix(";")
        val parameters = descriptor.substringAfter('(').substringBefore(')')
        val returnType = descriptor.substringAfter(')')
        if (receiver == null) {
            // boxing is invisible in Kotlin: Integer.valueOf(i)
            return if (name == "valueOf" && BOXES[internal] == parameters) arguments.firstOrNull() else null
        }
        val noArguments = parameters.isEmpty()
        when {
            name == "getClass" && descriptor == "()Ljava/lang/Class;" -> return "$receiver.javaClass"
            internal in CHAR_SEQUENCES && name == "length" && noArguments -> return "$receiver.length"
            internal in CHAR_SEQUENCES && name == "charAt" && parameters == "I" -> return "$receiver[${arguments[0]}]"
            internal in COLLECTIONS && name == "size" && noArguments -> return "$receiver.size"
            internal in COLLECTIONS && name == "get" && arguments.size == 1 -> return "$receiver[${arguments[0]}]"
            internal in MAPS && noArguments && name in MAP_VIEWS -> return "$receiver.${MAP_VIEWS[name]}"
            internal == "java/util/Map\$Entry" && noArguments && name in setOf("getKey", "getValue") -> return "$receiver.${name.removePrefix("get").lowercase()}"
            internal in NUMBERS && noArguments && name in UNBOXING ->
                // unboxing is invisible: a value of type Int? which isn't null
                return if (BOXES[internal] == returnType) receiver else "$receiver.${UNBOXING[name]}()"
            internal == "java/lang/Enum" && noArguments && name in setOf("ordinal", "name") -> return "$receiver.$name"
            internal == "java/lang/Throwable" && noArguments && name in setOf("getMessage", "getCause") -> return "$receiver.${name.removePrefix("get").lowercase()}"
        }
        if (internal in MAPPED) return null
        // a Java getter is a property in Kotlin: getName() → name, isEmpty() → isEmpty
        if (noArguments && returnType != "V") {
            GETTER.matchEntire(name)?.let { return member(receiver, decapitalize(it.groupValues[1])) }
            if (BOOLEAN_GETTER.matches(name) && returnType == "Z") return member(receiver, name)
        }
        return null
    }

    /** Like Kotlin names the property of a getter: `getName` → `name`, `getURL` → `url`, `getURLName` → `urlName`. */
    private fun decapitalize(name: String): String {
        if (name.length < 2 || !name[1].isUpperCase()) return name.replaceFirstChar { it.lowercase() }
        val wordEnd = name.indexOfFirst { !it.isUpperCase() }
        if (wordEnd < 0) return name.lowercase()
        return name.substring(0, wordEnd - 1).lowercase() + name.substring(wordEnd - 1)
    }

    /** The class of a static method in Kotlin: classes of Java which Kotlin maps, like `java.lang.Long`, with their package. */
    private fun staticOwner(owner: String): String {
        val internal = owner.removePrefix("L").removeSuffix(";")
        return if (internal in MAPPED) SmaliTypes.qualifiedName(owner) else typeName(owner)
    }

    /** The type of the exception which a handler catches, `Throwable` if it catches several. */
    private fun caught(instruction: Instruction): String = method.caughtTypes(instruction).singleOrNull() ?: "Ljava/lang/Throwable;"

    /** The types of the `.catch` directives which point to the label before [instruction]. */
    private fun caughtTypes(instruction: Instruction): String {
        val types = method.caughtTypes(instruction)
        if (types.isEmpty() || types.any { it == null }) return "Throwable"
        return types.filterNotNull().joinToString(" | ") { typeName(it) }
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
        // an ID with entry 0 has the lower 16 bits zero, which const/high16 loads
        if (op == "const" || op == "const/high16") resources?.name(value)?.let { return it }
        return when (op) {
            "const/high16" -> "${Float.fromBits(value.toInt())}f"
            "const-wide/high16" -> Double.fromBits(value).toString()
            else -> if (op.startsWith("const-wide")) "${value}L" else value.toInt().toString()
        }
    }

    /** The other meaning of a constant, e.g. the int of a float constant or the float of baksmali's comment. */
    private fun constantComment(op: String, literal: String, comment: String?): String {
        val value = SmaliMethod.parseNumber(literal) ?: return ""
        if (resources?.name(value) != null) return ""
        val (int, long) = if (isKotlin) "Int" to "Long" else "int" to "long"
        return when {
            op == "const/high16" -> "  // or the $int ${value.toInt()}"
            op == "const-wide/high16" -> "  // or the $long ${value}L"
            comment != null -> "  // or $comment"
            else -> ""
        }
    }

    private fun operator(op: String) = (if (isKotlin) KOTLIN_OPERATORS else JAVA_OPERATORS)[op.substringBefore('-')]

    private fun literal(token: String) = SmaliMethod.parseNumber(token)?.toString() ?: token

    private fun field(ref: String) = ref.substringAfter("->").substringBefore(':')

    private fun owner(ref: String) = staticOwner(ref.substringBefore("->"))

    private companion object {
        const val MAX_VALUES = 16
        const val MAX_MOVES = 5
        const val INTRINSICS = "Lkotlin/jvm/internal/Intrinsics;"
        const val BOXING = "Lkotlin/coroutines/jvm/internal/Boxing;"
        val METHOD = Regex("""(\[*L[^;]+;|\[+[^L])->([^(]+)\(([^)]*)\)(\S+)""")
        val COMPARISONS = mapOf("eq" to "==", "ne" to "!=", "lt" to "<", "ge" to ">=", "gt" to ">", "le" to "<=")
        val JAVA_OPERATORS = mapOf("add" to "+", "sub" to "-", "mul" to "*", "div" to "/", "rem" to "%", "and" to "&", "or" to "|",
                "xor" to "^", "shl" to "<<", "shr" to ">>", "ushr" to ">>>")
        val KOTLIN_OPERATORS = mapOf("add" to "+", "sub" to "-", "mul" to "*", "div" to "/", "rem" to "%", "and" to "and", "or" to "or",
                "xor" to "xor", "shl" to "shl", "shr" to "shr", "ushr" to "ushr")
        val DESCRIPTORS = mapOf("int" to "I", "long" to "J", "float" to "F", "double" to "D", "byte" to "B", "char" to "C", "short" to "S")
        val ARRAY_ELEMENTS = mapOf("boolean" to "Z", "byte" to "B", "char" to "C", "short" to "S")
        val GETTER = Regex("""get(\p{Lu}.*)""")
        val BOOLEAN_GETTER = Regex("""is\p{Lu}.*""")

        /** The boxed primitives and the descriptor of their primitive. */
        val BOXES = mapOf("java/lang/Integer" to "I", "java/lang/Long" to "J", "java/lang/Short" to "S", "java/lang/Byte" to "B",
                "java/lang/Float" to "F", "java/lang/Double" to "D", "java/lang/Boolean" to "Z", "java/lang/Character" to "C")
        val NUMBERS = BOXES.keys + "java/lang/Number"
        val UNBOXING = mapOf("intValue" to "toInt", "longValue" to "toLong", "shortValue" to "toShort", "byteValue" to "toByte",
                "floatValue" to "toFloat", "doubleValue" to "toDouble", "booleanValue" to "booleanValue", "charValue" to "toChar")
        val CHAR_SEQUENCES = setOf("java/lang/String", "java/lang/CharSequence", "java/lang/StringBuilder", "java/lang/StringBuffer")
        val MAPS = setOf("java/util/Map", "java/util/HashMap", "java/util/LinkedHashMap", "java/util/TreeMap", "java/util/SortedMap",
                "java/util/concurrent/ConcurrentHashMap")
        val COLLECTIONS = setOf("java/util/Collection", "java/util/List", "java/util/Set", "java/util/ArrayList", "java/util/LinkedList",
                "java/util/HashSet", "java/util/LinkedHashSet", "java/util/TreeSet", "java/util/SortedSet", "java/util/AbstractList") + MAPS
        val MAP_VIEWS = mapOf("keySet" to "keys", "values" to "values", "entrySet" to "entries")

        /** Classes of Java which Kotlin sees as its own, they have no synthetic properties. */
        val MAPPED = setOf("java/lang/Object", "java/lang/String", "java/lang/CharSequence", "java/lang/Throwable", "java/lang/Number",
                "java/lang/Comparable", "java/lang/Enum", "java/lang/Cloneable", "java/lang/Iterable", "java/util/Iterator",
                "java/util/Collection", "java/util/List", "java/util/Set", "java/util/Map", "java/util/Map\$Entry", "java/util/ListIterator",
                "java/lang/annotation/Annotation") + BOXES.keys
    }
}
