package org.ollide.java2smali

import com.intellij.util.io.URLUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** A file of a multi-file class, `samples/MultiFile.kt`, shows its own part with the code and the facade it shares with `MultiFileOther.kt`. */
class KotlinMultifileClassTest {

    private val docs: SmaliDocs
    private val lines: List<String>

    init {
        val roots = listOf("HelloJava", "HelloKotlin").map { Path.of(javaClass.getResource("/samples/$it.class")!!.toURI()).parent.parent }
        val stdlib = Path.of(URLUtil.splitJarUrl(javaClass.getResource("/kotlin/jvm/functions/Function1.class")!!.toString())!!.first)
        val classpath = roots + listOf(stdlib)
        val classFiles = CompiledClassFinder.findClassFiles(listOf("samples.Texts"), roots, "MultiFile.kt")
        val dex = Class2DexHelper.dexClassFiles(classFiles, classpath, ApiLevels.DEFAULT)
        val classes = Dex2SmaliHelper.disassemble(dex, "samples", ApiLevels.DEFAULT,
                first = listOf(CompiledClassFinder.multifileClassPart("samples.Texts", "MultiFile.kt")))
        val source = Files.readAllLines(Path.of("src/test/kotlin/samples/MultiFile.kt"))
        val model = SmaliModel(classes, "MultiFile.kt", source.size)
        docs = SmaliDocs(model, "MultiFile.kt", source, ApiLevels.DEFAULT, KotlinClasses(model, classpath))
        lines = model.text.lines()
    }

    @Test
    fun `the part has the code of the file`() {
        val part = at("# Texts__MultiFileKt ", "#")
        assertEquals("package samples\nfun shout(text: String): String", part.definition!!.text)
        assertTrue(text(part), "The file belongs to the multi-file class `samples.Texts`" in text(part))
    }

    @Test
    fun `the facade lists the declarations of all its files and calls the parts`() {
        val facade = at("# Texts ", "#")
        assertEquals("@file:JvmMultifileClass\n@file:JvmName(\"Texts\")\npackage samples\nfun shout(text: String): String\nfun whisper(text: String): String",
                facade.definition!!.text)
        assertTrue(text(facade), "like `samples.Texts__MultiFileKt` for MultiFile.kt" in text(facade))

        val shout = at(".method public static final shout(Ljava/lang/String;)Ljava/lang/String;", ".method", occurrence = 1)
        assertTrue(text(shout), "Only calls the method in `samples.Texts__MultiFileKt`, the part with the code of MultiFile.kt." in text(shout))
        val whisper = at(".method public static final whisper(Ljava/lang/String;)Ljava/lang/String;", ".method")
        assertTrue(text(whisper), "the part with the code of another file of the multi-file class" in text(whisper))
    }

    private fun text(doc: SmaliDocs.Doc) = doc.paragraphs.joinToString(" ")

    /** The documentation of [token] in the [occurrence] of the line which is [line], or starts with it if it ends with a space. */
    private fun at(line: String, token: String, occurrence: Int = 0): SmaliDocs.Doc {
        val index = lines.withIndex().filter { it.value.trim() == line || (line.endsWith(' ') && it.value.trim().startsWith(line)) }[occurrence].index
        return docs.find(lines.take(index).sumOf { it.length + 1 } + lines[index].indexOf(token) + 1)!!
    }
}
