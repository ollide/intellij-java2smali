package org.ollide.java2smali

/** Writes Kotlin declarations and types from Kotlin's metadata, like the source declares them. */
object KotlinSyntax {

    /**
     * @param typeParameters the type parameters in scope, of the class and the function, as types refer to them by id
     */
    fun type(type: KotlinType, typeParameters: List<KotlinTypeParameter> = emptyList()): String {
        type.abbreviation?.let { return type(it.copy(nullable = it.nullable || type.nullable), typeParameters) }
        val arguments = type.arguments
        val className = type.className
        val functionArity = className?.let { FUNCTION.matchEntire(it) }?.groupValues?.get(1)?.toInt()
        val text = when {
            type.typeParameterName != null -> type.typeParameterName
            type.typeParameter != null -> typeParameters.lastOrNull { it.id == type.typeParameter }?.name ?: "T"
            functionArity != null && arguments.size == functionArity + 1 -> functionType(type, typeParameters)
            className != null || type.typeAlias != null -> simpleName(type.typeAlias ?: className!!) + arguments(arguments, typeParameters)
            else -> "Any?"
        }
        return when {
            type.nullable && functionArity != null && text.contains("->") -> "($text)?"
            type.nullable -> "$text?"
            type.flexibleUpperBound != null && type.flexibleUpperBound.nullable -> "$text!"
            else -> text
        }
    }

    /** `(Int) -> String`, `String.() -> Unit`, `suspend () -> Int` */
    private fun functionType(type: KotlinType, typeParameters: List<KotlinTypeParameter>): String {
        var types = type.arguments.map { argument(it, typeParameters) }
        // the metadata keeps `suspend () -> T` as `Function1<Continuation<T>, Any?>` with the suspend flag
        val continuation = type.arguments.getOrNull(type.arguments.size - 2)?.type
        if (type.isSuspend && continuation?.className == CONTINUATION && continuation.arguments.size == 1) {
            types = types.dropLast(2) + argument(continuation.arguments[0], typeParameters)
        }
        val isExtension = "kotlin/ExtensionFunctionType" in type.annotations && types.size >= 2
        val receiver = if (isExtension) parenthesized(type.arguments[0].type, types[0]) + "." else ""
        val parameters = types.dropLast(1).drop(if (isExtension) 1 else 0)
        return (if (type.isSuspend) "suspend " else "") + receiver + parameters.joinToString(", ", "(", ")") + " -> " + types.last()
    }

    private fun arguments(arguments: List<KotlinTypeArgument>, typeParameters: List<KotlinTypeParameter>) =
            if (arguments.isEmpty()) "" else arguments.joinToString(", ", "<", ">") { argument(it, typeParameters) }

    private fun argument(argument: KotlinTypeArgument, typeParameters: List<KotlinTypeParameter>): String {
        val type = argument.type ?: return "*"
        return when (argument.projection) {
            0 -> "in " + type(type, typeParameters)
            1 -> "out " + type(type, typeParameters)
            KotlinTypeArgument.STAR -> "*"
            else -> type(type, typeParameters)
        }
    }

    /** A function type needs parentheses as a receiver: `((Int) -> Unit).name` */
    private fun parenthesized(type: KotlinType?, text: String) =
            if (type != null && !type.nullable && text.contains("->")) "($text)" else text

    /** `kotlin/collections/Map.Entry` → `Map.Entry` */
    fun simpleName(classId: String): String = classId.substringAfterLast('/')

    /** @param isOverride shows `override` instead of `open`, an override is an operator if the overridden function is */
    fun function(function: KotlinFunction, classTypeParameters: List<KotlinTypeParameter> = emptyList(), isInterfaceMember: Boolean = false,
                 isOverride: Boolean = false): String {
        val scope = classTypeParameters + function.typeParameters
        val modifiers = listOfNotNull(
                visibility(function.visibility),
                if (isOverride) "override" else modality(function.modality, isInterfaceMember),
                "external".takeIf { function.isExternal },
                "tailrec".takeIf { function.isTailrec },
                "suspend".takeIf { function.isSuspend },
                "inline".takeIf { function.isInline },
                "infix".takeIf { function.isInfix },
                "operator".takeIf { function.isOperator && !isOverride },
        )
        val receiver = function.receiver?.let { parenthesized(it, type(it, scope)) + "." } ?: ""
        val returnType = type(function.returnType, scope).takeIf { it != "Unit" }?.let { ": $it" } ?: ""
        val typeParameters = typeParameters(function.typeParameters, scope).ifEmpty { null }
        return (modifiers + listOfNotNull("fun", typeParameters)).joinToString(" ") + " " + receiver + function.name +
                parameters(function.parameters, scope) + returnType
    }

    fun property(property: KotlinProperty, classTypeParameters: List<KotlinTypeParameter> = emptyList(), isInterfaceMember: Boolean = false,
                 isOverride: Boolean = false): String {
        val scope = classTypeParameters + property.typeParameters
        val modifiers = listOfNotNull(
                visibility(property.visibility),
                if (isOverride) "override" else modality(property.modality, isInterfaceMember),
                "const".takeIf { property.isConst },
                "lateinit".takeIf { property.isLateinit },
                if (property.isVar) "var" else "val",
                typeParameters(property.typeParameters, scope).ifEmpty { null },
        )
        val receiver = property.receiver?.let { parenthesized(it, type(it, scope)) + "." } ?: ""
        return modifiers.joinToString(" ") + " " + receiver + property.name + ": " +
                type(property.returnType, scope) + if (property.isDelegated) " by …" else ""
    }

