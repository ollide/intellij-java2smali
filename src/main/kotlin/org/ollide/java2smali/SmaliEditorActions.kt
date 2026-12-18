package org.ollide.java2smali

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.PopupStep
import com.intellij.openapi.ui.popup.util.BaseListPopupStep
import java.io.IOException
import javax.swing.JComponent

/**
 * An action of the smali editor, in its context menu and the "⋮" menu of its banner.
 * Popups open underneath the banner's "⋮" menu if they were chosen from it, otherwise at the best position for the context.
 */
abstract class SmaliEditorAction : AnAction(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    final override fun update(e: AnActionEvent) {
        val file = e.smaliFile
        e.presentation.isVisible = file != null && e.project != null
        e.presentation.isEnabled = e.presentation.isVisible && isEnabled(e.project!!, file!!)
        if (file != null) updateText(e, file)
    }

    final override fun actionPerformed(e: AnActionEvent) {
        val file = e.smaliFile ?: return
        perform(e.project ?: return, file) { popup -> show(popup, e.dataContext) }
    }

    protected open fun isEnabled(project: Project, file: SmaliVirtualFile): Boolean = true

    protected open fun updateText(e: AnActionEvent, file: SmaliVirtualFile) = Unit

    protected abstract fun perform(project: Project, file: SmaliVirtualFile, show: (JBPopup) -> Unit)

    private val AnActionEvent.smaliFile get() = getData(CommonDataKeys.VIRTUAL_FILE) as? SmaliVirtualFile

    companion object {
        /** Where the banner shows the popups of the actions */
        val POPUP_ANCHOR: DataKey<JComponent> = DataKey.create("java2smali.popupAnchor")

        fun show(popup: JBPopup, dataContext: DataContext) {
            val anchor = dataContext.getData(POPUP_ANCHOR)
            if (anchor != null && anchor.isShowing) popup.showUnderneathOf(anchor) else popup.showInBestPositionFor(dataContext)
        }

        /** A list popup of [items] which calls [onChosen] after it has closed */
        fun <T> listPopup(title: String, items: List<T>, selected: T?, text: (T) -> String = { it.toString() }, onChosen: (T) -> Unit): JBPopup {
            val step = object : BaseListPopupStep<T>(title, items) {
                override fun getTextFor(value: T) = text(value)
                override fun onChosen(selectedValue: T, finalChoice: Boolean): PopupStep<*>? = doFinalStep { onChosen(selectedValue) }
            }
            step.defaultOptionIndex = maxOf(0, items.indexOf(selected))
            return JBPopupFactory.getInstance().createListPopup(step)
        }
    }
}

/** The chosen level is used for later conversions as well. */
class ChangeApiLevelAction : SmaliEditorAction() {
    override fun isEnabled(project: Project, file: SmaliVirtualFile) = file.sourceFile.isValid

    override fun perform(project: Project, file: SmaliVirtualFile, show: (JBPopup) -> Unit) = show(createPopup(project, file))

    companion object {
        /** Also used by the API level link of the banner */
        fun createPopup(project: Project, file: SmaliVirtualFile): JBPopup =
                listPopup("Minimum API Level", ApiLevels.ALL, ApiLevels.of(file.apiLevel)) {
                    ApiLevels.selected = it.level
                    SmaliGenerator.generate(project, file.sourceFile, it.level)
                }
    }
}

/** Comparing a changed source with another level would mix up both changes, so it needs the current code. */
class CompareApiLevelsAction : SmaliEditorAction() {
    override fun isEnabled(project: Project, file: SmaliVirtualFile) = file.sourceFile.isValid && !file.isStale

    override fun perform(project: Project, file: SmaliVirtualFile, show: (JBPopup) -> Unit) {
        val levels = ApiLevels.ALL.filter { it.level != file.apiLevel }
        show(listPopup("Compare with", levels, levels.firstOrNull { it.level > file.apiLevel }) {
            SmaliCompare.compareApiLevels(project, file, it.level)
        })
    }
}

/** Lists the changes, newest first; the diff view shows the chosen one and steps through the others. */
class HistoryAction : SmaliEditorAction() {
    override fun isEnabled(project: Project, file: SmaliVirtualFile) = SmaliHistory.getInstance(project).versions(file.sourceFile).size > 1

    override fun perform(project: Project, file: SmaliVirtualFile, show: (JBPopup) -> Unit) {
        val versions = SmaliHistory.getInstance(project).versions(file.sourceFile)
        val steps = (versions.size - 1 downTo 1).toList()
        show(listPopup("Changes of ${file.name}", steps, steps.firstOrNull(),
                { "${versions[it].timeText}  ${SmaliHistory.describe(versions[it - 1], versions[it])}" }) {
            SmaliCompare.showHistory(project, versions, it)
        })
    }
}

class ToggleSideBySideAction : SmaliEditorAction() {
    override fun updateText(e: AnActionEvent, file: SmaliVirtualFile) {
        e.presentation.text = if (SmaliViewer.isSideBySide) "Show in Tab" else "Show Beside Source"
    }

    override fun perform(project: Project, file: SmaliVirtualFile, show: (JBPopup) -> Unit) = SmaliViewer.toggleSideBySide(project, file)
}

class SaveToDirectoryAction : SmaliEditorAction() {
    override fun perform(project: Project, file: SmaliVirtualFile, show: (JBPopup) -> Unit) {
        val descriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor()
        val directory = FileChooser.chooseFile(descriptor, project, null) ?: return

        val existing = with(SmaliVirtualFile) { file.smaliClasses.map { it.fileName } }.filter { directory.findChild(it) != null }
        if (existing.isNotEmpty() && !MessageDialogBuilder
                        .yesNo("Overwrite Files?", "These files already exist:\n" + existing.joinToString("\n"))
                        .ask(project)) {
            return
        }
        try {
            file.saveTo(directory)
        } catch (e: IOException) {
            Messages.showErrorDialog(project, e.message, "Could Not Save Smali Files")
        }
    }
}
