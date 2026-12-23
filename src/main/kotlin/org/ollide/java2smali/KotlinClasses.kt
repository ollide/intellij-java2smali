package org.ollide.java2smali

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/**
 * Finds Kotlin's description of classes: of the classes in the smali code from their annotation, of other classes,
 * e.g. of the standard library, from the class files on the [classpath]. Classes without it are Java classes.
 */
class KotlinClasses(private val model: SmaliModel, private val classpath: List<Path>) {

    /** What is known about a class. */
    sealed class Info {
        /** A Kotlin class, file or part of one. [container] is null if its metadata can't be read. */
        class Kotlin(val metadata: KotlinMetadata) : Info() {
            val container get() = metadata.container
        }

        /** A class without Kotlin metadata, compiled from Java. */
        data object Java : Info()

        /** Not on the classpath, e.g. a class of the JDK or of Android, which are Java classes. */
        data object Unknown : Info()
    }

    private val cache = ConcurrentHashMap<String, Info>()

    /** The jars which contain each package, read once: looking for a class in every jar would open all of them each time. */
    private val jarPackages: Map<String, List<Path>> by lazy {
        val index = HashMap<String, MutableList<Path>>()
        for (jar in classpath.filter { Files.isRegularFile(it) }) {
            try {
                ZipFile(jar.toFile()).use { zip ->
                    zip.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.map { it.substringBeforeLast('/', "") }.toSet()
                            .forEach { index.getOrPut(it) { mutableListOf() }.add(jar) }
                }
            } catch (e: IOException) {
                // not a readable jar
            }
        }
        index
    }

    private val directories by lazy { classpath.filter { Files.isDirectory(it) } }

    /** @param internalName e.g. `kotlin/collections/CollectionsKt` */
    fun info(internalName: String): Info = cache.getOrPut(internalName) { load(internalName) }

    /** @param descriptor e.g. `Lkotlin/collections/CollectionsKt;` */
    fun infoOf(descriptor: String): Info =
            if (descriptor.startsWith("L") && descriptor.endsWith(";")) info(descriptor.substring(1, descriptor.length - 1)) else Info.Unknown

    fun container(descriptor: String): KotlinContainer? = (infoOf(descriptor) as? Info.Kotlin)?.container

    /** Whether Kotlin sees the class as a Java class, whose getters are properties. */
    fun isJava(descriptor: String) = infoOf(descriptor) !is Info.Kotlin

    /**
     * The containers with the top-level declarations a class has: the class itself, or the parts of a multi-file facade
     * like `CollectionsKt`, whose methods call the parts.
     */
    fun packageContainers(descriptor: String): List<KotlinPackage> {
        val metadata = (infoOf(descriptor) as? Info.Kotlin)?.metadata ?: return emptyList()
        if (metadata.kind == KotlinMetadata.FACADE) return facadeParts(descriptor).values.toList()
        return listOfNotNull(metadata.container as? KotlinPackage)
    }

    /**
     * For the facade of a multi-file class like `CollectionsKt`, its parts by internal name, e.g. `kotlin/collections/CollectionsKt___CollectionsKt`.
     * Empty for other classes.
     */
    fun facadeParts(descriptor: String): Map<String, KotlinPackage> {
        val metadata = (infoOf(descriptor) as? Info.Kotlin)?.metadata?.takeIf { it.kind == KotlinMetadata.FACADE } ?: return emptyMap()
        val packageName = descriptor.substring(1).substringBeforeLast('/', "")
        return metadata.parts.mapNotNull { part ->
            val name = if ('/' in part || packageName.isEmpty()) part else "$packageName/$part"
            ((info(name) as? Info.Kotlin)?.container as? KotlinPackage)?.let { name to it }
        }.toMap()
    }

    /** For a part of a multi-file class, the internal name of the facade, e.g. `samples/Texts`. */
    fun facadeOf(descriptor: String): String? =
            (infoOf(descriptor) as? Info.Kotlin)?.metadata?.takeIf { it.kind == KotlinMetadata.PART }?.extraString

    /** For a method of the facade of a multi-file class, the internal name of the part with its code. */
    fun partDeclaring(facade: String, name: String, descriptor: String): String? =
            facadeParts(facade).entries.firstOrNull { (_, part) -> member(part, part.functions, part.properties, null, name, descriptor) != null }?.key

