package org.ollide.java2smali

import com.intellij.openapi.diagnostic.Logger
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.name

/**
 * Android resources in the bytecode: reads of the fields of `R` classes, and resource IDs which the compiler inlined from `final` fields,
 * e.g. of `android.R`. Names the IDs with the `R` classes on the [classpath], which includes `android.jar` of an Android module.
 */
class AndroidResources(private val classpath: List<Path>) {

    /**
     * @param type e.g. `string`
     * @param name the name of the field, which has `_` where the name of the resource may have `.`, e.g. `Theme_App` for `Theme.App`
     */
    data class Resource(val type: String, val name: String, val isAndroid: Boolean)

    /** The fields of the `R` classes by their value, read once. The classpath order decides which name comes first. */
    private val names: Map<Int, List<String>> by lazy {
        val index = LinkedHashMap<Int, MutableList<String>>()
        fun add(entry: String, bytes: () -> ByteArray) {
            val match = R_CLASS_FILE.matchEntire(entry) ?: return
            val (packagePath, type) = match.destructured
            if (type !in TYPES) return
            val owner = packagePath.replace('/', '.') + "R.$type."
            for ((field, value) in ClassFiles.intConstants(bytes())) {
                if (isPossibleId(value.toLong() and 0xffffffffL)) index.getOrPut(value) { mutableListOf() } += owner + field
            }
        }
        for (root in classpath) {
            try {
                when {
                    Files.isDirectory(root) -> Files.walk(root).use { files ->
                        files.filter { it.name.startsWith("R$") && Files.isRegularFile(it) }.forEach { file ->
                            add(root.relativize(file).joinToString("/")) { Files.readAllBytes(file) }
                        }
                    }
                    Files.isRegularFile(root) -> ZipFile(root.toFile()).use { zip ->
                        for (entry in zip.entries()) {
                            if (R_CLASS_FILE.matches(entry.name)) add(entry.name) { zip.getInputStream(entry).use { it.readBytes() } }
                        }
                    }
                }
            } catch (e: IOException) {
                LOG.debug("Skipping $root", e)
            }
        }
        index
    }

    /**
     * The field of an `R` class with the resource ID [value], e.g. `android.R.id.content`, null if no `R` class has one.
     * An app's own `R` class only has the values if its fields are `final`, otherwise the build assigns them later.
     */
    fun name(value: Long): String? = if (isPossibleId(value)) names[value.toInt()]?.firstOrNull() else null

    companion object {

        /** Android resource IDs look like `0x7f0b0003`: package (`0x01` Android, `0x7f` the app), type and entry. */
        fun isPossibleId(value: Long): Boolean {
            val packageId = value ushr 24
            val typeId = (value ushr 16) and 0xff
            return value <= 0xffffffffL && (packageId == 0x7fL || packageId == 0x01L) && typeId in 1L..0x30L
        }

        /**
         * The resource which a field of an `R` class refers to, e.g. type `string` and name `total` for `Lcom/example/R$string;`, `total`
         * and `I`. Null if [owner] isn't an `R` class, or for a position in an array of `R.styleable`, which isn't a resource.
         */
        fun resource(owner: String, name: String, type: String): Resource? {
            val match = R_CLASS.matchEntire(owner) ?: return null
            val (packagePath, resourceType) = match.destructured
            if (resourceType !in TYPES || type != (if (resourceType == "styleable") "[I" else "I")) return null
            return Resource(resourceType, name, isAndroid = packagePath == "android/")
        }

        /**
         * What a field of an `R` class is, null if [owner] isn't an `R` class.
         * The field of a `final` class like `android.R` usually doesn't appear, as the compiler inlines its value.
         */
        fun fieldNote(owner: String, name: String, type: String): String? {
            val resource = resource(owner, name, type)
            return when {
                resource?.type == "styleable" -> "The IDs of the attributes of the styleable `$name`, " +
                        "which `obtainStyledAttributes` takes. The fields `${name}_…` are the positions of the attributes in this array."
                resource == null -> if (type == "I" && R_CLASS.matchEntire(owner)?.groupValues?.get(2) == "styleable") {
                    "The position of an attribute in an array of `R.styleable`, where `TypedArray` has its value. Not a resource ID."
                } else null
                resource.isAndroid -> "The ID of the Android resource `@android:${resource.type}/$name`."
                else -> "The ID of the resource `@${resource.type}/$name`. The fields of `R` classes aren't `final` in library modules, " +
                        "and since AGP 8.0 also in apps, so the code reads the ID when it runs instead of a constant, " +
                        "and a change of the resources doesn't need the code to be compiled again."
            }
        }

        private val R_CLASS = Regex("""L((?:[^;]+/)?)R\$([a-z]+);""")
        private val R_CLASS_FILE = Regex("""((?:[^$]+/)?)R\$([a-z]+)\.class""")

        /** The resource types of `R` classes, so that other classes named `R` with nested classes aren't taken for them. */
        private val TYPES = setOf("anim", "animator", "array", "attr", "bool", "color", "dimen", "drawable", "font", "fraction", "id",
                "integer", "interpolator", "layout", "menu", "mipmap", "navigation", "plurals", "raw", "string", "style", "styleable",
                "transition", "xml")

        private val LOG = Logger.getInstance(AndroidResources::class.java)
    }
}
