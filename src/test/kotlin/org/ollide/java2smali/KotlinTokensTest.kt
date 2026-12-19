package org.ollide.java2smali

import org.junit.Assert.assertEquals
import org.junit.Test

class KotlinTokensTest {

    @Test
    fun `soft keywords are keywords where they are modifiers`() {
        assertEquals(listOf("private", "suspend"), keywords("private suspend fun load(id: Int): Int"))
        assertEquals(listOf("override", "operator"), keywords("override operator fun get(index: Int): Any?"))
        assertEquals(listOf("data", "private", "constructor"), keywords("data class Item private constructor(val name: String)"))
        assertEquals(listOf("companion"), keywords("companion object"))
        assertEquals(listOf("const"), keywords("const val MAX: Int = 10"))
        assertEquals(listOf("lateinit"), keywords("lateinit var label: String"))
        assertEquals(listOf("vararg"), keywords("fun of(vararg items: Int): List<Int>"))
        assertEquals(listOf("inline", "reified", "out"), keywords("inline fun <reified T> List<out T>.first(): T"))
        assertEquals(listOf("by"), keywords("val size: Int by …"))
        assertEquals(listOf("init"), keywords("/* static */ init { … }"))
    }

    @Test
    fun `soft keywords used as names stay names`() {
        assertEquals(emptyList<String>(), keywords("val data: String"))
        assertEquals(emptyList<String>(), keywords("fun open(value: Int, out: Int): Int"))
        assertEquals(emptyList<String>(), keywords("item.data.value"))
    }

    @Test
    fun `annotations are colored as annotations`() {
        val tokens = tokenize("@file:JvmName(\"Texts\")\n@Throws(IOException::class) fun read()")
        val annotations = KotlinTokens.classify(tokens) { tokens[it] in HARD_KEYWORDS }
                .filterValues { it == KotlinTokens.Kind.ANNOTATION }.keys.sorted().joinToString("") { tokens[it] }
        assertEquals("@file:JvmName@Throws", annotations)
    }

    private fun keywords(code: String): List<String> {
        val tokens = tokenize(code)
        return KotlinTokens.classify(tokens) { tokens[it] in HARD_KEYWORDS }
                .filterValues { it == KotlinTokens.Kind.KEYWORD }.keys.sorted().map { tokens[it] }
    }

    /** Splits like Kotlin's lexer: whitespace, names and single characters. */
    private fun tokenize(code: String) = Regex("\\s+|[\\p{L}_][\\p{L}\\p{Digit}_]*|\"[^\"]*\"|.").findAll(code).map { it.value }.toList()

    private companion object {
        val HARD_KEYWORDS = setOf("fun", "val", "var", "class", "object", "interface", "typealias")
    }
}
