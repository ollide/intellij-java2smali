package samples

class HelloKotlin(private val name: String) {

    data class Greeting(val text: String, val length: Int)

    fun greet(): Greeting {
        val text = listOf("Hello", name).joinToString(" ") { it.uppercase() }
        return Greeting(text, text.length)
    }
}
