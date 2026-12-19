package samples

import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

data class Item(val name: String, val price: Int, val tags: List<String> = emptyList())

class KotlinFeatures(private val prefix: String = "#") {
    lateinit var label: String
    var count = 0

    fun describe(item: Item?, suffix: String = "!", upper: Boolean = false): String {
        val name = item?.name ?: "none"
        val text = "$prefix$name$suffix"
        return if (upper) text.uppercase() else text
    }

    fun total(items: List<Item>): Int = items.filter { it.price > 0 }.map { it.price }.sum()

    fun first(items: List<Item>): Item = items.firstOrNull()!!

    fun kind(name: String): Int = when (name) {
        "x" -> 1
        "yy" -> 2
        else -> 0
    }

    fun calls(item: Item): String {
        count++
        val short = describe(item, upper = true)
        val same = item == Item("a", 1)
        val copy = item.copy(price = 2)
        val (n, p) = copy
        return short + same + n + p + item.discounted(10) + item.label + Registry.size + create().prefix
    }

    suspend fun load(id: Int): Int {
        val a = fetch(id)
        val b = fetch(a + 1)
        return a + b
    }

    private suspend fun fetch(id: Int): Int = suspendCoroutine { it.resume(id * 2) }

    companion object {
        const val MAX = 10
        fun create(): KotlinFeatures = KotlinFeatures()
    }
}

object Registry {
    val size: Int get() = 3
}

fun Item.discounted(percent: Int): Int = price * (100 - percent) / 100

val Item.label: String get() = "[$name]"
