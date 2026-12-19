package org.ollide.java2smali

import com.intellij.util.io.URLUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** The docs of the smali code of a Kotlin source show Kotlin: the compiled `samples/KotlinFeatures.kt` converted like the plugin does. */
class KotlinDocsTest {

    @Test
    fun `classes as kotlin declares them`() {
        assertEquals("data class samples.Item(val name: String, val price: Int, val tags: List<String> = …)", at(".class public final Lsamples/Item;", ".class")!!.definition!!.text)
        assertEquals("object samples.Registry", at(".class public final Lsamples/Registry;", ".class")!!.definition!!.text)
        val facade = at(".class public final Lsamples/KotlinFeaturesKt;", ".class")!!
        assertEquals("package samples\nfun Item.discounted(percent: Int): Int\nval Item.label: String", facade.definition!!.text)
        assertTrue(facade.definition!!.isSource)

        val continuation = at("# KotlinFeatures\$load\$1 ", "#")!!
        assertTrue(text(continuation), text(continuation).startsWith("The state of the suspend function `load` while it is suspended"))

        val metadata = at(".annotation runtime Lkotlin/Metadata;", ".annotation", afterLine = ".class public final Lsamples/KotlinFeatures;")!!.definition!!.text
        assertTrue(metadata, metadata.startsWith("class samples.KotlinFeatures(private val prefix: String = …) {\n    companion object\n"))
        // the property of the primary constructor is declared in the header only
        assertTrue(metadata, "    private val prefix" !in metadata)
        assertTrue(metadata, "    suspend fun load(id: Int): Int\n" in metadata)
        val item = at(".annotation runtime Lkotlin/Metadata;", ".annotation", afterLine = ".class public final Lsamples/Item;")!!.definition!!.text
        assertTrue(item, "override fun equals(other: Any?): Boolean" in item)
    }

    @Test
    fun `calls as the source writes them`() {
        assertEquals("describe(item, upper = true)", code("invoke-static/range {v0 .. v5}, Lsamples/KotlinFeatures;->describe\$default(Lsamples/KotlinFeatures;Lsamples/Item;Ljava/lang/String;ZILjava/lang/Object;)Ljava/lang/String;"))
        assertEquals("item.copy(price = 2)", code("invoke-static/range {v0 .. v5}, Lsamples/Item;->copy\$default(Lsamples/Item;Ljava/lang/String;ILjava/util/List;ILjava/lang/Object;)Lsamples/Item;"))
        assertEquals("v1 = Item(\"a\", 1)", code("invoke-direct/range {v1 .. v6}, Lsamples/Item;-><init>(Ljava/lang/String;ILjava/util/List;ILkotlin/jvm/internal/DefaultConstructorMarker;)V"))
        assertEquals("item.name", code("invoke-virtual {p1}, Lsamples/Item;->getName()Ljava/lang/String;"))
        assertEquals("item.discounted(10)", code("invoke-static {v0, v4}, Lsamples/KotlinFeaturesKt;->discounted(Lsamples/Item;I)I"))
        assertEquals("item.label", code("invoke-static {v0}, Lsamples/KotlinFeaturesKt;->getLabel(Lsamples/Item;)Ljava/lang/String;"))
        assertEquals("Registry.size", code("invoke-virtual {v7}, Lsamples/Registry;->getSize()I"))
        assertEquals("KotlinFeatures.create()", code("invoke-virtual {v8}, Lsamples/KotlinFeatures\$Companion;->create()Lsamples/KotlinFeatures;"))
        assertEquals("items.firstOrNull()", code("invoke-static {p1}, Lkotlin/collections/CollectionsKt;->firstOrNull(Ljava/util/List;)Ljava/lang/Object;"))
        // the compiler's intrinsics are the operators of the source
        assertEquals("v0!!", code("invoke-static {v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNull(Ljava/lang/Object;)V"))
        assertEquals("name == \"x\"", code("invoke-static {p1, v0}, Lkotlin/jvm/internal/Intrinsics;->areEqual(Ljava/lang/Object;Ljava/lang/Object;)Z"))
        assertEquals("v0 = v0 as Item", code("check-cast v0, Lsamples/Item;"))
        // a field of this is written without this, like a property in the source
        assertEquals("count = v0", code("iput v0, p0, Lsamples/KotlinFeatures;->count:I"))
        assertEquals("v8 = KotlinFeatures.Companion", code("sget-object v8, Lsamples/KotlinFeatures;->Companion:Lsamples/KotlinFeatures\$Companion;"))
    }

