package org.ollide.java2smali

import com.intellij.ide.util.PropertiesComponent

/** The minimum Android API level D8 compiles for. */
class ApiLevel(val level: Int, val androidVersion: String) {
    override fun toString() = "API $level · Android $androidVersion"
}

object ApiLevels {

    /**
     * The levels to choose from. The level decides which Java 8+ language features and APIs D8 has to replace
     * (default methods, records, List.of, ...) and the version of the dex file. 37 is the highest level D8 supports.
     */
    val ALL: List<ApiLevel> = listOf(
            21 to "5.0", 22 to "5.1", 23 to "6.0", 24 to "7.0", 25 to "7.1", 26 to "8.0", 27 to "8.1", 28 to "9",
            29 to "10", 30 to "11", 31 to "12", 32 to "12L", 33 to "13", 34 to "14", 35 to "15", 36 to "16", 37 to "17",
    ).map { (level, version) -> ApiLevel(level, version) }

    /** Android 7.0, the first to support default methods, so D8 doesn't add helper classes for them */
    const val DEFAULT = 24

    private const val PROPERTY = "java2smali.apiLevel"

    /** The level of new conversions: the one chosen last. */
    var selected: Int
        get() = PropertiesComponent.getInstance().getInt(PROPERTY, DEFAULT).takeIf { level -> ALL.any { it.level == level } } ?: DEFAULT
        set(value) = PropertiesComponent.getInstance().setValue(PROPERTY, value, DEFAULT)

    fun of(level: Int): ApiLevel = ALL.first { it.level == level }
}
