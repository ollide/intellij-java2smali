package org.ollide.java2smali

/**
 * Kotlin's own description of the declarations of a class file, read from its `kotlin.Metadata` annotation: nullability,
 * default values, properties, extension receivers, `suspend` and the like, which the bytecode doesn't contain.
 *
 * The annotation holds a protobuf message in [data1] and its strings in [data2], see `metadata.proto` and
 * `jvm_metadata.proto` of the Kotlin compiler. Only what is needed to show declarations in Kotlin is read.
 *
 * @param kind 1 a class, 2 a file of top-level declarations, 3 a synthetic class like a lambda,
 *   4 the facade of a multi-file class, 5 a part of a multi-file class
 * @param extraString for a part of a multi-file class, the internal name of its facade
 */
class KotlinMetadata(val kind: Int, val data1: List<String>, val data2: List<String>, val extraString: String? = null) {

    /** The declarations, null if they can't be read, e.g. for a facade or if the format is unknown. */
    val container: KotlinContainer? by lazy {
        try {
            decode()
        } catch (e: RuntimeException) {
            // e.g. a future format; the bytecode is shown instead
            null
        }
    }

    /** For the facade of a multi-file class, the internal names of its parts, which contain the declarations. */
    val parts: List<String> get() = if (kind == FACADE) data1 else emptyList()

    private fun decode(): KotlinContainer? {
        if (kind !in setOf(CLASS, FILE, SYNTHETIC, PART) || data1.isEmpty()) return null
        val bytes = decodeBytes(data1)
        val input = ProtoReader(bytes, 0, bytes.size)
        val strings = NameResolver(input.readDelimited(), data2)
        val message = input.rest()
        return when (kind) {
            CLASS -> readClass(message, strings)
            FILE, PART -> readPackage(message, strings)
            else -> KotlinLambda(readFunction(message, strings, TypeTable.read(message, strings)))
        }
    }

