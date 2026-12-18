package org.ollide.java2smali

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmaliDocsTest {

    private val main = """
        .class public final Lcom/example/Foo;
        .super Ljava/lang/Object;
        .source "Foo.java"

        .field private count:I

        .method public greet(Ljava/lang/String;JI)Ljava/lang/String;
            .registers 8
            .param p1, "name"

            .line 3
            const/4 v0, 0x1f
            .local v0, "x":I
            move v1, v0
            iget v1, p0, Lcom/example/Foo;->count:I
            invoke-virtual {p0, p1, p2, p3, p4}, Lcom/example/Foo;->greet(Ljava/lang/String;JI)Ljava/lang/String;
            move-result-object v2
            .end local v0
            if-eqz v0, :cond_0
            .restart local v0
            move v1, v0
            :cond_0
            if-eqz p1, :cond_1
            move-object p1, v2
            :cond_1
            return-object p1
        .end method

        .method public static twice(JI)I
            .locals 1
            move v0, p1
            add-int/2addr p2, p2
            return p2
        .end method

        .method static pick(I)I
            .registers 2
            :try_start_0
            packed-switch p0, :pswitch_data_0
            :try_end_0
            .catch Ljava/lang/RuntimeException; {:try_start_0 .. :try_end_0} :catch_0
            const/4 v0, 0x0
            return v0
            :pswitch_0
            const/high16 v0, 0x40400000    # 3.0f
            return v0
            :catch_0
            move-exception v0
            throw v0
            :pswitch_data_0
            .packed-switch 0x1
                :pswitch_0
            .end packed-switch
        .end method
    """.trimIndent()

    private val lambda = ".class final synthetic Lcom/example/Foo$0;\n.implements Ljava/lang/Runnable;\n.source \"D8$\$SyntheticClass\""
    private val model = SmaliModel(listOf(SmaliClass("Foo", main), SmaliClass("Foo$0", lambda)), "Foo.java", 3)

    /** The documentation of [token] in the [occurrence] of the line with the code [line]. */
    private fun at(line: String, token: String, occurrence: Int = 0, model: SmaliModel = this.model): SmaliDocs.Doc? {
        val index = lineIndex(line, occurrence, model)
        val lines = model.text.lines()
        val column = lines[index].indexOf(token)
        check(column >= 0) { "token not found: $token" }
        val docs = SmaliDocs(model, "Foo.java", listOf("class Foo {", "", "    int x = 31;"), ApiLevels.DEFAULT)
        return docs.find(lines.take(index).sumOf { it.length + 1 } + column + 1)
    }

    /** The line number in the editor. */
    private fun lineOf(line: String, occurrence: Int = 0) = lineIndex(line, occurrence, model) + 1

    private fun lineIndex(line: String, occurrence: Int, model: SmaliModel) =
            model.text.lines().withIndex().filter { it.value.trim() == line }.map { it.index }.getOrNull(occurrence) ?: error("line not found: $line")

    private fun text(doc: SmaliDocs.Doc?) = doc!!.paragraphs.joinToString(" ")


    private fun section(doc: SmaliDocs.Doc?, label: String) = doc!!.sections.firstOrNull { it.first == label }?.second

    private val invoke = "invoke-virtual {p0, p1, p2, p3, p4}, Lcom/example/Foo;->greet(Ljava/lang/String;JI)Ljava/lang/String;"

    @Test
    fun `instructions as java`() {
        val call = at(invoke, "invoke-virtual")
        // the long takes p2 and p3
        assertEquals("this.greet(name, p2, p4)", call!!.definition!!.text)
        assertTrue(text(call).startsWith("Calls a method that may be overridden"))
        assertEquals("`String com.example.Foo.greet(String, long, int)`", section(call, "Calls"))
        assertEquals("`p0` = `this`\n`p1` = `name`, a `String`", section(call, "Variables"))
        assertTrue(call.footer!!.startsWith("Format: `invoke-virtual {vC, vD, …}, method`."))

        assertEquals("v2 = this.greet(name, p2, p4)", at("move-result-object v2", "move-result")!!.definition!!.text)
        assertEquals("v0 = 31", at("const/4 v0, 0x1f", "const")!!.definition!!.text)
        assertEquals("v1 = this.count", at("iget v1, p0, Lcom/example/Foo;->count:I", "iget")!!.definition!!.text)
        assertEquals("p2 += p2", at("add-int/2addr p2, p2", "add-int")!!.definition!!.text)
        // without a variable, a register which can only hold a constant shows it
        assertEquals("if (31 == 0) goto :cond_0", at("if-eqz v0, :cond_0", "if-eqz")!!.definition!!.text)
        assertEquals("`v0` = `31`, set in line ${lineOf("const/4 v0, 0x1f")}", section(at("if-eqz v0, :cond_0", "if-eqz"), "Variables"))
        assertEquals("`:cond_0`, line ${lineOf(":cond_0")}", section(at("if-eqz v0, :cond_0", "if-eqz"), "Jumps to"))
        // compared with null, as the parameter is a String
        assertEquals("if (name == null) goto :cond_1", at("if-eqz p1, :cond_1", "if-eqz")!!.definition!!.text)
        assertEquals("v0 = 3.0f  // or the int 1077936128", at("const/high16 v0, 0x40400000    # 3.0f", "const")!!.definition!!.text)
        assertEquals("catch (RuntimeException v0)", at("move-exception v0", "move-exception")!!.definition!!.text)

        val switch = at("packed-switch p0, :pswitch_data_0", "packed-switch")
        assertEquals("switch (p0)", switch!!.definition!!.text)
        assertEquals("`case 1` → `:pswitch_0`, line ${lineOf(":pswitch_0")}", section(switch, "Cases"))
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
        val self = at("iget v1, p0, Lcom/example/Foo;->count:I", "p0")
        assertEquals("`p0` holds `this`, the object `greet` was called on.", text(self))
        assertNull(section(self, "Set in"))
        assertEquals("`v3`", section(self, "Also called"))
        val parameter = at("if-eqz p1, :cond_1", "p1")
        assertEquals("`p1` holds the parameter `name`, a `String`.", text(parameter))
        assertEquals("String name", parameter!!.definition!!.text)
        assertEquals("Registers are the local storage of a method, like local variables without names. " +
                "`greet` has 8 registers: `v0` to `v2` are local, `p0` to `p4` (also `v3` to `v7`) hold the parameters.", parameter.footer)

        // static method with .locals: long p0/p1 and int p2 follow the single local v0
        assertEquals("`p1` holds the second half of parameter 1, a `long`. A `long` or `double` takes two registers.", text(at("move v0, p1", "p1")))
        val written = at("add-int/2addr p2, p2", "p2")
        assertEquals("`p2` receives `p2 + p2` here, an `int`.", text(written))
        assertEquals("line ${lineOf("return p2")}: `return p2`", section(written, "Used in"))
        // without a name it is no longer the parameter
        assertEquals("`p2` holds `p2 + p2`, an `int`. At the start of the method it held parameter 2, then it was overwritten.", text(at("return p2", "p2")))
        assertEquals("line ${lineOf("add-int/2addr p2, p2")}: `p2 += p2`", section(at("return p2", "p2"), "Set in"))
    }

    private val bar = SmaliModel(listOf(SmaliClass("Bar", """
        .class LBar;
        .source "Foo.java"

        .method static twice(I)I
            .registers 2
            .param p0, "x"
            mul-int/lit8 p0, p0, 0x2
            add-int/lit8 v0, p0, 0x1
            return v0
        .end method

        .method static length(Ljava/lang/String;Ljava/lang/String;Z)I
            .registers 5
            .param p0, "a"
            .param p1, "b"
            .param p2, "c"
            move-object v0, p0
            .local v0, "s":Ljava/lang/String;
            if-eqz p2, :cond_4
            move-object v0, p1
            :cond_4
            invoke-virtual {v0}, Ljava/lang/String;->length()I
            move-result v1
            if-eqz v0, :cond_5
            :cond_5
            .end local v0
            move-object v0, p0
            return v1
        .end method

        .method static kind(Ljava/lang/String;)I
            .registers 3
            .param p0, "name"
            invoke-virtual {p0}, Ljava/lang/String;->hashCode()I
            move-result v0
            const/4 v1, -0x1
            sparse-switch v0, :sswitch_data_0
            goto :goto_0
            :sswitch_0
            const-string v0, "x"
            invoke-virtual {p0, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :goto_0
            const/4 v0, 0x0
            goto :goto_1
            :goto_0
            move v0, v1
            :goto_1
            return v0
            :sswitch_data_0
            .sparse-switch
                0x78 -> :sswitch_0
            .end sparse-switch
        .end method

        .method static count(I)I
            .registers 2
            const/4 v0, 0x0
            :goto_2
            if-ge v0, p0, :cond_6
            add-int/lit8 v0, v0, 0x1
            goto :goto_2
            :cond_6
            return v0
        .end method

        .method static safe()I
            .registers 2
            const/4 v0, 0x1
            :try_start_0
            const/4 v0, 0x4
            invoke-static {}, LBar;->risky()V
            const/4 v0, 0x2
            invoke-static {}, LBar;->risky()V
            const/4 v0, 0x3
            :try_end_0
            .catch Ljava/lang/Exception; {:try_start_0 .. :try_end_0} :catch_0
            return v0
            :catch_0
            move-exception v1
            return v0
        .end method

        .method static wide()J
            .registers 2
            invoke-static {}, LBar;->now()J
            move-result-wide v0
            return-wide v0
        .end method
    """.trimIndent())), "Foo.java", 3)

    @Test
    fun `variables keep their names when they are assigned`() {
        // x = x * 2; return x + 1;
        assertEquals("v0 = x + 1", at("add-int/lit8 v0, p0, 0x1", "add-int", model = bar)!!.definition!!.text)
        val x = at("add-int/lit8 v0, p0, 0x1", "p0", model = bar)
        assertEquals("`p0` holds the parameter `x`, an `int`.", text(x))
        assertEquals("line ${lineIndex("mul-int/lit8 p0, p0, 0x2", 0, bar) + 1}: `x = x * 2`", section(x, "Set in"))
        // String s = a; if (c) s = b; return s.length();
        assertEquals("s.length()", at("invoke-virtual {v0}, Ljava/lang/String;->length()I", "invoke", model = bar)!!.definition!!.text)
        val s = at("invoke-virtual {v0}, Ljava/lang/String;->length()I", "v0", model = bar)
        assertEquals("`v0` holds the local variable `s`, a `String`.", text(s))
        assertEquals("line ${lineIndex("move-object v0, p0", 0, bar) + 1}: `v0 = a`\nline ${lineIndex("move-object v0, p1", 0, bar) + 1}: `s = b`",
                section(s, "Set in"))
        assertEquals("if (s == null) goto :cond_5", at("if-eqz v0, :cond_5", "if-eqz", model = bar)!!.definition!!.text)
        // the debug info ends it, the new value has no name
        assertEquals("`v0` receives `a` here, a `String`. The value isn't used afterwards.", text(at("move-object v0, p0", "v0", occurrence = 1, model = bar)))
    }

    @Test
    fun `values on several paths`() {
        // switch (name) { case "x": … } compiles to two switches, the second one on 0 or -1
        val result = at("return v0", "v0", occurrence = 1, model = bar)
        assertEquals("`v0` holds `0` or `-1`, depending on the path to this line.", text(result))
        assertEquals("line ${lineIndex("const/4 v0, 0x0", 0, bar) + 1}: `v0 = 0`\nline ${lineIndex("move v0, v1", 0, bar) + 1}: `v0 = -1`",
                section(result, "Set in"))
        val hash = at("move-result v0", "v0", model = bar)
        assertEquals("`v0` receives `name.hashCode()` here, an `int`.", text(hash))
        assertEquals("line ${lineIndex("sparse-switch v0, :sswitch_data_0", 0, bar) + 1}: `switch (v0)`", section(hash, "Used in"))
        assertEquals("`v0` holds `name.equals(\"x\")`, a `boolean`.", text(at("if-eqz v0, :goto_0", "v0", model = bar)))
        assertEquals("if (!v0) goto :goto_0", at("if-eqz v0, :goto_0", "if-eqz", model = bar)!!.definition!!.text)

        // a loop: the value of the previous iteration
        assertEquals("`v0` holds an `int`: `0` or `v0 + 1`, depending on the path to this line.", text(at("if-ge v0, p0, :cond_6", "v0", model = bar)))
        assertEquals("line ${lineIndex("if-ge v0, p0, :cond_6", 0, bar) + 1}: `if (v0 >= p0) goto :cond_6`\n" +
                "line ${lineIndex("add-int/lit8 v0, v0, 0x1", 0, bar) + 1}: `v0 = v0 + 1`\nline ${lineIndex("return v0", 2, bar) + 1}: `return v0`",
                section(at("const/4 v0, 0x0", "v0", occurrence = 1, model = bar), "Used in"))
    }

    @Test
    fun `exceptions continue at their handler`() {
        assertEquals("`v0` holds `3`.", text(at("return v0", "v0", occurrence = 3, model = bar)))
        // only the calls may throw, with the value from before them: not 1, as const can't throw
        val handler = at("return v0", "v0", occurrence = 4, model = bar)
        assertEquals("`v0` holds `4` or `2`, depending on the path to this line.", text(handler))
        assertEquals("line ${lineIndex("const/4 v0, 0x4", 0, bar) + 1}: `v0 = 4`\nline ${lineIndex("const/4 v0, 0x2", 0, bar) + 1}: `v0 = 2`",
                section(handler, "Set in"))
        assertEquals("`v0` receives `1` here. The value isn't used afterwards.", text(at("const/4 v0, 0x1", "v0", model = bar)))
        assertEquals("line ${lineIndex("return v0", 4, bar) + 1}: `return v0`", section(at("const/4 v0, 0x2", "v0", model = bar), "Used in"))
        assertEquals("`v0` receives the caught exception here, a `RuntimeException`.", text(at("move-exception v0", "v0")))
        assertEquals("`v0` holds the exception caught in line ${lineOf("move-exception v0")}, a `RuntimeException`.", text(at("throw v0", "v0")))
        assertEquals("`v1` receives the caught exception here, an `Exception`. The value isn't used afterwards.",
                text(at("move-exception v1", "v1", model = bar)))
    }

    @Test
    fun `long values take two registers`() {
        assertEquals("`v0` receives `Bar.now()` here, a `long`. It takes `v1` too, as a `long` or `double` needs two registers.",
                text(at("move-result-wide v0", "v0", model = bar)))
        assertEquals("`v0` holds `Bar.now()`, a `long`.", text(at("return-wide v0", "v0", model = bar)))
    }

    @Test
    fun `local registers and their variables`() {
        val constant = at("const/4 v0, 0x1f", "v0")
        assertEquals("`v0` receives `31` here.", text(constant))
        assertEquals("line ${lineOf("move v1, v0")}: `v1 = x`\nline ${lineOf("if-eqz v0, :cond_0")}: `if (31 == 0) goto :cond_0`\n" +
                "line ${lineOf("move v1, v0", 1)}: `v1 = x`", section(constant, "Used in"))
        val variable = at("move v1, v0", "v0")
        assertEquals("`v0` holds the local variable `x`, an `int`.", text(variable))
        assertEquals("int x", variable!!.definition!!.text)
        assertEquals("line ${lineOf("const/4 v0, 0x1f")}: `v0 = 31`", section(variable, "Set in"))
        // between .end local and .restart local
        assertEquals("`v0` holds `31`.", text(at("if-eqz v0, :cond_0", "v0")))
        assertEquals("`v0` holds the local variable `x`, an `int`.", text(at("move v1, v0", "v0", occurrence = 1)))
    }

    @Test
    fun `methods, fields and types`() {
        val declaration = "com.example.Foo\npublic String greet(String name, long, int)"
        assertEquals(declaration, at(".method public greet(Ljava/lang/String;JI)Ljava/lang/String;", "greet")?.definition?.text)
        val reference = at(invoke, "greet")
        assertEquals(declaration, reference?.definition?.text)
        assertEquals("Declared in this file, line ${lineOf(".method public greet(Ljava/lang/String;JI)Ljava/lang/String;")}.", text(reference))
        assertEquals("com.example.Foo\nprivate int count", at(".field private count:I", "count")?.definition?.text)
        assertEquals("com.example.Foo\nprivate int count", at("iget v1, p0, Lcom/example/Foo;->count:I", "count")?.definition?.text)
        assertEquals("com.example.Foo\npublic static int twice(long, int)", at(".method public static twice(JI)I", ".method")?.definition?.text)

        val types = at(".method public greet(Ljava/lang/String;JI)Ljava/lang/String;", "Ljava")
        assertEquals("String, long, int", types?.title)
        assertEquals("java.lang.String", types?.definition?.text)
        assertEquals("com.example.Foo", at("iget v1, p0, Lcom/example/Foo;->count:I", "Lcom")?.definition?.text)
        assertTrue(text(at("iget v1, p0, Lcom/example/Foo;->count:I", "Lcom")).startsWith("Declared in this file, line 2."))
        assertEquals("public final class com.example.Foo", at(".class public final Lcom/example/Foo;", ".class")?.definition?.text)
    }

    @Test
    fun `directives`() {
        val registers = at(".registers 8", ".registers")
        assertTrue(text(registers).contains("including the parameter registers"))
        assertTrue(text(registers).contains("`greet` has 8 registers: `v0` to `v2` are local, `p0` to `p4` (also `v3` to `v7`) hold the parameters."))
        assertEquals("`p0` (`v3`): `this`\n`p1` (`v4`): `name` (`String`)\n`p2`, `p3` (`v5`, `v6`): parameter 2 (`long`)\n`p4` (`v7`): parameter 3 (`int`)",
                section(registers, "Parameters"))
        assertEquals(registers!!.paragraphs, at(".registers 8", " 8")!!.paragraphs)

        val line = at(".line 3", ".line")
        assertEquals("int x = 31;", line!!.definition!!.text)
        assertTrue(line.definition!!.isSource)
        assertEquals("int x", at(".local v0, \"x\":I", ".local")?.definition?.text)
        assertTrue(text(at(".end local v0", ".end")).startsWith("From here on, `v0` no longer holds `x`."))
        assertEquals("A `RuntimeException` (or a subclass) thrown between `:try_start_0` (line ${lineOf(":try_start_0")}) and " +
                "`:try_end_0` (line ${lineOf(":try_end_0")}) is handled at `:catch_0` (line ${lineOf(":catch_0")}).",
                text(at(".catch Ljava/lang/RuntimeException; {:try_start_0 .. :try_end_0} :catch_0", ".catch")))
        assertTrue(text(at(".packed-switch 0x1", ".packed-switch")).endsWith("Used by `packed-switch p0, :pswitch_data_0` in line ${lineOf("packed-switch p0, :pswitch_data_0")}."))
    }

    @Test
    fun `labels`() {
        val target = at(":cond_0", ":cond_0")
        assertEquals("The target of a conditional jump (`if-*`).", text(target))
        assertEquals("`if-eqz v0, :cond_0`, line ${lineOf("if-eqz v0, :cond_0")}", section(target, "Jumps from"))
        assertEquals("line ${lineOf(":cond_0")}", section(at("if-eqz v0, :cond_0", ":cond_0"), "Defined in"))

        val case = at(":pswitch_0", ":pswitch_0")
        assertEquals("A case of a `packed-switch`. `case 1` of `packed-switch p0, :pswitch_data_0` in line ${lineOf("packed-switch p0, :pswitch_data_0")}.", text(case))
        // the entry of the table isn't a jump
        assertNull(section(case, "Jumps from"))

        assertTrue(text(at(":catch_0", ":catch_0")).contains("Handles `RuntimeException` thrown in the try blocks"))
        assertEquals("`RuntimeException` → `:catch_0` (line ${lineOf(":catch_0")})", section(at(":try_start_0", ":try_start_0"), "Handlers"))
    }

    @Test
    fun `numbers and class headers`() {
        val number = at("const/4 v0, 0x1f", "0x1f")
        assertEquals("31", number!!.definition!!.text)
        assertFalse(text(number).contains("char"))
        assertEquals("As a `float`: `3.0f`. The lower 16 bits are zero, which suits many float values.",
                text(at("const/high16 v0, 0x40400000    # 3.0f", "0x40400000")))
        assertTrue(text(at("# Foo$0 (2 of 2, generated by D8)", "Foo$0")).startsWith("A lambda."))
        val header = at("# Foo (1 of 2)", "Foo")
        assertEquals("A class declared in Foo.java.", text(header))
        assertEquals("public final class com.example.Foo", header!!.definition!!.text)
    }

    @Test
    fun `nothing for whitespace, punctuation and common modifiers`() {
        assertNull(at("if-eqz v0, :cond_0", ","))
        assertNull(at("if-eqz v0, :cond_0", " "))
        assertNull(at(".class public final Lcom/example/Foo;", "final"))
    }

    @Test
    fun `html shows code in backticks`() {
        val html = SmaliDocs.Doc("t", SmaliDocs.Code("a < b"), listOf("Use `x<y`."), listOf("Key" to "1\n2")).toHtml()
        assertTrue(html, html.contains("a &lt; b"))
        assertTrue(html, html.contains("Use <code>x&lt;y</code>."))
        assertTrue(html, html.contains("1<br>2"))
    }
}
