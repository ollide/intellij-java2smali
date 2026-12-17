package org.ollide.java2smali

import com.intellij.psi.TokenType
import org.junit.Assert.assertEquals
import org.junit.Test

class SmaliLexerTest {

    @Test
    fun declarations() {
        assertTokens(".class public final Lcom/example/A\$B;", "DIRECTIVE .class", "MODIFIER public", "MODIFIER final", "TYPE Lcom/example/A\$B;")
        assertTokens(".field private count:I", "DIRECTIVE .field", "MODIFIER private", "FIELD count", "TEXT :", "TYPE I")
        assertTokens(".method constructor <init>(I[Ljava/lang/String;J)V",
                "DIRECTIVE .method", "MODIFIER constructor", "METHOD <init>", "TEXT (", "TYPE I[Ljava/lang/String;J", "TEXT )", "TYPE V")
        assertTokens(".end method", "DIRECTIVE .end method")
        assertTokens(".registers 3", "DIRECTIVE .registers", "NUMBER 3")
        assertTokens("    .local v0, \"x\":I", "DIRECTIVE .local", "REGISTER v0", "TEXT ,", "STRING \"x\"", "TEXT :", "TYPE I")
    }

    @Test
    fun instructions() {
        assertTokens("    invoke-virtual {p0, v12}, Lcom/example/A;->v1(I)V",
                "INSTRUCTION invoke-virtual", "TEXT {", "REGISTER p0", "TEXT ,", "REGISTER v12", "TEXT }", "TEXT ,",
                "TYPE Lcom/example/A;", "TEXT ->", "METHOD v1", "TEXT (", "TYPE I", "TEXT )", "TYPE V")
        assertTokens("    iget v0, p0, LA;->p1:I",
                "INSTRUCTION iget", "REGISTER v0", "TEXT ,", "REGISTER p0", "TEXT ,", "TYPE LA;", "TEXT ->", "FIELD p1", "TEXT :", "TYPE I")
        assertTokens("    add-int/lit8 v0, v0, -0x1", "INSTRUCTION add-int/lit8", "REGISTER v0", "TEXT ,", "REGISTER v0", "TEXT ,", "NUMBER -0x1")
        assertTokens("    new-array v0, v1, [I", "INSTRUCTION new-array", "REGISTER v0", "TEXT ,", "REGISTER v1", "TEXT ,", "TYPE [I")
        assertTokens("    const-string v0, \"a \\\" # b\"    # note",
                "INSTRUCTION const-string", "REGISTER v0", "TEXT ,", "STRING \"a \\\" # b\"", "COMMENT # note")
        assertTokens("    if-eqz v0, :cond_0", "INSTRUCTION if-eqz", "REGISTER v0", "TEXT ,", "LABEL :cond_0")
        assertTokens("    :cond_0", "LABEL :cond_0")
    }

    @Test
    fun annotations() {
        assertTokens(".annotation system Ldalvik/annotation/InnerClass;",
                "DIRECTIVE .annotation", "MODIFIER system", "TYPE Ldalvik/annotation/InnerClass;")
        assertTokens("    accessFlags = 0x8", "TEXT accessFlags", "TEXT =", "NUMBER 0x8")
    }

    @Test
    fun `unterminated strings end at the end of the line`() {
        assertTokens("\"abc\n.line 1", "STRING \"abc", "DIRECTIVE .line", "NUMBER 1")
        assertTokens("\"abc\\", "STRING \"abc\\")
    }

    private fun assertTokens(text: String, vararg expected: String) {
        val tokens = mutableListOf<String>()
        val lexer = SmaliLexer()
        lexer.start(text)
        var end = 0
        while (lexer.tokenType != null) {
            assertEquals("tokens must not have gaps", end, lexer.tokenStart)
            end = lexer.tokenEnd
            if (lexer.tokenType != TokenType.WHITE_SPACE) tokens += "${lexer.tokenType} ${lexer.tokenText}"
            lexer.advance()
        }
        assertEquals(text.length, end)
        assertEquals(expected.toList(), tokens)
    }
}