    companion object {
        const val CLASS = 1
        const val FILE = 2
        const val SYNTHETIC = 3
        const val FACADE = 4
        const val PART = 5

        /** The strings of `d1` are bytes, as chars of one byte each after a marker, or 7 bits per char in old versions. */
        fun decodeBytes(data: List<String>): ByteArray {
            val first = data.firstOrNull()
            if (first != null && first.isNotEmpty() && first[0] == UTF8_MODE_MARKER) {
                val text = data.joinToString("").substring(1)
                return ByteArray(text.length) { text[it].code.toByte() }
            }
            val strings = if (first != null && first.isNotEmpty() && first[0] == '\uffff') listOf(first.substring(1)) + data.drop(1) else data
            val text = strings.joinToString("")
            val encoded = ByteArray(text.length) { ((text[it].code + 0x7f) and 0x7f).toByte() }
            return decode7to8(encoded)
        }

        private const val UTF8_MODE_MARKER = '\u0000'

        private fun decode7to8(data: ByteArray): ByteArray {
            val resultLength = 7 * data.size / 8
            val result = ByteArray(resultLength)
            var byteIndex = 0
            var bit = 0
            for (i in 0 until resultLength) {
                val firstPart = (data[byteIndex].toInt() and 0xff) ushr bit
                byteIndex++
                val secondPart = (data[byteIndex].toInt() and ((1 shl (bit + 1)) - 1)) shl (7 - bit)
                result[i] = (firstPart + secondPart).toByte()
                if (bit == 6) {
                    byteIndex++
                    bit = 0
                } else {
                    bit++
                }
            }
            return result
        }

        private fun readClass(message: ProtoReader, strings: NameResolver): KotlinClass {
            val table = TypeTable.read(message, strings)
            var flags = 6
            var name = ""
            var companion: String? = null
            val typeParameters = mutableListOf<KotlinTypeParameter>()
            val supertypes = mutableListOf<KotlinType>()
            val constructors = mutableListOf<KotlinConstructor>()
            val functions = mutableListOf<KotlinFunction>()
            val properties = mutableListOf<KotlinProperty>()
            val enumEntries = mutableListOf<String>()
            message.read { field, wire ->
                when (field) {
                    1 -> flags = message.readInt()
                    3 -> name = strings.className(message.readInt())
                    4 -> companion = strings.string(message.readInt())
                    5 -> typeParameters += readTypeParameter(message.readMessage(), strings, table)
                    6 -> supertypes += readType(message.readMessage(), strings, table)
                    2 -> message.readPacked(wire).mapTo(supertypes) { table.type(it) }
                    8 -> constructors += readConstructor(message.readMessage(), strings, table)
                    9 -> functions += readFunction(message.readMessage(), strings, table)
                    10 -> properties += readProperty(message.readMessage(), strings, table)
                    13 -> enumEntries += readEnumEntry(message.readMessage(), strings)
                    else -> return@read false
                }
                true
            }
            return KotlinClass(name, flags, typeParameters, supertypes, constructors, functions, properties, companion, enumEntries)
        }

        private fun readPackage(message: ProtoReader, strings: NameResolver): KotlinPackage {
            val table = TypeTable.read(message, strings)
            val functions = mutableListOf<KotlinFunction>()
            val properties = mutableListOf<KotlinProperty>()
            message.read { field, _ ->
                when (field) {
                    3 -> functions += readFunction(message.readMessage(), strings, table)
                    4 -> properties += readProperty(message.readMessage(), strings, table)
                    else -> return@read false
                }
                true
            }
            return KotlinPackage(functions, properties)
        }

        private fun readEnumEntry(message: ProtoReader, strings: NameResolver): String {
            var name = ""
            message.read { field, _ ->
                if (field != 1) return@read false
                name = strings.string(message.readInt())
                true
            }
            return name
        }

        private fun readConstructor(message: ProtoReader, strings: NameResolver, table: TypeTable): KotlinConstructor {
            var flags = 6
            val parameters = mutableListOf<KotlinParameter>()
            var signature: JvmSignature? = null
            message.read { field, _ ->
                when (field) {
                    1 -> flags = message.readInt()
                    2 -> parameters += readParameter(message.readMessage(), strings, table)
                    100 -> signature = readJvmSignature(message.readMessage(), strings)
                    else -> return@read false
                }
                true
            }
            val defaults = parameters.map { defaultDescriptor(it.type) }
            val descriptor = signature?.descriptor ?: defaults.takeIf { null !in it }?.joinToString("", "(", ")V")
            return KotlinConstructor(flags, parameters, descriptor)
        }

        private fun readFunction(message: ProtoReader, strings: NameResolver, outerTable: TypeTable): KotlinFunction {
            val table = TypeTable.read(message, strings).takeIf { it.isNotEmpty } ?: outerTable
            var flags: Int? = null
            var oldFlags = 6
            var name = ""
            var returnType: KotlinType? = null
            var receiver: KotlinType? = null
            val typeParameters = mutableListOf<KotlinTypeParameter>()
            val parameters = mutableListOf<KotlinParameter>()
            var signature: JvmSignature? = null
            message.read { field, _ ->
                when (field) {
                    9 -> flags = message.readInt()
                    1 -> oldFlags = message.readInt()
                    2 -> name = strings.string(message.readInt())
                    3 -> returnType = readType(message.readMessage(), strings, table)
                    7 -> returnType = table.type(message.readInt())
                    4 -> typeParameters += readTypeParameter(message.readMessage(), strings, table)
                    5 -> receiver = readType(message.readMessage(), strings, table)
                    8 -> receiver = table.type(message.readInt())
                    6 -> parameters += readParameter(message.readMessage(), strings, table)
                    100 -> signature = readJvmSignature(message.readMessage(), strings)
                    else -> return@read false
                }
                true
            }
            val type = returnType ?: KotlinType.UNKNOWN
            val jvmName = signature?.name ?: name
            val descriptor = signature?.descriptor ?: run {
                val types = listOfNotNull(receiver) + parameters.map { it.type }
                val parameterDescriptors = types.map { defaultDescriptor(it) ?: return@run null }
                defaultDescriptor(type)?.let { parameterDescriptors.joinToString("", "(", ")") + it }
            }
            return KotlinFunction(name, flags ?: convertOldFlags(oldFlags), typeParameters, receiver, parameters, type, jvmName, descriptor)
        }

        private fun readProperty(message: ProtoReader, strings: NameResolver, table: TypeTable): KotlinProperty {
            var flags: Int? = null
            var oldFlags = 2054
            var name = ""
            var returnType: KotlinType? = null
            var receiver: KotlinType? = null
            val typeParameters = mutableListOf<KotlinTypeParameter>()
            var field: JvmSignature? = null
            var getter: JvmSignature? = null
            var setter: JvmSignature? = null
            var hasFieldSignature = false
            message.read { number, _ ->
                when (number) {
                    11 -> flags = message.readInt()
                    1 -> oldFlags = message.readInt()
                    2 -> name = strings.string(message.readInt())
                    3 -> returnType = readType(message.readMessage(), strings, table)
                    9 -> returnType = table.type(message.readInt())
                    4 -> typeParameters += readTypeParameter(message.readMessage(), strings, table)
                    5 -> receiver = readType(message.readMessage(), strings, table)
                    10 -> receiver = table.type(message.readInt())
                    100 -> {
                        val signature = message.readMessage()
                        signature.read { part, _ ->
                            when (part) {
                                1 -> {
                                    field = readJvmSignature(signature.readMessage(), strings)
                                    hasFieldSignature = true
                                }
                                3 -> getter = readJvmSignature(signature.readMessage(), strings)
                                4 -> setter = readJvmSignature(signature.readMessage(), strings)
                                else -> return@read false
                            }
                            true
                        }
                    }
                    else -> return@read false
                }
                true
            }
            val type = returnType ?: KotlinType.UNKNOWN
            val backingField = if (hasFieldSignature) {
                JvmSignature(field?.name ?: name, field?.descriptor ?: defaultDescriptor(type))
            } else {
                null
            }
            return KotlinProperty(name, flags ?: convertOldFlags(oldFlags), typeParameters, receiver, type, backingField, getter, setter)
        }

        private fun readParameter(message: ProtoReader, strings: NameResolver, table: TypeTable): KotlinParameter {
            var flags = 0
            var name = ""
            var type: KotlinType? = null
            var varargElement: KotlinType? = null
            message.read { field, _ ->
                when (field) {
                    1 -> flags = message.readInt()
                    2 -> name = strings.string(message.readInt())
                    3 -> type = readType(message.readMessage(), strings, table)
                    5 -> type = table.type(message.readInt())
                    4 -> varargElement = readType(message.readMessage(), strings, table)
                    6 -> varargElement = table.type(message.readInt())
                    else -> return@read false
                }
                true
            }
            return KotlinParameter(name, flags, type ?: KotlinType.UNKNOWN, varargElement)
        }

        private fun readTypeParameter(message: ProtoReader, strings: NameResolver, table: TypeTable): KotlinTypeParameter {
            var id = 0
            var name = ""
            var reified = false
            var variance = 2
            val bounds = mutableListOf<KotlinType>()
            message.read { field, wire ->
                when (field) {
                    1 -> id = message.readInt()
                    2 -> name = strings.string(message.readInt())
                    3 -> reified = message.readInt() != 0
                    4 -> variance = message.readInt()
                    5 -> bounds += readType(message.readMessage(), strings, table)
                    6 -> message.readPacked(wire).mapTo(bounds) { table.type(it) }
                    else -> return@read false
                }
                true
            }
            return KotlinTypeParameter(id, name, reified, variance, bounds)
        }

        internal fun readType(message: ProtoReader, strings: NameResolver, table: TypeTable): KotlinType {
            var flags = 0
            var nullable = false
            var className: String? = null
            var typeParameter: Int? = null
            var typeParameterName: String? = null
            var typeAlias: String? = null
            var flexibleUpperBound: KotlinType? = null
            var abbreviation: KotlinType? = null
            val arguments = mutableListOf<KotlinTypeArgument>()
            val annotations = mutableListOf<String>()
            message.read { field, _ ->
                when (field) {
                    1 -> flags = message.readInt()
                    2 -> arguments += readTypeArgument(message.readMessage(), strings, table)
                    3 -> nullable = message.readInt() != 0
                    5 -> flexibleUpperBound = readType(message.readMessage(), strings, table)
                    8 -> flexibleUpperBound = table.type(message.readInt())
                    6 -> className = strings.className(message.readInt())
                    7 -> typeParameter = message.readInt()
                    9 -> typeParameterName = strings.string(message.readInt())
                    12 -> typeAlias = strings.className(message.readInt())
                    13 -> abbreviation = readType(message.readMessage(), strings, table)
                    14 -> abbreviation = table.type(message.readInt())
                    100 -> {
                        val annotation = message.readMessage()
                        annotation.read { part, _ ->
                            if (part != 1) return@read false
                            annotations += strings.className(annotation.readInt())
                            true
                        }
                    }
                    else -> return@read false
                }
                true
            }
            return KotlinType(className, typeParameter, typeParameterName, typeAlias, arguments, nullable, flags, flexibleUpperBound,
                    abbreviation, annotations)
        }

        private fun readTypeArgument(message: ProtoReader, strings: NameResolver, table: TypeTable): KotlinTypeArgument {
            var projection = KotlinTypeArgument.INVARIANT
            var type: KotlinType? = null
            message.read { field, _ ->
                when (field) {
                    1 -> projection = message.readInt()
                    2 -> type = readType(message.readMessage(), strings, table)
                    3 -> type = table.type(message.readInt())
                    else -> return@read false
                }
                true
            }
            return KotlinTypeArgument(projection, type)
        }

        private fun readJvmSignature(message: ProtoReader, strings: NameResolver): JvmSignature {
            var name: String? = null
            var descriptor: String? = null
            message.read { field, _ ->
                when (field) {
                    1 -> name = strings.string(message.readInt())
                    2 -> descriptor = strings.string(message.readInt())
                    else -> return@read false
                }
                true
            }
            return JvmSignature(name, descriptor)
        }

        /** The flags of versions before Kotlin 1.1 had a gap of two bits after the first six. */
        private fun convertOldFlags(old: Int): Int = (old and 0x3f) + ((old shr 8) shl 6)

        /**
         * The JVM descriptor the compiler leaves out of the metadata, as it can be derived: it maps the class of the type
         * and ignores nullability and type arguments. Null for a type parameter, then the compiler always writes the descriptor.
         */
        private fun defaultDescriptor(type: KotlinType): String? = type.className?.let { CLASS_DESCRIPTORS[it] ?: "L${it.replace('.', '$')};" }

        /** Like `ClassMapperLite` of the Kotlin compiler. */
        private val CLASS_DESCRIPTORS: Map<String, String> = buildMap {
            listOf("Boolean" to "Z", "Char" to "C", "Byte" to "B", "Short" to "S", "Int" to "I", "Float" to "F", "Long" to "J", "Double" to "D")
                    .forEach { (name, descriptor) ->
                        put("kotlin/$name", descriptor)
                        put("kotlin/${name}Array", "[$descriptor")
                    }
            put("kotlin/Unit", "V")
            fun add(kotlin: String, java: String) = put("kotlin/$kotlin", "L$java;")
            add("Any", "java/lang/Object")
            add("Nothing", "java/lang/Void")
            add("Annotation", "java/lang/annotation/Annotation")
            listOf("String", "CharSequence", "Throwable", "Cloneable", "Number", "Comparable", "Enum").forEach { add(it, "java/lang/$it") }
            listOf("Iterator", "Collection", "List", "Set", "Map", "ListIterator").forEach {
                add("collections/$it", "java/util/$it")
                add("collections/Mutable$it", "java/util/$it")
            }
            add("collections/Iterable", "java/lang/Iterable")
            add("collections/MutableIterable", "java/lang/Iterable")
            add("collections/Map.Entry", "java/util/Map\$Entry")
            add("collections/MutableMap.MutableEntry", "java/util/Map\$Entry")
            for (i in 0..22) {
                add("Function$i", "kotlin/jvm/functions/Function$i")
                add("reflect/KFunction$i", "kotlin/reflect/KFunction")
            }
            listOf("Char", "Byte", "Short", "Int", "Float", "Long", "Double", "String", "Enum").forEach {
                add("$it.Companion", "kotlin/jvm/internal/${it}CompanionObject")
            }
        }
    }
}

