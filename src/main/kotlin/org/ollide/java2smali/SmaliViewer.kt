package org.ollide.java2smali

import com.intellij.codeInsight.actions.ReaderModeMatcher
import com.intellij.codeInsight.actions.ReaderModeProvider
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import java.io.IOException
import java.util.function.Function
import javax.swing.JComponent
import javax.swing.SwingConstants

/** Read-only, in-memory file with the smali code of all classes of [sourceFile]. */
class SmaliVirtualFile(val sourceFile: VirtualFile, private val sourceText: String, val smaliClasses: List<SmaliClass>) :
        LightVirtualFile(sourceFile.nameWithoutExtension + SMALI_EXTENSION, smaliFileType(), "") {

    val model = SmaliModel(smaliClasses, sourceFile.name, StringUtil.countNewLines(sourceText) + 1)

    /** Whether the source has been changed since the smali code was generated. Requires a read action. */
    val isStale: Boolean
        get() {
            val document = if (sourceFile.isValid) FileDocumentManager.getInstance().getDocument(sourceFile) else null
            return document == null || !StringUtil.equals(document.immutableCharSequence, sourceText)
        }

    init {
        setContent(null, model.text, false)
        isWritable = false
    }

    fun copy() = SmaliVirtualFile(sourceFile, sourceText, smaliClasses)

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

    private const val SIDE_BY_SIDE_PROPERTY = "java2smali.sideBySide"

    /** Whether the smali code is shown next to the source or in a regular tab. */
    var isSideBySide: Boolean
        get() = PropertiesComponent.getInstance().getBoolean(SIDE_BY_SIDE_PROPERTY, true)
        set(value) = PropertiesComponent.getInstance().setValue(SIDE_BY_SIDE_PROPERTY, value, true)

    /** Shows the smali code and replaces the tab of an earlier run for the same source file. */
    fun open(project: Project, file: SmaliVirtualFile) {
        val editorManager = FileEditorManagerEx.getInstanceEx(project)
        val oldFiles = editorManager.openFiles.filter { it is SmaliVirtualFile && it.sourceFile == file.sourceFile }

        if (isSideBySide) openBesideSource(editorManager, file) else openInSourceWindow(editorManager, file)
        // closed last, as this would remove the split if there is no other tab
        oldFiles.forEach { oldFile ->
            // without the window, IDEA would show the source in the split instead of removing it
            editorManager.windows.filter { oldFile in it.fileList }.forEach { editorManager.closeFile(oldFile, it) }
        }
    }

    /** Switches between the side-by-side view and a regular tab. */
    fun toggleSideBySide(project: Project, file: SmaliVirtualFile) {
        isSideBySide = !isSideBySide
        open(project, file.copy())
    }

    private fun openInSourceWindow(editorManager: FileEditorManagerEx, file: SmaliVirtualFile) {
        editorManager.windows.firstOrNull { file.sourceFile in it.fileList }?.let { editorManager.currentWindow = it }
        editorManager.openFile(file, true)
    }

    /** The focus stays in the source, so that moving the caret there updates the smali code. */
    private fun openBesideSource(editorManager: FileEditorManagerEx, file: SmaliVirtualFile) {
        val windows = editorManager.windows
        val smaliWindow = windows.firstOrNull { window ->
            window.fileList.any { it is SmaliVirtualFile } && file.sourceFile !in window.fileList
        }
        if (smaliWindow != null && windows.size > 1) {
            val sourceWindow = windows.firstOrNull { file.sourceFile in it.fileList } ?: windows.first { it != smaliWindow }
            editorManager.currentWindow = smaliWindow
            editorManager.openFile(file, false)
            editorManager.currentWindow = sourceWindow
            editorManager.openFile(file.sourceFile, true)
            return
        }
        // makes sure that the source is visible, it may have been closed during the build
        editorManager.openFile(file.sourceFile, true)
        // all arguments are passed, as the method generated for default values differs between IDE versions
        val newWindow = editorManager.currentWindow?.split(SwingConstants.VERTICAL, true, file, false, true)
        if (newWindow == null) editorManager.openFile(file, true)
    }
}

/** Adds a banner to the smali editor which allows saving the code. */
/** Generated code can't be edited, so the IDE's reader mode (and its label in the editor) only gets in the way. */
class SmaliReaderModeMatcher : ReaderModeMatcher {
    override fun matches(project: Project, file: VirtualFile, editor: Editor?, mode: ReaderModeProvider.ReaderMode): Boolean? =
            if (file is SmaliVirtualFile) false else null
}

class SmaliNotificationProvider : EditorNotificationProvider, DumbAware {

    override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
        if (file !is SmaliVirtualFile) return null
        return Function { editor ->
            val isStale = file.isStale
            val status = if (isStale) EditorNotificationPanel.Status.Warning else EditorNotificationPanel.Status.Info
            EditorNotificationPanel(editor, status).apply {
                text = when {
                    isStale -> "${file.sourceFile.name} has changed"
                    file.smaliClasses.size > 1 -> "Generated from ${file.sourceFile.name} (${file.smaliClasses.size} classes)"
                    else -> "Generated from ${file.sourceFile.name}"
                }
                if (isStale && file.sourceFile.isValid) {
                    createActionLabel("Regenerate") { SmaliGenerator.generate(project, file.sourceFile) }
                }
                createActionLabel(if (SmaliViewer.isSideBySide) "Show in tab" else "Show beside source") {
                    SmaliViewer.toggleSideBySide(project, file)
                }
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
