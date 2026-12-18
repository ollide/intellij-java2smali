package org.ollide.java2smali

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffDialogHints
import com.intellij.diff.DiffManager
import com.intellij.diff.chains.SimpleDiffRequestChain
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.WindowWrapper
import com.intellij.util.Consumer

/** Shows two versions of the smali code of a source file in the IDE's diff view. */
object SmaliCompare {

    /** Converts the source of [file] for [apiLevel] and compares the result with [file]. */
    fun compareApiLevels(project: Project, file: SmaliVirtualFile, apiLevel: Int) {
        SmaliGenerator.generate(project, file.sourceFile, apiLevel) { other ->
            show(project, createRequest(project, "${file.name}: API ${file.apiLevel} vs API $apiLevel",
                    file to ApiLevels.of(file.apiLevel).toString(), other to ApiLevels.of(apiLevel).toString()))
        }
    }

    /** Regenerates [file] after its source has changed and shows what the change did to the smali code. */
    fun showChanges(project: Project, file: SmaliVirtualFile) {
        SmaliGenerator.generate(project, file.sourceFile, file.apiLevel) { changed ->
            SmaliViewer.open(project, changed)
            show(project, createRequest(project, "${file.name}: before and after changing ${file.sourceFile.name}",
                    file to "Before", changed to "After"))
        }
    }

    /**
     * Shows the change from version `step - 1` to version [step] of the [SmaliHistory];
     * the arrows of the diff view step through the other changes.
     */
    fun showHistory(project: Project, versions: List<SmaliHistory.Version>, step: Int) {
        // the index of the chain can only be passed here, setting it later has no effect
        val chain = SimpleDiffRequestChain(createHistoryRequests(project, versions), step - 1)
        DiffManager.getInstance().showDiff(project, chain, NEW_WINDOW)
    }

    /** One request per change, oldest first */
    fun createHistoryRequests(project: Project?, versions: List<SmaliHistory.Version>): List<SimpleDiffRequest> =
            versions.zipWithNext { old, new ->
                createRequest(project, "${new.file.name}: ${SmaliHistory.describe(old, new)}", old.file to old.label, new.file to new.label)
            }

    /** The smali code is highlighted, but the diff view doesn't offer the explanations and navigation of the viewer. */
    fun createRequest(project: Project?, title: String, left: Pair<SmaliVirtualFile, String>, right: Pair<SmaliVirtualFile, String>): SimpleDiffRequest {
        val factory = DiffContentFactory.getInstance()
        return SimpleDiffRequest(title,
                factory.create(project, left.first.model.text, left.first.fileType),
                factory.create(project, right.first.model.text, right.first.fileType),
                left.second, right.second)
    }

    /**
     * In a window of its own, as a tab beside the source would often be too narrow for two versions of the code.
     * The IDE shows diffs with [DiffDialogHints.FRAME] as an editor tab, unless the hints come with a window consumer.
     */
    private val NEW_WINDOW = DiffDialogHints(WindowWrapper.Mode.FRAME, null, Consumer<WindowWrapper> {})

    private fun show(project: Project, request: SimpleDiffRequest) = DiffManager.getInstance().showDiff(project, request, NEW_WINDOW)
}