/** The protobuf wire format, see https://protobuf.dev/programming-guides/encoding/. */
internal class ProtoReader(private val bytes: ByteArray, private var position: Int, private val end: Int) {

    private val start = position

    /** Reads the fields of the message: [field] returns false for the ones it doesn't read, which are skipped. */
    inline fun read(field: (number: Int, wireType: Int) -> Boolean) {
        while (position < end) {
            val tag = readInt()
            val wireType = tag and 7
            if (!field(tag ushr 3, wireType)) skip(wireType)
        }
    }

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            check(position < end) { "truncated varint" }
            val byte = bytes[position++].toInt()
            result = result or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }
    }

    fun readInt(): Int = readVarint().toInt()

    fun readMessage(): ProtoReader {
        val length = readInt()
        check(length >= 0 && position + length <= end) { "truncated message" }
        return ProtoReader(bytes, position, position + length).also { position += length }
    }

    /** A message which is preceded by its length, followed by other data. */
    fun readDelimited(): ProtoReader = readMessage()

    /** The rest of the data as a message. */
    fun rest(): ProtoReader = ProtoReader(bytes, position, end).also { position = end }

    fun readString(): String {
        val length = readInt()
        check(length >= 0 && position + length <= end) { "truncated string" }
        return String(bytes, position, length, Charsets.UTF_8).also { position += length }
    }

    /** A repeated `int32` field, packed or not. */
    fun readPacked(wireType: Int): List<Int> {
        if (wireType != 2) return listOf(readInt())
        val packed = readMessage()
        return buildList { while (packed.position < packed.end) add(packed.readInt()) }
    }

    /** A copy which reads the message again from its start. */
    fun copy(): ProtoReader = ProtoReader(bytes, start, end)

    fun skip(wireType: Int) {
        when (wireType) {
            0 -> readVarint()
            1 -> position += 8
            2 -> {
                // not `position += readInt()`, which adds to the position before the length
                val length = readInt()
                position += length
            }
            5 -> position += 4
            else -> error("unsupported wire type $wireType")
        }
        check(position <= end) { "truncated field" }
    }
}

