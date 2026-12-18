package org.ollide.java2smali

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile

class GenerateAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = getVirtualFile(e) ?: return
        SmaliGenerator.generate(project, file)
    }

    override fun update(e: AnActionEvent) {
        val project = e.project
        val file = getVirtualFile(e)

        val applicable = project != null && file != null && !file.isDirectory
                && file.fileType.defaultExtension in SUPPORTED_EXTENSIONS
                && ProjectRootManager.getInstance(project).fileIndex.getModuleForFile(file) != null
        e.presentation.isEnabled = applicable
        // keeps right-click menus short, the main menu shows the action disabled instead
        if (e.isFromContextMenu) e.presentation.isVisible = applicable
    }

    /** The editor's file, or the file selected in the project view */
    private fun getVirtualFile(e: AnActionEvent): VirtualFile? = e.getData(CommonDataKeys.VIRTUAL_FILE)

    private companion object {
        val SUPPORTED_EXTENSIONS = setOf("java", "kt")
    }
}
