package org.ollide.java2smali

import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import java.io.StringWriter

/**
 * @property name class name without its package, e.g. `Outer$Inner`
 * @property text the smali code
 */
class SmaliClass(val name: String, val text: String)

object Dex2SmaliHelper {

    /**
     * Uses baksmali, a disassembler for Android's dex format.
     * Source code and more information: https://github.com/google/smali
     *
     * Only classes in [packageName] are disassembled, so that synthetic helper classes D8 may add
     * (e.g. `com.android.tools.r8.RecordTag`) are not part of the result.
     *
     * @param dex content of the dex file
     * @param packageName Java package of the source file, empty for the default package
     * @param apiLevel the API level the dex file was created for
     * @param first binary names of classes which come first with their nested classes, e.g. the part of a Kotlin multi-file class
     *              with the code of the source file, before the facade shared with other files
     * @return the disassembled classes, outer classes are followed by their nested classes
     */
    fun disassemble(dex: ByteArray, packageName: String, apiLevel: Int, first: Collection<String> = emptyList()): List<SmaliClass> {
        val opcodes = Opcodes.forApi(apiLevel)
        val options = BaksmaliOptions().apply { this.apiLevel = opcodes.api }
        val packagePrefix = if (packageName.isEmpty()) "L" else "L" + packageName.replace('.', '/') + "/"
        val firstNames = first.map { it.substringAfterLast('.') }.toSet()

        return DexBackedDexFile(opcodes, dex).classes
                .filter { it.type.startsWith(packagePrefix) && it.type.indexOf('/', packagePrefix.length) < 0 }
                .map { classDef ->
                    val text = StringWriter()
                    BaksmaliWriter(text, null).use { ClassDefinition(options, classDef).writeTo(it) }
                    SmaliClass(
                            name = classDef.type.removePrefix(packagePrefix).removeSuffix(";"),
                            // baksmali uses the line separator of the OS, IDEA's editor requires \n
                            text = text.toString().replace("\r\n", "\n"),
                    )
                }
                .sortedBy { it.name }
                .sortedBy { if (it.name.substringBefore('$') in firstNames) 0 else 1 }
    }
}