/**
 * The strings of the metadata: entries of `d2`, or predefined ones, possibly transformed. Like `JvmNameResolver`
 * of the Kotlin compiler, read from the message `StringTableTypes`.
 */
internal class NameResolver(types: ProtoReader, private val strings: List<String>) {

    private class Record(val string: String?, val predefined: Int?, val operation: Int, val substring: List<Int>, val replaceChar: List<Int>)

    private val records: List<Record>

    init {
        val records = mutableListOf<Record>()
        types.read { field, _ ->
            if (field != 1) return@read false
            val message = types.readMessage()
            var range = 1
            var string: String? = null
            var predefined: Int? = null
            var operation = 0
            val substring = mutableListOf<Int>()
            val replaceChar = mutableListOf<Int>()
            message.read { number, wire ->
                when (number) {
                    1 -> range = message.readInt()
                    2 -> predefined = message.readInt()
                    6 -> string = message.readString()
                    3 -> operation = message.readInt()
                    4 -> substring += message.readPacked(wire)
                    5 -> replaceChar += message.readPacked(wire)
                    else -> return@read false
                }
                true
            }
            val record = Record(string, predefined, operation, substring, replaceChar)
            repeat(range) { records += record }
            true
        }
        this.records = records
    }

    fun string(index: Int): String {
        val record = records.getOrNull(index)
        var string = when {
            record?.string != null -> record.string
            record?.predefined != null && record.predefined in PREDEFINED.indices -> PREDEFINED[record.predefined]
            else -> strings[index]
        }
        if (record == null) return string
        if (record.substring.size >= 2) {
            val (begin, end) = record.substring
            if (begin in 0..end && end <= string.length) string = string.substring(begin, end)
        }
        if (record.replaceChar.size >= 2) {
            val (from, to) = record.replaceChar
            string = string.replace(from.toChar(), to.toChar())
        }
        when (record.operation) {
            // internal name to class id: nested classes are separated by '.'
            1 -> string = string.replace('$', '.')
            // descriptor to class id
            2 -> {
                if (string.length >= 2) string = string.substring(1, string.length - 1)
                string = string.replace('$', '.')
            }
        }
        return string
    }

