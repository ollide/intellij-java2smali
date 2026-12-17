package org.ollide.java2smali

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmaliNavigationTest {

    private val foo = """
        .class public final Lcom/example/Foo;
        .source "Foo.java"

        .field private count:I

        .method public greet(Ljava/lang/String;I)V
            .registers 4
            if-eqz p2, :cond_0
            iget v0, p0, Lcom/example/Foo;->count:I
            new-instance v1, Lcom/example/Foo${'$'}0;
            invoke-direct {v1}, Lcom/example/Foo${'$'}0;-><init>()V
            invoke-virtual {p0, p1, v0}, Lcom/example/Other;->run(Ljava/lang/String;I)V
            move-object v2, p1
            :cond_0
            return-void
        .end method
    """.trimIndent()

    private val helper = """
        .class final synthetic Lcom/example/Foo${'$'}0;
        .source "D8${'$'}${'$'}SyntheticClass"

        .method public constructor <init>()V
            .registers 1
            return-void
        .end method
    """.trimIndent()

    private val model = SmaliModel(listOf(SmaliClass("Foo", foo), SmaliClass("Foo\$0", helper)), "Foo.java", 10)
    private val text = model.text

    /** Offset in the line with the code [line] at [token], plus [shift]. */
    private fun offset(line: String, token: String, shift: Int = 1): Int {
        val lineStart = text.indexOf("\n" + line) + 1
        val lineIndex = text.lines().indexOfFirst { it.trim() == line.trim() }
        check(lineIndex >= 0) { "line not found: $line" }
        val start = text.lines().take(lineIndex).sumOf { it.length + 1 }
        return start + text.lines()[lineIndex].indexOf(token) + shift + 0 * lineStart
    }

    private fun lineOf(offset: Int) = text.substring(text.lastIndexOf('\n', offset - 1) + 1).substringBefore('\n').trim()

    @Test
    fun references() {
        assertEquals(SmaliReference.Field("Lcom/example/Foo;", "count", "I"),
                SmaliReference.at(model, offset("iget v0, p0, Lcom/example/Foo;->count:I", "count")))
        assertEquals(SmaliReference.Method("Lcom/example/Other;", "run", "(Ljava/lang/String;I)V"),
                SmaliReference.at(model, offset("invoke-virtual {p0, p1, v0}, Lcom/example/Other;->run(Ljava/lang/String;I)V", "run")))
        assertEquals(SmaliReference.Type("Ljava/lang/String;"),
                SmaliReference.at(model, offset(".method public greet(Ljava/lang/String;I)V", "Ljava")))
        assertNull("primitive", SmaliReference.at(model, offset(".method public greet(Ljava/lang/String;I)V", "I)V", 0)))
        assertEquals(SmaliReference.Method("Lcom/example/Foo;", "greet", "(Ljava/lang/String;I)V"),
                SmaliReference.at(model, offset(".method public greet(Ljava/lang/String;I)V", "greet")))
    }

    @Test
    fun `targets in the smali code`() {
        fun target(line: String, token: String) =
                SmaliNavigation.findInSmali(model, offset(line, token), SmaliReference.at(model, offset(line, token))!!)?.let { lineOf(it) }

        assertEquals(".class final synthetic Lcom/example/Foo\$0;", target("new-instance v1, Lcom/example/Foo\$0;", "Lcom"))
        assertEquals(".method public constructor <init>()V", target("invoke-direct {v1}, Lcom/example/Foo\$0;-><init>()V", "<init>"))
        assertEquals(".field private count:I", target("iget v0, p0, Lcom/example/Foo;->count:I", "count"))
        assertEquals(":cond_0", target("if-eqz p2, :cond_0", ":cond_0"))
        assertNull("not part of the smali code", target("invoke-virtual {p0, p1, v0}, Lcom/example/Other;->run(Ljava/lang/String;I)V", "run"))
        assertNull("the declaration itself", target(".method public greet(Ljava/lang/String;I)V", "greet"))
        assertNull("the label itself", target(":cond_0", ":cond_0"))
    }

    @Test
    fun occurrences() {
        fun occurrences(line: String, token: String) =
                SmaliNavigation.findOccurrences(model, offset(line, token)).map { text.substring(it.startOffset, it.endOffset) }

        // p1 is v2: 4 registers, this, p1 and p2 are the last three
        assertEquals(listOf("p1", "v2", "p1"), occurrences("move-object v2, p1", "p1"))
        assertEquals(listOf("v0", "v0"), occurrences("iget v0, p0, Lcom/example/Foo;->count:I", "v0"))
        assertEquals(listOf(":cond_0", ":cond_0"), occurrences(":cond_0", ":cond_0"))
        assertEquals(emptyList<String>(), occurrences("iget v0, p0, Lcom/example/Foo;->count:I", "iget"))
    }

    @Test
    fun members() {
        val foo = model.classes[0]
        assertEquals(listOf("count" to "I", "greet" to "(Ljava/lang/String;I)V"), foo.members.map { it.name to it.descriptor })
        assertEquals(".end method", text.substring(foo.members[1].start, foo.members[1].end).lines().last().trim())
        assertEquals("Lcom/example/Foo\$0;", model.classes[1].descriptor)
    }
}