    /** The Kotlin declaration a method of the bytecode belongs to, null for a method without one, e.g. an accessor. */
    fun method(owner: String, name: String, descriptor: String): KotlinMember? {
        for (container in containers(owner)) {
            when (container) {
                is KotlinClass -> {
                    if (name == "<init>") {
                        container.constructors.firstOrNull { it.descriptor == descriptor }?.let { return KotlinMember.Constructor(it, container, false) }
                        container.constructors.firstOrNull { it.descriptor != null && defaultsConstructor(it.descriptor, it.parameters.size) == descriptor }
                                ?.let { return KotlinMember.Constructor(it, container, true) }
                        continue
                    }
                    member(container, container.functions, container.properties, owner, name, descriptor)?.let { return it }
                }
                is KotlinPackage -> member(container, container.functions, container.properties, null, name, descriptor)?.let { return it }
                is KotlinLambda -> Unit
            }
        }
        return null
    }

    /** The property whose backing field this is. The fields of a companion's properties are in the class around it. */
    fun field(owner: String, name: String): KotlinMember.BackingField? {
        for (container in containers(owner)) {
            val properties = when (container) {
                is KotlinClass -> container.properties + companionOf(container)?.properties.orEmpty()
                is KotlinPackage -> container.properties
                is KotlinLambda -> emptyList()
            }
            properties.firstOrNull { it.field?.name == name }?.let { return KotlinMember.BackingField(it, container) }
        }
        return null
    }

    /** The companion object of [kotlinClass]. */
    fun companionOf(kotlinClass: KotlinClass): KotlinClass? {
        val name = kotlinClass.companion ?: return null
        return container("L${kotlinClass.name.replace('.', '$')}\$$name;") as? KotlinClass
    }

    /** The classes and parts of files which may contain the declarations of methods of [owner]. */
    private fun containers(owner: String): List<KotlinContainer> = when (val container = container(owner)) {
        is KotlinClass -> listOf(container)
        null -> packageContainers(owner)
        else -> listOf(container)
    }

    /** @param dispatchReceiver the class of a member, whose `$default` method gets the object as first parameter */
    private fun member(container: KotlinContainer, functions: List<KotlinFunction>, properties: List<KotlinProperty>, dispatchReceiver: String?,
                       name: String, descriptor: String): KotlinMember? {
        functions.firstOrNull { it.jvmName == name && it.descriptor == descriptor }?.let { return KotlinMember.Function(it, container, false) }
        properties.firstOrNull { it.getter?.name == name && it.getter.descriptor == descriptor }?.let { return KotlinMember.Getter(it, container) }
        properties.firstOrNull { it.setter?.name == name && it.setter.descriptor == descriptor }?.let { return KotlinMember.Setter(it, container) }
        if (name.endsWith(DEFAULTS)) {
            val base = name.removeSuffix(DEFAULTS)
            functions.firstOrNull { it.jvmName == base && it.descriptor != null && defaultsFunction(it.descriptor, it.parameters.size, dispatchReceiver) == descriptor }
                    ?.let { return KotlinMember.Function(it, container, true) }
        }
        return null
    }

    private companion object {
        const val DEFAULTS = "\$default"
        val JAVA_PACKAGES = listOf("java/", "javax/", "android/", "dalvik/", "sun/", "jdk/")

        /** The method for calls which leave out arguments: the parameters, a bit mask per 32 of them and a marker. */
        fun defaultsFunction(descriptor: String, parameterCount: Int, dispatchReceiver: String?): String {
            val parameters = descriptor.substringAfter('(').substringBefore(')')
            val masks = "I".repeat(maxOf(1, (parameterCount + 31) / 32))
            return "(${dispatchReceiver ?: ""}$parameters${masks}Ljava/lang/Object;)" + descriptor.substringAfter(')')
        }

        fun defaultsConstructor(descriptor: String, parameterCount: Int): String {
            val parameters = descriptor.substringAfter('(').substringBefore(')')
            val masks = "I".repeat(maxOf(1, (parameterCount + 31) / 32))
            return "($parameters${masks}Lkotlin/jvm/internal/DefaultConstructorMarker;)V"
        }
    }

    private fun load(internalName: String): Info {
        model.findClass("L$internalName;")?.let { smaliClass ->
            return metadataOf(smaliClass)?.let { Info.Kotlin(it) } ?: Info.Java
        }
        // classes of the JDK and Android are Java classes, also if they aren't on the classpath
        if (JAVA_PACKAGES.any { internalName.startsWith(it) }) return Info.Java
        val bytes = readClassFile(internalName) ?: return Info.Unknown
        return try {
            ClassFiles.kotlinMetadata(bytes)?.let { Info.Kotlin(it) } ?: Info.Java
        } catch (e: IOException) {
            Info.Unknown
        } catch (e: RuntimeException) {
            Info.Unknown
        }
    }