    @Test
    fun `what calls the compiler generates are for`() {
        val call = at("invoke-static/range {v0 .. v5}, Lsamples/KotlinFeatures;->describe\$default(Lsamples/KotlinFeatures;Lsamples/Item;Ljava/lang/String;ZILjava/lang/Object;)Ljava/lang/String;", "invoke")!!
        assertTrue(text(call), "Here it leaves out `suffix`, which gets its default value." in text(call))
        assertEquals("`fun describe(item: Item?, suffix: String = …, upper: Boolean = …): String`, of `samples.KotlinFeatures`", section(call, "Calls"))
        // the constants as the parameters take them
        val variables = section(call, "Variables")!!
        assertTrue(variables, "`v2` = `null`, set in line" in variables && "`v3` = `true`, set in line" in variables && "`v4` = `2`, set in line" in variables)

        val firstOrNull = at("invoke-static {p1}, Lkotlin/collections/CollectionsKt;->firstOrNull(Ljava/util/List;)Ljava/lang/Object;", "invoke")!!
        assertEquals("`fun <T> List<T>.firstOrNull(): T?`, in `kotlin.collections`, compiled into `kotlin.collections.CollectionsKt`", section(firstOrNull, "Calls"))

        val check = at("invoke-static {p1, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullParameter(Ljava/lang/Object;Ljava/lang/String;)V", "invoke",
                afterLine = ".method public final calls(Lsamples/Item;)Ljava/lang/String;")!!
        assertEquals("// checks that the parameter item isn't null", check.definition!!.text)
        assertTrue(text(check), "because Java may pass `null`" in text(check))

        val suspend = at("invoke-direct {v3, p1, v0}, Lsamples/KotlinFeatures;->fetch(ILkotlin/coroutines/Continuation;)Ljava/lang/Object;", "invoke")!!
        assertEquals("fetch(id)", suspend.definition!!.text)
        assertTrue(text(suspend), "A call of a suspend function" in text(suspend))
        assertEquals("id = fetch(id)  // or COROUTINE_SUSPENDED, if it suspended", at("move-result-object p1", "move-result-object", afterLine = SUSPEND_CALL)!!.definition!!.text)
    }

    @Test
    fun `members as kotlin declares them`() {
        assertEquals("samples.KotlinFeatures\nconst val MAX: Int = 10", at(".field public static final MAX:I = 0xa", ".field")!!.definition!!.text)
        val label = at(".field public label:Ljava/lang/String;", ".field")!!
        assertEquals("samples.KotlinFeatures\nlateinit var label: String", label.definition!!.text)
        assertTrue(text(label).startsWith("Stores the `lateinit` property `label`"))

        val getter = at(".method public final getName()Ljava/lang/String;", ".method")!!
        assertEquals("samples.Item\nval name: String", getter.definition!!.text)
        assertTrue(text(getter).startsWith("Reads the property `name`."))
        assertEquals("samples.KotlinFeatures\nsuspend fun load(id: Int): Int", at(".method public final load(ILkotlin/coroutines/Continuation;)Ljava/lang/Object;", ".method")!!.definition!!.text)
        assertEquals("samples.Item\noverride fun equals(other: Any?): Boolean", at(".method public equals(Ljava/lang/Object;)Z", ".method")!!.definition!!.text)
        // without Kotlin's declaration: what the JVM has, as Kotlin
        assertEquals("samples.KotlinFeatures\n/* static synthetic */ fun `access\$fetch`(`\$this`: KotlinFeatures, id: Int, `\$completion`: Continuation): Any",
                at(".method public static final synthetic access\$fetch(Lsamples/KotlinFeatures;ILkotlin/coroutines/Continuation;)Ljava/lang/Object;", ".method")!!.definition!!.text)

        // the types of parameters with their nullability
        val describe = ".method public final describe(Lsamples/Item;Ljava/lang/String;Z)Ljava/lang/String;"
        assertEquals("item: Item?", at(".param p1, \"item\"    # Lsamples/Item;", ".param", afterLine = describe)!!.definition!!.text)
        assertEquals("item: Item", at(".param p1, \"item\"    # Lsamples/Item;", ".param")!!.definition!!.text)
        val register = at("if-eqz p1, :cond_d", "p1", afterLine = describe)!!
        assertTrue(text(register), text(register).startsWith("`p1` holds the parameter `item`, an `Item?`."))
    }