    fun constructor(constructor: KotlinConstructor, classTypeParameters: List<KotlinTypeParameter> = emptyList()): String {
        val visibility = visibility(constructor.visibility)?.let { "$it " } ?: ""
        return visibility + "constructor" + parameters(constructor.parameters, classTypeParameters)
    }

    /**
     * The class with its primary constructor, whose parameters which are properties get `val` or `var`.
     * @param qualified shows the class with its package, e.g. `samples.HelloKotlin.Greeting`
     */
    fun classDeclaration(kotlinClass: KotlinClass, qualified: Boolean = false): String {
        val scope = kotlinClass.typeParameters
        val kind = when (kotlinClass.kind) {
            KotlinClass.INTERFACE -> if (kotlinClass.isFunInterface) "fun interface" else "interface"
            KotlinClass.ENUM_CLASS -> "enum class"
            KotlinClass.ENUM_ENTRY -> "enum entry"
            KotlinClass.ANNOTATION_CLASS -> "annotation class"
            KotlinClass.OBJECT -> "object"
            KotlinClass.COMPANION_OBJECT -> "companion object"
            else -> "class"
        }
        val modifiers = listOfNotNull(
                visibility(kotlinClass.visibility),
                modality(kotlinClass.modality, kotlinClass.isInterface || kotlinClass.isObject || kotlinClass.kind == KotlinClass.ENUM_CLASS),
                "inner".takeIf { kotlinClass.isInner },
                "data".takeIf { kotlinClass.isData },
                "value".takeIf { kotlinClass.isValue },
                kind,
        )
        val name = kotlinClass.name.substringAfterLast('/').substringAfterLast('.')
        val shownName = when {
            kotlinClass.kind == KotlinClass.COMPANION_OBJECT && name == "Companion" -> ""
            qualified -> " " + kotlinClass.name.replace('/', '.')
            else -> " $name"
        }
        val supertypes = kotlinClass.supertypes
                .filter { it.className != "kotlin/Any" && !(kotlinClass.kind == KotlinClass.ENUM_CLASS && it.className == "kotlin/Enum") }
                .map { type(it, scope) }
        return modifiers.joinToString(" ") + shownName + typeParameters(kotlinClass.typeParameters, scope) + primaryConstructor(kotlinClass) +
                if (supertypes.isEmpty()) "" else " : " + supertypes.joinToString()
    }

    /** `(val text: String, length: Int)`, empty for a class without parameters in its primary constructor. */
    private fun primaryConstructor(kotlinClass: KotlinClass): String {
        // objects can't have constructors, those of enums are private anyway
        if (kotlinClass.isObject || kotlinClass.kind == KotlinClass.ENUM_ENTRY) return ""
        val constructor = kotlinClass.constructors.firstOrNull { !it.isSecondary } ?: return ""
        val isEnum = kotlinClass.kind == KotlinClass.ENUM_CLASS
        if (constructor.parameters.isEmpty()) return if (constructor.visibility == KotlinFlags.PRIVATE && !isEnum) " private constructor()" else ""
        val parameters = constructor.parameters.joinToString(", ", "(", ")") { parameter ->
            val property = kotlinClass.properties.firstOrNull { it.name == parameter.name && it.receiver == null && !it.isDelegated }
            val declaration = property?.let { listOfNotNull(visibility(it.visibility), if (it.isVar) "var" else "val").joinToString(" ") + " " } ?: ""
            declaration + parameters(listOf(parameter), kotlinClass.typeParameters).removeSurrounding("(", ")")
        }
        val visibility = visibility(constructor.visibility)?.takeIf { !isEnum }?.let { " $it constructor" } ?: ""
        return visibility + parameters
    }

    private fun parameters(parameters: List<KotlinParameter>, scope: List<KotlinTypeParameter>) = parameters.joinToString(", ", "(", ")") {
        val modifiers = listOfNotNull("vararg".takeIf { _ -> it.varargElement != null }, "crossinline".takeIf { _ -> it.isCrossinline },
                "noinline".takeIf { _ -> it.isNoinline })
        val type = type(it.varargElement ?: it.type, scope)
        (modifiers + "${it.name}: $type").joinToString(" ") + if (it.declaresDefault) " = …" else ""
    }

    private fun typeParameters(typeParameters: List<KotlinTypeParameter>, scope: List<KotlinTypeParameter>): String {
        if (typeParameters.isEmpty()) return ""
        return typeParameters.joinToString(", ", "<", ">") { parameter ->
            val modifiers = listOfNotNull("reified".takeIf { parameter.reified }, "in".takeIf { parameter.variance == 0 },
                    "out".takeIf { parameter.variance == 1 })
            val bound = parameter.bounds.firstOrNull()?.let { type(it, scope) }?.takeIf { it != "Any?" }?.let { " : $it" } ?: ""
            (modifiers + parameter.name).joinToString(" ") + bound
        }
    }

    private fun visibility(visibility: Int) = when (visibility) {
        KotlinFlags.PRIVATE, KotlinFlags.PRIVATE_TO_THIS -> "private"
        KotlinFlags.PROTECTED -> "protected"
        KotlinFlags.INTERNAL -> "internal"
        else -> null
    }

    private fun modality(modality: Int, isInterfaceMember: Boolean) = when (modality) {
        KotlinFlags.OPEN -> "open".takeUnless { isInterfaceMember }
        KotlinFlags.ABSTRACT -> "abstract".takeUnless { isInterfaceMember }
        KotlinFlags.SEALED -> "sealed"
        else -> null
    }

    private val FUNCTION = Regex("""kotlin/Function(\d+)""")
    private const val CONTINUATION = "kotlin/coroutines/Continuation"
}