    /** A class id like `kotlin/collections/Map.Entry`: the package separated by '/', nested classes by '.'. */
    fun className(index: Int): String = string(index)

    private companion object {
        val PREDEFINED = listOf(
                "kotlin/Any", "kotlin/Nothing", "kotlin/Unit", "kotlin/Throwable", "kotlin/Number",
                "kotlin/Byte", "kotlin/Double", "kotlin/Float", "kotlin/Int", "kotlin/Long", "kotlin/Short", "kotlin/Boolean", "kotlin/Char",
                "kotlin/CharSequence", "kotlin/String", "kotlin/Comparable", "kotlin/Enum",
                "kotlin/Array", "kotlin/ByteArray", "kotlin/DoubleArray", "kotlin/FloatArray", "kotlin/IntArray", "kotlin/LongArray",
                "kotlin/ShortArray", "kotlin/BooleanArray", "kotlin/CharArray",
                "kotlin/Cloneable", "kotlin/Annotation",
                "kotlin/collections/Iterable", "kotlin/collections/MutableIterable", "kotlin/collections/Collection",
                "kotlin/collections/MutableCollection", "kotlin/collections/List", "kotlin/collections/MutableList", "kotlin/collections/Set",
                "kotlin/collections/MutableSet", "kotlin/collections/Map", "kotlin/collections/MutableMap", "kotlin/collections/Map.Entry",
                "kotlin/collections/MutableMap.MutableEntry", "kotlin/collections/Iterator", "kotlin/collections/MutableIterator",
                "kotlin/collections/ListIterator", "kotlin/collections/MutableListIterator",
        )
    }
}

