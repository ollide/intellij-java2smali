package org.ollide.java2smali

import com.intellij.openapi.util.TextRange
import com.intellij.util.diff.Diff

/**
 * Summarizes what changed between two versions of the smali code, by class and member,
 * e.g. `new class Foo$Bar` or `greet(): +3 −1`.
 *
 * `.line` directives are ignored, as an edit shifts the source lines of all code below it,
 * and so is the Kotlin metadata, which changes with almost every edit of a Kotlin file.
 */
object SmaliChanges {

    fun describe(old: SmaliModel, new: SmaliModel): List<String> {
        val changes = mutableListOf<String>()
        val oldClasses = old.classes.associateBy { it.name }
        val newNames = new.classes.map { it.name }.toSet()

        for (newClass in new.classes) {
            val oldClass = oldClasses[newClass.name]
            if (oldClass == null) {
                changes += "new class ${newClass.name}"
                continue
            }
            val memberChanges = describeMembers(old, oldClass, new, newClass)
            changes += memberChanges
            if (memberChanges.isEmpty() && classRest(old, oldClass) != classRest(new, newClass)) {
                changes += "${newClass.name} changed"
            }
        }
        old.classes.filter { it.name !in newNames }.mapTo(changes) { "removed class ${it.name}" }

        if (changes.isEmpty() && old.text != new.text) {
            changes += if (old.metadata.isEmpty() && new.metadata.isEmpty()) "only .line numbers" else "only .line numbers and metadata"
        }
        return changes
    }

    private fun describeMembers(old: SmaliModel, oldClass: SmaliModel.ClassInfo, new: SmaliModel, newClass: SmaliModel.ClassInfo): List<String> {
        val changes = mutableListOf<String>()
        val oldMembers = oldClass.members.associateBy { it.key }
        val newKeys = newClass.members.map { it.key }.toSet()

        for (member in newClass.members) {
            val oldMember = oldMembers[member.key]
            when {
                oldMember == null -> changes += "new ${member.kindName} ${member.displayName}"
                member.kind == SmaliModel.MemberKind.METHOD -> {
                    val counts = countChangedLines(code(old, oldMember.range), code(new, member.range))
                    if (counts != null) changes += "${member.displayName}: $counts"
                }
            }
        }
        oldClass.members.filter { it.key !in newKeys }.mapTo(changes) { "removed ${it.kindName} ${it.displayName}" }
        return changes
    }

    /** E.g. `+3 −1`, or null if the lines are the same */
    private fun countChangedLines(old: List<String>, new: List<String>): String? {
        if (old == new) return null
        var inserted = 0
        var deleted = 0
        var change = Diff.buildChanges(old.toTypedArray(), new.toTypedArray())
        while (change != null) {
            inserted += change.inserted
            deleted += change.deleted
            change = change.link
        }
        return listOfNotNull(if (inserted > 0) "+$inserted" else null, if (deleted > 0) "−$deleted" else null)
                .joinToString(" ").ifEmpty { null }
    }

    /** The code of the class outside of its members and the Kotlin metadata, e.g. the super class and annotations */
    private fun classRest(model: SmaliModel, info: SmaliModel.ClassInfo): List<String> {
        val excluded = info.members.map { it.range } + model.metadata.filter { it.startOffset in info.declaration..info.end }
        val text = StringBuilder()
        var offset = info.declaration
        for (range in excluded.sortedBy { it.startOffset }) {
            if (range.startOffset > offset) text.append(model.text, offset, range.startOffset)
            offset = maxOf(offset, range.endOffset)
        }
        if (offset < info.end) text.append(model.text, offset, info.end)
        return normalize(text)
    }

    private fun code(model: SmaliModel, range: TextRange): List<String> = normalize(range.subSequence(model.text))

    private fun normalize(text: CharSequence): List<String> =
            text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith(".line ") }

    private val SmaliModel.Member.key get() = "$kind $name$descriptor"

    private val SmaliModel.Member.range get() = TextRange(start, end)

    private val SmaliModel.Member.kindName get() = if (kind == SmaliModel.MemberKind.METHOD) "method" else "field"

    private val SmaliModel.Member.displayName get() = if (kind == SmaliModel.MemberKind.METHOD) "$name()" else name
}
