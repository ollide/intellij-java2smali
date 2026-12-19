package org.ollide.java2smali

import com.intellij.lang.Language
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.editor.richcopy.HtmlSyntaxInfoUtil
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil

/**
 * Highlights source code in the documentation like the editor does.
 *
 * Documentation snippets only get the colors of the lexer. Kotlin's lexer sees modifiers like `private`, `override` or `suspend`
 * as names, the editor colors them in a later pass, so for Kotlin they are colored here: as keywords where they are modifiers,
 * and annotations like `@file:JvmName` as annotations.
 */
object SourceHighlighting {

    fun toHtml(project: Project, language: Language, code: String): String {
        if (language.id != KOTLIN) {
            return HtmlSyntaxInfoUtil.appendHighlightedByLexerAndEncodedAsHtmlCodeSnippet(StringBuilder(), project, language, code, 1f).toString()
        }
        val scheme = EditorColorsManager.getInstance().globalScheme
        val tokens = tokens(project, language, code, scheme)
        val keyword = tokens(project, language, "fun", scheme).single().attributes
        val annotation = scheme.getAttributes(DefaultLanguageHighlighterColors.METADATA) ?: TextAttributes()
        val kinds = KotlinTokens.classify(tokens.map { it.text }) { tokens[it].attributes == keyword }
        val html = StringBuilder()
        tokens.forEachIndexed { index, token ->
            val attributes = when (kinds[index]) {
                KotlinTokens.Kind.KEYWORD -> keyword
                KotlinTokens.Kind.ANNOTATION -> annotation
                null -> token.attributes
            }
            // encoded like the platform does, as the documentation doesn't keep line breaks and spaces otherwise
            val text = StringUtil.escapeXmlEntities(token.text).replace(" ", "&#32;").replace("\n", "<br>")
            HtmlSyntaxInfoUtil.appendStyledSpan(html, attributes, text, 1f)
        }
        return html.toString()
    }

    private class Token(val text: String, val attributes: TextAttributes)

    /** The tokens with the colors the editor's highlighter gives them. */
    private fun tokens(project: Project, language: Language, code: String, scheme: EditorColorsScheme): List<Token> {
        val syntaxHighlighter = SyntaxHighlighterFactory.getSyntaxHighlighter(language, project, null)
        val highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(syntaxHighlighter, scheme)
        highlighter.setText(code)
        val iterator = highlighter.createIterator(0)
        val tokens = mutableListOf<Token>()
        while (!iterator.atEnd()) {
            tokens += Token(code.substring(iterator.start, iterator.end), iterator.textAttributes ?: TextAttributes())
            iterator.advance()
        }
        return tokens
    }

    private const val KOTLIN = "kotlin"
}

/** Which of Kotlin's soft keywords are keywords in the code: the lexer sees them as names, as they may be names elsewhere. */
object KotlinTokens {

    enum class Kind { KEYWORD, ANNOTATION }

    /**
     * @param tokens the code as the lexer splits it, including whitespace
     * @param isKeyword whether the lexer already made a token a keyword, like `fun` or `class`
     */
    fun classify(tokens: List<String>, isKeyword: (Int) -> Boolean): Map<Int, Kind> {
        val kinds = HashMap<Int, Kind>()
        fun next(index: Int) = (index + 1 until tokens.size).firstOrNull { tokens[it].isNotBlank() }
        fun previous(index: Int) = (index - 1 downTo 0).firstOrNull { tokens[it].isNotBlank() }
        fun text(index: Int?) = index?.let { tokens[it] }
        fun isName(index: Int?) = index != null && IDENTIFIER.matches(tokens[index]) && !isKeyword(index)

        // from the end, as a modifier is one if a keyword or another modifier follows it: `private suspend fun`
        for (index in tokens.indices.reversed()) {
            val token = tokens[index]
            if (isKeyword(index)) continue
            val next = next(index)
            val isModifier = when (token) {
                in MODIFIERS -> next != null && (isKeyword(next) || kinds[next] == Kind.KEYWORD) ||
                        // modifiers of parameters: `vararg items: Int`
                        token in PARAMETER_MODIFIERS && isName(next) && text(next?.let(::next)) == ":"
                // variance and reified type parameters: `List<out T>`, `<reified T>`
                in TYPE_PARAMETER_MODIFIERS -> text(previous(index)) in setOf("<", ",") && isName(next)
                "constructor" -> text(next) == "("
                "init" -> text(next) == "{"
                // a delegated property: `val x: Int by …`
                "by" -> text(previous(index)) !in setOf(null, ".", "val", "var", "fun") && text(next) !in setOf(null, ":", "(", "=", ",", ")")
                else -> false
            }
            if (isModifier) kinds[index] = Kind.KEYWORD
        }
        // annotations: `@Throws`, `@file:JvmName`, `@kotlin.jvm.Synchronized`
        for (index in tokens.indices) {
            if (tokens[index] != "@") continue
            var end = index + 1
            if (end + 1 < tokens.size && tokens[end] in USE_SITE_TARGETS && tokens[end + 1] == ":") end += 2
            while (end < tokens.size && (IDENTIFIER.matches(tokens[end]) || tokens[end] == "." && end + 1 < tokens.size && IDENTIFIER.matches(tokens[end + 1]))) end++
            if (end > index + 1) (index until end).forEach { kinds[it] = Kind.ANNOTATION }
        }
        return kinds
    }

    private val MODIFIERS = setOf(
            "public", "private", "protected", "internal", "open", "final", "abstract", "sealed", "override", "data", "value", "enum", "annotation",
            "inner", "companion", "lateinit", "const", "suspend", "inline", "noinline", "crossinline", "tailrec", "operator", "infix", "external",
            "vararg", "expect", "actual",
    )
    private val PARAMETER_MODIFIERS = setOf("vararg", "noinline", "crossinline")
    private val TYPE_PARAMETER_MODIFIERS = setOf("out", "reified")
    private val USE_SITE_TARGETS = setOf("file", "field", "property", "get", "set", "param", "setparam", "receiver", "delegate")
    private val IDENTIFIER = Regex("[\\p{L}_][\\p{L}\\p{Digit}_]*")
}
