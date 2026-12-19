package org.ollide.java2smali

import com.intellij.util.io.URLUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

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
        // below API 24, D8 copies the default method into the class, which needs the interface
        val smali = convert("samples.HelloDefaultMethod", apiLevel = 21).single().text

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
    fun `class files are up to date only if all are newer than the source`() {
        val root = temp.newFolder("out").toPath()
        val source = temp.newFile("Foo.java").toPath()
        val foo = Files.createFile(root.resolve("Foo.class"))
        val nested = Files.createFile(root.resolve("Foo\$Bar.class"))
        fun setModified(file: Path, seconds: Long) = Files.setLastModifiedTime(file, FileTime.fromMillis(seconds * 1000))
        fun upToDate() = CompiledClassFinder.findUpToDateClassFiles(listOf("Foo"), listOf(root), source)

        setModified(source, 100)
        setModified(foo, 200)
        setModified(nested, 200)
        assertEquals(listOf(foo, nested), upToDate())

        setModified(nested, 50)
        assertNull("a class file is older than the source", upToDate())

        setModified(nested, 200)
        setModified(source, 300)
        assertNull("the source was saved after the build", upToDate())

        assertNull("never compiled", CompiledClassFinder.findUpToDateClassFiles(listOf("Missing"), listOf(root), source))
    }

    @Test
    fun `invalid class file reports the D8 error`() {
        val file = temp.root.toPath().resolve("Broken.class")
        Files.write(file, byteArrayOf(1, 2, 3))

        val error = assertThrows(SmaliGenerationException::class.java) { Class2DexHelper.dexClassFiles(listOf(file), emptyList(), ApiLevels.DEFAULT) }
        assertTrue(error.message, error.message!!.startsWith("D8 failed: "))
    }

    @Test
    fun `api level decides what D8 has to replace`() {
        fun greetMethods(apiLevel: Int) = convert("samples.HelloDefaultMethod", apiLevel = apiLevel).single().text
                .lines().filter { it.startsWith(".method") && "greet()" in it }

        assertEquals(1, greetMethods(21).size)
        // Android 7.0 supports default methods, so the class no longer needs a copy of the inherited method
        assertEquals(emptyList<String>(), greetMethods(24))
    }

    @Test
    fun `all api levels can be converted`() {
        ApiLevels.ALL.forEach { assertEquals(it.toString(), "HelloRecord", convert("samples.HelloRecord", apiLevel = it.level).first().name) }
    }

    @Test
    fun `a file of a multi-file class shows its own part first`() {
        val classes = convert("samples.Texts", sourceFileName = "MultiFile.kt")

        // the code of the other file of the class isn't shown, only the facade's method which calls it
        assertEquals(listOf("Texts__MultiFileKt", "Texts"), classes.map { it.name })
        val part = classes[0].text
        assertTrue(part, ".method public static final shout(Ljava/lang/String;)Ljava/lang/String;" in part && "toUpperCase" in part)
        val facade = classes[1].text
        assertTrue(facade, "Lsamples/Texts__MultiFileKt;->shout(" in facade && "Lsamples/Texts__MultiFileOtherKt;->whisper(" in facade)
    }

    @Test
    fun `parts of multi-file classes are named like the kotlin compiler does`() {
        assertEquals("a.Texts__StringsKt", CompiledClassFinder.multifileClassPart("a.Texts", "strings.kt"))
        assertEquals("a.Texts___CollectionsKt", CompiledClassFinder.multifileClassPart("a.Texts", "_Collections.kt"))
        assertEquals("Texts__My_fileKt", CompiledClassFinder.multifileClassPart("Texts", "my-file.kt"))
        assertEquals("Texts___1stKt", CompiledClassFinder.multifileClassPart("Texts", "1st.kt"))
    }

    private fun convert(vararg classNames: String, apiLevel: Int = ApiLevels.DEFAULT, sourceFileName: String? = null): List<SmaliClass> {
        val classFiles = CompiledClassFinder.findClassFiles(classNames.toList(), OUTPUT_ROOTS, sourceFileName)
        // listed twice on purpose: duplicate classes on the classpath are common and must not fail
        val dex = Class2DexHelper.dexClassFiles(classFiles, OUTPUT_ROOTS + listOf(KOTLIN_STDLIB, KOTLIN_STDLIB), apiLevel)
        val parts = sourceFileName?.let { name -> classNames.map { CompiledClassFinder.multifileClassPart(it, name) } }.orEmpty()
        return Dex2SmaliHelper.disassemble(dex, "samples", apiLevel, first = parts)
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
