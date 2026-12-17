package org.ollide.java2smali

import com.intellij.util.io.URLUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

/** Converts the compiled classes of the `samples` package. */
class SmaliConversionTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `java class with nested class and lambda`() {
        val classes = convert("samples.HelloJava")

        assertEquals("HelloJava", classes.first().name)
        assertTrue(classes.any { it.name == "HelloJava\$Counter" })
        assertTrue("lambda is desugared", classes.size > 2)
        assertFalse(classes.any { it.name == "HelloJavaOther" })
        assertTrue(classes.first().text.startsWith(".class public Lsamples/HelloJava;"))
        assertFalse(classes.any { '\r' in it.text })
    }

    @Test
    fun `record does not contain helper classes of D8`() {
        val classes = convert("samples.HelloRecord")

        assertEquals("HelloRecord", classes.first().name)
        assertTrue(classes.all { it.name.startsWith("HelloRecord") })
    }

    @Test
    fun `kotlin class`() {
        val names = convert("samples.HelloKotlin").map { it.name }

        assertEquals("HelloKotlin", names.first())
        assertTrue("HelloKotlin\$Greeting" in names)
    }

    @Test
    fun `kotlin top-level function`() {
        val classes = convert("samples.TopLevelKt")

        assertEquals(listOf("TopLevelKt"), classes.map { it.name })
        assertTrue(classes.single().text.contains(".method public static final greet(Ljava/lang/String;)Ljava/lang/String;"))
    }

    @Test
    fun `referenced classes are resolved on the classpath`() {
        val smali = convert("samples.HelloDefaultMethod").single().text

        assertTrue(smali, smali.contains(".method public synthetic greet()Ljava/lang/String;")
                || smali.contains(".method public bridge synthetic greet()Ljava/lang/String;"))
    }

    @Test
    fun `smali is mapped to the lines of the source`() {
        val source = Path.of("src/test/java/samples/HelloJava.java").toFile().readLines()
        val model = SmaliModel(convert("samples.HelloJava"), "HelloJava.java", source.size)

        val code = model.getBlocks(source.indexOfFirst { "return ++count" in it })
                .flatMap { model.text.lines().slice(it.smaliLines) }
        assertTrue(code.any { "iput" in it && "->count:I" in it })
    }

    @Test
    fun `several classes of one file`() {
        val names = convert("samples.HelloRecord", "samples.HelloJavaOther").map { it.name }

        assertTrue(names.containsAll(listOf("HelloRecord", "HelloJavaOther")))
    }

    @Test
    fun `missing class files`() {
        assertThrows(SmaliGenerationException::class.java) { convert("samples.DoesNotExist") }
        assertThrows(SmaliGenerationException::class.java) { convert() }
    }

    @Test
    fun `invalid class file reports the D8 error`() {
        val file = temp.root.toPath().resolve("Broken.class")
        Files.write(file, byteArrayOf(1, 2, 3))

        val error = assertThrows(SmaliGenerationException::class.java) { Class2DexHelper.dexClassFiles(listOf(file), emptyList()) }
        assertTrue(error.message, error.message!!.startsWith("D8 failed: "))
    }

    private fun convert(vararg classNames: String): List<SmaliClass> {
        val classFiles = CompiledClassFinder.findClassFiles(classNames.toList(), OUTPUT_ROOTS)
        // listed twice on purpose: duplicate classes on the classpath are common and must not fail
        val dex = Class2DexHelper.dexClassFiles(classFiles, OUTPUT_ROOTS + listOf(KOTLIN_STDLIB, KOTLIN_STDLIB))
        return Dex2SmaliHelper.disassemble(dex, "samples")
    }

    private companion object {
        /** Like in Gradle projects, Java and Kotlin classes are in different directories. */
        val OUTPUT_ROOTS = listOf("HelloJava", "HelloKotlin").map {
            Path.of(SmaliConversionTest::class.java.getResource("/samples/$it.class")!!.toURI()).parent.parent
        }

        val KOTLIN_STDLIB: Path = SmaliConversionTest::class.java.getResource("/kotlin/jvm/functions/Function1.class")!!
                .let { Path.of(URLUtil.splitJarUrl(it.toString())!!.first) }
                .also { assertTrue("$it is a jar", Files.isRegularFile(it)) }
    }
}
