package org.ollide.java2smali

import com.intellij.util.io.URLUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** Reads Kotlin's metadata from class files without a library: of the samples and of the standard library. */
class KotlinMetadataTest {

    private val roots = listOf("HelloJava", "HelloKotlin").map { Path.of(javaClass.getResource("/samples/$it.class")!!.toURI()).parent.parent }
    private val stdlib = Path.of(URLUtil.splitJarUrl(javaClass.getResource("/kotlin/jvm/functions/Function1.class")!!.toString())!!.first)
    private val classes = KotlinClasses(SmaliModel(emptyList(), "Foo.kt", 1), roots + listOf(stdlib))

    @Test
    fun `classes of the samples`() {
        val greeting = classes.container("Lsamples/HelloKotlin\$Greeting;") as KotlinClass
        assertEquals("data class Greeting(val text: String, val length: Int)", KotlinSyntax.classDeclaration(greeting))
        assertEquals("data class samples.HelloKotlin.Greeting(val text: String, val length: Int)", KotlinSyntax.classDeclaration(greeting, qualified = true))
        val copy = greeting.functions.single { it.name == "copy" }
        assertEquals("fun copy(text: String = …, length: Int = …): HelloKotlin.Greeting", KotlinSyntax.function(copy))
        assertEquals("(Ljava/lang/String;I)Lsamples/HelloKotlin\$Greeting;", copy.descriptor)
        assertTrue(classes.isJava("Lsamples/HelloJava;"))
        assertTrue(classes.isJava("Ljava/lang/String;"))
    }

    @Test
    fun `methods and fields are matched to their declarations`() {
        val greet = classes.method("Lsamples/TopLevelKt;", "greet", "(Ljava/lang/String;)Ljava/lang/String;") as KotlinMember.Function
        assertEquals("fun greet(name: String): String", KotlinSyntax.function(greet.function))
        assertTrue(greet.container is KotlinPackage)

        val text = classes.method("Lsamples/HelloKotlin\$Greeting;", "getText", "()Ljava/lang/String;") as KotlinMember.Getter
        assertEquals("text", text.property.name)
        val defaults = classes.method("Lsamples/HelloKotlin\$Greeting;", "copy\$default",
                "(Lsamples/HelloKotlin\$Greeting;Ljava/lang/String;IILjava/lang/Object;)Lsamples/HelloKotlin\$Greeting;") as KotlinMember.Function
        assertTrue(defaults.isDefaults)
        assertEquals("text", classes.field("Lsamples/HelloKotlin\$Greeting;", "text")!!.property.name)
        assertNull(classes.method("Lsamples/HelloKotlin\$Greeting;", "unknown", "()V"))
    }

    @Test
    fun `standard library`() {
        // a multi-file facade: the functions are in its parts
        val firstOrNull = classes.method("Lkotlin/collections/CollectionsKt;", "firstOrNull", "(Ljava/util/List;)Ljava/lang/Object;") as KotlinMember.Function
        assertEquals("fun <T> List<T>.firstOrNull(): T?", KotlinSyntax.function(firstOrNull.function))
        val pair = classes.container("Lkotlin/Pair;") as KotlinClass
        assertEquals("data class Pair<out A, out B>(val first: A, val second: B) : Serializable", KotlinSyntax.classDeclaration(pair))
        val suspended = classes.method("Lkotlin/coroutines/intrinsics/IntrinsicsKt;", "getCOROUTINE_SUSPENDED", "()Ljava/lang/Object;") as KotlinMember.Getter
        assertEquals("val COROUTINE_SUSPENDED: Any", KotlinSyntax.property(suspended.property))
        // the metadata keeps a suspend function type as Function1<Continuation<T>, Any?>
        val createCoroutine = classes.method("Lkotlin/coroutines/ContinuationKt;", "createCoroutine",
                "(Lkotlin/jvm/functions/Function1;Lkotlin/coroutines/Continuation;)Lkotlin/coroutines/Continuation;") as KotlinMember.Function
        assertEquals("fun <T> (suspend () -> T).createCoroutine(completion: Continuation<T>): Continuation<Unit>",
                KotlinSyntax.function(createCoroutine.function))
        assertTrue(classes.isJava("Lkotlin/jvm/internal/Intrinsics;"))
    }

    @Test
    fun `metadata in smali`() {
        val classFile = Files.readAllBytes(roots[1].resolve("samples/TopLevelKt.class"))
        val metadata = ClassFiles.kotlinMetadata(classFile)!!
        assertEquals(KotlinMetadata.FILE, metadata.kind)
        val function = (metadata.container as KotlinPackage).functions.single()
        assertEquals("greet", function.name)
    }

    @Test
    fun `line mapping of inline functions`() {
        val smap = Smap.parse("""
            SMAP
            Foo.kt
            Kotlin
            *S Kotlin
            *F
            + 1 Foo.kt
            com/example/Foo
            + 2 _Collections.kt
            kotlin/collections/CollectionsKt___CollectionsKt
            + 3 fake.kt
            kotlin/jvm/internal/FakeKt
            *L
            1#1,20:1
            774#2:21
            865#2,2:22
            1#3:24
            *E
            *S KotlinDebug
            *F
            + 1 Foo.kt
            com/example/Foo
            *L
            18#1:21
            18#1:22,2
            *E
        """.trimIndent())!!
        assertEquals("Foo.kt" to 7, smap.source(7)!!.let { it.first.name to it.second })
        assertEquals("_Collections.kt" to 774, smap.source(21)!!.let { it.first.name to it.second })
        assertEquals("kotlin/collections/CollectionsKt___CollectionsKt" to 866, smap.source(23)!!.let { it.first.path to it.second })
        assertEquals(18, smap.callSite(23))
        assertNull(smap.callSite(7))
        assertNull(smap.source(30))
        assertEquals(listOf("Foo.kt", "_Collections.kt"), smap.inlinedFiles.map { it.name })
        assertNull(Smap.parse("not a mapping"))
    }

    @Test
    fun `kotlin terms`() {
        assertEquals("Casts like `x as Type`, a `Long` or `Int`.", KotlinTerms.text("Casts like `(Type) x`, a `long` or `int`."))
        assertEquals("Converts like `x.toFloat()`.", KotlinTerms.text("Converts like `(float) x`."))
        assertEquals("Annotated with `@Synchronized`.", KotlinTerms.text("Declared as `synchronized`."))
        assertTrue(KotlinTerms.localNote("\$i\$f\$filter")!!.startsWith("Kotlin marks the code of the inline function `filter`"))
        assertTrue(KotlinTerms.localNote("\$i\$a\$-map-Foo\$total\$1")!!.startsWith("Kotlin marks the code of a lambda passed to the inline function `map`"))
        assertTrue(KotlinTerms.localNote("\$this\$filterTo\$iv\$iv")!!.contains("2 levels deep"))
        assertTrue(KotlinTerms.localNote("element\$iv")!!.startsWith("Holds the variable `element`"))
        assertTrue(KotlinTerms.localNote("\$this\$apply")!!.startsWith("The receiver of `apply`"))
        assertNull(KotlinTerms.localNote("count"))
    }
}
