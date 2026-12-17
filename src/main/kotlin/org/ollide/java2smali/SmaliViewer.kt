package org.ollide.java2smali

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import java.io.IOException
import java.util.function.Function
import javax.swing.JComponent

/**
 * Read-only, in-memory file with the smali code of all classes of [sourceFile].
 * If there is more than one class, each of them starts with a header comment.
 */
class SmaliVirtualFile(val sourceFile: VirtualFile, val smaliClasses: List<SmaliClass>) :
        LightVirtualFile(sourceFile.nameWithoutExtension + SMALI_EXTENSION, smaliFileType(), "") {

    /** Text ranges of the classes, empty if there is only a single class. */
    val sections: List<Section>

    init {
        val text = StringBuilder()
        sections = if (smaliClasses.size < 2) {
            smaliClasses.forEach { text.append(it.text) }
            emptyList()
        } else {
            smaliClasses.mapIndexed { index, smaliClass ->
                if (index > 0) text.append("\n\n")
                val start = text.length
                text.append("# ${smaliClass.name} (${index + 1} of ${smaliClasses.size})")
                val headerEnd = text.length
                text.append("\n").append(smaliClass.text.trimEnd())
                Section(start, headerEnd, text.length)
            }
        }
        setContent(null, text, false)
        isWritable = false
    }

    /** The header is located at [start] until [headerEnd], followed by the class until [end]. */
    class Section(val start: Int, val headerEnd: Int, val end: Int)

    /** Creates one file per class in [directory], as expected by the smali assembler. */
    @Throws(IOException::class)
    fun saveTo(directory: VirtualFile) {
        WriteAction.run<IOException> {
            smaliClasses.forEach { VfsUtil.saveText(directory.findOrCreateChildData(this, it.fileName), it.text) }
        }
    }

    companion object {
        const val SMALI_EXTENSION = ".smali"

        val SmaliClass.fileName: String get() = name + SMALI_EXTENSION

        /** Uses the file type of an installed smali plugin, if there is one. */
        private fun smaliFileType(): FileType =
                FileTypeManager.getInstance().getFileTypeByFileName("a$SMALI_EXTENSION").takeUnless { it.isBinary }
                        ?: SmaliFileType
    }
}

object SmaliViewer {

    /** Shows the smali code in an editor tab and replaces the tab of an earlier run for the same source file. */
    fun open(project: Project, sourceFile: VirtualFile, smaliClasses: List<SmaliClass>) {
        val editorManager = FileEditorManager.getInstance(project)
        editorManager.openFiles
                .filter { it is SmaliVirtualFile && it.sourceFile == sourceFile }
                .forEach { editorManager.closeFile(it) }
        editorManager.openFile(SmaliVirtualFile(sourceFile, smaliClasses), true)
    }
}

/** Adds a banner to the smali editor which allows saving the code. */
class SmaliNotificationProvider : EditorNotificationProvider, DumbAware {

    override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
        if (file !is SmaliVirtualFile) return null
        return Function { editor ->
            EditorNotificationPanel(editor, EditorNotificationPanel.Status.Info).apply {
                text = "Generated from ${file.sourceFile.name}" +
                        if (file.smaliClasses.size > 1) " (${file.smaliClasses.size} classes)" else ""
                createActionLabel("Save to directory…") { save(project, file) }
            }
        }
    }

    private fun save(project: Project, file: SmaliVirtualFile) {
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
