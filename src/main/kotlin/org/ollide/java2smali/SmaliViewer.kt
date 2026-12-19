package org.ollide.java2smali

import com.intellij.codeInsight.actions.ReaderModeMatcher
import com.intellij.codeInsight.actions.ReaderModeProvider
import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.ClickListener
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.components.DropDownLink
import java.awt.Cursor
import java.awt.event.MouseEvent
import java.io.IOException
import java.nio.file.Path
import java.util.function.Function
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.SwingConstants

/**
 * Read-only, in-memory file with the smali code of all classes of [sourceFile].
 *
 * @property apiLevel the minimum Android API level the code was generated for
 */
class SmaliVirtualFile(
        val sourceFile: VirtualFile,
        val sourceText: String,
        val smaliClasses: List<SmaliClass>,
        val apiLevel: Int = ApiLevels.DEFAULT,
        /** Output directories and libraries of the module, to read Kotlin's metadata of the classes the code uses. */
        val classpath: List<Path> = emptyList(),
) :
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

    fun copy() = SmaliVirtualFile(sourceFile, sourceText, smaliClasses, apiLevel, classpath)

    /** Kotlin's description of the classes, read when needed and kept with the file. */
    val kotlinClasses by lazy { KotlinClasses(model, classpath) }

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

    /** Shows the smali code and replaces the tab of an earlier run for the same source file. Adds it to the [SmaliHistory]. */
    fun open(project: Project, file: SmaliVirtualFile) {
        // before opening, as the banner offers the history once there are two versions
        SmaliHistory.getInstance(project).record(file)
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

/** Generated code can't be edited, so the IDE's reader mode (and its label in the editor) only gets in the way. */
class SmaliReaderModeMatcher : ReaderModeMatcher {
    override fun matches(project: Project, file: VirtualFile, editor: Editor?, mode: ReaderModeProvider.ReaderMode): Boolean? =
            if (file is SmaliVirtualFile) false else null
}

/**
 * Adds a banner to the smali editor which tells where the code comes from. It offers the API level, or regenerating
 * after the source has changed; the other actions are in its "⋮" menu and the editor's context menu.
 */
class SmaliNotificationProvider : EditorNotificationProvider, DumbAware {

    override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
        if (file !is SmaliVirtualFile) return null
        return Function { editor ->
            val isStale = file.isStale
            SmaliBanner(editor, if (isStale) EditorNotificationPanel.Status.Warning else EditorNotificationPanel.Status.Info).apply {
                val classes = if (file.smaliClasses.size > 1) " (${file.smaliClasses.size} classes)" else ""
                text = if (isStale) "${file.sourceFile.name} has changed" else "Generated from ${file.sourceFile.name}$classes"
                if (isStale && file.sourceFile.isValid) {
                    createActionLabel("Regenerate") { SmaliGenerator.generate(project, file.sourceFile, file.apiLevel, build = true) }
                } else if (file.sourceFile.isValid) {
                    addDropDownLink("API ${file.apiLevel}", "Generated for ${ApiLevels.of(file.apiLevel)}. Click to change the minimum API level.") {
                        ChangeApiLevelAction.createPopup(project, file)
                    }
                }
                setMoreActions { anchor -> showMoreActions(project, file, anchor) }
            }
        }
    }

    /** A menu like the context menu, which shows unavailable actions disabled, unlike a list popup which looks clickable throughout */
    private fun showMoreActions(project: Project, file: SmaliVirtualFile, anchor: JComponent) {
        val group = ActionManager.getInstance().getAction(EDITOR_ACTIONS) as ActionGroup
        val context = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, project)
                .add(CommonDataKeys.VIRTUAL_FILE, file)
                .add(SmaliEditorAction.POPUP_ANCHOR, anchor)
                .build()
        val menu = ActionManager.getInstance().createActionPopupMenu(PLACE, group)
        menu.setDataContext { context }
        menu.component.show(anchor, 0, anchor.height)
    }

    private companion object {
        /** Declared in plugin.xml */
        const val EDITOR_ACTIONS = "java2smali.SmaliEditorActions"
        const val PLACE = "SmaliEditorBanner"
    }
}

/** A banner with a drop-down link, which can be clicked including its arrow, and an icon for a menu at its end. */
class SmaliBanner(editor: FileEditor, status: Status) : EditorNotificationPanel(editor, status) {

    /** Added like the links of [createActionLabel] */
    fun addDropDownLink(text: String, toolTip: String, popup: () -> JBPopup) {
        myLinksPanel.add(DropDownLink(text) { popup() }.apply { toolTipText = toolTip })
    }

    /** Uses the icon at the end of the banner, which the IDE's banners use for their settings */
    fun setMoreActions(onClick: (JComponent) -> Unit) {
        myGearLabel.icon = AllIcons.Actions.More
        myGearLabel.toolTipText = MORE_ACTIONS
        myGearLabel.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        object : ClickListener() {
            override fun onClick(event: MouseEvent, clickCount: Int): Boolean {
                onClick(myGearLabel)
                return true
            }
        }.installOn(myGearLabel)
    }

    /** The label of the "⋮" menu, for tests */
    val moreActionsLabel: JLabel? get() = myGearLabel.takeIf { it.toolTipText == MORE_ACTIONS }

    private companion object {
        const val MORE_ACTIONS = "More actions"
    }
}