/** Types referenced by their index, only used by some compilers. Types from [firstNullable] on are nullable. */
internal class TypeTable private constructor(private val types: List<KotlinType>, private val firstNullable: Int) {

    val isNotEmpty get() = types.isNotEmpty()

    fun type(index: Int): KotlinType {
        val type = types.getOrNull(index) ?: return KotlinType.UNKNOWN
        return if (firstNullable in 0..index) type.copy(nullable = true) else type
    }

    companion object {
        private val EMPTY = TypeTable(emptyList(), -1)

        /** The table in field 30 of a class, package or function. */
        fun read(message: ProtoReader, strings: NameResolver): TypeTable {
            var table = EMPTY
            val copy = message.copy()
            copy.read { field, _ ->
                if (field != 30) return@read false
                val tableMessage = copy.readMessage()
                val raw = mutableListOf<ProtoReader>()
                var firstNullable = -1
                tableMessage.read { number, _ ->
                    when (number) {
                        1 -> raw += tableMessage.readMessage()
                        2 -> firstNullable = tableMessage.readInt()
                        else -> return@read false
                    }
                    true
                }
                // types may refer to earlier types of the table
                val types = mutableListOf<KotlinType>()
                val partial = TypeTable(types, firstNullable)
                raw.forEach { types += KotlinMetadata.readType(it, strings, partial) }
                table = TypeTable(types, firstNullable)
                true
            }
            return table
        }
    }
}

/** A name and descriptor of the JVM, either may be left out if it can be derived. */
class JvmSignature(val name: String?, val descriptor: String?)

sealed class KotlinContainer

/** @param name a class id like `samples/Outer.Inner` */
class KotlinClass(
        val name: String,
        val flags: Int,
        val typeParameters: List<KotlinTypeParameter>,
        val supertypes: List<KotlinType>,
        val constructors: List<KotlinConstructor>,
        val functions: List<KotlinFunction>,
        val properties: List<KotlinProperty>,
        val companion: String?,
        val enumEntries: List<String>,
) : KotlinContainer() {
    val visibility get() = KotlinFlags.visibility(flags)
    val modality get() = KotlinFlags.modality(flags)
    val kind get() = (flags shr 6) and 7
    val isInner get() = flags and (1 shl 9) != 0
    val isData get() = flags and (1 shl 10) != 0
    val isValue get() = flags and (1 shl 13) != 0
    val isFunInterface get() = flags and (1 shl 14) != 0
    val isObject get() = kind == OBJECT || kind == COMPANION_OBJECT
    val isInterface get() = kind == INTERFACE || kind == ANNOTATION_CLASS

    companion object {
        const val CLASS = 0
        const val INTERFACE = 1
        const val ENUM_CLASS = 2
        const val ENUM_ENTRY = 3
        const val ANNOTATION_CLASS = 4
        const val OBJECT = 5
        const val COMPANION_OBJECT = 6
    }
}

/** The top-level functions and properties of a file. */
class KotlinPackage(val functions: List<KotlinFunction>, val properties: List<KotlinProperty>) : KotlinContainer()

