package org.ollide.java2smali

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * The versions of the smali code shown for each source file since the IDE started, to see what each change did.
 * Kept in memory only. Used on the UI thread.
 */
@Service(Service.Level.PROJECT)
class SmaliHistory {

    class Version(val file: SmaliVirtualFile, val time: LocalTime) {
        val timeText: String get() = time.format(TIME_FORMAT)
        val label: String get() = "$timeText · API ${file.apiLevel}"
    }

    private val versionsBySource = HashMap<VirtualFile, MutableList<Version>>()

    /** Adds [file] unless its code is the same as that of the latest version. Drops the oldest version beyond [LIMIT]. */
    fun record(file: SmaliVirtualFile, time: LocalTime = LocalTime.now()) {
        val versions = versionsBySource.getOrPut(file.sourceFile) { mutableListOf() }
        val latest = versions.lastOrNull()?.file
        if (latest != null && latest.apiLevel == file.apiLevel && latest.model.text == file.model.text) return
        versions += Version(file, time)
        if (versions.size > LIMIT) versions.removeAt(0)
    }

    /** Oldest first */
    fun versions(sourceFile: VirtualFile): List<Version> = versionsBySource[sourceFile].orEmpty().toList()

    companion object {
        const val LIMIT = 20

        private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss")

        fun getInstance(project: Project): SmaliHistory = project.service()

        /**
         * What changed in the smali code from [old] to [new], e.g. `main(): +6 −2, new class Foo$Bar`,
         * preceded by the API levels if they differ
         */
        fun describe(old: Version, new: Version): String {
            val changes = SmaliChanges.describe(old.file.model, new.file.model)
            val shown = changes.take(MAX_CHANGES).joinToString(", ") +
                    if (changes.size > MAX_CHANGES) " +${changes.size - MAX_CHANGES} more" else ""
            if (old.file.apiLevel == new.file.apiLevel) return shown
            return "API ${old.file.apiLevel} → API ${new.file.apiLevel}: " + shown.ifEmpty { "same code" }
        }

        private const val MAX_CHANGES = 3
    }
}
