package org.ollide.java2smali

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** Android resources in the smali code of samples/HelloResources.java, with samples/R.java and a stand-in for android.R. */
class AndroidResourcesTest {

    @Test
    fun `inlined ids are named after their R field`() {
        assertEquals("this.show(android.R.id.content)", definition("invoke-virtual {p0, v0}, Lsamples/HelloResources;->show(I)V", "invoke-virtual"))
        assertEquals("v0 = android.R.id.content", definition("const v0, 0x1020002", "const"))
        // an app's R class with final fields, like before AGP 8.0
        assertEquals("v0 = samples.R.string.title", definition("const v0, 0x7f0f0001", "const"))

        val number = at("const v0, 0x1020002", "0x1020002")!!
        assertEquals("android.R.id.content", number.definition!!.text)
        assertTrue(text(number), text(number).startsWith("The Android resource ID `android.R.id.content`, 16908290. The compiler copies"))
    }

    @Test
    fun `an id without an R field stays a number`() {
        assertEquals("v1 = 2131689625", definition("const v1, 0x7f0f0099", "const"))
        val number = text(at("const v1, 0x7f0f0099", "0x7f0f0099"))
        assertTrue(number, number.contains("Possibly an Android resource ID"))
        // the value of a non-final field doesn't name the id, as the build of the app assigns the ids later
        assertNull(AndroidResources(listOf(root)).name(0x7f0b0000))
        assertEquals("samples.R.string.title", AndroidResources(listOf(root)).name(0x7f0f0001))
    }

    @Test
    fun `reads of R fields are explained`() {
        val read = at("sget v0, Lsamples/R\$layout;->main:I", "sget")!!
        assertEquals("v0 = R.layout.main", read.definition!!.text)
        assertTrue(text(read), "The ID of the resource `@layout/main`. The fields of `R` classes aren't `final` in library modules" in text(read))
        val field = at("sget v0, Lsamples/R\$layout;->main:I", "main")!!
        assertTrue(text(field), "`@layout/main`" in text(field))

        assertTrue("attributes of the styleable `Hello`" in text(at("sget-object v0, Lsamples/R\$styleable;->Hello:[I", "sget-object")))
        assertTrue("Not a resource ID" in text(at("sget v1, Lsamples/R\$styleable;->Hello_size:I", "sget")))
    }

    @Test
    fun `R classes`() {
        assertEquals("The ID of the Android resource `@android:string/ok`.", AndroidResources.fieldNote("Landroid/R\$string;", "ok", "I"))
        assertTrue(AndroidResources.fieldNote("LR\$string;", "ok", "I")!!.startsWith("The ID of the resource `@string/ok`."))
        // other classes named R
        assertNull(AndroidResources.fieldNote("Lcom/example/R;", "ok", "I"))
        assertNull(AndroidResources.fieldNote("Lcom/example/R\$Helper;", "ok", "I"))
        assertNull(AndroidResources.fieldNote("Lcom/example/FooR\$string;", "ok", "I"))
        assertNull(AndroidResources.fieldNote("Lcom/example/R\$string;", "ok", "Ljava/lang/String;"))

        assertTrue(AndroidResources.isPossibleId(0x7f0b0003))
        assertTrue(AndroidResources.isPossibleId(0x01020002))
        assertFalse(AndroidResources.isPossibleId(0x7f000003))
        assertFalse(AndroidResources.isPossibleId(0x12345678))
        assertFalse(AndroidResources.isPossibleId(0x17f0b0003))
    }

    @Test
    fun `constants of a class file`() {
        val bytes = Files.readAllBytes(root.resolve("android/R\$id.class"))
        assertEquals(mapOf("content" to 0x01020002), ClassFiles.intConstants(bytes))
        assertEquals(emptyMap<String, Int>(), ClassFiles.intConstants(Files.readAllBytes(root.resolve("samples/R\$layout.class"))))
    }

    private fun definition(line: String, token: String) = at(line, token)!!.definition!!.text

    private fun text(doc: SmaliDocs.Doc?) = doc!!.paragraphs.joinToString(" ")

    private fun at(line: String, token: String): SmaliDocs.Doc? {
        val index = lines.indexOfFirst { it.trim() == line }
        check(index >= 0) { "line not found: $line in\n${lines.joinToString("\n")}" }
        val column = lines[index].indexOf(token)
        return docs.find(lines.take(index).sumOf { it.length + 1 } + column + 1)
    }

    companion object {
        private lateinit var root: Path
        private lateinit var docs: SmaliDocs
        private lateinit var lines: List<String>

        @BeforeClass
        @JvmStatic
        fun convert() {
            root = Path.of(AndroidResourcesTest::class.java.getResource("/samples/HelloResources.class")!!.toURI()).parent.parent
            val classFiles = CompiledClassFinder.findClassFiles(listOf("samples.HelloResources"), listOf(root))
            val dex = Class2DexHelper.dexClassFiles(classFiles, listOf(root), ApiLevels.DEFAULT)
            val classes = Dex2SmaliHelper.disassemble(dex, "samples", ApiLevels.DEFAULT)
            val source = Files.readAllLines(Path.of("src/test/java/samples/HelloResources.java"))
            val model = SmaliModel(classes, "HelloResources.java", source.size)
            docs = SmaliDocs(model, "HelloResources.java", source, ApiLevels.DEFAULT, resources = AndroidResources(listOf(root)))
            lines = model.text.lines()
        }
    }
}