    private fun metadataOf(smaliClass: SmaliModel.ClassInfo): KotlinMetadata? {
        val range = model.metadata.firstOrNull { it.startOffset in smaliClass.start..smaliClass.end } ?: return null
        return SmaliAnnotations.kotlinMetadata(model.text.substring(range.startOffset, range.endOffset))
    }

    private fun readClassFile(internalName: String): ByteArray? {
        val entry = "$internalName.class"
        val roots = directories + jarPackages[internalName.substringBeforeLast('/', "")].orEmpty()
        return roots.firstNotNullOfOrNull { read(it, entry) }
    }

    private fun read(root: Path, entry: String): ByteArray? = try {
        when {
            Files.isDirectory(root) -> root.resolve(entry).takeIf { Files.isRegularFile(it) }?.let { Files.readAllBytes(it) }
            Files.isRegularFile(root) -> ZipFile(root.toFile()).use { zip -> zip.getEntry(entry)?.let { zip.getInputStream(it).readBytes() } }
            else -> null
        }
    } catch (e: IOException) {
        null
    }

}

/** A Kotlin declaration which a method or field of the bytecode belongs to, in its class or file [container]. */
sealed class KotlinMember {
    abstract val container: KotlinContainer

    /** @param isDefaults the method for calls which leave out arguments with default values, `name$default` */
    class Function(val function: KotlinFunction, override val container: KotlinContainer, val isDefaults: Boolean) : KotlinMember()
    class Getter(val property: KotlinProperty, override val container: KotlinContainer) : KotlinMember()
    class Setter(val property: KotlinProperty, override val container: KotlinContainer) : KotlinMember()
    class BackingField(val property: KotlinProperty, override val container: KotlinContainer) : KotlinMember()

    /** @param isDefaults the constructor for calls which leave out arguments with default values */
    class Constructor(val constructor: KotlinConstructor, override val container: KotlinClass, val isDefaults: Boolean) : KotlinMember()

    /** The type parameters of the class, which types of the member may refer to. */
    val classTypeParameters: List<KotlinTypeParameter> get() = (container as? KotlinClass)?.typeParameters.orEmpty()
}

/** Reads the `kotlin.Metadata` annotation and the constants of a class file, see the JVM specification, chapter 4. */
object ClassFiles {

    fun kotlinMetadata(bytes: ByteArray): KotlinMetadata? {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val (utf8, integers) = readConstantPool(input) ?: return null
        // access flags, this class, super class
        input.skipBytes(6)
        input.skipBytes(2 * input.readUnsignedShort())
        repeat(2) {
            // fields, then methods
            repeat(input.readUnsignedShort()) {
                input.skipBytes(6)
                repeat(input.readUnsignedShort()) {
                    input.skipBytes(2)
                    input.skipBytes(input.readInt())
                }
            }
        }
        repeat(input.readUnsignedShort()) {
            val name = utf8[input.readUnsignedShort()]
            val length = input.readInt()
            if (name != "RuntimeVisibleAnnotations") {
                input.skipBytes(length)
                return@repeat
            }
            repeat(input.readUnsignedShort()) {
                val annotation = readAnnotation(input, utf8, integers)
                if (annotation.first == "Lkotlin/Metadata;") return fromValues(annotation.second)
            }
        }
        return null
    }

    /** The values of the `int` constants of a class: its `static final int` fields with a constant value, e.g. those of an `R` class. */
    fun intConstants(bytes: ByteArray): Map<String, Int> {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val (utf8, integers) = readConstantPool(input) ?: return emptyMap()
        val constants = LinkedHashMap<String, Int>()
        // access flags, this class, super class
        input.skipBytes(6)
        input.skipBytes(2 * input.readUnsignedShort())
        repeat(input.readUnsignedShort()) {
            input.skipBytes(2)
            val name = utf8[input.readUnsignedShort()]
            val descriptor = utf8[input.readUnsignedShort()]
            repeat(input.readUnsignedShort()) {
                val attribute = utf8[input.readUnsignedShort()]
                val length = input.readInt()
                if (attribute == "ConstantValue" && descriptor == "I" && name != null) {
                    constants[name] = integers[input.readUnsignedShort()]
                } else {
                    input.skipBytes(length)
                }
            }
        }
        return constants
    }

