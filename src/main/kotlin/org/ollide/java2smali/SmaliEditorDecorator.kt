package org.ollide.java2smali

import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.SeparatorPlacement
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.ui.JBColor
import java.awt.Font

/**
 * Separates the classes in the smali editor: highlights their headers and makes every class collapsible.
 * Helper classes of D8 and Kotlin's metadata are collapsed by default.
 */
class SmaliEditorDecorator : EditorFactoryListener {

    override fun editorCreated(event: EditorFactoryEvent) {
        val editor = event.editor
        val file = FileDocumentManager.getInstance().getFile(editor.document) as? SmaliVirtualFile ?: return

        file.model.sections.forEachIndexed { index, section ->
            val name = editor.markupModel.addRangeHighlighter(
                    section.name.startOffset, section.name.endOffset,
                    HighlighterLayer.ADDITIONAL_SYNTAX, CLASS_NAME_ATTRIBUTES, HighlighterTargetArea.EXACT_RANGE)
            if (index > 0) {
                name.lineSeparatorColor = editor.colorsScheme.getColor(CodeInsightColors.METHOD_SEPARATORS_COLOR) ?: JBColor.border()
                name.lineSeparatorPlacement = SeparatorPlacement.TOP
            }
        }
        editor.foldingModel.runBatchFoldingOperation {
            file.model.sections.forEach {
                editor.foldingModel.addFoldRegion(it.headerEnd, it.end, " …")?.isExpanded = !it.isHelper
            }
            file.model.metadata.forEach {
                editor.foldingModel.addFoldRegion(it.startOffset, it.endOffset, "# Kotlin metadata …")?.isExpanded = false
            }
        }
        SmaliSourceSync.install(editor, file)
        SmaliOccurrenceHighlighter.install(editor, file)
    }

    private companion object {
        /** Stands out from the rest of the header, which has the color of a comment. Follows changes of the theme. */
        val CLASS_NAME_ATTRIBUTES = TextAttributes(
                JBColor.lazy { EditorColorsManager.getInstance().globalScheme.defaultForeground }, null, null, null, Font.BOLD)
    }
}
