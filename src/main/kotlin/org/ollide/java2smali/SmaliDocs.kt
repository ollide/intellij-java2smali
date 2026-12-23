package org.ollide.java2smali

import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.openapi.util.text.StringUtil

/**
 * Creates the explanations of the smali code at an offset of [model]: what a line does in Java or Kotlin terms,
 * the declarations of the methods, fields and classes it refers to, and what the generated code is for.
 *
 * @param sourceLines the lines of the source file, to show the line of a `.line` directive
 * @param apiLevel the minimum API level the code was generated for
 * @param kotlin Kotlin's description of the classes, given for a Kotlin source: then all code is shown as Kotlin
 */
class SmaliDocs(
        private val model: SmaliModel,
        private val sourceName: String,
        private val sourceLines: List<String>,
        private val apiLevel: Int,
        private val kotlin: KotlinClasses? = null,
        private val resources: AndroidResources? = null,
) {

    private val isKotlin get() = kotlin != null

    /** Code shown highlighted, in Java or in the language of the source file, which is Kotlin for all code of a Kotlin source. */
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

    /** Code in the language of the docs: Java, or Kotlin like the source. */
    private fun code(text: String, isSource: Boolean = false) = Code(text, isSource || isKotlin)

    private fun typeName(descriptor: String) = if (isKotlin) SmaliTypes.kotlinName(descriptor) else SmaliTypes.javaName(descriptor)

    private fun qualified(descriptor: String) = if (isKotlin) SmaliTypes.kotlinQualifiedName(descriptor) else SmaliTypes.qualifiedName(descriptor)

    /** A text written for Java with Kotlin's terms, e.g. the description of an instruction. */
    private fun terms(text: String) = if (isKotlin) KotlinTerms.text(text) else text

    private fun pseudoCode(method: SmaliMethod) = SmaliPseudoCode(method, kotlin, resources)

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
            info != null && kotlin?.facadeOf(info.descriptor) != null -> {
                val multifileClass = qualified("L${kotlin.facadeOf(info.descriptor)};")
                "Contains the top-level functions and properties of $sourceName. The file belongs to the multi-file class `$multifileClass`, " +
                        "which several files share with `@file:JvmMultifileClass`: callers use `$multifileClass`, whose methods call this class."
            }
            info != null && kotlin?.facadeParts(info.descriptor)?.isNotEmpty() == true -> {
                val part = kotlin.facadeParts(info.descriptor).keys.firstOrNull { model.findClass("L$it;") != null }
                "The multi-file class `${qualified(info.descriptor)}`, which the files with `@file:JvmMultifileClass` and the same `@file:JvmName` share, " +
                        "so that callers see one class. Its methods only call the parts with the code" +
                        (part?.let { ", like `${qualified("L$it;")}` for $sourceName." } ?: ".")
            }
            name == facade || kotlin?.container(info?.descriptor ?: "") is KotlinPackage ->
                "Contains the top-level functions and properties of $sourceName." +
                        if (isKotlin) " The JVM has no functions outside of classes, so Kotlin compiles them into this class." else ""
            isKotlin -> kotlinClassNote(name, code, info) ?: "A class declared in $sourceName."
            NESTED_CLASS.matches(name) -> "The nested class `${name.substringAfterLast('$')}` of `${name.substringBeforeLast('$').replace('$', '.')}`."
            '$' in name -> "An anonymous class of `${name.substringBeforeLast('$').replace('$', '.')}`, or a class the compiler generated for it."
            else -> "A class declared in $sourceName."
        }
        return Doc(name, info?.let { code(classDeclaration(it)) }, listOf(description))
    }

    /** What a class of a Kotlin source is: a data class, an object, the state of a suspend function, … */
    private fun kotlinClassNote(name: String, code: String, info: SmaliModel.ClassInfo?): String? {
        val superclass = code.lineSequence().firstOrNull { it.startsWith(".super ") }?.substringAfter(' ')?.trim()
        val outer = name.substringBeforeLast('$').replace('$', '.')
        val function = name.split('$').getOrNull(1)
        val kotlinClass = info?.let { kotlin?.container(it.descriptor) } as? KotlinClass
        return when {
            superclass == CONTINUATION_IMPL -> "The state of the suspend function `$function` while it is suspended: `label` is the point where it " +
                    "continues, the other fields keep its variables. Kotlin generates such a class for each suspend function which calls other suspend functions."
            superclass == SUSPEND_LAMBDA -> "A suspend lambda in `$outer.$function`. Its code is in `invokeSuspend`, as a state machine like a suspend function."
            superclass == KOTLIN_LAMBDA -> "A lambda in `$outer`, compiled to a class."
            name.endsWith("\$WhenMappings") -> "Maps the constants of enums to the cases of `when` expressions in `$outer`: each `ordinal` to the number " +
                    "of its case. That way a `when` still works if the enum gets new constants."
            name.endsWith("\$DefaultImpls") -> "The code of the functions with a body of the interface `$outer`, for Java and for code compiled without " +
                    "default methods."
            kotlinClass == null -> null
            kotlinClass.isData -> "A data class: Kotlin generates `equals`, `hashCode`, `toString`, `copy` and `componentN` from the properties of its " +
                    "primary constructor."
            kotlinClass.kind == KotlinClass.COMPANION_OBJECT -> "The companion object of `$outer`. Its single instance is in the static field " +
                    "`${kotlinClass.name.substringAfterLast('.')}` of `$outer`, its members are called like `$outer.member`."
            kotlinClass.kind == KotlinClass.OBJECT -> "An `object`: a class with a single instance, which is in the static field `INSTANCE`."
            kotlinClass.kind == KotlinClass.ENUM_CLASS -> "An enum class. Each constant is an instance in a static field."
            kotlinClass.kind == KotlinClass.INTERFACE -> "An interface. Functions with a body become default methods, or methods of `DefaultImpls`."
            NESTED_CLASS.matches(name) -> "The nested class `${name.substringAfterLast('$')}` of `$outer`." +
                    if (kotlinClass.isInner) " It is `inner`: it has a reference to an instance of `$outer`." else ""
            else -> "A class declared in $sourceName."
        }
    }

    /** The class as Java, e.g. `public final class com.example.Foo extends Bar implements Runnable`, or as Kotlin. */
    private fun classDeclaration(info: SmaliModel.ClassInfo): String {
        if (isKotlin) return kotlinClassDeclaration(info)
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

        val superName = signature?.second ?: superclass?.let { typeName(it) }
        val interfaceNames = signature?.third ?: interfaces.map { typeName(it) }
        val implicitSuper = when (kind) {
            "enum" -> superName?.startsWith("Enum") == true
            "class" -> superName == "Object"
            else -> true
        }
        return buildString {
            append(javaModifiers(shown)).append(kind).append(' ').append(qualified(parts.last()))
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
        val notes = mutableListOf<String>()
        var definition: Code? = null
        val method = SmaliMethod.at(model, token.start)
        val instruction = method?.lineAt(token.start)?.let { method.instruction(it) }
        if (method != null && instruction != null) {
            definition = pseudoCode(method).of(instruction)?.let { code(it) }
            val reference = instruction.reference ?: ""
            when {
                name.startsWith("invoke-") -> METHOD_REFERENCE.matchEntire(reference)?.let {
                    val (owner, methodName, signature) = it.destructured
                    sections += "Calls" to if (isKotlin) kotlinCallee(owner, methodName, signature) else "`${methodSignature(owner, methodName, signature)}`"
                    if (isKotlin) kotlinCallNote(owner, methodName, signature, instruction, method)?.let { note -> notes += note }
                }
                name.endsWith("-switch") -> method.switchTable(reference)?.let { sections += "Cases" to cases(method, it) }
                name.startsWith("if-") || name.startsWith("goto") -> method.labelDefinition(reference)?.let {
                    sections += "Jumps to" to "`$reference`, line ${lineNumber(it.start)}"
                }
                name.startsWith("move-result") -> method.instructionBefore(instruction.line)?.let {
                    sections += "Result of" to "`${it.line.code}`, line ${lineNumber(it.line.start)}"
                }
                name.startsWith("sget") -> FIELD_REFERENCE.matchEntire(reference)?.let {
                    val (owner, fieldName, type) = it.destructured
                    AndroidResources.fieldNote(owner, fieldName, type)?.let { note -> notes += note }
                }
            }
            val pseudo = pseudoCode(method)
            val written = method.writtenRegisters(instruction).isNotEmpty()
            val variables = instruction.registers.withIndex().distinctBy { it.value }.mapNotNull { (index, register) ->
                val variable = method.variable(register, instruction.line)?.takeIf { it.name != null }
                // a register which is only written doesn't hold its constant
                val constant = if (index == 0 && written && !name.endsWith("/2addr")) null else pseudo.typedConstant(register, instruction)
                when {
                    variable?.name == "this" -> "`$register` = `this`"
                    variable != null -> "`$register` = `${variable.name}`, ${typeText(variableType(variable, method))}"
                    constant != null -> "`$register` = `${constant.first}`, set in line ${lineNumber(constant.second.line.start)}"
                    else -> null
                }
            }
            if (variables.isNotEmpty()) sections += "Variables" to variables.joinToString("\n")
        }
        val format = info.syntax.takeIf { it.isNotEmpty() }
                ?.let { "Format: `$it`. Each letter stands for 4 bits, e.g. `vAA` is one of the registers `v0` to `v255`." }
        return Doc(name, definition, listOf(terms(info.description)) + notes, sections, DALVIK_BYTECODE, format)
    }

    private fun cases(method: SmaliMethod, cases: List<Pair<Long, String>>): String = cases.joinToString("\n") { (value, label) ->
        val line = method.labelDefinition(label)?.let { ", line ${lineNumber(it.start)}" } ?: ""
        "`case $value` → `$label`$line"
    }

    // directives

    private fun describeDirective(directive: String, token: SmaliToken): Doc? {
        val generic = SmaliInstructions.DIRECTIVES[directive]?.let(::terms) ?: return null
        val code = text.substring(token.start, token.lineEnd)
        val method = SmaliMethod.at(model, token.start)
        val line = method?.lineAt(token.start)
        fun plain() = Doc(directive, null, listOf(generic))
        return when (directive) {
            ".class" -> model.classAt(token.start)?.let { Doc(directive, code(classDeclaration(it)), listOf(generic)) }
            ".super", ".implements" -> Doc(directive, code(qualified(code.substringAfter(' ').trim())), listOf(generic))
            ".field" -> {
                val member = model.memberAt(token.start)
                val owner = model.classAt(token.start)?.descriptor
                val note = if (isKotlin && member != null && owner != null) kotlinFieldNote(owner, member.name, member.descriptor) else null
                Doc(directive, code(fieldDeclaration(token.start)), listOfNotNull(note, generic))
            }
            ".method" -> method?.let {
                val notes = if (isKotlin) kotlinMethodNotes(it.owner, it.name, it.descriptor) else emptyList()
                Doc(directive, code(methodDeclaration(it)), notes + generic)
            }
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
            val what = if (parameter.isThis) "`this`" else "${parameter.name?.let { "`$it`" } ?: "parameter ${parameter.index}"} (`${parameterType(parameter, method)}`)"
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
        val declaration = if (isKotlin) "${identifier(name)}: ${parameterType(parameter, method)}" else "${parameter.javaType} $name"
        return Doc(".param", code(declaration), listOfNotNull(generic,
                "Parameter ${parameter.index} of `${method.name}` is passed in `$register`, which is also called `${method.alias(register)}`.",
                if (isKotlin) KotlinTerms.localNote(name) else null))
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
        return Doc(directive, code(declarationOf(variable, method)), listOfNotNull(concrete, if (isKotlin) KotlinTerms.localNote(name) else null, generic))
    }

    private fun describeLine(generic: String, code: String, offset: Int): Doc {
        val number = code.substringAfter(' ').trim().toIntOrNull() ?: return Doc(".line", null, listOf(generic))
        val source = model.classAt(offset)?.let { SOURCE.find(text.substring(it.declaration, it.end))?.groupValues?.get(1) }
        if (number > sourceLines.size && source == sourceName) inlinedLine(number, offset)?.let { return it }
        return when {
            number == 0 -> Doc(".line", null, listOf("Line 0: the following code doesn't belong to a line of the source, e.g. because D8 generated it."))
            source != sourceName -> Doc(".line", null, listOf(generic, "Line $number of ${source ?: "the source"}."))
            number > sourceLines.size -> Doc(".line", null, listOf(generic,
                    "Line $number is beyond the end of $sourceName: Kotlin numbers the lines of inlined functions like that. " +
                            "The `SourceDebugExtension` annotation maps them to their source."))
            else -> Doc(".line", code(sourceLines[number - 1].trim(), isSource = true), listOf(
                    "Debug info: the following instructions were compiled from line $number of $sourceName. " +
                            "With the caret here, the line is highlighted in the source."))
        }
    }

    /** A line of an inline function, which Kotlin numbers after the end of the file: its source and where it is called. */
    private fun inlinedLine(number: Int, offset: Int): Doc? {
        val smap = smap(offset) ?: return null
        val (file, line) = smap.source(number) ?: return null
        val callSite = smap.callSite(number)?.takeIf { it in 1..sourceLines.size }
        val method = SmaliMethod.at(model, offset)
        val function = method?.lineAt(offset)?.let { inlinedFunction(method, it) }
        val what = function?.let { "the inline function `$it`" } ?: "an inline function"
        val inSource = file.name == sourceName && line in 1..sourceLines.size
        val origin = (if (inSource) sourceName else "`${file.name}`") + (file.path?.takeIf { !inSource }?.let { " (`${it.replace('/', '.')}`)" } ?: "")
        val shown = callSite?.let { sourceLines[it - 1].trim() } ?: if (inSource) sourceLines[line - 1].trim() else null
        val paragraphs = listOfNotNull(
                "Debug info: the following instructions are the code of $what, which the compiler copied here from line $line of $origin.",
                callSite?.let { "It is called in line $it of $sourceName, shown above." },
                "Kotlin numbers the lines of inlined code after the end of the file, the `SourceDebugExtension` annotation of the class maps them to their source.",
        )
        return Doc(".line", shown?.let { code(it, isSource = true) }, paragraphs)
    }

    /** The mapping of inlined lines of the class at [offset]. */
    private fun smap(offset: Int): Smap? {
        val info = model.classAt(offset) ?: return null
        val code = text.substring(info.declaration, info.end)
        val start = code.indexOf(".annotation system $SOURCE_DEBUG_EXTENSION")
        if (start < 0) return null
        val end = code.indexOf(".end annotation", start).takeIf { it >= 0 } ?: return null
        return SmaliAnnotations.value(code.substring(start, end))?.let { Smap.parse(it) }
    }

    /**
     * The inline function whose code is at [line]: the innermost marker variable `$i$f$name` which is active there,
     * or which is declared before the next instruction.
     */
    private fun inlinedFunction(method: SmaliMethod, line: SmaliMethod.Line): String? {
        val active = mutableListOf<Pair<String, String>>()
        var isAfter = false
        for (current in method.lines) {
            if (current === line) isAfter = true
            if (isAfter && current.isInstruction) break
            val local = INLINE_MARKER.find(current.code)
            if (local != null) {
                val register = local.groupValues[1]
                active.removeAll { it.first == register }
                local.groupValues[2].takeIf { it.isNotEmpty() }?.let { active += register to it }
            } else {
                END_LOCAL.find(current.code)?.let { match -> active.removeAll { it.first == match.groupValues[1] } }
            }
        }
        return active.lastOrNull()?.second
    }

    private fun describeCatch(directive: String, generic: String, method: SmaliMethod, line: SmaliMethod.Line): Doc? {
        val catch = method.catches.firstOrNull { it.line === line } ?: return null
        val what = catch.type?.let { "A `${typeName(it)}` (or a subclass)" } ?: "Any exception"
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
        val generic = terms(SmaliInstructions.DIRECTIVES[directive]!!)
        val sections = if (type == SOURCE_DEBUG_EXTENSION && isKotlin) {
            smap(token.start)?.inlinedFiles?.filter { it.name != sourceName }?.takeIf { it.isNotEmpty() }?.let { files ->
                listOf("Inlined from" to files.joinToString("\n") { "`${it.name}`" + (it.path?.let { path -> " (`${path.replace('/', '.')}`)" } ?: "") })
            }
        } else null
        val value = annotationValue(type, token)
        var description = SmaliInstructions.ANNOTATIONS[type]?.let(::terms)
        if (type == KOTLIN_METADATA && isKotlin && value != null) {
            description = description?.replace("isn't human-readable.", "isn't human-readable. Above, decoded: the declarations of the Kotlin source.")
        }
        return Doc(directive, value, listOfNotNull(description, generic),
                sections.orEmpty(), url = if (type.startsWith("Ldalvik/annotation/")) DEX_ANNOTATIONS else null)
    }

    /** The value of a signature or throws annotation as Java, e.g. the generic type of a field. Kotlin's metadata decoded. */
    private fun annotationValue(type: String, token: SmaliToken): Code? {
        val lines = text.substring(token.lineStart).lineSequence().takeWhile { it.trim() != ".end annotation" }.toList()
        if (isKotlin) kotlinAnnotationValue(type, token, lines)?.let { return code(it) }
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
                code(java ?: signature)
            }
            THROWS -> lines.drop(1).flatMap { CLASS_DESCRIPTOR.findAll(it).map { m -> typeName(m.value) } }
                    .takeIf { it.isNotEmpty() }?.let { code("throws ${it.joinToString()}") }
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
        val paragraphs = (if (isKotlin) kotlinMethodNotes(reference.owner, reference.name, reference.signature) else methodNotes(reference.name, reference.owner))
                .toMutableList()
        if (declared != null && !isSameLine(declared.start, token.start)) paragraphs += "Declared in this file, line ${lineNumber(declared.start)}."
        return Doc(reference.name, code(definition), paragraphs)
    }

    /** The method as Java, with its parameter names, its generic types and the class above it. */
    private fun methodDeclaration(method: SmaliMethod): String {
        if (isKotlin) return kotlinMethodDeclaration(method)
        val owner = qualified(method.owner)
        if (method.name == "<clinit>") return "$owner\nstatic { … }"
        val signature = annotationStrings(method.lines.map { it.code }, SIGNATURE)?.let { SmaliTypes.methodSignature(it) }
        val parameters = method.parameters.filter { !it.isThis && !it.isSecondHalf }
        val types = signature?.parameters?.takeIf { it.size == parameters.size } ?: parameters.map { it.javaType }
        val shownTypes = if ("varargs" in method.modifiers && types.isNotEmpty()) types.dropLast(1) + (types.last().removeSuffix("[]") + "...") else types
        val parameterList = parameters.zip(shownTypes).joinToString { (parameter, type) -> listOfNotNull(type, parameter.name).joinToString(" ") }
        val exceptions = signature?.exceptions?.takeIf { it.isNotEmpty() }
                ?: method.lines.map { it.code }.dropWhile { it != ".annotation system $THROWS" }.drop(1).takeWhile { it != ".end annotation" }
                        .flatMap { CLASS_DESCRIPTOR.findAll(it).map { m -> typeName(m.value) } }
        val head = if (method.isConstructor) {
            constructorName(method.owner)
        } else {
            "${signature?.typeParameters?.let { if (it.isEmpty()) "" else "$it " } ?: ""}${signature?.returnType ?: typeName(method.descriptor.substringAfter(')'))} ${method.name}"
        }
        val throws = if (exceptions.isEmpty()) "" else " throws ${exceptions.joinToString()}"
        return "$owner\n${javaModifiers(method.modifiers)}$head($parameterList)$throws"
    }

    /** A method which isn't declared in the smali code, e.g. `java.lang.Long` and `long parseLong(String)` */
    private fun methodReference(owner: String, name: String, signature: String): String {
        if (isKotlin) return kotlinMethodReference(owner, name, signature)
        val parameters = SmaliTypes.parseDescriptors(signature.substringAfter('(').substringBefore(')')).joinToString { typeName(it) }
        val head = when (name) {
            "<init>" -> constructorName(owner)
            "<clinit>" -> return "${qualified(owner)}\nstatic { … }"
            else -> "${typeName(signature.substringAfter(')'))} $name"
        }
        return if (owner.isEmpty()) "$head($parameters)" else "${qualified(owner)}\n$head($parameters)"
    }

    /** On one line, e.g. `long java.lang.Long.parseLong(String)` */
    private fun methodSignature(owner: String, name: String, signature: String): String {
        val parameters = SmaliTypes.parseDescriptors(signature.substringAfter('(').substringBefore(')')).joinToString { typeName(it) }
        return when (name) {
            "<init>" -> "new ${qualified(owner)}($parameters)"
            else -> "${typeName(signature.substringAfter(')'))} ${qualified(owner)}.$name($parameters)"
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
            if (isKotlin) return@run kotlinFieldDeclaration(reference.owner ?: "", reference.name, type, emptyList(), null, null)
            listOfNotNull(reference.owner?.let { qualified(it) }, "${typeName(type)} ${reference.name}").joinToString("\n")
        }
        val paragraphs = listOfNotNull(if (isKotlin) kotlinFieldNote(reference.owner ?: "", reference.name, reference.type) else null, fieldNote(reference),
                reference.owner?.let { AndroidResources.fieldNote(it, reference.name, reference.type) }).toMutableList()
        if (member != null && !isSameLine(member.start, token.start)) paragraphs += "Declared in this file, line ${lineNumber(member.start)}."
        return Doc(reference.name, code(definition), paragraphs)
    }

    /** The field at [offset] as Java, e.g. `private static final float RATIO = 1.5f` */
    private fun fieldDeclaration(offset: Int): String {
        val lineStart = text.lastIndexOf('\n', offset - 1) + 1
        val lines = text.substring(lineStart).lines()
        val declaration = lines.first().trim()
        val literal = declaration.substringAfter(" = ", "").ifEmpty { null }?.let(::decimal)
        val initialValue = literal?.let { " = $it" } ?: ""
        val parts = declaration.substringBefore(" = ").removePrefix(".field ").split(' ')
        val (name, type) = parts.last().split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        // annotations of a field are indented and followed by .end field
        val annotations = lines.drop(1).takeWhile { it.startsWith(" ") || it.isEmpty() }
        val signature = annotationStrings(annotations.map { it.trim() }, SIGNATURE)
        if (isKotlin) return kotlinFieldDeclaration(model.classAt(offset)?.descriptor ?: "", name, type, parts.dropLast(1), literal, signature)
        val javaType = signature?.let { SmaliTypes.typeSignature(it) } ?: typeName(type)
        val owner = model.classAt(offset)?.descriptor?.let { qualified(it) }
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
            else -> "`$element` denotes `${typeName(element)}`"
        }
        val array = if (descriptor.startsWith("[")) ", each `[` an array dimension" else ""
        val list = if (descriptors.size > 1) " The types of a list follow each other without a separator." else ""
        paragraphs += "Type descriptor: $encoding$array.$list"

        val title = if (descriptors.size > 1) descriptors.joinToString { typeName(it) } else typeName(descriptor)
        val kotlinClass = if (descriptor == element) kotlin?.container(element) as? KotlinClass else null
        return Doc(title, code(kotlinClass?.let { KotlinSyntax.classDeclaration(it, qualified = true) } ?: qualified(descriptor)), paragraphs)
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
        val pseudo = pseudoCode(method)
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
        if (isKotlin) variable?.name?.let { KotlinTerms.localNote(it) }?.let { paragraphs += it }
        method.alias(register)?.let { sections += "Also called" to "`$it`" }
        val definition = variable?.takeIf { it.name != "this" }?.let { code(declarationOf(it, method)) }
        val footer = "Registers are the local storage of a method, like local variables without names. ${method.registerSummary()}"
        return Doc(register, definition, paragraphs, sections, footer = footer)
    }

    /** `v4` receives `name.hashCode()` here, an `int`. */
    private fun receives(register: String, variable: SmaliMethod.Variable?, method: SmaliMethod, pseudo: SmaliPseudoCode,
                         instruction: SmaliMethod.Instruction): String {
        val type = pseudo.kotlinType(instruction) ?: typeOf(instruction, method, pseudo)?.let { typeName(it) }
        val who = variable?.let { " (${variableText(it)})" } ?: ""
        val what = pseudo.value(instruction)?.let { "`$it`" }
                ?: when (instruction.name) {
                    "move-exception" -> "the caught exception"
                    "new-instance" -> "a new object, whose constructor is called next"
                    else -> "a new value"
                }
        val written = method.writtenRegisters(instruction)
        val pair = if (written.size == 2) " It takes `${register[0]}${register.substring(1).toInt() + 1}` too, as ${wide()} needs two registers." else ""
        return "`$register`$who receives $what here${type?.let { ", ${typeText(it)}" } ?: ""}.$pair"
    }

    /** What [register] holds before [line]: a variable, a value, or one of several values. */
    private fun holds(register: String, variable: SmaliMethod.Variable?, method: SmaliMethod, pseudo: SmaliPseudoCode,
                      origins: List<SmaliMethod.Origin>, line: SmaliMethod.Line): String {
        val parameter = method.parameter(register)
        val sentence = when {
            variable?.name == "this" -> "`$register` holds `this`, the object `${method.name}` was called on."
            variable != null -> "`$register` holds ${variableText(variable)}, ${typeText(variableType(variable, method))}."
            origins.isNotEmpty() && origins.all { it.isSecondHalf } -> {
                val first = "${register[0]}${register.substring(1).toInt() - 1}"
                val name = method.variable(first, line)?.name?.let { "`$it`" }
                        ?: if (origins.all { it.instruction == null }) parameterText(parameter) else "the value in `$first`"
                val types = origins.mapNotNull { origin -> origin.instruction?.let { typeOf(it, method, pseudo) } ?: parameter?.type }.distinct()
                val type = types.singleOrNull()?.let { ", ${typeText(typeName(it))}" } ?: ""
                "`$register` holds the second half of $name$type. ${wide().replaceFirstChar { it.uppercase() }} takes two registers."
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
        val javaType = type?.let { typeName(it) }
        // 0 is also null and false
        val texts = values.map {
            when {
                type != null && SmaliTypes.isReference(type) && it.text == "`0`" -> "`null`"
                type == "Z" && it.text == "`0`" -> "`false`"
                type == "Z" && it.text == "`1`" -> "`true`"
                else -> it.text
            }
        }.distinct()
        if (texts.size == 1) return "`$register` holds ${texts[0]}${javaType?.let { ", ${typeText(it)}" } ?: ""}."
        val list = if (texts.size <= MAX_VALUES) texts.dropLast(1).joinToString() + " or " + texts.last() else "one of ${texts.size} values"
        return "`$register` holds ${javaType?.let { "${typeText(it)}: " } ?: ""}$list, depending on the path to this line."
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

    /** `an `int``, in Kotlin `an `Int`` */
    private fun typeText(type: String) = "${article(type)} `$type`"

    /** `a `long` or `double``, in Kotlin with its types */
    private fun wide() = "a `${typeName("J")}` or `${typeName("D")}`"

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
                "${it.type?.let { type -> "`${typeName(type)}`" } ?: "any exception"} → ${labelAt(method, it.handler)}"
            }
        }
        val handled = method.catches.filter { it.handler == label }
        if (handled.isNotEmpty()) {
            val types = handled.map { it.type }.distinct().joinToString { type -> type?.let { "`${typeName(it)}`" } ?: "any exception" }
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
        val type = mapOf('l' to "J", 's' to "S", 't' to "B")[suffix]?.let(::typeName)
        val paragraphs = mutableListOf<String>()
        val instruction = line.substringBefore(' ')
        resources?.name(value)?.let { name ->
            return Doc(token, code(name), listOf("The Android resource ID `$name`, ${value}. The compiler copies the value of a `final` field " +
                    "into the code, such as the fields of `android.R`, or of an app's `R` class if its fields are `final`."))
        }
        when (instruction) {
            "const/high16" -> paragraphs += "As a `${typeName("F")}`: `${Float.fromBits(value.toInt())}f`. The lower 16 bits are zero, which suits many float values."
            "const-wide/high16" -> paragraphs += "As a `${typeName("D")}`: `${Double.fromBits(value)}`. The lower 48 bits are zero, which suits many double values."
            "const", "const-wide" -> if (value != 0L) {
                val floatingPoint = if (instruction == "const") "`${typeName("F")}`: `${Float.fromBits(value.toInt())}f`" else "`${typeName("D")}`: `${Double.fromBits(value)}`"
                paragraphs += "As a $floatingPoint, if the constant is one."
            }
        }
        if (value in 0x20..0x7e) paragraphs += "As a `${typeName("C")}`: `'${value.toInt().toChar()}'`."
        resourceId(value)?.let { paragraphs += it }
        if (type != null) paragraphs += "The suffix `${token.last()}` marks a `$type` literal."
        return Doc(token, code(value.toString() + if (suffix == 'l') "L" else ""), paragraphs)
    }

    /** Android resource IDs look like `0x7f0b0003`: package, type and entry. */
    private fun resourceId(value: Long): String? {
        if (!AndroidResources.isPossibleId(value)) return null
        val packageId = value ushr 24
        val typeId = (value ushr 16) and 0xff
        val owner = if (packageId == 0x7fL) "the app, its `R` class" else "Android, `android.R`"
        return "Possibly an Android resource ID: package `0x${"%02x".format(packageId)}` ($owner has the names), " +
                "type `0x${"%02x".format(typeId)}`, entry ${value and 0xffff}."
    }

    // Kotlin

    /** The Kotlin declaration of a method of this file, null for a method without one, e.g. a lambda's code or an accessor. */
    private fun kotlinMember(method: SmaliMethod): KotlinMember? = kotlin?.method(method.owner, method.name, method.descriptor)

    /** A member as the Kotlin source declares it. */
    private fun memberDeclaration(member: KotlinMember): String {
        val owner = member.container as? KotlinClass
        val isInterface = owner?.isInterface == true
        val scope = member.classTypeParameters
        return when (member) {
            is KotlinMember.Function -> member.function.let {
                KotlinSyntax.function(it, scope, isInterface, isOverride(owner, it.modality, it.name, it.parameters.size))
            }
            is KotlinMember.Getter -> property(member.property, owner, scope)
            is KotlinMember.Setter -> property(member.property, owner, scope)
            is KotlinMember.BackingField -> property(member.property, owner, scope)
            is KotlinMember.Constructor -> KotlinSyntax.constructor(member.constructor, scope)
        }
    }

    private fun property(property: KotlinProperty, owner: KotlinClass?, scope: List<KotlinTypeParameter>) =
            KotlinSyntax.property(property, scope, owner?.isInterface == true, isOverride(owner, property.modality, property.name, -1))

    /**
     * The metadata doesn't tell overrides apart from open members: an open member of a final class is an override,
     * like the functions of `Any`.
     */
    private fun isOverride(owner: KotlinClass?, modality: Int, name: String, parameterCount: Int): Boolean {
        if (owner == null || modality != KotlinFlags.OPEN) return false
        val ofAny = (name == "equals" && parameterCount == 1) || ((name == "hashCode" || name == "toString") && parameterCount == 0)
        return ofAny || (owner.modality == KotlinFlags.FINAL && !owner.isInterface)
    }

    /** The line above a declaration: the class, or the package of a top-level declaration. */
    private fun kotlinOwner(owner: String, member: KotlinMember?): String = when (val container = member?.container ?: kotlin?.container(owner)) {
        is KotlinClass -> container.name.replace('/', '.')
        is KotlinPackage -> "package " + owner.removePrefix("L").substringBeforeLast('/', "").replace('/', '.')
        else -> qualified(owner)
    }.trim()

    /** A name in backticks if it isn't a Kotlin identifier, like the names the compiler generates: `` `$this$filter` `` */
    private fun identifier(name: String) = if (IDENTIFIER.matches(name)) name else "`$name`"

    private fun kotlinClassDeclaration(info: SmaliModel.ClassInfo): String {
        when (val container = kotlin?.container(info.descriptor)) {
            is KotlinClass -> return KotlinSyntax.classDeclaration(container, qualified = true)
            is KotlinPackage -> return fileOutline(info.descriptor, listOf(container))
            else -> multifileOutline(info.descriptor)?.let { return it }
        }
        // a class without Kotlin's metadata, e.g. generated by D8, written as Kotlin
        val lines = text.substring(info.declaration, info.end).lines()
        val parts = lines.first().removePrefix(".class ").split(' ')
        val modifiers = parts.dropLast(1)
        val kind = when {
            "annotation" in modifiers -> "annotation class"
            "interface" in modifiers -> "interface"
            "enum" in modifiers -> "enum class"
            else -> "class"
        }
        val signature = annotationStrings(lines.takeWhile { !it.startsWith(".field") && !it.startsWith(".method") }, SIGNATURE)
                ?.let { SmaliTypes.classSignature(it, kotlin = true) }
        val superclass = signature?.second ?: lines.firstOrNull { it.startsWith(".super ") }?.substringAfter(' ')?.let { typeName(it) }
        val interfaces = signature?.third ?: lines.filter { it.startsWith(".implements ") }.map { typeName(it.substringAfter(' ')) }
        val supertypes = listOfNotNull(superclass?.takeIf { kind == "class" && it != "Any" }?.let { "$it()" }) +
                interfaces.filter { kind != "annotation class" || it != "Annotation" }
        val open = if (kind == "class" && "final" !in modifiers && "abstract" !in modifiers) "open " else ""
        return kotlinModifiers(modifiers.filter { it != "abstract" || kind == "class" }) + open + kind + " " + qualified(parts.last()) +
                (signature?.first ?: "") + if (supertypes.isEmpty()) "" else " : " + supertypes.joinToString()
    }

    /** The top-level declarations of Kotlin files, like the files declare them. */
    private fun fileOutline(descriptor: String, containers: List<KotlinPackage>, annotations: List<String> = emptyList()): String {
        val declarations = containers.flatMap { container ->
            container.functions.map { KotlinSyntax.function(it) } + container.properties.map { KotlinSyntax.property(it) }
        }
        val more = if (declarations.size > MAX_DECLARATIONS) listOf("// and ${declarations.size - MAX_DECLARATIONS} more") else emptyList()
        val packageName = descriptor.removePrefix("L").substringBeforeLast('/', "").replace('/', '.')
        return (annotations + listOfNotNull(packageName.ifEmpty { null }?.let { "package $it" }) + declarations.take(MAX_DECLARATIONS) + more)
                .joinToString("\n")
    }

    /** The declarations of all files of a multi-file class, with the annotations which make them one, null for other classes. */
    private fun multifileOutline(descriptor: String): String? {
        val parts = kotlin?.facadeParts(descriptor)?.ifEmpty { null } ?: return null
        val name = descriptor.removePrefix("L").removeSuffix(";").substringAfterLast('/')
        return fileOutline(descriptor, parts.values.toList(), listOf("@file:JvmMultifileClass", "@file:JvmName(\"$name\")"))
    }

    /** The members a class declares, as its declaration with the members below. */
    private fun classOutline(kotlinClass: KotlinClass): String {
        val scope = kotlinClass.typeParameters
        // the properties of the primary constructor are declared in the header
        val inHeader = kotlinClass.constructors.firstOrNull { !it.isSecondary }?.parameters?.map { it.name }.orEmpty()
        val companion = kotlinClass.companion?.let { if (it == "Companion") "companion object" else "companion object $it" }
        val members = listOfNotNull(companion) + kotlinClass.constructors.filter { it.isSecondary }.map { KotlinSyntax.constructor(it, scope) } +
                kotlinClass.properties.filter { it.name !in inHeader || it.receiver != null }.map { property(it, kotlinClass, scope) } +
                kotlinClass.functions.map { KotlinSyntax.function(it, scope, kotlinClass.isInterface, isOverride(kotlinClass, it.modality, it.name, it.parameters.size)) } +
                kotlinClass.enumEntries
        val more = if (members.size > MAX_DECLARATIONS) listOf("    // and ${members.size - MAX_DECLARATIONS} more") else emptyList()
        val body = members.take(MAX_DECLARATIONS).map { "    $it" } + more
        val header = KotlinSyntax.classDeclaration(kotlinClass, qualified = true)
        return if (body.isEmpty()) header else (listOf("$header {") + body + "}").joinToString("\n")
    }

    /** Modifiers of the JVM as Kotlin, with a space after them. Those without a Kotlin keyword are shown as a comment. */
    private fun kotlinModifiers(modifiers: List<String>): String {
        val kotlin = modifiers.mapNotNull {
            when (it) {
                "private", "protected", "abstract" -> it
                "native" -> "external"
                "declared-synchronized" -> "@Synchronized"
                "volatile" -> "@Volatile"
                "transient" -> "@Transient"
                else -> null
            }
        }
        val jvm = modifiers.filter { it in setOf("static", "synthetic", "bridge", "enum") }
        val comment = if (jvm.isEmpty()) emptyList() else listOf("/* ${jvm.joinToString(" ")} */")
        return (comment + kotlin).joinToString("") { "$it " }
    }

    /** A method of this file as Kotlin declares it, or for a method the compiler generated, what the JVM has, written as Kotlin. */
    private fun kotlinMethodDeclaration(method: SmaliMethod): String {
        val member = kotlinMember(method)
        val owner = kotlinOwner(method.owner, member)
        if (method.name == "<clinit>") return "$owner\n/* static */ init { … }"
        if (member != null) return "$owner\n${memberDeclaration(member)}"
        val parameters = method.parameters.filter { !it.isThis && !it.isSecondHalf }
        val isVarargs = "varargs" in method.modifiers
        val list = parameters.withIndex().joinToString { (index, parameter) ->
            val type = if (isVarargs && index == parameters.lastIndex) "vararg " to SmaliTypes.kotlinName(parameter.type.removePrefix("["))
            else "" to parameterType(parameter, method)
            "${type.first}${identifier(parameter.name ?: "p${parameter.index}")}: ${type.second}"
        }
        val returnType = SmaliTypes.kotlinName(method.descriptor.substringAfter(')')).takeIf { it != "Unit" }?.let { ": $it" } ?: ""
        val head = if (method.isConstructor) "constructor($list)" else "fun ${identifier(method.name)}($list)$returnType"
        return "$owner\n${kotlinModifiers(method.modifiers)}$head"
    }

    /** A method of another class: its Kotlin declaration, or for Java its parameter types, e.g. `fun parseLong(String): Long` */
    private fun kotlinMethodReference(owner: String, name: String, signature: String): String {
        val member = kotlin?.method(owner, name, signature)
        val ownerLine = if (owner.isEmpty()) null else kotlinOwner(owner, member)
        if (member != null) return listOfNotNull(ownerLine, memberDeclaration(member)).joinToString("\n")
        val parameters = SmaliTypes.parseDescriptors(signature.substringAfter('(').substringBefore(')')).joinToString { SmaliTypes.kotlinName(it) }
        val returnType = SmaliTypes.kotlinName(signature.substringAfter(')')).takeIf { it != "Unit" }?.let { ": $it" } ?: ""
        val head = when (name) {
            "<init>" -> "constructor($parameters)"
            "<clinit>" -> "/* static */ init { … }"
            else -> "fun ${identifier(name)}($parameters)$returnType"
        }
        return listOfNotNull(ownerLine, head).joinToString("\n")
    }

    /** What an `invoke` calls, as markup: the Kotlin declaration and where it is, or the Java method with Kotlin's types. */
    private fun kotlinCallee(owner: String, name: String, signature: String): String {
        val member = kotlin?.method(owner, name, signature)
        if (member != null) {
            val where = when (val container = member.container) {
                is KotlinClass -> "of `${container.name.replace('/', '.')}`"
                else -> "in `${owner.removePrefix("L").substringBeforeLast('/', "").replace('/', '.')}`, compiled into `${qualified(owner)}`"
            }
            return "`${memberDeclaration(member)}`, $where"
        }
        val parameters = SmaliTypes.parseDescriptors(signature.substringAfter('(').substringBefore(')')).joinToString { SmaliTypes.kotlinName(it) }
        val returnType = SmaliTypes.kotlinName(signature.substringAfter(')')).takeIf { it != "Unit" }?.let { ": $it" } ?: ""
        return if (name == "<init>") "`${qualified(owner)}($parameters)`" else "`${qualified(owner)}.$name($parameters)$returnType`"
    }

    /** What a call the Kotlin compiler generates is for, e.g. a null check or the version of a function for left out arguments. */
    private fun kotlinCallNote(owner: String, name: String, signature: String, instruction: SmaliMethod.Instruction, method: SmaliMethod): String? {
        if (owner == INTRINSICS) return INTRINSIC_NOTES[name] ?: "A helper of the Kotlin runtime for code the compiler generates."
        if (owner == BOXING) return "Puts the primitive value into an object, because a suspend function returns `Any?`."
        val member = kotlin?.method(owner, name, signature)
        if (member is KotlinMember.Function && member.isDefaults) {
            // the mask is the argument before the marker
            val mask = instruction.registers.getOrNull(instruction.registers.size - 2)
                    ?.let { pseudoCode(method).constant(it, instruction)?.first?.toLongOrNull() }
            val leftOut = member.function.parameters.filterIndexed { index, _ -> mask != null && index < 32 && (mask shr index) and 1L == 1L }
            val names = when (leftOut.size) {
                0 -> ""
                1 -> " Here it leaves out `${leftOut[0].name}`, which gets its default value."
                else -> " Here it leaves out ${leftOut.joinToString { "`${it.name}`" }}, which get their default values."
            }
            return "The call leaves out arguments, so it calls `${member.function.name}\$default`: a version which fills in the default values of the " +
                    "parameters whose bit is set in the `Int` mask.$names"
        }
        if (member is KotlinMember.Constructor && member.isDefaults) {
            return "The call leaves out arguments, so it calls the constructor which fills in the default values of the parameters whose bit is set in the `Int` mask."
        }
        if (member is KotlinMember.Function && member.function.isSuspend) {
            return "A call of a suspend function: the compiler passes the continuation as the last argument, so that `${member.function.name}` can resume " +
                    "this function with the result. It returns `COROUTINE_SUSPENDED` instead of a result when it suspends."
        }
        return null
    }

    /** What a method is in Kotlin terms: a property accessor, a suspend function, generated code, … */
    private fun kotlinMethodNotes(owner: String?, name: String, signature: String): List<String> {
        val member = owner?.let { kotlin?.method(it, name, signature) }
        val note = when {
            member is KotlinMember.Getter -> "Reads the property `${member.property.name}`. The JVM has no properties: Kotlin compiles reading " +
                    "`x.${member.property.name}` to a call of this method."
            member is KotlinMember.Setter -> "Writes the property `${member.property.name}`. The JVM has no properties: Kotlin compiles " +
                    "`x.${member.property.name} = value` to a call of this method."
            member is KotlinMember.Function && member.isDefaults -> "The version of `${member.function.name}` for calls which leave out arguments: " +
                    "each set bit of the `Int` mask marks a left out argument, which gets its default value. The last parameter is unused."
            member is KotlinMember.Constructor && member.isDefaults -> "The version of the constructor for calls which leave out arguments: each set bit " +
                    "of the `Int` mask marks a left out argument, which gets its default value. The last parameter is unused."
            member is KotlinMember.Function && member.function.memberKind == SYNTHESIZED -> "Generated by Kotlin for the data class."
            member is KotlinMember.Function && member.function.isSuspend -> "A suspend function: the compiler adds the parameter `\$completion`, " +
                    "the continuation which receives the result, and returns `Any?`: the result, or `COROUTINE_SUSPENDED` when it suspends."
            member != null && owner != null && kotlin?.facadeParts(owner)?.isNotEmpty() == true -> {
                val part = kotlin.partDeclaring(owner, name, signature)
                val file = if (part != null && model.findClass("L$part;") != null) "of $sourceName" else "of another file of the multi-file class"
                part?.let { "Only calls the method in `${qualified("L$it;")}`, the part with the code $file." }
            }
            member is KotlinMember.Function && member.container is KotlinPackage && owner != null && model.findClass(owner) == null ->
                "A top-level function. The JVM has no functions outside of classes, so Kotlin compiles it into the class `${qualified(owner)}`."
            member is KotlinMember.Function && member.function.isInline -> "An inline function: the compiler copies its body into each call, " +
                    "this method is only used by Java and by reflection."
            member != null -> null
            name == "invokeSuspend" -> "The code of the suspend function or lambda, as a state machine: `label` is the point where it continues " +
                    "after it was suspended, `\$result` is the result it waited for."
            name == "<clinit>" -> "The static initializer, called `<clinit>` in bytecode. It creates the instance of an `object` or companion object " +
                    "and initializes their properties and top-level properties, when the class is used for the first time."
            name == "throwOnFailure" -> "Throws the exception if the suspend function this one waited for failed."
            owner == INTRINSICS -> INTRINSIC_NOTES[name] ?: "A helper of the Kotlin runtime for code the compiler generates."
            else -> null
        }
        return listOfNotNull(note) + if (member == null && note == null) methodNotes(name, owner) else emptyList()
    }

    /** A field as the property it stores, or a field of the JVM written as Kotlin. */
    private fun kotlinFieldDeclaration(owner: String, name: String, type: String, modifiers: List<String>, value: String?, signature: String?): String {
        val field = kotlin?.field(owner, name)
        val ownerLine = if (owner.isEmpty()) null else kotlinOwner(owner, null)
        val initialValue = value?.let { " = $it" } ?: ""
        if (field != null) return listOfNotNull(ownerLine, memberDeclaration(field) + initialValue).joinToString("\n")
        val kotlinType = signature?.let { SmaliTypes.typeSignature(it, kotlin = true) } ?: SmaliTypes.kotlinName(type)
        val keyword = if ("final" in modifiers) "val" else "var"
        return listOfNotNull(ownerLine, "${kotlinModifiers(modifiers)}$keyword ${identifier(name)}: $kotlinType$initialValue").joinToString("\n")
    }

    /** What a field is in Kotlin terms, e.g. the storage of a property. */
    private fun kotlinFieldNote(owner: String, name: String, type: String): String? {
        kotlin?.field(owner, name)?.let { field ->
            val property = field.property
            return when {
                property.isConst -> "The constant `${property.name}`. Kotlin copies its value into the code which uses it."
                property.isLateinit -> "Stores the `lateinit` property `${property.name}`, which is `null` until it is set."
                property.isDelegated -> "Stores the delegate of the property `${property.name}`, which reads and writes its value."
                else -> "Stores the value of the property `${property.name}`, its backing field."
            }
        }
        val isContinuation = owner.isNotEmpty() && model.findClass(owner)?.let { info ->
            text.substring(info.declaration, info.end).lineSequence().any { it.trim() == ".super $CONTINUATION_IMPL" }
        } == true
        return when {
            isContinuation && name == "label" -> "The point where the suspend function continues when it resumes."
            isContinuation && name == "result" -> "The result of the suspend function it waited for, when it resumes."
            isContinuation && SPILLED.matches(name) -> "Keeps a local variable of the suspend function while it is suspended."
            name == "\$stable" -> "Generated by the Compose compiler: whether the class is stable, so that Compose can skip unchanged composables."
            else -> null
        }
    }

    /** The type of a parameter as the Kotlin source declares it, with its nullability, null if Kotlin's metadata doesn't declare it. */
    private fun kotlinParameterType(method: SmaliMethod, name: String?): String? {
        name ?: return null
        val member = kotlinMember(method) ?: return null
        val scope = member.classTypeParameters
        return when (member) {
            is KotlinMember.Function -> {
                val function = member.function
                val functionScope = scope + function.typeParameters
                if (name.startsWith("\$this\$") && function.receiver != null) KotlinSyntax.type(function.receiver, functionScope)
                else function.parameters.firstOrNull { it.name == name }?.let { KotlinSyntax.type(it.type, functionScope) }
            }
            is KotlinMember.Constructor -> member.constructor.parameters.firstOrNull { it.name == name }?.let { KotlinSyntax.type(it.type, scope) }
            is KotlinMember.Setter -> member.property.takeIf { !name.startsWith("\$this\$") }?.let { KotlinSyntax.type(it.returnType, scope) }
            else -> null
        }
    }

    private fun parameterType(parameter: SmaliMethod.Parameter, method: SmaliMethod): String =
            if (isKotlin) kotlinParameterType(method, parameter.name) ?: SmaliTypes.kotlinName(parameter.type) else parameter.javaType

    private fun variableType(variable: SmaliMethod.Variable, method: SmaliMethod): String {
        if (!isKotlin) return variable.javaType
        if (variable.isParameter) kotlinParameterType(method, variable.name)?.let { return it }
        return variable.signature?.let { SmaliTypes.typeSignature(it, kotlin = true) } ?: SmaliTypes.kotlinName(variable.type)
    }

    /** `String name`, in Kotlin `name: String` */
    private fun declarationOf(variable: SmaliMethod.Variable, method: SmaliMethod): String =
            if (isKotlin) "${identifier(variable.name ?: "_")}: ${variableType(variable, method)}" else variable.declaration

    /** The annotations whose value Kotlin shows differently: generic signatures, `@Throws` and its metadata, decoded. */
    private fun kotlinAnnotationValue(type: String, token: SmaliToken, lines: List<String>): String? = when (type) {
        KOTLIN_METADATA -> model.classAt(token.start)?.descriptor?.let { descriptor ->
            when (val container = kotlin?.container(descriptor)) {
                is KotlinClass -> classOutline(container)
                is KotlinPackage -> fileOutline(descriptor, listOf(container))
                is KotlinLambda -> "// a lambda\n" + KotlinSyntax.function(container.function)
                null -> multifileOutline(descriptor)
            }
        }
        SIGNATURE -> annotationStrings(lines, SIGNATURE)?.let { signature ->
            val member = model.memberAt(token.start)
            when (member?.kind) {
                null -> SmaliTypes.classSignature(signature, kotlin = true)?.let { (parameters, superclass, interfaces) ->
                    val name = model.classAt(token.start)?.descriptor?.let { typeName(it) } ?: ""
                    val supertypes = listOf(superclass).filter { it != "Any" } + interfaces
                    "class $name$parameters" + if (supertypes.isEmpty()) "" else " : ${supertypes.joinToString()}"
                }
                SmaliModel.MemberKind.METHOD -> SmaliTypes.methodSignature(signature, kotlin = true)?.let {
                    val typeParameters = it.typeParameters.ifEmpty { null }?.let { parameters -> "$parameters " } ?: ""
                    val returnType = it.returnType.takeIf { type -> type != "Unit" }?.let { type -> ": $type" } ?: ""
                    val head = if (member.name == "<init>") "constructor" else "fun $typeParameters${identifier(member.name)}"
                    "$head(${it.parameters.joinToString()})$returnType"
                }
                SmaliModel.MemberKind.FIELD -> SmaliTypes.typeSignature(signature, kotlin = true)?.let { "${identifier(member.name)}: $it" }
            }
        }
        THROWS -> lines.drop(1).flatMap { CLASS_DESCRIPTOR.findAll(it).map { m -> typeName(m.value) } }
                .takeIf { it.isNotEmpty() }?.let { types -> "@Throws(${types.joinToString { "$it::class" }})" }
        else -> null
    }

    /** A literal of smali in decimal, e.g. `0xa` → `10`, `-0x1L` → `-1L`. Other literals stay as they are. */
    private fun decimal(literal: String): String {
        val match = HEX.matchEntire(literal) ?: return literal
        val (sign, digits, suffix) = match.destructured
        val value = digits.toBigInteger(16).let { if (sign == "-") it.negate() else it }
        return value.toString() + if (suffix.equals("l", ignoreCase = true)) "L" else ""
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
        private const val SOURCE_DEBUG_EXTENSION = "Ldalvik/annotation/SourceDebugExtension;"
        private const val CONTINUATION_IMPL = "Lkotlin/coroutines/jvm/internal/ContinuationImpl;"
        private const val SUSPEND_LAMBDA = "Lkotlin/coroutines/jvm/internal/SuspendLambda;"
        private const val KOTLIN_LAMBDA = "Lkotlin/jvm/internal/Lambda;"
        private const val INTRINSICS = "Lkotlin/jvm/internal/Intrinsics;"
        private const val KOTLIN_METADATA = "Lkotlin/Metadata;"
        private const val BOXING = "Lkotlin/coroutines/jvm/internal/Boxing;"
        private const val MAX_DECLARATIONS = 12

        /** The kind of a function Kotlin generates, e.g. `equals` of a data class */
        private const val SYNTHESIZED = 3
        private val SPILLED = Regex("""[A-Z]\$\d+""")

        private val INTRINSIC_NOTES = mapOf(
                "checkNotNullParameter" to "Kotlin checks parameters of non-null types at the start of a function which Java code can call, " +
                        "because Java may pass `null`. It throws a `NullPointerException` which names the parameter.",
                "checkNotNull" to "The `!!` operator: throws a `NullPointerException` if the value is `null`.",
                "checkNotNullExpressionValue" to "A value from Java, which may be `null`, is used where Kotlin expects a non-null type: Kotlin checks it " +
                        "and throws a `NullPointerException` which names the expression.",
                "areEqual" to "The `==` operator: calls `equals`, and handles `null` on either side.",
                "stringPlus" to "`+` on a `String?`: `null` becomes `\"null\"`.",
                "compare" to "Compares two numbers, like `compareTo`.",
                "throwUninitializedPropertyAccessException" to "A `lateinit` property is read before a value was set.",
                "throwNpe" to "Throws a `NullPointerException`, e.g. for `!!`.",
                "throwJavaNpe" to "Throws a `NullPointerException`, e.g. for `!!`.",
        )
        private const val D = "$"
        /** `.local v3, "$i$f$filter":I`: the register and the inline function, which is empty for other variables */
        private val INLINE_MARKER = Regex("""^(?:\.local|\.restart local)\s+([vp]\d+)(?:,\s*"\${D}i\${D}f\$D([^"$D]+))?""")
        private val END_LOCAL = Regex("""^\.end local\s+([vp]\d+)""")
        private val IDENTIFIER = Regex("""[\p{L}_][\p{L}\p{N}_]*""")
        private val HEX = Regex("""(-?)0x([0-9a-fA-F]+)([lLsStT]?)""")

        private val METHOD_REFERENCE = Regex("""(\[*L[^;]+;|\[+[^L])->([^(]+)(\(.*)""")
        private val FIELD_REFERENCE = Regex("""(L[^;]+;)->([^:]+):(.+)""")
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