    @Test
    fun `inlined code`() {
        val receiver = at(".local v0, \"\$this\$filter\$iv\":Ljava/lang/Iterable;", ".local")!!
        assertEquals("`\$this\$filter\$iv`: Iterable", receiver.definition!!.text)
        assertTrue(text(receiver), "Holds the receiver of `filter`" in text(receiver))
        val marker = at(".local v1, \"\$i\$f\$filter\":I", ".local")!!
        assertTrue(text(marker), "Kotlin marks the code of the inline function `filter` with this variable" in text(marker))

        // the first line of the inlined filter, numbered after the end of the file
        val line = at(".line ", ".line", afterLine = ".local v0, \"\$this\$filter\$iv\":Ljava/lang/Iterable;")!!
        assertEquals("fun total(items: List<Item>): Int = items.filter { it.price > 0 }.map { it.price }.sum()", line.definition!!.text)
        assertTrue(text(line), "the code of the inline function `filter`, which the compiler copied here from line" in text(line))
        assertTrue(text(line), "of `_Collections.kt` (`kotlin.collections.CollectionsKt___CollectionsKt`)." in text(line))
        assertTrue(text(line), "It is called in line 18 of KotlinFeatures.kt, shown above." in text(line))
    }

    @Test
    fun `instruction texts use kotlin terms`() {
        val cast = at("check-cast v0, Lsamples/Item;", "check-cast")!!
        assertTrue(text(cast), "like `x as Type`" in text(cast))
        val iget = at("iget v0, p0, Lsamples/KotlinFeatures;->count:I", "iget")!!
        assertTrue(text(iget), "which is an `Int` or `Float`" in text(iget))
    }

    private fun code(line: String) = at(line, line.substringBefore(' '))!!.definition!!.text

    private fun text(doc: SmaliDocs.Doc) = doc.paragraphs.joinToString(" ")

    private fun section(doc: SmaliDocs.Doc, label: String) = doc.sections.firstOrNull { it.first == label }?.second

    /** The documentation of [token] in the [occurrence] of the line [line], or in the first one after the line [afterLine]. */
    private fun at(line: String, token: String, occurrence: Int = 0, afterLine: String? = null): SmaliDocs.Doc? =
            docs.find(offsetOf(line, occurrence, afterLine) + lines[lineIndex(line, occurrence, afterLine)].indexOf(token) + 1)

    private fun offsetOf(line: String, occurrence: Int = 0, afterLine: String? = null): Int =
            lines.take(lineIndex(line, occurrence, afterLine)).sumOf { it.length + 1 }

    private fun lineIndex(line: String, occurrence: Int, afterLine: String?): Int {
        val start = afterLine?.let { after -> lines.indexOfFirst { it.trim() == after }.also { check(it >= 0) { "line not found: $after" } } } ?: -1
        val matches = lines.withIndex().filter { it.index > start && (it.value.trim() == line || (line.endsWith(' ') && it.value.trim().startsWith(line))) }
        return matches.getOrNull(occurrence)?.index ?: error("line not found: $line")
    }

    companion object {
        private const val SUSPEND_CALL = "invoke-direct {v3, p1, v0}, Lsamples/KotlinFeatures;->fetch(ILkotlin/coroutines/Continuation;)Ljava/lang/Object;"
        private lateinit var docs: SmaliDocs
        private lateinit var lines: List<String>

        @BeforeClass
        @JvmStatic
        fun convert() {
            val roots = listOf("HelloJava", "HelloKotlin").map { Path.of(KotlinDocsTest::class.java.getResource("/samples/$it.class")!!.toURI()).parent.parent }
            val stdlib = Path.of(URLUtil.splitJarUrl(KotlinDocsTest::class.java.getResource("/kotlin/jvm/functions/Function1.class")!!.toString())!!.first)
            val classpath = roots + listOf(stdlib)
            val classNames = listOf("samples.Item", "samples.Registry", "samples.KotlinFeatures", "samples.KotlinFeaturesKt")
            val dex = Class2DexHelper.dexClassFiles(CompiledClassFinder.findClassFiles(classNames, roots), classpath, ApiLevels.DEFAULT)
            val classes = Dex2SmaliHelper.disassemble(dex, "samples", ApiLevels.DEFAULT)
            val source = Files.readAllLines(Path.of("src/test/kotlin/samples/KotlinFeatures.kt"))
            val model = SmaliModel(classes, "KotlinFeatures.kt", source.size)
            docs = SmaliDocs(model, "KotlinFeatures.kt", source, ApiLevels.DEFAULT, KotlinClasses(model, classpath))
            lines = model.text.lines()
        }
    }
}