    /** Reads the header and the constant pool: its strings and its integers by index. Null if it isn't a class file. */
    private fun readConstantPool(input: DataInputStream): Pair<Array<String?>, IntArray>? {
        if (input.readInt() != 0xCAFEBABE.toInt()) return null
        input.readUnsignedShort()
        input.readUnsignedShort()
        val count = input.readUnsignedShort()
        val utf8 = arrayOfNulls<String>(count)
        val integers = IntArray(count)
        var index = 1
        while (index < count) {
            when (val tag = input.readUnsignedByte()) {
                1 -> utf8[index] = input.readUTF()
                3 -> integers[index] = input.readInt()
                4 -> input.readInt()
                5, 6 -> {
                    input.readLong()
                    // takes two entries
                    index++
                }
                7, 8, 16, 19, 20 -> input.readUnsignedShort()
                9, 10, 11, 12, 17, 18 -> input.readInt()
                15 -> {
                    input.readUnsignedByte()
                    input.readUnsignedShort()
                }
                else -> throw IOException("unknown constant pool tag $tag")
            }
            index++
        }
        return utf8 to integers
    }

    private fun fromValues(values: Map<String, Any?>): KotlinMetadata? {
        val kind = values["k"] as? Int ?: return null
        @Suppress("UNCHECKED_CAST")
        fun strings(name: String) = (values[name] as? List<Any?>)?.filterIsInstance<String>() ?: emptyList()
        return KotlinMetadata(kind, strings("d1"), strings("d2"), values["xs"] as? String)
    }

    private fun readAnnotation(input: DataInputStream, utf8: Array<String?>, integers: IntArray): Pair<String?, Map<String, Any?>> {
        val type = utf8[input.readUnsignedShort()]
        val values = mutableMapOf<String, Any?>()
        repeat(input.readUnsignedShort()) {
            val name = utf8[input.readUnsignedShort()] ?: ""
            values[name] = readValue(input, utf8, integers)
        }
        return type to values
    }

    private fun readValue(input: DataInputStream, utf8: Array<String?>, integers: IntArray): Any? =
            when (val tag = input.readUnsignedByte().toChar()) {
                'I', 'B', 'C', 'S', 'Z' -> integers[input.readUnsignedShort()]
                's' -> utf8[input.readUnsignedShort()]
                'D', 'F', 'J', 'c' -> input.readUnsignedShort().let { null }
                'e' -> {
                    input.readUnsignedShort()
                    input.readUnsignedShort()
                    null
                }
                '@' -> readAnnotation(input, utf8, integers)
                '[' -> List(input.readUnsignedShort()) { readValue(input, utf8, integers) }
                else -> throw IOException("unknown element value tag $tag")
            }
}

/** Reads annotations of the smali code. */
object SmaliAnnotations {

    /** The values of the annotation `.annotation runtime Lkotlin/Metadata;` … `.end annotation`. */
    fun kotlinMetadata(annotation: String): KotlinMetadata? {
        val kind = KIND.find(annotation)?.let { SmaliMethod.parseNumber(it.groupValues[1]) }?.toInt() ?: return null
        val extra = EXTRA_STRING.find(annotation)?.let { SmaliMethod.unescape(it.groupValues[1]) }
        return KotlinMetadata(kind, strings(annotation, "d1"), strings(annotation, "d2"), extra)
    }

    /** The strings of an array value `name = { "a", "b" }`. */
    fun strings(annotation: String, name: String): List<String> {
        val start = Regex("""(?m)^\s*$name = \{""").find(annotation) ?: return emptyList()
        val end = Regex("""(?m)^\s*}""").find(annotation, start.range.last) ?: return emptyList()
        return STRING.findAll(annotation.substring(start.range.last + 1, end.range.first)).map { SmaliMethod.unescape(it.groupValues[1]) }.toList()
    }

    /** The string `value` of an annotation like `Ldalvik/annotation/SourceDebugExtension;`. */
    fun value(annotation: String): String? = VALUE.find(annotation)?.let { SmaliMethod.unescape(it.groupValues[1]) }

    private val KIND = Regex("""(?m)^\s*k = (\S+)""")
    private val EXTRA_STRING = Regex("""(?m)^\s*xs = "((?:[^"\\]|\\.)*)"""")
    private val VALUE = Regex("""(?m)^\s*value = "((?:[^"\\]|\\.)*)"""")
    private val STRING = Regex(""""((?:[^"\\]|\\.)*)"""")
}
