package org.ollide.java2smali

import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.openapi.util.text.StringUtil

/**
 * Creates the explanations of the smali code at an offset of [model]: what a line does in Java terms,
 * the declarations of the methods, fields and classes it refers to, and what the generated code is for.
 *
 * @param sourceLines the lines of the source file, to show the line of a `.line` directive
 * @param apiLevel the minimum API level the code was generated for
 */
class SmaliDocs(
        private val model: SmaliModel,
        private val sourceName: String,
        private val sourceLines: List<String>,
        private val apiLevel: Int,
) {

    /** Code shown highlighted, in Java or in the language of the source file. */
    class Code(val text: String, val isSource: Boolean = false)

    /**
     * Paragraphs and section values may contain code in backticks.
     *
     * @property definition shown on top as code, e.g. what an instruction does as Java
     * @property sections pairs of a label and a value, values may have several lines
     * @property url of a reference for more information
     * @property footer background shown below everything else, e.g. the format of an instruction
     */
    class Doc(
            val title: String,
            val definition: Code?,
            val paragraphs: List<String>,
            val sections: List<Pair<String, String>> = emptyList(),
            val url: String? = null,
            val footer: String? = null,
    ) {
        fun toHtml(highlight: (Code) -> String = { escape(it.text) }): String = buildString {
            if (definition != null) append(DocumentationMarkup.DEFINITION_START).append(highlight(definition)).append(DocumentationMarkup.DEFINITION_END)
            if (paragraphs.isNotEmpty()) {
                append(DocumentationMarkup.CONTENT_START)
                paragraphs.forEach { append("<p>").append(markup(it)).append("</p>") }
                append(DocumentationMarkup.CONTENT_END)
            }
            if (sections.isNotEmpty()) {
                append(DocumentationMarkup.SECTIONS_START)
                for ((label, value) in sections) {
                    append(DocumentationMarkup.SECTION_HEADER_START).append(markup(label)).append(':')
                    append(DocumentationMarkup.SECTION_SEPARATOR).append("<p>").append(markup(value)).append(DocumentationMarkup.SECTION_END)
                }
                append(DocumentationMarkup.SECTIONS_END)
            }
            if (footer != null) {
                append(DocumentationMarkup.CONTENT_START).append("<p>").append(DocumentationMarkup.GRAYED_START).append(markup(footer))
                append(DocumentationMarkup.GRAYED_END).append(DocumentationMarkup.CONTENT_END)
            }
        }

        companion object {
            fun escape(text: String): String = StringUtil.escapeXmlEntities(text)

            /** Escapes the text, shows code in backticks as code and keeps line breaks. */
            fun markup(text: String): String = escape(text).replace(CODE, "<code>$1</code>").replace("\n", "<br>")

            private val CODE = Regex("`([^`]+)`")
        }
    }

    private val text = model.text

    fun find(offset: Int): Doc? {
        if (offset !in text.indices) return null
        model.sections.firstOrNull { offset in it.start until it.headerEnd }?.let { return describeSection(it) }

        val token = SmaliLexer.tokenAt(text, offset) ?: return null
        val tokenText = token.text(text)
        return when (token.type) {
            SmaliTokenType.INSTRUCTION -> describeInstruction(tokenText, token)
            SmaliTokenType.DIRECTIVE -> describeDirective(tokenText, token)
            SmaliTokenType.MODIFIER -> SmaliInstructions.MODIFIERS[tokenText]?.let { Doc(tokenText, null, listOf(it)) }
            SmaliTokenType.TYPE -> describeType(tokenText, token, offset)
            SmaliTokenType.METHOD -> (SmaliReference.at(model, offset) as? SmaliReference.Method)?.let { describeMethod(it, token) }
            SmaliTokenType.FIELD -> (SmaliReference.at(model, offset) as? SmaliReference.Field)?.let { describeField(it, token) }
            SmaliTokenType.REGISTER -> describeRegister(tokenText, token)
            SmaliTokenType.LABEL -> describeLabel(tokenText, token)
            SmaliTokenType.NUMBER -> describeNumber(tokenText, token)
            else -> null
        }
    }

    // classes

    private fun describeSection(section: SmaliModel.Section): Doc {
        val name = section.name.substring(text)
        val info = model.classAt(section.headerEnd + 1)
        val code = text.substring(section.headerEnd, section.end)
        val facade = sourceName.substringBeforeLast('.').replaceFirstChar { it.uppercase() } + "Kt"
        val lambda = annotationLines(code, LAMBDA_METHOD)?.let { lines ->
            val values = lines.mapNotNull { ELEMENT.matchEntire(it.trim()) }.associate { it.groupValues[1] to it.groupValues[2] }
            val holder = values["holder"]?.let { SmaliTypes.simpleName(it) }
            val method = values["method"]
            if (holder != null && method != null) "`$holder.$method`" else null
        }
        val description = when {
            section.isHelper && "\n.implements " in code ->
                "A lambda. Android doesn't create classes for lambdas at runtime like the JVM does, so D8 generates one at build time." +
                        (lambda?.let { " Its code is in $it." } ?: "")
            section.isHelper ->
                "Generated by D8, e.g. to provide an API or a language feature which doesn't exist at the minimum API level $apiLevel, like `List.of` or records."
            name == facade -> "Contains the top-level functions and properties of $sourceName."
            NESTED_CLASS.matches(name) -> "The nested class `${name.substringAfterLast('$')}` of `${name.substringBeforeLast('$').replace('$', '.')}`."
            '$' in name -> "An anonymous class of `${name.substringBeforeLast('$').replace('$', '.')}`, or a class the compiler generated for it."
            else -> "A class declared in $sourceName."
        }
        return Doc(name, info?.let { Code(classDeclaration(it)) }, listOf(description))
    }

    /** The class as Java, e.g. `public final class com.example.Foo extends Bar implements Runnable` */
    private fun classDeclaration(info: SmaliModel.ClassInfo): String {
        val lines = text.substring(info.declaration, info.end).lines()
        val parts = lines.first().removePrefix(".class ").split(' ')
        val modifiers = parts.dropLast(1)
        val kind = when {
            "annotation" in modifiers -> "@interface"
            "interface" in modifiers -> "interface"
            "enum" in modifiers -> "enum"
            else -> "class"
        }
        val shown = modifiers.filter { it !in setOf("annotation", "interface", "enum") && !(kind != "class" && it == "abstract") }
        val superclass = lines.firstOrNull { it.startsWith(".super ") }?.substringAfter(' ')
        val interfaces = lines.filter { it.startsWith(".implements ") }.map { it.substringAfter(' ') }
        val signature = annotationStrings(lines.takeWhile { !it.startsWith(".field") && !it.startsWith(".method") }, SIGNATURE)
                ?.let { SmaliTypes.classSignature(it) }

        val superName = signature?.second ?: superclass?.let { SmaliTypes.javaName(it) }
        val interfaceNames = signature?.third ?: interfaces.map { SmaliTypes.javaName(it) }
        val implicitSuper = when (kind) {
            "enum" -> superName?.startsWith("Enum") == true
            "class" -> superName == "Object"
            else -> true
        }
        return buildString {
            append(javaModifiers(shown)).append(kind).append(' ').append(SmaliTypes.qualifiedName(parts.last()))
            append(signature?.first ?: "")
            if (superName != null && !implicitSuper) append(" extends ").append(superName)
            val interfacesShown = interfaceNames.filter { kind != "@interface" || it != "Annotation" }
            if (interfacesShown.isNotEmpty()) append(if (kind == "interface") " extends " else " implements ").append(interfacesShown.joinToString())
        }
    }

    // instructions

    private fun describeInstruction(name: String, token: SmaliToken): Doc? {
        val info = SmaliInstructions.find(name) ?: return null
        val sections = mutableListOf<Pair<String, String>>()
        var definition: Code? = null
        val method = SmaliMethod.at(model, token.start)
        val instruction = method?.lineAt(token.start)?.let { method.instruction(it) }
        if (method != null && instruction != null) {
            definition = SmaliPseudoCode(method).of(instruction)?.let { Code(it) }
            val reference = instruction.reference ?: ""
            when {
                name.startsWith("invoke-") -> METHOD_REFERENCE.matchEntire(reference)?.let {
                    sections += "Calls" to "`${methodSignature(it.groupValues[1], it.groupValues[2], it.groupValues[3])}`"
                }
                name.endsWith("-switch") -> method.switchTable(reference)?.let { sections += "Cases" to cases(method, it) }
                name.startsWith("if-") || name.startsWith("goto") -> method.labelDefinition(reference)?.let {
                    sections += "Jumps to" to "`$reference`, line ${lineNumber(it.start)}"
                }
                name.startsWith("move-result") -> method.instructionBefore(instruction.line)?.let {
                    sections += "Result of" to "`${it.line.code}`, line ${lineNumber(it.line.start)}"
                }
            }
            val pseudo = SmaliPseudoCode(method)
            val written = method.writtenRegisters(instruction).isNotEmpty()
            val variables = instruction.registers.withIndex().distinctBy { it.value }.mapNotNull { (index, register) ->
                val variable = method.variable(register, instruction.line)?.takeIf { it.name != null }
                // a register which is only written doesn't hold its constant
                val constant = if (index == 0 && written && !name.endsWith("/2addr")) null else pseudo.constant(register, instruction)
                when {
                    variable?.name == "this" -> "`$register` = `this`"
                    variable != null -> "`$register` = `${variable.name}`, ${article(variable.javaType)} `${variable.javaType}`"
                    constant != null -> "`$register` = `${constant.first}`, set in line ${lineNumber(constant.second.line.start)}"
                    else -> null
                }
            }
            if (variables.isNotEmpty()) sections += "Variables" to variables.joinToString("\n")
        }
        val format = info.syntax.takeIf { it.isNotEmpty() }
                ?.let { "Format: `$it`. Each letter stands for 4 bits, e.g. `vAA` is one of the registers `v0` to `v255`." }
        return Doc(name, definition, listOf(info.description), sections, DALVIK_BYTECODE, format)
    }

    private fun cases(method: SmaliMethod, cases: List<Pair<Long, String>>): String = cases.joinToString("\n") { (value, label) ->
        val line = method.labelDefinition(label)?.let { ", line ${lineNumber(it.start)}" } ?: ""
        "`case $value` → `$label`$line"
    }

    // directives

    private fun describeDirective(directive: String, token: SmaliToken): Doc? {
        val generic = SmaliInstructions.DIRECTIVES[directive] ?: return null
        val code = text.substring(token.start, token.lineEnd)
        val method = SmaliMethod.at(model, token.start)
        val line = method?.lineAt(token.start)
        fun plain() = Doc(directive, null, listOf(generic))
        return when (directive) {
            ".class" -> model.classAt(token.start)?.let { Doc(directive, Code(classDeclaration(it)), listOf(generic)) }
            ".super", ".implements" -> Doc(directive, Code(SmaliTypes.qualifiedName(code.substringAfter(' ').trim())), listOf(generic))
            ".field" -> Doc(directive, Code(fieldDeclaration(token.start)), listOf(generic))
            ".method" -> method?.let { Doc(directive, Code(methodDeclaration(it)), listOf(generic)) }
            ".registers", ".locals" -> method?.let { describeRegisterCount(directive, generic, it) }
            ".param" -> method?.let { describeParam(generic, code, it) }
            ".local", ".end local", ".restart local" -> if (method != null && line != null) describeLocal(directive, generic, method, line) else null
            ".line" -> describeLine(generic, code, token.start)
            ".catch", ".catchall" -> if (method != null && line != null) describeCatch(directive, generic, method, line) else null
            ".packed-switch", ".sparse-switch", ".array-data" -> if (method != null && line != null) describeTable(directive, generic, method, line) else null
            ".annotation", ".subannotation" -> describeAnnotation(directive, token)
            else -> null
        } ?: plain()
    }

    private fun describeRegisterCount(directive: String, generic: String, method: SmaliMethod): Doc {
        val parameters = method.parameters.withIndex().filter { !it.value.isSecondHalf }.map { (index, parameter) ->
            val register = if (method.parameters.getOrNull(index + 1)?.isSecondHalf == true) {
                "`p$index`, `p${index + 1}` (`v${method.firstParameter + index}`, `v${method.firstParameter + index + 1}`)"
            } else {
                "`p$index` (`v${method.firstParameter + index}`)"
            }
            val what = if (parameter.isThis) "`this`" else "${parameter.name?.let { "`$it`" } ?: "parameter ${parameter.index}"} (`${parameter.javaType}`)"
            "$register: $what"
        }
        val paragraphs = listOf(generic, "${method.registerSummary()} The parameters are passed in the last registers, " +
                "the `p` registers are another name for them.")
        val sections = if (parameters.isEmpty()) emptyList() else listOf("Parameters" to parameters.joinToString("\n"))
        return Doc(directive, null, paragraphs, sections)
    }

    private fun describeParam(generic: String, code: String, method: SmaliMethod): Doc? {
        val register = REGISTER.find(code)?.value ?: return null
        val parameter = method.parameter(register) ?: return null
        val name = parameter.name ?: return null
        return Doc(".param", Code("${parameter.javaType} $name"), listOf(generic,
                "Parameter ${parameter.index} of `${method.name}` is passed in `$register`, which is also called `${method.alias(register)}`."))
    }

    private fun describeLocal(directive: String, generic: String, method: SmaliMethod, line: SmaliMethod.Line): Doc? {
        val register = REGISTER.find(line.code)?.value ?: return null
        val declared = LOCAL_VARIABLE.find(line.code)?.let {
            SmaliMethod.Variable(SmaliMethod.unescape(it.groupValues[1]), it.groupValues[2], it.groupValues[3].ifEmpty { null }?.let(SmaliMethod::unescape))
        }
        val variable = declared ?: method.variable(register, line) ?: return null
        val name = variable.name ?: return null
        val concrete = when (directive) {
            ".local" -> "From here on, `$register` holds the local variable `$name`."
            ".end local" -> "From here on, `$register` no longer holds `$name`." +
                    if (name == "this") " D8 often ends `this` early, the register still holds it until it is overwritten." else ""
            else -> "From here on, `$register` holds `$name` again."
        }
        return Doc(directive, Code(variable.declaration), listOf(concrete, generic))
    }

    private fun describeLine(generic: String, code: String, offset: Int): Doc {
        val number = code.substringAfter(' ').trim().toIntOrNull() ?: return Doc(".line", null, listOf(generic))
        val source = model.classAt(offset)?.let { SOURCE.find(text.substring(it.declaration, it.end))?.groupValues?.get(1) }
        return when {
            number == 0 -> Doc(".line", null, listOf("Line 0: the following code doesn't belong to a line of the source, e.g. because D8 generated it."))
            source != sourceName -> Doc(".line", null, listOf(generic, "Line $number of ${source ?: "the source"}."))
            number > sourceLines.size -> Doc(".line", null, listOf(generic,
                    "Line $number is beyond the end of $sourceName: Kotlin numbers the lines of inlined functions like that. " +
                            "The `SourceDebugExtension` annotation maps them to their source."))
            else -> Doc(".line", Code(sourceLines[number - 1].trim(), isSource = true), listOf(
                    "Debug info: the following instructions were compiled from line $number of $sourceName. " +
                            "With the caret here, the line is highlighted in the source."))
        }
    }

    private fun describeCatch(directive: String, generic: String, method: SmaliMethod, line: SmaliMethod.Line): Doc? {
        val catch = method.catches.firstOrNull { it.line === line } ?: return null
        val what = catch.type?.let { "A `${SmaliTypes.javaName(it)}` (or a subclass)" } ?: "Any exception"
        val concrete = "$what thrown between ${labelAt(method, catch.tryStart)} and ${labelAt(method, catch.tryEnd)} " +
                "is handled at ${labelAt(method, catch.handler)}."
        return Doc(directive, null, listOf(concrete) + if (catch.type == null) listOf(generic) else emptyList())
    }

    private fun describeTable(directive: String, generic: String, method: SmaliMethod, line: SmaliMethod.Line): Doc {
        val index = method.lines.indexOf(line)
        val label = method.lines.subList(0, index).lastOrNull { it.code.isNotEmpty() && !it.code.startsWith("#") }?.code
                ?.takeIf { it.startsWith(":") } ?: return Doc(directive, null, listOf(generic))
        val user = method.labelReferences(label).firstOrNull { it.isInstruction }
        val paragraphs = listOfNotNull(generic, user?.let { "Used by `${it.code}` in line ${lineNumber(it.start)}." })
        val sections = if (directive == ".array-data") {
            method.arrayData(label)?.let { listOf("Values" to it.joinToString()) } ?: emptyList()
        } else {
            method.switchTable(label)?.let { listOf("Cases" to cases(method, it)) } ?: emptyList()
        }
        return Doc(directive, null, paragraphs, sections)
    }

    private fun describeAnnotation(directive: String, token: SmaliToken): Doc {
        val type = text.substring(token.start, token.lineEnd).trim().substringAfterLast(' ')
        val generic = SmaliInstructions.DIRECTIVES[directive]!!
        return Doc(directive, annotationValue(type, token), listOfNotNull(SmaliInstructions.ANNOTATIONS[type], generic),
                url = if (type.startsWith("Ldalvik/annotation/")) DEX_ANNOTATIONS else null)
    }

    /** The value of a signature or throws annotation as Java, e.g. the generic type of a field. */
    private fun annotationValue(type: String, token: SmaliToken): Code? {
        val lines = text.substring(token.lineStart).lineSequence().takeWhile { it.trim() != ".end annotation" }.toList()
        return when (type) {
            SIGNATURE -> {
                val signature = annotationStrings(lines, SIGNATURE) ?: return null
                val member = model.memberAt(token.start)
                val java = when (member?.kind) {
                    null -> SmaliTypes.classSignature(signature)?.let { (parameters, superclass, interfaces) ->
                        val name = model.classAt(token.start)?.descriptor?.let { SmaliTypes.simpleName(it) } ?: ""
                        "$name$parameters extends $superclass" + if (interfaces.isEmpty()) "" else " implements ${interfaces.joinToString()}"
                    }
                    SmaliModel.MemberKind.METHOD -> SmaliTypes.methodSignature(signature)?.let {
                        val name = member.name.let { name -> if (name == "<init>") "" else " $name" }
                        "${it.typeParameters} ${it.returnType}$name(${it.parameters.joinToString()})".trim() +
                                if (it.exceptions.isEmpty()) "" else " throws ${it.exceptions.joinToString()}"
                    }
                    SmaliModel.MemberKind.FIELD -> SmaliTypes.typeSignature(signature)?.let { "$it ${member.name}" }
                }
                Code(java ?: signature)
            }
            THROWS -> lines.drop(1).flatMap { CLASS_DESCRIPTOR.findAll(it).map { m -> SmaliTypes.javaName(m.value) } }
                    .takeIf { it.isNotEmpty() }?.let { Code("throws ${it.joinToString()}") }
            else -> null
        }
    }

    // methods and fields

    private fun describeMethod(reference: SmaliReference.Method, token: SmaliToken): Doc {
        val declared = reference.owner?.let { model.findClass(it) }?.members
                ?.firstOrNull { it.kind == SmaliModel.MemberKind.METHOD && it.name == reference.name && it.descriptor == reference.signature }
                ?.let { SmaliMethod.at(model, it.start) }
        val definition = declared?.let { methodDeclaration(it) }
                ?: methodReference(reference.owner ?: "", reference.name, reference.signature)
        val paragraphs = methodNotes(reference.name, reference.owner).toMutableList()
        if (declared != null && !isSameLine(declared.start, token.start)) paragraphs += "Declared in this file, line ${lineNumber(declared.start)}."
        return Doc(reference.name, Code(definition), paragraphs)
    }

    /** The method as Java, with its parameter names, its generic types and the class above it. */
    private fun methodDeclaration(method: SmaliMethod): String {
        val owner = SmaliTypes.qualifiedName(method.owner)
        if (method.name == "<clinit>") return "$owner\nstatic { … }"
        val signature = annotationStrings(method.lines.map { it.code }, SIGNATURE)?.let { SmaliTypes.methodSignature(it) }
        val parameters = method.parameters.filter { !it.isThis && !it.isSecondHalf }
        val types = signature?.parameters?.takeIf { it.size == parameters.size } ?: parameters.map { it.javaType }
        val shownTypes = if ("varargs" in method.modifiers && types.isNotEmpty()) types.dropLast(1) + (types.last().removeSuffix("[]") + "...") else types
        val parameterList = parameters.zip(shownTypes).joinToString { (parameter, type) -> listOfNotNull(type, parameter.name).joinToString(" ") }
        val exceptions = signature?.exceptions?.takeIf { it.isNotEmpty() }
                ?: method.lines.map { it.code }.dropWhile { it != ".annotation system $THROWS" }.drop(1).takeWhile { it != ".end annotation" }
                        .flatMap { CLASS_DESCRIPTOR.findAll(it).map { m -> SmaliTypes.javaName(m.value) } }
        val head = if (method.isConstructor) {
            constructorName(method.owner)
        } else {
            "${signature?.typeParameters?.let { if (it.isEmpty()) "" else "$it " } ?: ""}${signature?.returnType ?: SmaliTypes.javaName(method.descriptor.substringAfter(')'))} ${method.name}"
        }
        val throws = if (exceptions.isEmpty()) "" else " throws ${exceptions.joinToString()}"
        return "$owner\n${javaModifiers(method.modifiers)}$head($parameterList)$throws"
    }

    /** A method which isn't declared in the smali code, e.g. `java.lang.Long` and `long parseLong(String)` */
    private fun methodReference(owner: String, name: String, signature: String): String {
        val parameters = SmaliTypes.parseDescriptors(signature.substringAfter('(').substringBefore(')')).joinToString { SmaliTypes.javaName(it) }
        val head = when (name) {
            "<init>" -> constructorName(owner)
            "<clinit>" -> return "${SmaliTypes.qualifiedName(owner)}\nstatic { … }"
            else -> "${SmaliTypes.javaName(signature.substringAfter(')'))} $name"
        }
        return if (owner.isEmpty()) "$head($parameters)" else "${SmaliTypes.qualifiedName(owner)}\n$head($parameters)"
    }

    /** On one line, e.g. `long java.lang.Long.parseLong(String)` */
    private fun methodSignature(owner: String, name: String, signature: String): String {
        val parameters = SmaliTypes.parseDescriptors(signature.substringAfter('(').substringBefore(')')).joinToString { SmaliTypes.javaName(it) }
        return when (name) {
            "<init>" -> "new ${SmaliTypes.qualifiedName(owner)}($parameters)"
            else -> "${SmaliTypes.javaName(signature.substringAfter(')'))} ${SmaliTypes.qualifiedName(owner)}.$name($parameters)"
        }
    }

    private fun constructorName(owner: String) = SmaliTypes.simpleName(owner).substringAfterLast('.')

    private fun methodNotes(name: String, owner: String?): List<String> {
        val lambda = LAMBDA.matchEntire(name)
        val note = when {
            name == "<init>" -> "A constructor. In bytecode, constructors are called `<init>`."
            name == "<clinit>" -> "The static initializer, called `<clinit>` in bytecode. It initializes the static fields and runs the `static {}` blocks " +
                    "when the class is used for the first time."
            lambda != null -> "Contains the code of a lambda in `${lambda.groupValues[1].ifEmpty { lambda.groupValues[2] }}`. " +
                    "The compiler generates such a method for each lambda."
            name.startsWith("access\$") -> "An accessor generated by the compiler, so that a nested class can access a private member of its outer class."
            name.startsWith("-\$\$Nest\$") -> "An accessor generated by D8, so that another class of the nest can access a private member."
            name.endsWith("\$default") -> "Generated by Kotlin for calls which leave out arguments with default values. " +
                    "The `int` mask has a bit for each left out argument."
            name == "\$values" -> "Generated by javac: creates the array of the enum constants for `values()`."
            COMPONENT.matches(name) -> "Generated by Kotlin for a property of a data class, used by destructuring declarations like `val (a, b) = x`."
            owner == "Lkotlin/jvm/internal/Intrinsics;" -> "A helper of the Kotlin runtime, e.g. to check that a value which must not be `null` isn't."
            owner?.let { model.findClass(it) }?.isHelper == true -> "A method of a class generated by D8."
            else -> null
        }
        return listOfNotNull(note)
    }

    private fun describeField(reference: SmaliReference.Field, token: SmaliToken): Doc? {
        val member = reference.owner?.let { model.findClass(it) }?.members
                ?.firstOrNull { it.kind == SmaliModel.MemberKind.FIELD && it.name == reference.name }
        val definition = member?.let { fieldDeclaration(it.start) } ?: run {
            val type = SmaliTypes.parseDescriptors(reference.type).firstOrNull() ?: return null
            listOfNotNull(reference.owner?.let { SmaliTypes.qualifiedName(it) }, "${SmaliTypes.javaName(type)} ${reference.name}").joinToString("\n")
        }
        val paragraphs = listOfNotNull(fieldNote(reference)).toMutableList()
        if (member != null && !isSameLine(member.start, token.start)) paragraphs += "Declared in this file, line ${lineNumber(member.start)}."
        return Doc(reference.name, Code(definition), paragraphs)
    }

    /** The field at [offset] as Java, e.g. `private static final float RATIO = 1.5f` */
    private fun fieldDeclaration(offset: Int): String {
        val lineStart = text.lastIndexOf('\n', offset - 1) + 1
        val lines = text.substring(lineStart).lines()
        val declaration = lines.first().trim()
        val initialValue = declaration.substringAfter(" = ", "").let { if (it.isEmpty()) "" else " = $it" }
        val parts = declaration.substringBefore(" = ").removePrefix(".field ").split(' ')
        val (name, type) = parts.last().split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        // annotations of a field are indented and followed by .end field
        val annotations = lines.drop(1).takeWhile { it.startsWith(" ") || it.isEmpty() }
        val javaType = annotationStrings(annotations.map { it.trim() }, SIGNATURE)?.let { SmaliTypes.typeSignature(it) } ?: SmaliTypes.javaName(type)
        val owner = model.classAt(offset)?.descriptor?.let { SmaliTypes.qualifiedName(it) }
        return listOfNotNull(owner, "${javaModifiers(parts.dropLast(1))}$javaType $name$initialValue").joinToString("\n")
    }

    private fun fieldNote(field: SmaliReference.Field): String? = when {
        THIS_FIELD.matches(field.name) -> "Generated by javac: the instance of the outer class, which an inner class needs to access its members."
        field.name.startsWith("val\$") -> "Generated by javac: a copy of the local variable `${field.name.removePrefix("val\$")}` " +
                "which a local or anonymous class uses."
        CAPTURED.matches(field.name) -> "Generated by D8: a value which the lambda captures."
        field.name == "\$VALUES" -> "Generated by javac: the array of the enum constants, which `values()` copies."
        field.name == "\$assertionsDisabled" -> "Generated by javac for `assert` statements. Assertions are disabled on Android by default."
        field.name == "Companion" && field.type.endsWith("\$Companion;") -> "The companion object of a Kotlin class."
        field.name == "INSTANCE" && field.type == field.owner -> "The instance of a Kotlin `object`."
        else -> null
    }

    /** Java modifiers with a space after them. Modifiers without a Java keyword are shown as a comment. */
    private fun javaModifiers(modifiers: List<String>): String {
        val java = modifiers.mapNotNull {
            when (it) {
                "declared-synchronized" -> "synchronized"
                "constructor", "varargs", "synthetic", "bridge", "enum" -> null
                else -> it
            }
        }
        val generated = modifiers.filter { it in setOf("synthetic", "bridge", "enum") }
        val comment = if (generated.isEmpty()) emptyList() else listOf("/* ${generated.joinToString(" ")} */")
        return (java + comment).joinToString("") { "$it " }
    }

    // types

    private fun describeType(token: String, smaliToken: SmaliToken, offset: Int): Doc? {
        val line = text.substring(smaliToken.lineStart, smaliToken.lineEnd).trim()
        if (line.startsWith(".annotation ") || line.startsWith(".subannotation ")) {
            return describeAnnotation(line.substringBefore(' '), smaliToken)
        }
        val descriptors = SmaliTypes.parseDescriptors(token)
        var position = smaliToken.start
        val descriptor = descriptors.firstOrNull { position += it.length; offset < position } ?: return null
        val element = descriptor.trimStart('[')
        val paragraphs = mutableListOf<String>()

        if (element.startsWith("L")) {
            val nested = element.removeSuffix(";").substringAfterLast('/')
            if ('$' in nested) {
                val outer = nested.substringBeforeLast('$')
                val inner = nested.substringAfterLast('$')
                paragraphs += if (inner.firstOrNull()?.isLetter() == true) {
                    "`$inner` is a class nested in `${outer.replace('$', '.')}`, the compiler separates them with `$`."
                } else {
                    "An anonymous class of `${outer.replace('$', '.')}`, or a class the compiler generated for it, e.g. for a lambda."
                }
            }
            model.findClass(element)?.takeIf { !isSameLine(it.declaration, offset) }?.let { info ->
                paragraphs += if (info.isHelper) "Generated by D8, see line ${lineNumber(info.declaration)}." else "Declared in this file, line ${lineNumber(info.declaration)}."
            }
        }
        val encoding = when {
            element.startsWith("L") -> "`L…;` denotes a class, with `/` between the packages"
            else -> "`$element` denotes `${SmaliTypes.javaName(element)}`"
        }
        val array = if (descriptor.startsWith("[")) ", each `[` an array dimension" else ""
        val list = if (descriptors.size > 1) " The types of a list follow each other without a separator." else ""
        paragraphs += "Type descriptor: $encoding$array.$list"

        val title = if (descriptors.size > 1) descriptors.joinToString { SmaliTypes.javaName(it) } else SmaliTypes.javaName(descriptor)
        return Doc(title, Code(SmaliTypes.qualifiedName(descriptor)), paragraphs)
    }

    // registers, labels and numbers

    /**
     * What a register holds in Java terms, then where its value is set or used. The register being written on its line
     * receives a value, any other register holds one.
     */
    private fun describeRegister(register: String, token: SmaliToken): Doc {
        val method = SmaliMethod.at(model, token.start)
        val line = method?.lineAt(token.start)
        if (method == null || line == null) {
            return Doc(register, null, listOf("A register, the local storage of a method: `v` registers are numbered from the start, " +
                    "`p` registers hold the parameters."))
        }
        val pseudo = SmaliPseudoCode(method)
        val instruction = method.instruction(line)
        val variable = method.variable(register, line)?.takeIf { it.name != null }
        val paragraphs = mutableListOf<String>()
        val sections = mutableListOf<Pair<String, String>>()

        val isDestination = instruction != null && !instruction.usesRegisterList &&
                method.writtenRegisters(instruction).isNotEmpty() && registerIndex(token) == 0
        if (instruction != null && isDestination) {
            paragraphs += receives(register, variable, method, pseudo, instruction)
            val uses = method.uses(register, line)
            if (uses.isEmpty()) paragraphs += "The value isn't used afterwards." else sections += "Used in" to rows(uses, pseudo)
        } else {
            val origins = method.origins(register, line)
            paragraphs += holds(register, variable, method, pseudo, origins, line)
            val set = origins.mapNotNull { it.instruction }
            if (set.isNotEmpty()) {
                val call = if (origins.any { it.instruction == null }) "method start: ${parameterText(method.parameter(register))}\n" else ""
                sections += "Set in" to call + rows(set, pseudo)
            }
        }
        method.alias(register)?.let { sections += "Also called" to "`$it`" }
        val definition = variable?.takeIf { it.name != "this" }?.let { Code(it.declaration) }
        val footer = "Registers are the local storage of a method, like local variables without names. ${method.registerSummary()}"
        return Doc(register, definition, paragraphs, sections, footer = footer)
    }

    /** `v4` receives `name.hashCode()` here, an `int`. */
    private fun receives(register: String, variable: SmaliMethod.Variable?, method: SmaliMethod, pseudo: SmaliPseudoCode,
                         instruction: SmaliMethod.Instruction): String {
        val type = typeOf(instruction, method, pseudo)?.let { SmaliTypes.javaName(it) }
        val who = variable?.let { " (${variableText(it)})" } ?: ""
        val what = pseudo.value(instruction)?.let { "`$it`" } ?: if (instruction.name == "move-exception") "the caught exception" else "a new value"
        val written = method.writtenRegisters(instruction)
        val pair = if (written.size == 2) " It takes `${register[0]}${register.substring(1).toInt() + 1}` too, as a `long` or `double` needs two registers." else ""
        return "`$register`$who receives $what here${type?.let { ", ${article(it)} `$it`" } ?: ""}.$pair"
    }

    /** What [register] holds before [line]: a variable, a value, or one of several values. */
    private fun holds(register: String, variable: SmaliMethod.Variable?, method: SmaliMethod, pseudo: SmaliPseudoCode,
                      origins: List<SmaliMethod.Origin>, line: SmaliMethod.Line): String {
        val parameter = method.parameter(register)
        val sentence = when {
            variable?.name == "this" -> "`$register` holds `this`, the object `${method.name}` was called on."
            variable != null -> "`$register` holds ${variableText(variable)}, ${article(variable.javaType)} `${variable.javaType}`."
            origins.isNotEmpty() && origins.all { it.isSecondHalf } -> {
                val first = "${register[0]}${register.substring(1).toInt() - 1}"
                val name = method.variable(first, line)?.name?.let { "`$it`" }
                        ?: if (origins.all { it.instruction == null }) parameterText(parameter) else "the value in `$first`"
                val types = origins.mapNotNull { origin -> origin.instruction?.let { typeOf(it, method, pseudo) } ?: parameter?.type }.distinct()
                val type = types.singleOrNull()?.let { ", ${article(SmaliTypes.javaName(it))} `${SmaliTypes.javaName(it)}`" } ?: ""
                "`$register` holds the second half of $name$type. A `long` or `double` takes two registers."
            }
            else -> valuesText(register, values(method, pseudo, register, line, 0), method)
        }
        val isReused = parameter != null && !parameter.isSecondHalf && variable == null && origins.isNotEmpty() && origins.none { it.instruction == null }
        return if (isReused) "$sentence At the start of the method it held ${parameterText(parameter)}, then it was overwritten." else sentence
    }

    /** The type of the value which [instruction] writes, for a move the type of the value it copies. */
    private fun typeOf(instruction: SmaliMethod.Instruction, method: SmaliMethod, pseudo: SmaliPseudoCode): String? {
        pseudo.type(instruction)?.let { return it }
        val op = instruction.name
        if (!op.startsWith("move") || op.startsWith("move-result") || op == "move-exception") return null
        val source = instruction.registers.getOrNull(1) ?: return null
        return method.variable(source, instruction.line)?.type
                ?: values(method, pseudo, source, instruction.line, 1).mapNotNull { it.type }.distinct().singleOrNull()
    }

    /** A value of a register as markup, with its type descriptor if the instruction which sets it decides it. */
    private class Value(val text: String, val type: String?)

    /** The values [register] may have before [line], following moves to the values they copy. */
    private fun values(method: SmaliMethod, pseudo: SmaliPseudoCode, register: String, line: SmaliMethod.Line, depth: Int): List<Value> =
            method.origins(register, line).flatMap { origin ->
                val instruction = origin.instruction
                val op = instruction?.name ?: ""
                val isMove = op.startsWith("move") && !op.startsWith("move-result") && op != "move-exception"
                val source = instruction?.registers?.getOrNull(1)
                when {
                    origin.isSecondHalf -> emptyList()
                    instruction == null -> method.parameter(register)?.let { listOf(Value(parameterText(it), it.type)) } ?: emptyList()
                    isMove && source != null && depth < MAX_MOVES -> {
                        val named = method.variable(source, instruction.line)?.takeIf { it.name != null }
                        if (named != null) {
                            listOf(Value("`${named.name}`", named.type))
                        } else {
                            values(method, pseudo, source, instruction.line, depth + 1).ifEmpty { listOf(Value("`$source`", null)) }
                        }
                    }
                    op == "move-exception" -> listOf(Value("the exception caught in line ${lineNumber(instruction.line.start)}", pseudo.type(instruction)))
                    else -> listOf(Value("`${pseudo.value(instruction) ?: instruction.line.code}`", typeOf(instruction, method, pseudo)))
                }
            }.distinctBy { it.text }

    /** `v3` holds `0`, `1` or `-1`, depending on the path to this line. */
    private fun valuesText(register: String, values: List<Value>, method: SmaliMethod): String {
        if (values.isEmpty()) return "`$register` is a local register of `${method.name}`. No instruction sets it on a path to this line."
        val type = values.mapNotNull { it.type }.distinct().singleOrNull()
        val javaType = type?.let { SmaliTypes.javaName(it) }
        // 0 is also null and false
        val texts = values.map {
            when {
                type != null && SmaliTypes.isReference(type) && it.text == "`0`" -> "`null`"
                type == "Z" && it.text == "`0`" -> "`false`"
                type == "Z" && it.text == "`1`" -> "`true`"
                else -> it.text
            }
        }.distinct()
        if (texts.size == 1) return "`$register` holds ${texts[0]}${javaType?.let { ", ${article(it)} `$it`" } ?: ""}."
        val list = if (texts.size <= MAX_VALUES) texts.dropLast(1).joinToString() + " or " + texts.last() else "one of ${texts.size} values"
        return "`$register` holds ${javaType?.let { "${article(it)} `$it`: " } ?: ""}$list, depending on the path to this line."
    }

    private fun variableText(variable: SmaliMethod.Variable) = when {
        variable.name == "this" -> "`this`"
        variable.isParameter -> "the parameter `${variable.name}`"
        else -> "the local variable `${variable.name}`"
    }

    private fun parameterText(parameter: SmaliMethod.Parameter?) = when {
        parameter == null -> "a parameter"
        parameter.isThis -> "`this`"
        parameter.name != null -> "the parameter `${parameter.name}`"
        else -> "parameter ${parameter.index}"
    }

    private fun article(word: String) = if (word.firstOrNull()?.lowercaseChar()?.let { it in "aeiou" } == true) "an" else "a"

    /** `line 12: v0 = 31`, one per instruction */
    private fun rows(instructions: List<SmaliMethod.Instruction>, pseudo: SmaliPseudoCode): String {
        val more = if (instructions.size > MAX_ROWS) "\nand ${instructions.size - MAX_ROWS} more" else ""
        return instructions.take(MAX_ROWS).joinToString("\n", postfix = more) {
            "line ${lineNumber(it.line.start)}: `${pseudo.of(it) ?: it.line.code}`"
        }
    }

    /** The position of the register [token] among the registers of its line. */
    private fun registerIndex(token: SmaliToken): Int =
            SmaliLexer.tokens(text, token.lineStart, token.lineEnd).count { it.type == SmaliTokenType.REGISTER && it.start < token.start }

    private fun describeLabel(label: String, token: SmaliToken): Doc {
        val kind = LABELS.entries.firstOrNull { label.removePrefix(":").startsWith(it.key) }?.value ?: "A jump target."
        val method = SmaliMethod.at(model, token.start) ?: return Doc(label, null, listOf(kind))
        val paragraphs = mutableListOf(kind)
        val sections = mutableListOf<Pair<String, String>>()
        val definition = method.labelDefinition(label)
        val references = method.labelReferences(label)
        val instructions = method.lines.filter { it.isInstruction }.mapNotNull { method.instruction(it) }

        // a case of a switch
        for (switch in instructions.filter { it.name.endsWith("-switch") }) {
            val values = method.switchTable(switch.reference ?: continue)?.filter { it.second == label }?.map { it.first } ?: continue
            if (values.isNotEmpty()) {
                paragraphs += "${values.joinToString { "`case $it`" }} of `${switch.line.code}` in line ${lineNumber(switch.line.start)}."
            }
        }
        // the table of a switch or array data
        method.switchTable(label)?.let { sections += "Cases" to cases(method, it) }
        method.arrayData(label)?.let { sections += "Values" to it.joinToString() }
        // try blocks and handlers
        val tryBlocks = method.catches.filter { it.tryStart == label || it.tryEnd == label }
        if (tryBlocks.isNotEmpty()) {
            sections += "Handlers" to tryBlocks.distinctBy { it.type to it.handler }.joinToString("\n") {
                "${it.type?.let { type -> "`${SmaliTypes.javaName(type)}`" } ?: "any exception"} → ${labelAt(method, it.handler)}"
            }
        }
        val handled = method.catches.filter { it.handler == label }
        if (handled.isNotEmpty()) {
            val types = handled.map { it.type }.distinct().joinToString { type -> type?.let { "`${SmaliTypes.javaName(it)}`" } ?: "any exception" }
            paragraphs += "Handles $types thrown in the try blocks:"
            val blocks = handled.distinctBy { it.tryStart }
            val more = if (blocks.size > MAX_ROWS) "\nand ${blocks.size - MAX_ROWS} more" else ""
            sections += "Try blocks" to blocks.take(MAX_ROWS).joinToString("\n", postfix = more) {
                "${labelAt(method, it.tryStart)} to ${labelAt(method, it.tryEnd)}"
            }
        }
        // jumps
        val (users, jumps) = references.filter { it.isInstruction }.partition { it.code.substringBefore(' ').let { op -> op.endsWith("-switch") || op == "fill-array-data" } }
        users.forEach { paragraphs += "Used by `${it.code}` in line ${lineNumber(it.start)}." }
        if (jumps.isNotEmpty()) sections += "Jumps from" to jumps.joinToString("\n") { "`${it.code}`, line ${lineNumber(it.start)}" }
        if (definition != null && !isSameLine(definition.start, token.start)) sections += "Defined in" to "line ${lineNumber(definition.start)}"
        return Doc(label, null, paragraphs, sections)
    }

    private fun describeNumber(token: String, smaliToken: SmaliToken): Doc? {
        val line = text.substring(smaliToken.lineStart, smaliToken.lineEnd).trim()
        val value = SmaliMethod.parseNumber(token)
        if (value == null) {
            // e.g. the number of .registers or .line
            val directive = SmaliLexer.tokens(text, smaliToken.lineStart, smaliToken.lineEnd).firstOrNull { it.type == SmaliTokenType.DIRECTIVE }
            return directive?.let { describeDirective(it.text(text), it) }
        }
        val suffix = token.last().lowercaseChar()
        val type = mapOf('l' to "long", 's' to "short", 't' to "byte")[suffix]
        val paragraphs = mutableListOf<String>()
        val instruction = line.substringBefore(' ')
        when (instruction) {
            "const/high16" -> paragraphs += "As a `float`: `${Float.fromBits(value.toInt())}f`. The lower 16 bits are zero, which suits many float values."
            "const-wide/high16" -> paragraphs += "As a `double`: `${Double.fromBits(value)}`. The lower 48 bits are zero, which suits many double values."
            "const", "const-wide" -> if (value != 0L) {
                val floatingPoint = if (instruction == "const") "`float`: `${Float.fromBits(value.toInt())}f`" else "`double`: `${Double.fromBits(value)}`"
                paragraphs += "As a $floatingPoint, if the constant is one."
            }
        }
        if (value in 0x20..0x7e) paragraphs += "As a `char`: `'${value.toInt().toChar()}'`."
        resourceId(value)?.let { paragraphs += it }
        if (type != null) paragraphs += "The suffix `${token.last()}` marks a `$type` literal."
        return Doc(token, Code(value.toString() + if (suffix == 'l') "L" else ""), paragraphs)
    }

    /** Android resource IDs look like `0x7f0b0003`: package, type and entry. */
    private fun resourceId(value: Long): String? {
        val packageId = value ushr 24
        val typeId = (value ushr 16) and 0xff
        if (value > 0xffffffffL || (packageId != 0x7fL && packageId != 0x01L) || typeId == 0L || typeId > 0x30) return null
        val owner = if (packageId == 0x7fL) "the app, its `R` class" else "Android, `android.R`"
        return "Possibly an Android resource ID: package `0x${"%02x".format(packageId)}` ($owner has the names), " +
                "type `0x${"%02x".format(typeId)}`, entry ${value and 0xffff}."
    }

    // helpers

    /** `:try_start_0` (line 12) */
    private fun labelAt(method: SmaliMethod, label: String): String =
            method.labelDefinition(label)?.let { "`$label` (line ${lineNumber(it.start)})" } ?: "`$label`"

    /** The line number as shown by the editor. */
    private fun lineNumber(offset: Int): Int = StringUtil.offsetToLineNumber(text, offset) + 1

    private fun isSameLine(first: Int, second: Int) = lineNumber(first) == lineNumber(second)

    /** The lines of the first annotation of [type] in [code], without its first line. */
    private fun annotationLines(code: String, type: String): List<String>? {
        val lines = code.lines().map { it.trim() }
        val start = lines.indexOfFirst { it.startsWith(".annotation ") && it.endsWith(" $type") }
        if (start < 0) return null
        return lines.drop(start + 1).takeWhile { it != ".end annotation" }
    }

    /** The strings of the first annotation of [type] in [lines] joined, e.g. of a signature. */
    private fun annotationStrings(lines: List<String>, type: String): String? =
            annotationLines(lines.joinToString("\n"), type)?.flatMap { STRING.findAll(it).map { m -> SmaliMethod.unescape(m.groupValues[1]) } }
                    ?.joinToString("")?.takeIf { it.isNotEmpty() }

    companion object {
        private const val MAX_ROWS = 5
        private const val MAX_VALUES = 3
        private const val MAX_MOVES = 5
        private const val DALVIK_BYTECODE = "https://source.android.com/docs/core/runtime/dalvik-bytecode"
        private const val DEX_ANNOTATIONS = "https://source.android.com/docs/core/runtime/dex-format#system-annotation"
        private const val SIGNATURE = "Ldalvik/annotation/Signature;"
        private const val THROWS = "Ldalvik/annotation/Throws;"
        private const val LAMBDA_METHOD = "Lcom/android/tools/r8/annotations/LambdaMethod;"

        private val METHOD_REFERENCE = Regex("""(\[*L[^;]+;|\[+[^L])->([^(]+)(\(.*)""")
        private val REGISTER = Regex("""(?<![\w$])[vp]\d+(?![\w$])""")
        private val LOCAL_VARIABLE = Regex(""""((?:[^"\\]|\\.)*)":(\S+?)(?:, "((?:[^"\\]|\\.)*)")?\s*$""")
        private val STRING = Regex(""""((?:[^"\\]|\\.)*)"""")
        private val CLASS_DESCRIPTOR = Regex("""\[*L[^;\s]+;""")
        private val SOURCE = Regex("""(?m)^\.source "(.*)"$""")
        private val ELEMENT = Regex("""(\w+) = "(.*)"""")
        private val LAMBDA = Regex("""lambda\$(.+)\$\d+|(.+)\${'$'}lambda\$\d+""")
        private val NESTED_CLASS = Regex(""".*\$\p{L}[^$]*""")
        private val COMPONENT = Regex("""component\d+""")
        private val THIS_FIELD = Regex("""this\$\d+""")
        private val CAPTURED = Regex("""f\$\d+""")

        private val LABELS = linkedMapOf(
                "cond_" to "The target of a conditional jump (`if-*`).",
                "goto_" to "The target of a `goto`.",
                "try_start_" to "The start of a try block, see `.catch`.",
                "try_end_" to "The end of a try block, see `.catch`.",
                "catchall_" to "An exception handler for any exception, e.g. for a `finally` block or to release a lock.",
                "catch_" to "An exception handler.",
                "pswitch_data_" to "The jump table of a `packed-switch`.",
                "sswitch_data_" to "The jump table of a `sparse-switch`.",
                "pswitch_" to "A case of a `packed-switch`.",
                "sswitch_" to "A case of a `sparse-switch`.",
                "array_" to "The constants for a `fill-array-data`.",
        )
    }
}
