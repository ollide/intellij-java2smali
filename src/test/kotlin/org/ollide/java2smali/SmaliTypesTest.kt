package org.ollide.java2smali

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmaliTypesTest {

    @Test
    fun names() {
        assertEquals("String[][]", SmaliTypes.javaName("[[Ljava/lang/String;"))
        assertEquals("java.lang.reflect.Method", SmaliTypes.javaName("Ljava/lang/reflect/Method;"))
        assertEquals("java.util.Map.Entry", SmaliTypes.javaName("Ljava/util/Map\$Entry;"))
        assertEquals("java.lang.String", SmaliTypes.qualifiedName("Ljava/lang/String;"))
        assertEquals("Foo.Bar", SmaliTypes.simpleName("Lcom/example/Foo\$Bar;"))
        // generated classes keep their name
        assertEquals("Foo\$0", SmaliTypes.simpleName("Lcom/example/Foo\$0;"))
        assertEquals("int[]", SmaliTypes.simpleName("[I"))
        assertEquals(listOf("I", "[Ljava/lang/String;", "J"), SmaliTypes.parseDescriptors("I[Ljava/lang/String;J"))
    }

    @Test
    fun `kotlin names`() {
        assertEquals("IntArray", SmaliTypes.kotlinName("[I"))
        assertEquals("Array<IntArray>", SmaliTypes.kotlinName("[[I"))
        assertEquals("Array<String>", SmaliTypes.kotlinName("[Ljava/lang/String;"))
        assertEquals("Any", SmaliTypes.kotlinName("Ljava/lang/Object;"))
        assertEquals("Int", SmaliTypes.kotlinName("Ljava/lang/Integer;"))
        assertEquals("Map.Entry", SmaliTypes.kotlinName("Ljava/util/Map\$Entry;"))
        assertEquals("Unit", SmaliTypes.kotlinName("V"))
        assertEquals("kotlin.collections.List", SmaliTypes.kotlinQualifiedName("Ljava/util/List;"))
        assertEquals("java.util.Locale", SmaliTypes.kotlinQualifiedName("Ljava/util/Locale;"))
        assertEquals("Map<String, out List<*>>", SmaliTypes.typeSignature("Ljava/util/Map<Ljava/lang/String;+Ljava/util/List<*>;>;", kotlin = true))
        val method = SmaliTypes.methodSignature("<T::Ljava/lang/Comparable<TT;>;>([ILjava/util/List<-TT;>;)V", kotlin = true)!!
        assertEquals("<T : Comparable<T>>", method.typeParameters)
        assertEquals(listOf("IntArray", "List<in T>"), method.parameters)
        assertEquals("Unit", method.returnType)
    }

    @Test
    fun signatures() {
        assertEquals("Map<String, ? extends List<?>>", SmaliTypes.typeSignature("Ljava/util/Map<Ljava/lang/String;+Ljava/util/List<*>;>;"))
        assertEquals("Outer<T>.Inner<? super U>[]", SmaliTypes.typeSignature("[Lcom/example/Outer<TT;>.Inner<-TU;>;"))

        val method = SmaliTypes.methodSignature("<T::Ljava/lang/Comparable<TT;>;>(Ljava/util/List<TT;>;I)TT;^Ljava/io/IOException;")!!
        assertEquals("<T extends Comparable<T>>", method.typeParameters)
        assertEquals(listOf("List<T>", "int"), method.parameters)
        assertEquals("T", method.returnType)
        assertEquals(listOf("IOException"), method.exceptions)

        val (parameters, superclass, interfaces) = SmaliTypes.classSignature("<K:Ljava/lang/Object;V:Ljava/lang/Number;>Ljava/lang/Object;Ljava/lang/Iterable<TK;>;")!!
        assertEquals("<K, V extends Number>", parameters)
        assertEquals("Object", superclass)
        assertEquals(listOf("Iterable<K>"), interfaces)

        assertNull(SmaliTypes.typeSignature("Ljava/util/List<"))
    }
}