/** A lambda or another function compiled to a class of its own. */
class KotlinLambda(val function: KotlinFunction) : KotlinContainer()

class KotlinConstructor(val flags: Int, val parameters: List<KotlinParameter>, val descriptor: String?) {
    val visibility get() = KotlinFlags.visibility(flags)
    val isSecondary get() = flags and (1 shl 4) != 0
}

/** @param jvmName the name in the bytecode, which differs e.g. for `@JvmName` or functions with value class parameters */
class KotlinFunction(
        val name: String,
        val flags: Int,
        val typeParameters: List<KotlinTypeParameter>,
        val receiver: KotlinType?,
        val parameters: List<KotlinParameter>,
        val returnType: KotlinType,
        val jvmName: String,
        val descriptor: String?,
) {
    val visibility get() = KotlinFlags.visibility(flags)
    val modality get() = KotlinFlags.modality(flags)
    val memberKind get() = (flags shr 6) and 3
    val isOperator get() = flags and (1 shl 8) != 0
    val isInfix get() = flags and (1 shl 9) != 0
    val isInline get() = flags and (1 shl 10) != 0
    val isTailrec get() = flags and (1 shl 11) != 0
    val isExternal get() = flags and (1 shl 12) != 0
    val isSuspend get() = flags and (1 shl 13) != 0
}

/**
 * @param field the backing field, null if there is none
 * @param getter the getter, null if there is none or it is the default one of a private property, which is accessed directly
 */
class KotlinProperty(
        val name: String,
        val flags: Int,
        val typeParameters: List<KotlinTypeParameter>,
        val receiver: KotlinType?,
        val returnType: KotlinType,
        val field: JvmSignature?,
        val getter: JvmSignature?,
        val setter: JvmSignature?,
) {
    val visibility get() = KotlinFlags.visibility(flags)
    val modality get() = KotlinFlags.modality(flags)
    val isVar get() = flags and (1 shl 8) != 0
    val isConst get() = flags and (1 shl 11) != 0
    val isLateinit get() = flags and (1 shl 12) != 0
    val isDelegated get() = flags and (1 shl 15) != 0
}

class KotlinParameter(val name: String, val flags: Int, val type: KotlinType, val varargElement: KotlinType?) {
    val declaresDefault get() = flags and (1 shl 1) != 0
    val isCrossinline get() = flags and (1 shl 2) != 0
    val isNoinline get() = flags and (1 shl 3) != 0
}

/** @param variance 0 `in`, 1 `out`, 2 none */
class KotlinTypeParameter(val id: Int, val name: String, val reified: Boolean, val variance: Int, val bounds: List<KotlinType>)

/**
 * A type: a class [className], a [typeParameter] by its id or a [typeParameterName], or a [typeAlias].
 * @param flexibleUpperBound for a platform type of Java, whose nullability is unknown
 * @param abbreviation the type alias the source uses for this type
 * @param annotations class ids, e.g. `kotlin/ExtensionFunctionType`
 */
data class KotlinType(
        val className: String?,
        val typeParameter: Int?,
        val typeParameterName: String?,
        val typeAlias: String?,
        val arguments: List<KotlinTypeArgument>,
        val nullable: Boolean,
        val flags: Int,
        val flexibleUpperBound: KotlinType?,
        val abbreviation: KotlinType?,
        val annotations: List<String>,
) {
    val isSuspend get() = flags and 1 != 0

    companion object {
        val UNKNOWN = KotlinType(null, null, null, null, emptyList(), false, 0, null, null, emptyList())
    }
}

/** @param projection 0 `in`, 1 `out`, 2 none, 3 `*` */
data class KotlinTypeArgument(val projection: Int, val type: KotlinType?) {
    companion object {
        const val INVARIANT = 2
        const val STAR = 3
    }
}

object KotlinFlags {
    const val INTERNAL = 0
    const val PRIVATE = 1
    const val PROTECTED = 2
    const val PUBLIC = 3
    const val PRIVATE_TO_THIS = 4
    const val LOCAL = 5

    const val FINAL = 0
    const val OPEN = 1
    const val ABSTRACT = 2
    const val SEALED = 3

    fun visibility(flags: Int) = (flags shr 1) and 7
    fun modality(flags: Int) = (flags shr 4) and 3
}
