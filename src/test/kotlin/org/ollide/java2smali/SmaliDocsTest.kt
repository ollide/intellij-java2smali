package org.ollide.java2smali

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmaliDocsTest {

    private val main = """
        .class public final Lcom/example/Foo;
        .source "Foo.java"

        .field private count:I

        .method public greet(Ljava/lang/String;JI)Ljava/lang/String;
            .registers 7
            .param p1, "name"

            .line 3
            const/4 v0, 0x1f
            .local v0, "x":I
            move v1, v0
            iget v1, p0, Lcom/example/Foo;->count:I
            invoke-virtual {p0, p1}, Lcom/example/Foo;->greet(Ljava/lang/String;JI)Ljava/lang/String;
            .end local v0
            if-eqz v0, :cond_0
            .restart local v0
            move v1, v0
            :cond_0
            return-object p1
        .end method

        .method public static twice(JI)I
            .locals 1
            move v0, p1
            add-int/2addr p2, p2
            return p2
        .end method
    """.trimIndent()

    private val lambda = ".class final synthetic Lcom/example/Foo$0;\n.implements Ljava/lang/Runnable;\n.source \"D8$\$SyntheticClass\""
    private val model = SmaliModel(listOf(SmaliClass("Foo", main), SmaliClass("Foo$0", lambda)), "Foo.java", 10)
    private val docs = SmaliDocs(model, "Foo.java", ApiLevels.DEFAULT)

    /** The documentation of [token] in the [occurrence] of the line with the code [line]. */
    private fun at(line: String, token: String, occurrence: Int = 0): SmaliDocs.Doc? {
        val lines = model.text.lines()
        val index = lines.withIndex().filter { it.value.trim() == line }.map { it.index }.getOrNull(occurrence)
                ?: error("line not found: $line")
        val column = lines[index].indexOf(token)
        check(column >= 0) { "token not found: $token" }
        return docs.find(lines.take(index).sumOf { it.length + 1 } + column + 1)
    }

    private fun text(doc: SmaliDocs.Doc?) = doc!!.paragraphs.joinToString(" ")

    @Test
    fun instructions() {
        val doc = at("invoke-virtual {p0, p1}, Lcom/example/Foo;->greet(Ljava/lang/String;JI)Ljava/lang/String;", "invoke-virtual")
        assertEquals("invoke-virtual {vC, vD, …}, method", doc!!.definition)
        assertTrue(text(doc).startsWith("Calls a method that can be overridden."))
        assertTrue(text(at("add-int/2addr p2, p2", "add-int/2addr")).contains("vA = vA + vB"))
        assertTrue(text(at("if-eqz v0, :cond_0", "if-eqz")).contains("vA == 0 (or null for objects)"))
    }

    @Test
    fun `all instructions are explained`() {
        val opcodes = Opcodes.forApi(34)
        val missing = Opcode.values()
                .filter { opcodes.getOpcodeValue(it) != null && !it.odexOnly() && !it.name.endsWith("-payload") }
                .map { it.name }
                .filter { SmaliInstructions.find(it) == null }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun `parameter registers`() {
        assertEquals("Parameter register: this, the object the method was called on. Same register as v2.",
                text(at("iget v1, p0, Lcom/example/Foo;->count:I", "p0")))
        assertEquals("Parameter register: parameter 1 \"name\" (String). Same register as v3.",
                text(at("return-object p1", "p1")))
        // static method with .locals: long p0/p1 and int p2 follow the single local v0
        assertEquals("Parameter register: the second half of parameter 1 (long), as a long needs two registers. Same register as v2.",
                text(at("move v0, p1", "p1")))
        assertEquals("Parameter register: parameter 2 (int). Same register as v3.", text(at("add-int/2addr p2, p2", "p2")))
    }

    @Test
    fun `local registers and their variables`() {
        assertEquals("Local register of the method.", text(at("const/4 v0, 0x1f", "v0")))
        assertEquals("Local register of the method. Holds the local variable x (int) here.", text(at("move v1, v0", "v0")))
        assertEquals("Local register of the method.", text(at("if-eqz v0, :cond_0", "v0")))
        assertEquals("Local register of the method. Holds the local variable x (int) here.", text(at("move v1, v0", "v0", occurrence = 1)))
    }

    @Test
    fun `types and members`() {
        assertEquals("String com.example.Foo.greet(String, long, int)",
                at(".method public greet(Ljava/lang/String;JI)Ljava/lang/String;", "greet")?.definition)
        assertEquals("String com.example.Foo.greet(String, long, int)",
                at("invoke-virtual {p0, p1}, Lcom/example/Foo;->greet(Ljava/lang/String;JI)Ljava/lang/String;", "greet")?.definition)
        assertEquals("int com.example.Foo.count", at(".field private count:I", "count")?.definition)
        assertEquals("int com.example.Foo.count", at("iget v1, p0, Lcom/example/Foo;->count:I", "count")?.definition)
        assertEquals("String, long, int", at(".method public greet(Ljava/lang/String;JI)Ljava/lang/String;", "Ljava")?.title)
        assertEquals("com.example.Foo", at(".class public final Lcom/example/Foo;", "Lcom")?.title)
        assertEquals("String[][]", SmaliDocs.javaName("[[Ljava/lang/String;"))
        assertEquals("java.lang.reflect.Method", SmaliDocs.javaName("Ljava/lang/reflect/Method;"))
    }

    @Test
    fun `directives, labels, numbers and headers`() {
        assertTrue(text(at(".registers 7", ".registers")).contains("including the parameter registers"))
        assertEquals("Target of a conditional jump (if-*).", text(at(":cond_0", ":cond_0")))
        assertEquals("0x1f = 31", text(at("const/4 v0, 0x1f", "0x1f")))
        assertTrue(text(at("# Foo$0 (2 of 2, generated by D8)", "Foo$0")).startsWith("A lambda."))
        assertEquals("A class declared in Foo.java.", text(at("# Foo (1 of 2)", "Foo")))
    }

    @Test
    fun `nothing for whitespace, punctuation and common modifiers`() {
        assertNull(at("if-eqz v0, :cond_0", ","))
        assertNull(at("if-eqz v0, :cond_0", " "))
        assertNull(at(".class public final Lcom/example/Foo;", "final"))
    }
}
