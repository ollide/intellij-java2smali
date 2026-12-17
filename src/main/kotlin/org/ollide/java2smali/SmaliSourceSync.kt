package org.ollide.java2smali

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.ui.EditorNotifications
import com.intellij.util.ui.update.Activatable
import com.intellij.util.ui.update.UiNotifyConnector

/**
 * Highlights the code which belongs together when the caret moves in the smali or in the source editor.
 * Only active while the smali editor is visible and the source is unchanged.
 */
class SmaliSourceSync private constructor(
        private val smaliEditor: Editor,
        private val file: SmaliVirtualFile,
        private val sourceDocument: Document,
) : CaretListener, DocumentListener, Activatable, Disposable {

    private val highlighters = mutableListOf<RangeHighlighter>()
    private var isStale = file.isStale

    /** Editors are never showing in headless tests. */
    private val isVisible: Boolean
        get() = smaliEditor.contentComponent.isShowing || ApplicationManager.getApplication().isUnitTestMode

    override fun caretPositionChanged(event: CaretEvent) {
        val editor = event.editor
        val line = event.newPosition.line
        when {
            !isVisible || isStale || event.caret != editor.caretModel.primaryCaret -> return
            editor === smaliEditor -> showSource(line)
            isSourceEditor(editor) -> showSmali(line)
        }
    }

    override fun documentChanged(event: DocumentEvent) {
        val wasStale = isStale
        isStale = file.isStale
        if (isStale != wasStale) {
            clear()
            smaliEditor.project?.let { EditorNotifications.getInstance(it).updateNotifications(file) }
        }
    }

    override fun showNotify() {
        val sourceEditor = getSourceEditors().firstOrNull()
        if (sourceEditor != null && !isStale) showSmali(sourceEditor.caretModel.logicalPosition.line)
    }

    override fun hideNotify() = clear()

    override fun dispose() = clear()

    private fun showSource(smaliLine: Int) {
        clear()
        val sourceLine = file.model.getSourceLine(smaliLine) ?: return
        highlight(sourceLine)
        getSourceEditors().forEach { scrollTo(it, sourceLine) }
    }

    private fun showSmali(sourceLine: Int) {
        clear()
        val blocks = highlight(sourceLine)
        val visibleRange = smaliEditor.calculateVisibleRange()
        val isAnyVisible = blocks.any { visibleRange.contains(smaliEditor.document.getLineStartOffset(it.smaliLines.first)) }
        if (blocks.isNotEmpty() && !isAnyVisible) scrollTo(smaliEditor, blocks.first().smaliLines.first)
    }

    private fun highlight(sourceLine: Int): List<SmaliModel.LineBlock> {
        val blocks = file.model.getBlocks(sourceLine)
        if (blocks.isNotEmpty()) {
            blocks.forEach { addHighlighter(smaliEditor, it.smaliLines) }
            getSourceEditors().forEach { addHighlighter(it, sourceLine..sourceLine) }
        }
        return blocks
    }

    private fun addHighlighter(editor: Editor, lines: IntRange) {
        highlighters += editor.markupModel.addRangeHighlighter(
                EditorColors.IDENTIFIER_UNDER_CARET_ATTRIBUTES,
                editor.document.getLineStartOffset(lines.first), editor.document.getLineEndOffset(lines.last),
                HighlighterLayer.ADDITIONAL_SYNTAX, HighlighterTargetArea.LINES_IN_RANGE)
    }

    private fun scrollTo(editor: Editor, line: Int) =
            editor.scrollingModel.scrollTo(LogicalPosition(line, 0), ScrollType.MAKE_VISIBLE)

    private fun getSourceEditors(): List<Editor> =
            EditorFactory.getInstance().getEditors(sourceDocument, smaliEditor.project).toList()

    private fun isSourceEditor(editor: Editor) = editor.document === sourceDocument && editor.project == smaliEditor.project

    private fun clear() {
        highlighters.forEach { if (it.isValid) it.dispose() }
        highlighters.clear()
    }

    companion object {
        fun install(smaliEditor: Editor, file: SmaliVirtualFile) {
            val sourceDocument = FileDocumentManager.getInstance().getDocument(file.sourceFile) ?: return
            val sync = SmaliSourceSync(smaliEditor, file, sourceDocument)
            EditorUtil.disposeWithEditor(smaliEditor, sync)
            EditorFactory.getInstance().eventMulticaster.addCaretListener(sync, sync)
            sourceDocument.addDocumentListener(sync, sync)
            Disposer.register(sync, UiNotifyConnector.installOn(smaliEditor.contentComponent, sync))
        }
    }
}
