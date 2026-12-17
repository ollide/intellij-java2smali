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
        val module = ProjectRootManager.getInstance(project).fileIndex.getModuleForFile(file) ?: return

        SmaliGenerator(project, module, file).run()
    }

    override fun update(e: AnActionEvent) {
        val project = e.project
        val file = getVirtualFile(e)

        e.presentation.isEnabled = project != null && file != null
                && file.fileType.defaultExtension in SUPPORTED_EXTENSIONS
                && ProjectRootManager.getInstance(project).fileIndex.getModuleForFile(file) != null
    }

    private fun getVirtualFile(e: AnActionEvent): VirtualFile? = e.getData(CommonDataKeys.PSI_FILE)?.virtualFile

    private companion object {
        val SUPPORTED_EXTENSIONS = setOf("java", "kt")
    }
}
